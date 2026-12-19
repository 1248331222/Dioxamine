package io.github.rhythmcache.dioxamine.core

import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbRequest
import io.github.rhythmcache.fastboot.FastbootException
import io.github.rhythmcache.fastboot.FastbootTransport
import java.nio.ByteBuffer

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
        writer.write(buffer, offset, length)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (isClosed) throw FastbootException.Io("USB transport is closed")
        val want = minOf(length, MAX_READ_CHUNK_SIZE)
        val ret = connection.bulkTransfer(inEndpoint, buffer, offset, want, readTimeoutMs)
        if (ret < 0) {
            throw FastbootException.Io("USB bulk read failed ($ret) after waiting ${readTimeoutMs}ms")
        }
        return ret
    }

    override fun setReadTimeout(timeoutMs: Int) {
        readTimeoutMs = timeoutMs.coerceAtLeast(0)
    }

    override fun prepareTransfer() {
        writer.resetForOperation()
    }

    override fun takeDiagnostics(): String? =
        writer.takeDiagnostics()?.let { summary ->
            val backend = if (asyncQueue != null) "UsbRequest x2" else "sync fallback"
            "USB transport ($backend): $summary"
        }

    override fun reset() {
        // Reset USB interface if needed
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
