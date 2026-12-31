package io.github.rhythmcache.dioxamine.adb.shell

import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.util.Log
import com.termux.terminal.TerminalEmulator
import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets

/**
 * A local PTY shell running as the app uid. It does not require an ADB device;
 * the `adb` command is provided separately by [ShellAdbBridge].
 */
class LocalTerminalSession(
    private val scope: CoroutineScope,
    private val shellPath: String = "/system/bin/sh",
    private val environment: Array<String>,
    private val cwd: String?,
    private val transcriptRows: Int = 2000,
) : TerminalSession() {

    companion object {
        private const val TAG = "LocalTerminalSession"
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var emulator: TerminalEmulator? = null
    private var sessionClient: TerminalSessionClient? = null

    private var pfd: ParcelFileDescriptor? = null
    private var masterFd: Int = -1
    private var pid: Int = -1
    private var input: FileInputStream? = null
    private var output: FileOutputStream? = null

    private var active = false
    private var exitCode: Int? = null
    private var initialized = false

    private val writeChannel = Channel<ByteArray>(Channel.UNLIMITED)
    private var writerJob: Job? = null
    private var readerJob: Job? = null
    private var waitJob: Job? = null

    private val _state = MutableStateFlow(ShellSessionState.IDLE)
    val state: StateFlow<ShellSessionState> = _state

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage

    override fun getEmulator(): TerminalEmulator? = emulator

    override fun updateTerminalSessionClient(client: TerminalSessionClient?) {
        sessionClient = client
        emulator?.updateTerminalSessionClient(client)
    }

    override fun isRunning(): Boolean = active

    override fun getExitStatus(): Int = exitCode ?: 0

    override fun getPid(): Int = pid

    override fun getCwd(): String? = cwd

    override fun getTitle(): String? = emulator?.title

    override fun updateSize(columns: Int, rows: Int, cellWidthPixels: Int, cellHeightPixels: Int) {
        val cols = columns.coerceAtLeast(4)
        val r = rows.coerceAtLeast(4)
        if (!initialized) {
            initialize(cols, r, cellWidthPixels, cellHeightPixels)
        } else {
            emulator?.resize(cols, r, cellWidthPixels, cellHeightPixels)
            if (masterFd >= 0) {
                runCatching { LocalPtyNative.setSize(masterFd, cols, r) }
            }
        }
    }

    private fun initialize(columns: Int, rows: Int, cellWidthPixels: Int, cellHeightPixels: Int) {
        initialized = true
        emulator = TerminalEmulator(
            this,
            columns,
            rows,
            cellWidthPixels,
            cellHeightPixels,
            transcriptRows,
            sessionClient,
        )
        writerJob = scope.launch(Dispatchers.IO) {
            for (chunk in writeChannel) {
                try {
                    output?.write(chunk)
                    output?.flush()
                } catch (e: Exception) {
                    Log.w(TAG, "local shell write failed: ${e.message}")
                }
            }
        }
        scope.launch(Dispatchers.IO) {
            try {
                _state.value = ShellSessionState.STARTING
                val packed = LocalPtyNative.create(
                    shellPath = shellPath,
                    env = environment,
                    cwd = cwd,
                    columns = columns,
                    rows = rows,
                )
                if (packed == -1L) throw IllegalStateException("Unable to create local PTY")
                val (childPid, fd) = unpackPty(packed)
                pid = childPid
                masterFd = fd
                pfd = ParcelFileDescriptor.adoptFd(fd)
                input = FileInputStream(pfd!!.fileDescriptor)
                output = FileOutputStream(pfd!!.fileDescriptor)
                active = true
                _state.value = ShellSessionState.ACTIVE
                startReader()
                startWaiter()
            } catch (e: Exception) {
                Log.e(TAG, "local PTY startup failed", e)
                _errorMessage.value = e.message
                _state.value = ShellSessionState.ERROR
                withContext(Dispatchers.Main) {
                    val text = "\r\n[Local shell error: ${e.message}]\r\n"
                        .toByteArray(StandardCharsets.UTF_8)
                    emulator?.append(text, text.size)
                    sessionClient?.onTextChanged(this@LocalTerminalSession)
                }
            }
        }
    }

    private fun startReader() {
        readerJob = scope.launch(Dispatchers.IO) {
            val buffer = ByteArray(8192)
            try {
                val stream = input ?: return@launch
                while (isActive) {
                    val count = stream.read(buffer)
                    if (count < 0) break
                    if (count == 0) continue
                    val bytes = buffer.copyOf(count)
                    withContext(Dispatchers.Main) {
                        emulator?.append(bytes, bytes.size)
                        sessionClient?.onTextChanged(this@LocalTerminalSession)
                    }
                }
            } catch (e: Exception) {
                Log.d(TAG, "local shell reader ended: ${e.message}")
            } finally {
                if (_state.value != ShellSessionState.ERROR) {
                    withContext(Dispatchers.Main) { handleExit(exitCode) }
                }
            }
        }
    }

    private fun startWaiter() {
        waitJob = scope.launch(Dispatchers.IO) {
            val code = runCatching { LocalPtyNative.waitFor(pid) }.getOrDefault(-1)
            exitCode = code
        }
    }

    private fun handleExit(code: Int?) {
        if (!active && _state.value == ShellSessionState.CLOSED) return
        active = false
        val text = if (code != null) {
            "\r\n[Local shell exited (code $code)]\r\n"
        } else {
            "\r\n[Local shell exited]\r\n"
        }
        val bytes = text.toByteArray(StandardCharsets.UTF_8)
        emulator?.append(bytes, bytes.size)
        sessionClient?.onTextChanged(this)
        if (_state.value != ShellSessionState.ERROR) _state.value = ShellSessionState.CLOSED
        sessionClient?.onSessionFinished(this)
    }

    override fun write(data: ByteArray, offset: Int, count: Int) {
        writeChannel.trySend(data.copyOfRange(offset, offset + count))
    }

    fun sendRaw(bytes: ByteArray) = writeChannel.trySend(bytes)
    fun sendInterrupt() = sendRaw(byteArrayOf(0x03))
    fun sendEof() = sendRaw(byteArrayOf(0x04))
    fun sendSuspend() = sendRaw(byteArrayOf(0x1A))

    override fun reset() {
        mainHandler.post {
            emulator?.getScreen()?.clearTranscript()
            if (!active) emulator?.reset()
            sessionClient?.onTextChanged(this)
        }
        if (active) write(byteArrayOf(0x0C), 0, 1)
    }

    override fun finishIfRunning() {
        active = false
        runCatching { pfd?.close() }
        pfd = null
        if (pid > 0) {
            runCatching { android.os.Process.killProcess(pid) }
        }
    }

    fun destroy() {
        finishIfRunning()
        writeChannel.close()
        writerJob?.cancel()
        readerJob?.cancel()
        waitJob?.cancel()
        runCatching { pfd?.close() }
        pfd = null
        masterFd = -1
    }

    override fun titleChanged(oldTitle: String?, newTitle: String?) {
        sessionClient?.onTitleChanged(this)
    }

    override fun onCopyTextToClipboard(text: String?) {
        if (text != null) sessionClient?.onCopyTextToClipboard(this, text)
    }

    override fun onPasteTextFromClipboard() {
        sessionClient?.onPasteTextFromClipboard(this)
    }

    override fun onBell() {
        sessionClient?.onBell(this)
    }

    override fun onColorsChanged() {
        sessionClient?.onColorsChanged(this)
    }
}
