// Executable helper for the local-shell `adb` function.
//
// It transports argv and terminal stdio to ShellAdbBridge in the app process
// over a filesystem Unix socket. Native code is used instead of app-data shell
// scripts because targetSdk 36 denies exec() of writable app files.

#include <errno.h>
#include <fcntl.h>
#include <poll.h>
#include <signal.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/socket.h>
#include <sys/un.h>
#include <termios.h>
#include <unistd.h>

#define H_STDIN 1
#define H_WINSIZE 2
#define H_SIGNAL 3
#define H_STDIN_EOF 4
#define A_STDOUT 1
#define A_STDERR 2
#define A_EXIT 3
#define A_ERROR 4

static volatile sig_atomic_t g_sigwinch = 0;
static volatile sig_atomic_t g_sigint = 0;
static volatile sig_atomic_t g_sigterm = 0;

static void on_sigwinch(int sig) { (void) sig; g_sigwinch = 1; }
static void on_sigint(int sig) { (void) sig; g_sigint = 1; }
static void on_sigterm(int sig) { (void) sig; g_sigterm = 1; }

static int write_all(int fd, const void *data, size_t len) {
    const unsigned char *p = (const unsigned char *) data;
    while (len > 0) {
        ssize_t n = write(fd, p, len);
        if (n < 0) {
            if (errno == EINTR) continue;
            return -1;
        }
        p += n;
        len -= (size_t) n;
    }
    return 0;
}

static int read_exact(int fd, void *data, size_t len) {
    unsigned char *p = (unsigned char *) data;
    while (len > 0) {
        ssize_t n = read(fd, p, len);
        if (n < 0) {
            if (errno == EINTR) continue;
            return -1;
        }
        if (n == 0) return 0;
        p += n;
        len -= (size_t) n;
    }
    return 1;
}

static void put_u32(unsigned char *p, uint32_t v) {
    p[0] = (unsigned char) (v & 0xff);
    p[1] = (unsigned char) ((v >> 8) & 0xff);
    p[2] = (unsigned char) ((v >> 16) & 0xff);
    p[3] = (unsigned char) ((v >> 24) & 0xff);
}

static uint32_t get_u32(const unsigned char *p) {
    return (uint32_t) p[0] | ((uint32_t) p[1] << 8) | ((uint32_t) p[2] << 16) | ((uint32_t) p[3] << 24);
}

static int send_frame(int fd, unsigned char type, const void *data, uint32_t len) {
    unsigned char header[5];
    header[0] = type;
    put_u32(header + 1, len);
    if (write_all(fd, header, sizeof(header)) != 0) return -1;
    if (len > 0 && write_all(fd, data, len) != 0) return -1;
    return 0;
}

static int send_winsize(int fd) {
    struct winsize ws;
    if (ioctl(STDIN_FILENO, TIOCGWINSZ, &ws) != 0) return 0;
    unsigned char payload[8];
    put_u32(payload, ws.ws_col);
    put_u32(payload + 4, ws.ws_row);
    return send_frame(fd, H_WINSIZE, payload, sizeof(payload));
}

int main(int argc, char **argv) {
    const char *path = getenv("DIOX_ADB_SOCKET");
    if (path == NULL || path[0] == '\0') {
        fprintf(stderr, "adb: DIOX_ADB_SOCKET is not set\n");
        return 127;
    }

    int fd = socket(AF_UNIX, SOCK_STREAM, 0);
    if (fd < 0) {
        perror("adb: socket");
        return 127;
    }
    struct sockaddr_un addr;
    memset(&addr, 0, sizeof(addr));
    addr.sun_family = AF_UNIX;
    socklen_t addr_len;
    if (path[0] == '/') {
        if (strlen(path) >= sizeof(addr.sun_path)) {
            fprintf(stderr, "adb: socket path is too long\n");
            close(fd);
            return 127;
        }
        strncpy(addr.sun_path, path, sizeof(addr.sun_path) - 1);
        addr_len = (socklen_t) sizeof(addr);
    } else {
        // Linux/Android abstract socket: sun_path[0] is NUL, name follows.
        size_t name_len = strlen(path);
        if (name_len + 1 >= sizeof(addr.sun_path)) {
            fprintf(stderr, "adb: socket name is too long\n");
            close(fd);
            return 127;
        }
        addr.sun_path[0] = '\0';
        memcpy(addr.sun_path + 1, path, name_len);
        addr_len = (socklen_t) (offsetof(struct sockaddr_un, sun_path) + 1 + name_len);
    }
    if (connect(fd, (struct sockaddr *) &addr, addr_len) != 0) {
        fprintf(stderr, "adb: connect(%s): %s\n", path, strerror(errno));
        close(fd);
        return 127;
    }

    unsigned char hello[8];
    memcpy(hello, "DAB1", 4);
    put_u32(hello + 4, (uint32_t) (argc - 1));
    if (write_all(fd, hello, sizeof(hello)) != 0) {
        close(fd);
        return 127;
    }
    for (int i = 1; i < argc; i++) {
        size_t len = strlen(argv[i]);
        unsigned char size[4];
        put_u32(size, (uint32_t) len);
        if (write_all(fd, size, sizeof(size)) != 0 ||
            (len > 0 && write_all(fd, argv[i], len) != 0)) {
            close(fd);
            return 127;
        }
    }

    char cwd[4096];
    if (getcwd(cwd, sizeof(cwd)) == NULL) cwd[0] = '\0';
    size_t cwd_len = strlen(cwd);
    unsigned char cwd_size[4];
    put_u32(cwd_size, (uint32_t) cwd_len);
    if (write_all(fd, cwd_size, sizeof(cwd_size)) != 0 ||
        (cwd_len > 0 && write_all(fd, cwd, cwd_len) != 0)) {
        close(fd);
        return 127;
    }

    int tty = isatty(STDIN_FILENO);
    struct termios saved;
    if (tty && tcgetattr(STDIN_FILENO, &saved) == 0) {
        struct termios raw = saved;
        cfmakeraw(&raw);
        tcsetattr(STDIN_FILENO, TCSADRAIN, &raw);
    }

    struct sigaction sa;
    memset(&sa, 0, sizeof(sa));
    sa.sa_handler = on_sigwinch;
    sigaction(SIGWINCH, &sa, NULL);
    sa.sa_handler = on_sigint;
    sigaction(SIGINT, &sa, NULL);
    sa.sa_handler = on_sigterm;
    sigaction(SIGTERM, &sa, NULL);
    signal(SIGPIPE, SIG_IGN);

    if (tty) send_winsize(fd);

    unsigned char stdout_buffer[8192];
    int result = 0;
    for (;;) {
        if (g_sigwinch) {
            g_sigwinch = 0;
            if (send_winsize(fd) != 0) break;
        }
        if (g_sigint) {
            g_sigint = 0;
            unsigned char sig[4];
            put_u32(sig, SIGINT);
            if (send_frame(fd, H_SIGNAL, sig, sizeof(sig)) != 0) break;
        }
        if (g_sigterm) {
            g_sigterm = 0;
            unsigned char sig[4];
            put_u32(sig, SIGTERM);
            if (send_frame(fd, H_SIGNAL, sig, sizeof(sig)) != 0) break;
        }

        struct pollfd fds[2];
        fds[0].fd = STDIN_FILENO;
        fds[0].events = POLLIN;
        fds[0].revents = 0;
        fds[1].fd = fd;
        fds[1].events = POLLIN;
        fds[1].revents = 0;

        int polled = poll(fds, 2, -1);
        if (polled < 0) {
            if (errno == EINTR) continue;
            break;
        }

        if (fds[0].revents & (POLLIN | POLLHUP | POLLERR)) {
            ssize_t n = read(STDIN_FILENO, stdout_buffer, sizeof(stdout_buffer));
            if (n > 0) {
                if (send_frame(fd, H_STDIN, stdout_buffer, (uint32_t) n) != 0) break;
            } else if (n == 0) {
                send_frame(fd, H_STDIN_EOF, NULL, 0);
                fds[0].fd = -1;
            }
        }

        if (fds[1].revents & (POLLIN | POLLHUP | POLLERR)) {
            unsigned char header[5];
            int r = read_exact(fd, header, sizeof(header));
            if (r <= 0) break;
            unsigned char type = header[0];
            uint32_t len = get_u32(header + 1);
            if (len > 16 * 1024 * 1024) break;
            unsigned char *payload = len ? malloc(len) : NULL;
            if (len > 0) {
                if (read_exact(fd, payload, len) <= 0) {
                    free(payload);
                    break;
                }
            }
            if (type == A_STDOUT) {
                write_all(STDOUT_FILENO, payload, len);
            } else if (type == A_STDERR) {
                write_all(STDERR_FILENO, payload, len);
            } else if (type == A_ERROR) {
                write_all(STDERR_FILENO, payload, len);
                if (len == 0 || payload[len - 1] != '\n') write_all(STDERR_FILENO, "\n", 1);
                free(payload);
                result = 1;
                break;
            } else if (type == A_EXIT) {
                result = len >= 4 ? (int) get_u32(payload) : 0;
                free(payload);
                break;
            }
            free(payload);
        }
    }

    if (tty) tcsetattr(STDIN_FILENO, TCSADRAIN, &saved);
    close(fd);
    return result;
}
