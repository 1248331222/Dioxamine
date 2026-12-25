package io.github.rhythmcache.fastboot

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.Closeable

class FastbootConnection(
    private val transport: FastbootTransport,
) : Closeable {
    // fastboot is  half-duplex/lockstep; serialize concurrent callers
    // so command and response bytes never interleave on the wire.
    private val mutex = Mutex()

    /**
     * A single transport read may contain more than one NUL-delimited response
     * (for example an INFO message followed by OKAY). Keep the extra messages
     * here and hand them out one at a time, in order. This mirrors the AOSP
     * driver's response loop instead of assuming one read == one response.
     */
    private val pendingResponses = java.util.ArrayDeque<ByteArray>()

    /** Bytes left over from a response that was split across transport reads. */
    private var partialResponse = ByteArray(0)

    /** Response timeout for ordinary commands, in milliseconds. */
    @Volatile
    var responseTimeoutMs: Long = FastbootConst.RESPONSE_TIMEOUT_MS

    /** Timeout for flash/erase/other long-running commands, in milliseconds. */
    @Volatile
    var longOperationTimeoutMs: Long = FastbootConst.LONG_OPERATION_TIMEOUT_MS

    fun setTimeouts(
        responseMs: Long = responseTimeoutMs,
        longOperationMs: Long = longOperationTimeoutMs,
    ) {
        require(responseMs > 0) { "response timeout must be positive" }
        require(longOperationMs > 0) { "long-operation timeout must be positive" }
        responseTimeoutMs = responseMs
        longOperationTimeoutMs = longOperationMs
    }

    @Volatile
    private var closed = false

    @Volatile
    private var cancelRequested = false

    @Volatile
    private var operationInFlight = false

    val isClosed: Boolean get() = closed

    /** Requests cancellation of the operation currently in flight. */
    fun cancelCurrentOperation() {
        if (!operationInFlight) return
        cancelRequested = true
        runCatching { transport.abortPendingIo() }
    }

    /** Resets per-operation transport state before a new top-level transfer. */
    fun prepareTransfer() {
        transport.prepareTransfer()
    }

    /** Returns transport diagnostics for the transfer just completed, if any. */
    fun takeTransportDiagnostics(): String? = transport.takeDiagnostics()

    private fun resetCancelLocked() {
        cancelRequested = false
    }

    private fun checkCancelled() {
        if (cancelRequested) {
            cancelRequested = false
            throw FastbootException.Cancelled()
        }
    }

    /**
     * AOSP treats the short response timeout as a "no useful output" timer that
     * restarts on every INFO/TEXT packet. Reads themselves have no short timeout.
     * We keep that behavior by giving each individual read the phase timeout.
     */
    private fun timeoutForCommand(cmd: String): Int {
        val longOperation =
            cmd.startsWith("flash:") ||
                cmd.startsWith("erase:") ||
                cmd.startsWith("oem ") ||
                cmd.startsWith("flashing ") ||
                cmd.startsWith("update-super") ||
                cmd.startsWith("snapshot-update") ||
                cmd.startsWith("create-logical-partition") ||
                cmd.startsWith("delete-logical-partition") ||
                cmd.startsWith("resize-logical-partition") ||
                cmd.startsWith("gsi ") ||
                cmd.startsWith("fetch:") ||
                cmd == "continue" ||
                cmd == "shutdown" ||
                cmd.startsWith("reboot")
        return (if (longOperation) longOperationTimeoutMs else responseTimeoutMs).toInt()
    }

    suspend fun rawCommand(
        cmd: String,
        onInfo: ((String) -> Unit)? = null,
        onText: ((String) -> Unit)? = null,
    ): FastbootResult =
        mutex.withLock {
            withContext(Dispatchers.IO) {
                operationInFlight = true
                try {
                    checkCancelled()
                    writeCommand(cmd)
                    val timeoutMs = timeoutForCommand(cmd)
                    val infoLines = mutableListOf<String>()
                    val buf = ByteArray(FastbootConst.RESPONSE_MAX_SIZE)
                    while (true) {
                        checkCancelled()
                        when (val resp = readOneResponse(buf, timeoutMs)) {
                            is RawResponse.Info -> {
                                onInfo?.invoke(resp.message)
                                infoLines += resp.message
                            }
                            is RawResponse.Text -> onText?.invoke(resp.message)
                            is RawResponse.Okay -> {
                                resetCancelLocked()
                                return@withContext FastbootResult(resp.message, infoLines)
                            }
                            is RawResponse.Fail -> throw FastbootException.DeviceFail("remote: '${resp.message}'")
                            is RawResponse.Data -> throw FastbootException.Protocol(
                                "Unexpected DATA response in rawCommand (no data phase handler)",
                            )
                        }
                    }
                    @Suppress("UNREACHABLE_CODE")
                    throw FastbootException.Protocol("Unreachable")
                } finally {
                    operationInFlight = false
                }
            }
        }

    /**
     * Runs a full DATA-phase send cycle under a single lock: command, ack, bytes, terminal.
     * Locking the whole cycle (not sub-calls) is what prevents interleaving with other callers.
     */
    internal suspend fun executeDownload(
        size: Long,
        source: (offset: Long, dest: ByteArray, destOffset: Int, length: Int) -> Int,
        chunkSize: Int = 1024 * 1024,
        onProgress: ((Progress) -> Unit)? = null,
    ): FastbootResult {
        if (size <= 0 || size.toULong() > FastbootConst.MAX_DOWNLOAD_SIZE.toULong()) {
            throw FastbootException.BadArgument(
                "Download size out of range (got $size, max ${FastbootConst.MAX_DOWNLOAD_SIZE})",
            )
        }
        return mutex.withLock {
            withContext(Dispatchers.IO) {
                operationInFlight = true
                try {
                    checkCancelled()
                    writeCommand(Commands.download(size))
                    val buf = ByteArray(FastbootConst.RESPONSE_MAX_SIZE)
                    when (val resp = readOneResponse(buf, responseTimeoutMs.toInt())) {
                        is RawResponse.Data -> { /* proceed */ }
                        is RawResponse.Fail -> throw FastbootException.DeviceFail("remote: '${resp.message}'")
                        else -> throw FastbootException.Protocol("Expected DATA response to download")
                    }
                    sendChunked(size, source, chunkSize, onProgress)
                    checkCancelled()
                    val terminal = readTerminalLocked(buf, longOperationTimeoutMs.toInt())
                    resetCancelLocked()
                    terminal
                } finally {
                    operationInFlight = false
                }
            }
        }
    }

    /**
     * Runs a full DATA-phase receive cycle: command, size ack, bytes, terminal - under one lock.
     */
    internal suspend fun executeUpload(
        cmd: String,
        sink: (data: ByteArray, length: Int) -> Unit,
        chunkSize: Int = 1024 * 1024,
        onProgress: ((Progress) -> Unit)? = null,
    ): FastbootResult =
        mutex.withLock {
            withContext(Dispatchers.IO) {
                operationInFlight = true
                try {
                    checkCancelled()
                    writeCommand(cmd)
                    val buf = ByteArray(FastbootConst.RESPONSE_MAX_SIZE)
                    val size =
                        when (val resp = readOneResponse(buf, responseTimeoutMs.toInt())) {
                            is RawResponse.Data -> resp.size
                            is RawResponse.Fail -> throw FastbootException.DeviceFail("remote: '${resp.message}'")
                            else -> throw FastbootException.Protocol("Expected DATA response to $cmd")
                        }
                    if (size <= 0) {
                        throw FastbootException.Protocol("$cmd request failed, device reports $size bytes available")
                    }
                    recvChunked(size, chunkSize, sink, onProgress)
                    checkCancelled()
                    val terminal = readTerminalLocked(buf, longOperationTimeoutMs.toInt())
                    resetCancelLocked()
                    terminal
                } finally {
                    operationInFlight = false
                }
            }
        }

    private fun recvChunked(
        size: Long,
        chunkSize: Int,
        sink: (data: ByteArray, length: Int) -> Unit,
        onProgress: ((Progress) -> Unit)?,
    ) {
        transport.setReadTimeout(longOperationTimeoutMs.toInt())
        val chunk = ByteArray(chunkSize)
        var received = 0L
        while (received < size) {
            checkCancelled()
            val want = minOf(chunkSize.toLong(), size - received).toInt()
            val n =
                try {
                    transport.read(chunk, 0, want)
                } catch (e: FastbootException) {
                    if (cancelRequested) throw FastbootException.Cancelled()
                    throw e
                } catch (e: Exception) {
                    if (cancelRequested) throw FastbootException.Cancelled()
                    throw FastbootException.Io("Read from device failed in recvChunked()", e)
                }
            if (n <= 0) throw FastbootException.Io("Unexpected EOF while reading data phase")
            sink(chunk, n)
            received += n
            onProgress?.invoke(Progress(received, size))
        }
    }

    private fun writeCommand(cmd: String) {
        val bytes = cmd.toByteArray(Charsets.UTF_8)
        if (bytes.size > FastbootConst.MAX_COMMAND_SIZE) {
            throw FastbootException.BadArgument("Command exceeds max size (${FastbootConst.MAX_COMMAND_SIZE} bytes)")
        }
        try {
            transport.write(bytes, 0, bytes.size)
        } catch (e: Exception) {
            if (cancelRequested) throw FastbootException.Cancelled()
            throw FastbootException.Io("Write to device failed", e)
        }
    }

    private suspend fun readTerminalLocked(
        buf: ByteArray,
        timeoutMs: Int,
    ): FastbootResult {
        val infoLines = mutableListOf<String>()
        while (true) {
            when (val resp = readOneResponse(buf, timeoutMs)) {
                is RawResponse.Info -> infoLines += resp.message
                is RawResponse.Text -> { /* ignore */ }
                is RawResponse.Okay -> return FastbootResult(resp.message, infoLines)
                is RawResponse.Fail -> throw FastbootException.DeviceFail("remote: '${resp.message}'")
                is RawResponse.Data -> throw FastbootException.Protocol("Unexpected DATA while awaiting terminal status")
            }
        }
        @Suppress("UNREACHABLE_CODE")
        throw FastbootException.Protocol("Unreachable")
    }

    private suspend fun readOneResponse(
        buf: ByteArray,
        timeoutMs: Int,
    ): RawResponse {
        while (pendingResponses.isEmpty()) {
            transport.setReadTimeout(timeoutMs)
            val n =
                try {
                    transport.read(buf, 0, FastbootConst.RESPONSE_MAX_SIZE)
                } catch (e: FastbootException) {
                    if (cancelRequested) throw FastbootException.Cancelled()
                    throw e
                } catch (e: Exception) {
                    if (cancelRequested) throw FastbootException.Cancelled()
                    throw FastbootException.Io("Status read failed", e)
                }
            if (cancelRequested) throw FastbootException.Cancelled()
            if (n <= 0) throw FastbootException.Io("Status read failed: EOF")

            // A bootloader may coalesce several complete responses into one
            // transfer, pad a response to a fixed packet size with trailing NUL
            // bytes, or split a message across two reads. Split on NUL first;
            // keep a trailing fragment for the next read when it cannot be a
            // complete status message yet.
            val incoming = partialResponse + buf.copyOfRange(0, n)
            partialResponse = ByteArray(0)
            var start = 0
            while (true) {
                var end = start
                while (end < incoming.size && incoming[end] != 0.toByte()) end++
                if (end >= incoming.size) break
                if (end > start) pendingResponses.addLast(incoming.copyOfRange(start, end))
                start = end + 1
            }
            if (start < incoming.size) {
                val tail = incoming.copyOfRange(start, incoming.size)
                val prefix = tail.decodeToString().take(4)
                val completePrefix = prefix == "OKAY" || prefix == "FAIL" || prefix == "INFO" || prefix == "TEXT" || prefix == "DATA"
                if (tail.size < 4 && !completePrefix) {
                    // This cannot be a complete status message; wait for the
                    // rest of it in the next transport read.
                    partialResponse = tail
                } else {
                    pendingResponses.addLast(tail)
                }
            }
            if (pendingResponses.isEmpty() && partialResponse.isEmpty()) {
                throw FastbootException.Protocol("Device sent an empty response")
            }
        }

        val text = pendingResponses.removeFirst().decodeToString()
        return parseResponse(text)
    }

    private fun parseResponse(text: String): RawResponse =
        when {
            text.startsWith("INFO") -> RawResponse.Info(text.substring(4))
            text.startsWith("OKAY") -> RawResponse.Okay(text.substring(4))
            text.startsWith("FAIL") -> RawResponse.Fail(text.substring(4))
            text.startsWith("TEXT") -> RawResponse.Text(text.substring(4))
            text.startsWith("DATA") -> {
                val hex = text.substring(4).trim()
                val size =
                    hex.toLongOrNull(16)
                        ?: throw FastbootException.Protocol("Invalid DATA size field: '$hex'")
                if (size > FastbootConst.MAX_DOWNLOAD_SIZE) throw FastbootException.Protocol("Data size too large ($size)")
                RawResponse.Data(size)
            }
            else -> throw FastbootException.Protocol("Device sent unknown status code: $text")
        }

    /** Sends [total] bytes pulled from [source] into a single reusable chunk buffer no per chunk allocation. */
    private fun sendChunked(
        total: Long,
        source: (offset: Long, dest: ByteArray, destOffset: Int, length: Int) -> Int,
        chunkSize: Int,
        onProgress: ((Progress) -> Unit)?,
    ) {
        val chunk = ByteArray(chunkSize)
        var sent = 0L
        while (sent < total) {
            checkCancelled()
            val want = minOf(chunkSize.toLong(), total - sent).toInt()
            val n = source(sent, chunk, 0, want)
            if (n <= 0) throw FastbootException.Io("Source produced no data at offset $sent")
            try {
                transport.write(chunk, 0, n)
            } catch (e: Exception) {
                if (cancelRequested) throw FastbootException.Cancelled()
                throw FastbootException.Io("Write to device failed in sendChunked()", e)
            }
            sent += n
            onProgress?.invoke(Progress(sent, total))
        }
    }

    fun waitForDisconnect() = transport.waitForDisconnect()

    override fun close() {
        closed = true
        transport.close()
    }
}
