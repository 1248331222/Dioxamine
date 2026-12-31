// JNI helper for a local pseudo-terminal running /system/bin/sh.
//
// Kept in a small native library because Java has no portable way to allocate
// a PTY. A PTY is required for interactive line editing (Backspace, arrows,
// job control, full-screen programs) inside the local shell window.

#include <jni.h>
#include <fcntl.h>
#include <pty.h>
#include <signal.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/wait.h>
#include <termios.h>
#include <unistd.h>

static char *dup_jstring(JNIEnv *env, jstring value) {
    if (value == NULL) return NULL;
    const char *chars = (*env)->GetStringUTFChars(env, value, NULL);
    if (chars == NULL) return NULL;
    char *copy = strdup(chars);
    (*env)->ReleaseStringUTFChars(env, value, chars);
    return copy;
}

JNIEXPORT jlong JNICALL
Java_io_github_rhythmcache_dioxamine_adb_shell_LocalPtyNative_create(
        JNIEnv *env, jobject thiz, jstring shell_path, jobjectArray env_array,
        jstring cwd_path, jint columns, jint rows) {
    char *shell = dup_jstring(env, shell_path);
    if (shell == NULL) return -1;
    const char *cwd = NULL;
    char *cwd_copy = dup_jstring(env, cwd_path);
    if (cwd_copy != NULL) cwd = cwd_copy;

    int env_count = env_array == NULL ? 0 : (*env)->GetArrayLength(env, env_array);
    char **envp = calloc((size_t) env_count + 1, sizeof(char *));
    if (envp == NULL) {
        free(shell);
        free(cwd_copy);
        return -1;
    }
    for (int i = 0; i < env_count; i++) {
        jstring item = (jstring) (*env)->GetObjectArrayElement(env, env_array, i);
        envp[i] = dup_jstring(env, item);
        (*env)->DeleteLocalRef(env, item);
    }

    int master = posix_openpt(O_RDWR | O_NOCTTY | O_CLOEXEC);
    if (master < 0) {
        for (int i = 0; i < env_count; i++) free(envp[i]);
        free(envp); free(shell); free(cwd_copy);
        return -1;
    }
    if (grantpt(master) != 0 || unlockpt(master) != 0) {
        close(master);
        for (int i = 0; i < env_count; i++) free(envp[i]);
        free(envp); free(shell); free(cwd_copy);
        return -1;
    }
    char *slave_name = ptsname(master);
    if (slave_name == NULL) {
        close(master);
        for (int i = 0; i < env_count; i++) free(envp[i]);
        free(envp); free(shell); free(cwd_copy);
        return -1;
    }
    char slave_copy[256];
    strncpy(slave_copy, slave_name, sizeof(slave_copy) - 1);
    slave_copy[sizeof(slave_copy) - 1] = '\0';

    struct winsize ws;
    memset(&ws, 0, sizeof(ws));
    ws.ws_col = (unsigned short) (columns > 0 ? columns : 80);
    ws.ws_row = (unsigned short) (rows > 0 ? rows : 24);
    ioctl(master, TIOCSWINSZ, &ws);

    pid_t pid = fork();
    if (pid < 0) {
        close(master);
        for (int i = 0; i < env_count; i++) free(envp[i]);
        free(envp); free(shell); free(cwd_copy);
        return -1;
    }
    if (pid == 0) {
        setsid();
        int slave = open(slave_copy, O_RDWR | O_NOCTTY);
        if (slave < 0) _exit(126);
        ioctl(slave, TIOCSCTTY, 0);
        dup2(slave, STDIN_FILENO);
        dup2(slave, STDOUT_FILENO);
        dup2(slave, STDERR_FILENO);
        if (slave > STDERR_FILENO) close(slave);
        close(master);
        if (cwd != NULL) chdir(cwd);
        char *argv[] = {"-sh", NULL};
        execve(shell, argv, envp);
        _exit(127);
    }

    for (int i = 0; i < env_count; i++) free(envp[i]);
    free(envp);
    free(shell);
    free(cwd_copy);
    return ((jlong) pid << 32) | (jlong) (master & 0xffffffffL);
}

JNIEXPORT jint JNICALL
Java_io_github_rhythmcache_dioxamine_adb_shell_LocalPtyNative_setSize(
        JNIEnv *env, jobject thiz, jint fd, jint columns, jint rows) {
    struct winsize ws;
    memset(&ws, 0, sizeof(ws));
    ws.ws_col = (unsigned short) (columns > 0 ? columns : 80);
    ws.ws_row = (unsigned short) (rows > 0 ? rows : 24);
    return ioctl(fd, TIOCSWINSZ, &ws);
}

JNIEXPORT jint JNICALL
Java_io_github_rhythmcache_dioxamine_adb_shell_LocalPtyNative_waitFor(
        JNIEnv *env, jobject thiz, jint pid) {
    int status = 0;
    if (waitpid((pid_t) pid, &status, 0) < 0) return -1;
    if (WIFEXITED(status)) return WEXITSTATUS(status);
    if (WIFSIGNALED(status)) return 128 + WTERMSIG(status);
    return -1;
}
