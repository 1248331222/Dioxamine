package io.github.rhythmcache.dioxamine.core

import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbRequest
import io.github.rhythmcache.fastboot.FastbootException
import io.github.rhythmcache.fastboot.FastbootTransport
import java.nio.ByteBuffer

/** AOSP `usb_linux.cpp`: retry a failed bulk read twice, sleeping 100 ms between tries. */
internal object UsbReadRetryPolicy {
    const val MAX_RETRIES = 2
    const val RETRY_DELAY_MS = 100L

    fun shouldRetry(failedAttempts: Int): Boolean = failedAttempts <= MAX_RETRIES
}

/**
 * Fastboot USB Interface Matcher (Class 0xFF, Subclass 0x42, Protocol 0x03)
 * and Android USB Transport implementation for fastboot-kt.
 */
object UsbFastbootTransport {
    val FASTBOOT_INTERFACE_MATCHER = UsbInterfaceMatcher(0xFF, 0x42, 0x03)

    fun findFastbootInterface(device: UsbDevice): UsbInterface? =
        UsbPacketTransport.findMatchingInterface(device, FASTBOOT_INTERFACE_MATCHER)

    fun findFastbootEndpoints(iface: UsbInterface): Pair<UsbEndpoint, UsbEndpoint>? =
        UsbPacketTransport.findAdbEndpoints(iface)
}

class AndroidUsbFastbootTransport(
    private val connection: UsbDeviceConnection,
    private val iface: UsbInterface,
    private val inEndpoint: UsbEndpoint,
    private val outEndpoint: UsbEndpoint,
    private val writeTimeoutMs: Int = DEFAULT_WRITE_TIMEOUT_MS,
    readTimeoutMs: Int = DEFAULT_READ_TIMEOUT_MS,
) : FastbootTransport {

    @Volatile
    private var isClosed = false

    @Volatile
    private var readTimeoutMs = readTimeoutMs.coerceAtLeast(0)

    @Volatile
    private var readRetryCount = 0

    @Volatile
    private var readFailureCount = 0

    private val asyncQueue: UsbRequestBulkOutQueue? =
        runCatching { UsbRequestBulkOutQueue() }
            .onFailure { AppLogger.w(TAG, "USB request queue unavailable, using synchronous writes: ${it.message}") }
            .getOrNull()

    private val diagnostics =
        BulkWriteDiagnostics { from, to ->
            AppLogger.w(TAG, "USB bulk transfer fallback: ${from / 1024} KiB -> ${to / 1024} KiB")
        }

    private val writer =
        AdaptiveUsbBulkWriter(
            queue = asyncQueue ?: SyncBulkOutQueue(),
            maxInFlight = if (asyncQueue != null) 2 else 1,
            diagnostics = diagnostics,
        )

    /**
     * Two [UsbRequest]s over two direct buffers, mirroring AOSP's two-URB write loop.
     * A rejected submission returns false (no bytes on the wire); a completed request
     * reports how many bytes the endpoint actually accepted.
     */
    private inner class UsbRequestBulkOutQueue : BulkOutQueue {
        private val requests = arrayOf(UsbRequest(), UsbRequest())
        private val buffers = Array(2) { ByteBuffer.allocateDirect(AdaptiveUsbBulkWriter.MAX_CHUNK_SIZE) }
        private val requested = IntArray(2)
        private val pending = BooleanArray(2)

        init {
            for (request in requests) {
                if (!request.initialize(connection, outEndpoint)) {
                    throw FastbootException.Io("Failed to initialize USB bulk request")
                }
            }
        }

        override fun submit(
            buffer: ByteArray,
            offset: Int,
            length: Int,
        ): Boolean {
            var slot = -1
            for (i in pending.indices) {
                if (!pending[i]) {
                    slot = i
                    break
                }
            }
            if (slot < 0) throw FastbootException.Io("No free USB request slot")
            val direct = buffers[slot]
            direct.clear()
            direct.put(buffer, offset, length)
            direct.flip()
            val queued =
                try {
                    requests[slot].queue(direct)
                } catch (e: Exception) {
                    throw FastbootException.Io("Failed to queue USB write: ${e.message}", e)
                }
            if (!queued) {
                direct.clear()
                return false
            }
            pending[slot] = true
            requested[slot] = length
            return true
        }

        override fun waitForCompletion(): BulkCompletion {
            val request =
                try {
                    connection.requestWait()
                } catch (e: Exception) {
                    throw FastbootException.Io("USB request wait failed: ${e.message}", e)
                } ?: throw FastbootException.Io("USB request wait returned null")
            var slot = -1
            for (i in requests.indices) {
                if (requests[i] === request) {
                    slot = i
                    break
                }
            }
            if (slot < 0 || !pending[slot]) {
                throw FastbootException.Io("Unexpected USB request completion")
            }
            pending[slot] = false
            val transferred = buffers[slot].position()
            return BulkCompletion(requested[slot], transferred)
        }

        fun cancelPending() {
            for (i in pending.indices) {
                if (pending[i]) {
                    runCatching { requests[i].cancel() }
                    pending[i] = false
                }
            }
        }
    }

    /** Fallback for devices where UsbRequest cannot be initialized: single synchronous write. */
    private inner class SyncBulkOutQueue : BulkOutQueue {
        private var pending: BulkCompletion? = null

        override fun submit(
            buffer: ByteArray,
            offset: Int,
            length: Int,
        ): Boolean {
            if (pending != null) throw FastbootException.Io("USB write queue is busy")
            val ret = connection.bulkTransfer(outEndpoint, buffer, offset, length, writeTimeoutMs)
            if (ret < 0) return false
            pending = BulkCompletion(length, ret)
            return true
        }

        override fun waitForCompletion(): BulkCompletion {
            val completion = pending ?: throw FastbootException.Io("No pending USB write")
            pending = null
            return completion
        }
    }

    override fun write(buffer: ByteArray, offset: Int, length: Int) {
        if (isClosed) throw FastbootException.Io("USB transport is closed")
        try {
            writer.write(buffer, offset, length)
        } catch (e: FastbootException) {
            attemptClearHalt(outEndpoint)
            throw e
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (isClosed) throw FastbootException.Io("USB transport is closed")
        val want = minOf(length, MAX_READ_CHUNK_SIZE)
        var failedAttempts = 0
        while (true) {
            val ret = connection.bulkTransfer(inEndpoint, buffer, offset, want, readTimeoutMs)
            if (ret >= 0) return ret
            failedAttempts++
            readFailureCount++
            if (!UsbReadRetryPolicy.shouldRetry(failedAttempts) || isClosed) break
            readRetryCount++
            // A stalled endpoint needs CLEAR_FEATURE(ENDPOINT_HALT); Android's
            // public API has no clearHalt(), so issue the standard control request.
            attemptClearHalt(inEndpoint)
            try {
                Thread.sleep(UsbReadRetryPolicy.RETRY_DELAY_MS)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw FastbootException.Io("USB bulk read interrupted", e)
            }
        }
        throw FastbootException.Io(
            "USB bulk read failed after $failedAttempts attempts (timeout ${readTimeoutMs}ms)",
        )
    }

    /**
     * Best-effort `CLEAR_FEATURE(ENDPOINT_HALT)` (USB 2.0 §9.4.1). Android's
     * public UsbDeviceConnection API exposes no clearHalt()/port reset, so this
     * is the closest equivalent to AOSP's `USBDEVFS_CLEAR_HALT`.
     */
    private fun attemptClearHalt(endpoint: UsbEndpoint) {
        runCatching {
            connection.controlTransfer(
                0x02, // USB_DIR_OUT | USB_TYPE_STANDARD | USB_RECIP_ENDPOINT
                0x01, // CLEAR_FEATURE
                0x0000, // ENDPOINT_HALT
                endpoint.address,
                null,
                0,
                1000,
            )
        }
    }

    override fun setReadTimeout(timeoutMs: Int) {
        readTimeoutMs = timeoutMs.coerceAtLeast(0)
    }

    override fun prepareTransfer() {
        writer.resetForOperation()
    }

    override fun takeDiagnostics(): String? {
        val parts = mutableListOf<String>()
        writer.takeDiagnostics()?.let { parts += it }
        val retries = readRetryCount
        val failures = readFailureCount
        readRetryCount = 0
        readFailureCount = 0
        if (retries > 0 || failures > 0) {
            parts += "reads: $retries retries, $failures failed attempts"
        }
        if (parts.isEmpty()) return null
        val backend = if (asyncQueue != null) "UsbRequest x2" else "sync fallback"
        return "USB transport ($backend): ${parts.joinToString("; ")}"
    }

    override fun reset() {
        // Android has no USBDEVFS_RESET equivalent; clear both endpoint halts.
        attemptClearHalt(inEndpoint)
        attemptClearHalt(outEndpoint)
    }

    override fun close() {
        if (isClosed) return
        isClosed = true
        asyncQueue?.cancelPending()
        runCatching { connection.releaseInterface(iface) }
        runCatching { connection.close() }
    }

    companion object {
        private const val TAG = "UsbFastbootTransport"
        const val DEFAULT_WRITE_TIMEOUT_MS = 10_000
        const val DEFAULT_READ_TIMEOUT_MS = 30_000
        const val MAX_READ_CHUNK_SIZE = 16 * 1024
    }
}
