package io.github.rhythmcache.dioxamine.adb.shell

import android.content.Context
import android.net.LocalServerSocket
import android.net.LocalSocket
import io.github.rhythmcache.adb.AdbClient
import io.github.rhythmcache.adb.AdbInteractiveSession
import io.github.rhythmcache.adb.AdbStream
import io.github.rhythmcache.dioxamine.core.executeShellResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.DataInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream

private const val H_STDIN = 1
private const val H_WINSIZE = 2
private const val H_SIGNAL = 3
private const val H_STDIN_EOF = 4

private const val A_STDOUT = 1
private const val A_STDERR = 2
private const val A_EXIT = 3
private const val A_ERROR = 4

private fun readExactBytes(input: InputStream, len: Int): ByteArray? {
    val out = ByteArray(len)
    var offset = 0
    while (offset < len) {
        val n = input.read(out, offset, len - offset)
        if (n < 0) return null
        offset += n
    }
    return out
}

/**
 * Unix-socket server used by the native `adb` helper injected into local shells.
 * It keeps adb argument parsing and execution in Kotlin where the existing
 * AdbClient stack already lives.
 */
object ShellAdbBridge {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var server: LocalServerSocket? = null
    private var socketPath: String? = null

    /** Abstract Linux socket name shared with the native helper. */
    @Volatile
    var socketName: String = "io.github.rhythmcache.dioxamine.adb.bridge"
        private set

    @Synchronized
    fun start(context: Context) {
        if (server != null) return
        socketName = "dioxamine-adb-" + java.util.UUID.randomUUID().toString().replace("-", "")
        val local = LocalServerSocket(socketName)
        server = local
        scope.launch {
            while (isActive) {
                val client = try {
                    local.accept()
                } catch (_: Exception) {
                    break
                }
                launch { handle(client) }
            }
        }
    }

    @Synchronized
    fun stop() {
        runCatching { server?.close() }
        server = null
    }

    private suspend fun handle(socket: LocalSocket) {
        val io = SocketIo(socket.outputStream)
        try {
            val input = DataInputStream(socket.inputStream)
            val magic = ByteArray(4)
            input.readFully(magic)
            if (String(magic) != "DAB1") {
                io.error("invalid adb bridge handshake")
                return
            }
            val argc = readLeInt(input)
            val args = ArrayList<String>(argc)
            repeat(argc) {
                val len = readLeInt(input)
                val bytes = ByteArray(len)
                input.readFully(bytes)
                args += String(bytes, Charsets.UTF_8)
            }
            val cwdLen = readLeInt(input)
            val cwdBytes = ByteArray(cwdLen)
            input.readFully(cwdBytes)
            val cwd = String(cwdBytes, Charsets.UTF_8).ifBlank { "/" }
            ShellAdbRunner.run(args, cwd, io, input)
        } catch (e: Exception) {
            if (io.exitSent.compareAndSet(false, true)) {
                io.error(e.message ?: e.javaClass.simpleName)
            }
        } finally {
            runCatching { socket.close() }
        }
    }

    private fun readLeInt(input: DataInputStream): Int {
        val b0 = input.readUnsignedByte()
        val b1 = input.readUnsignedByte()
        val b2 = input.readUnsignedByte()
        val b3 = input.readUnsignedByte()
        return b0 or (b1 shl 8) or (b2 shl 16) or (b3 shl 24)
    }

    private class SocketIo(private val out: OutputStream) : AdbCommandIo {
        val exitSent = java.util.concurrent.atomic.AtomicBoolean(false)
        private val lock = Any()

        private fun frame(type: Int, payload: ByteArray) {
            synchronized(lock) {
                out.write(byteArrayOf(type.toByte()))
                out.write(leInt(payload.size))
                if (payload.isNotEmpty()) out.write(payload)
                out.flush()
            }
        }

        override fun stdout(bytes: ByteArray) = frame(A_STDOUT, bytes)
        override fun stderr(bytes: ByteArray) = frame(A_STDERR, bytes)
        override fun error(message: String) = frame(A_ERROR, (message + "\n").toByteArray())
        override fun exit(code: Int) {
            if (!exitSent.compareAndSet(false, true)) return
            frame(A_EXIT, leInt(code))
        }

        private fun leInt(value: Int): ByteArray = byteArrayOf(
            (value and 0xff).toByte(),
            ((value ushr 8) and 0xff).toByte(),
            ((value ushr 16) and 0xff).toByte(),
            ((value ushr 24) and 0xff).toByte(),
        )
    }
}

interface AdbCommandIo {
    fun stdout(bytes: ByteArray)
    fun stderr(bytes: ByteArray)
    fun error(message: String)
    fun exit(code: Int)
}

private class AdbCliException(message: String) : Exception(message)

private object ShellAdbRunner {
    suspend fun run(args: List<String>, cwd: String, io: AdbCommandIo, helperInput: InputStream) {
        try {
            val parsed = parse(args)
            val device = ShellAdbAccess.resolve(parsed.serial, parsed.requireDevice)
            when (parsed.command) {
                "help" -> io.stdout(USAGE.toByteArray())
                "devices" -> devices(parsed, io)
                "get-state" -> {
                    io.stdout(((if (device?.connected == true) "device" else "unknown") + "\n").toByteArray())
                    io.exit(0)
                }
                "wait-for-device" -> {
                    while (ShellAdbAccess.resolve(parsed.serial, parsed.requireDevice)?.connected != true) delay(250)
                    io.exit(0)
                }
                else -> {
                    if (device == null || device.client == null) throw AdbCliException("adb: no devices/emulators found")
                    val client = device.client
                    when (parsed.command) {
                        "shell" -> shell(client, device, parsed.rest, io, helperInput)
                        "exec-out" -> execOut(client, device, parsed.rest, io)
                        "logcat" -> logcat(client, parsed.rest, io, helperInput)
                        "push" -> push(client, cwd, parsed.rest, io)
                        "pull" -> pull(client, cwd, parsed.rest, io)
                        "install" -> install(client, cwd, parsed.rest, io)
                        "uninstall" -> uninstall(client, device, parsed.rest, io)
                        "reboot" -> simpleShell(client, device, "reboot ${parsed.rest.joinToString(" ")}", io)
                        "root" -> {
                            io.stdout((client.root() + "\n").toByteArray()); io.exit(0)
                        }
                        "unroot" -> {
                            io.stdout((client.unroot() + "\n").toByteArray()); io.exit(0)
                        }
                        "remount" -> simpleShell(client, device, "remount", io)
                        "tcpip" -> {
                            val port = parsed.rest.firstOrNull()?.toIntOrNull() ?: 5555
                            io.stdout((client.tcpip(port) + "\n").toByteArray()); io.exit(0)
                        }
                        "forward" -> forward(client, parsed.rest, io)
                        "reverse" -> reverse(client, parsed.rest, io)
                        "version" -> {
                            io.stdout("Dioxamine adb bridge 1.0\n".toByteArray()); io.exit(0)
                        }
                        else -> throw AdbCliException("adb: unsupported command '${parsed.command}'")
                    }
                }
            }
        } catch (e: AdbCliException) {
            io.error(e.message ?: "adb failed")
            io.exit(1)
        } catch (e: Exception) {
            io.error("adb: ${e.message ?: e.javaClass.simpleName}")
            io.exit(1)
        }
    }

    private data class Parsed(
        var serial: String? = null,
        var requireDevice: Boolean = false,
        val command: String,
        val rest: List<String>,
    )

    private fun parse(args: List<String>): Parsed {
        var i = 0
        var serial: String? = null
        var requireDevice = false
        while (i < args.size) {
            when (val arg = args[i]) {
                "-s" -> {
                    i++
                    if (i >= args.size) throw AdbCliException("adb: -s requires a serial")
                    serial = args[i]
                }
                "-d" -> requireDevice = true
                "-e" -> Unit
                "-t", "-T", "-x" -> Unit
                "-H", "-P" -> i++
                else -> {
                    if (arg.startsWith("-")) {
                        // Unknown global option: keep it out of the command name but
                        // let the command parser report useful help.
                        i++
                        continue
                    }
                    break
                }
            }
            i++
        }
        val command = args.getOrNull(i) ?: "help"
        return Parsed(serial, requireDevice, command, args.drop(i + 1))
    }

    private fun devices(parsed: Parsed, io: AdbCommandIo) {
        val list = ShellAdbAccess.devices()
        if (list.isEmpty()) {
            io.stdout("List of devices attached\n\n".toByteArray())
        } else {
            val sb = StringBuilder("List of devices attached\n")
            for (d in list) {
                sb.append(d.id).append('\t').append(if (d.connected) "device" else "offline")
                if (parsed.rest.contains("-l")) sb.append(" product:").append(d.label)
                sb.append('\n')
            }
            sb.append('\n')
            io.stdout(sb.toString().toByteArray())
        }
        io.exit(0)
    }

    private suspend fun shell(
        client: AdbClient,
        device: ShellAdbDevice,
        rest: List<String>,
        io: AdbCommandIo,
        helperInput: InputStream,
    ) {
        if (rest.isEmpty()) {
            interactive(client, device, io, helperInput)
            return
        }
        val cmd = rest.joinToString(" ")
        val result = client.executeShellResult(cmd, device.supportsShellV2)
        if (result.output.isNotBlank()) io.stdout((result.output + "\n").toByteArray())
        io.exit(if (result.isSuccess) result.exitCode else result.exitCode.coerceAtLeast(1))
    }

    private suspend fun execOut(client: AdbClient, device: ShellAdbDevice, rest: List<String>, io: AdbCommandIo) {
        if (rest.isEmpty()) throw AdbCliException("adb: exec-out requires a command")
        val result = client.executeShellResult(rest.joinToString(" "), device.supportsShellV2)
        io.stdout(result.output.toByteArray())
        io.exit(result.exitCode)
    }

    private suspend fun simpleShell(client: AdbClient, device: ShellAdbDevice, cmd: String, io: AdbCommandIo) {
        val result = client.executeShellResult(cmd, device.supportsShellV2)
        if (result.output.isNotBlank()) io.stdout((result.output + "\n").toByteArray())
        io.exit(result.exitCode)
    }

    private suspend fun interactive(
        client: AdbClient,
        device: ShellAdbDevice,
        io: AdbCommandIo,
        helperInput: InputStream,
    ) {
        if (device.supportsShellV2) {
            val session = client.openInteractiveShell()
            proxyV2(session, io, helperInput)
        } else {
            val stream = client.openLegacyInteractiveShell()
            proxyLegacy(stream, io, helperInput)
        }
    }

    private suspend fun proxyV2(session: AdbInteractiveSession, io: AdbCommandIo, helperInput: InputStream) {
        val done = CompletableDeferred<Int?>()
        val outputJob = CoroutineScope(Dispatchers.IO).launch {
            runCatching {
                session.outputFlow.collect { bytes -> io.stdout(bytes) }
            }
            if (!done.isCompleted) done.complete(null)
        }
        val inputJob = CoroutineScope(Dispatchers.IO).launch {
            runCatching {
                while (isActive) {
                    val header = ByteArray(5)
                    val h = helperInput.read(header)
                    if (h <= 0) break
                    if (h < 5) {
                        // The helper writes whole frames; a partial header means EOF.
                        break
                    }
                    val type = header[0].toInt() and 0xff
                    val len = (header[1].toInt() and 0xff) or
                        ((header[2].toInt() and 0xff) shl 8) or
                        ((header[3].toInt() and 0xff) shl 16) or
                        ((header[4].toInt() and 0xff) shl 24)
                    val payload = readExactBytes(helperInput, len) ?: break
                    when (type) {
                        H_STDIN -> session.write(payload)
                        H_WINSIZE -> if (payload.size >= 8) {
                            val cols = leInt(payload, 0)
                            val rows = leInt(payload, 4)
                            session.resize(cols, rows)
                        }
                        H_SIGNAL -> {
                            val sig = leInt(payload, 0)
                            if (sig == 2) session.write(byteArrayOf(0x03))
                        }
                        H_STDIN_EOF -> session.closeStdin()
                    }
                }
            }
            if (!done.isCompleted) done.complete(null)
        }
        val code = session.exitCode.await()
        outputJob.cancel()
        inputJob.cancel()
        io.exit(code ?: 0)
    }

    private suspend fun proxyLegacy(stream: AdbStream, io: AdbCommandIo, helperInput: InputStream) {
        val outputJob = CoroutineScope(Dispatchers.IO).launch {
            runCatching {
                while (isActive) {
                    val chunk = stream.recv() ?: break
                    io.stdout(chunk)
                }
            }
        }
        val inputJob = CoroutineScope(Dispatchers.IO).launch {
            runCatching {
                while (isActive) {
                    val header = ByteArray(5)
                    if (helperInput.read(header) < 5) break
                    val type = header[0].toInt() and 0xff
                    val len = (header[1].toInt() and 0xff) or
                        ((header[2].toInt() and 0xff) shl 8) or
                        ((header[3].toInt() and 0xff) shl 16) or
                        ((header[4].toInt() and 0xff) shl 24)
                    val payload = readExactBytes(helperInput, len) ?: break
                    when (type) {
                        H_STDIN -> stream.write(payload)
                        H_SIGNAL -> if (leInt(payload, 0) == 2) stream.write(byteArrayOf(0x03))
                        H_STDIN_EOF -> stream.closeWrite()
                    }
                }
            }
        }
        runCatching { outputJob.join() }
        inputJob.cancel()
        stream.close()
        io.exit(0)
    }

    private suspend fun logcat(client: AdbClient, rest: List<String>, io: AdbCommandIo, helperInput: InputStream) {
        val cmd = if (rest.isEmpty()) "logcat" else "logcat ${rest.joinToString(" ")}"
        val stream = client.open("shell,v2,raw:$cmd")
        val readJob = CoroutineScope(Dispatchers.IO).launch {
            runCatching {
                while (isActive) {
                    val chunk = stream.recv() ?: break
                    io.stdout(chunk)
                }
            }
        }
        val inputJob = CoroutineScope(Dispatchers.IO).launch {
            runCatching {
                while (isActive) {
                    val header = ByteArray(5)
                    if (helperInput.read(header) < 5) break
                    val type = header[0].toInt() and 0xff
                    val len = (header[1].toInt() and 0xff) or
                        ((header[2].toInt() and 0xff) shl 8) or
                        ((header[3].toInt() and 0xff) shl 16) or
                        ((header[4].toInt() and 0xff) shl 24)
                    val payload = readExactBytes(helperInput, len) ?: break
                    if (type == H_SIGNAL && leInt(payload, 0) == 2) {
                        stream.close()
                        break
                    }
                }
            }
        }
        readJob.join()
        inputJob.cancel()
        stream.close()
        io.exit(0)
    }

    private suspend fun push(client: AdbClient, cwd: String, rest: List<String>, io: AdbCommandIo) {
        if (rest.size < 2) throw AdbCliException("adb: push requires <local> <remote>")
        val local = resolveLocal(cwd, rest[0])
        val file = File(local)
        if (!file.exists()) throw AdbCliException("adb: cannot stat '$local': No such file or directory")
        FileInputStream(file).use { input ->
            client.sync.push(input, rest[1])
        }
        io.stdout("${rest[0]}: 1 file pushed.\n".toByteArray())
        io.exit(0)
    }

    private suspend fun pull(client: AdbClient, cwd: String, rest: List<String>, io: AdbCommandIo) {
        if (rest.size < 2) throw AdbCliException("adb: pull requires <remote> <local>")
        val target = File(resolveLocal(cwd, rest[1]))
        target.parentFile?.mkdirs()
        FileOutputStream(target).use { out ->
            client.sync.pull(rest[0], out)
        }
        io.stdout("${rest[0]}: 1 file pulled.\n".toByteArray())
        io.exit(0)
    }

    private suspend fun install(client: AdbClient, cwd: String, rest: List<String>, io: AdbCommandIo) {
        if (rest.isEmpty()) throw AdbCliException("adb: install requires an APK path")
        val flags = rest.filter { it.startsWith("-") }.toMutableList()
        if (flags.isEmpty()) flags += "-r"
        val path = rest.lastOrNull { !it.startsWith("-") } ?: throw AdbCliException("adb: install requires an APK path")
        val file = File(resolveLocal(cwd, path))
        if (!file.exists()) throw AdbCliException("adb: cannot stat '$path': No such file or directory")
        var last = -1
        client.install.install(file, flags).collect { progress ->
            val pct = progress.percentage.toInt()
            if (pct != last) {
                last = pct
                io.stdout("\r${progress.statusText} ${pct}%".toByteArray())
            }
        }
        io.stdout("\nSuccess\n".toByteArray())
        io.exit(0)
    }

    private suspend fun uninstall(client: AdbClient, device: ShellAdbDevice, rest: List<String>, io: AdbCommandIo) {
        if (rest.isEmpty()) throw AdbCliException("adb: uninstall requires a package")
        simpleShell(client, device, "pm uninstall ${rest.joinToString(" ")}", io)
    }

    private suspend fun forward(client: AdbClient, rest: List<String>, io: AdbCommandIo) {
        when {
            rest.isEmpty() -> {
                val rules = client.forward.list()
                val sb = StringBuilder()
                for (r in rules) sb.append(r.local).append(" -> ").append(r.remote).append('\n')
                io.stdout(sb.toString().toByteArray())
            }
            rest[0] == "--remove-all" -> client.forward.removeAll()
            rest[0] == "--remove" && rest.size >= 2 -> client.forward.remove(rest[1])
            rest.size >= 2 && rest[0].startsWith("tcp:") -> client.forward.add(rest[0], rest[1])
            else -> throw AdbCliException("adb: forward expects tcp:<port> <remote>")
        }
        io.exit(0)
    }

    private suspend fun reverse(client: AdbClient, rest: List<String>, io: AdbCommandIo) {
        when {
            rest.isEmpty() -> io.stdout("reverse forwarding list is not exposed by this bridge\n".toByteArray())
            rest[0] == "--remove-all" -> client.reverse.removeAll()
            rest[0] == "--remove" && rest.size >= 2 -> client.reverse.remove(rest[1])
            rest.size >= 2 -> client.reverse.add(rest[0], rest[1])
            else -> throw AdbCliException("adb: reverse expects <remote> <local>")
        }
        io.exit(0)
    }

    private fun resolveLocal(cwd: String, path: String): String =
        if (path.startsWith("/")) path else File(cwd, path).absolutePath

    private fun leInt(data: ByteArray, offset: Int): Int =
        (data[offset].toInt() and 0xff) or
            ((data[offset + 1].toInt() and 0xff) shl 8) or
            ((data[offset + 2].toInt() and 0xff) shl 16) or
            ((data[offset + 3].toInt() and 0xff) shl 24)

    private const val USAGE = """usage: adb [-s SERIAL] COMMAND
  devices [-l]           list devices
  get-state              device state
  wait-for-device        wait for a device
  shell [COMMAND...]     run a remote shell (interactive when no command)
  exec-out COMMAND       run and return stdout
  logcat [ARGS...]       stream logcat
  push LOCAL REMOTE      copy a file to the device
  pull REMOTE LOCAL      copy a file from the device
  install [-r] APK       install an APK
  uninstall PACKAGE      uninstall an app
  reboot [MODE]          reboot
  root / unroot          restart adbd as root/non-root
  remount                remount /system
  tcpip [PORT]           restart adbd on TCP
  forward / reverse      manage port forwarding
  version                bridge version
"""
}
