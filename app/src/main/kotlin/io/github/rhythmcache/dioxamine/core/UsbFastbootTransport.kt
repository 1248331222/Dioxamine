package io.github.rhythmcache.dioxamine.core

import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import io.github.rhythmcache.fastboot.FastbootException
import io.github.rhythmcache.fastboot.FastbootTransport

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

/**
 * Picks the largest USB bulk transfer size the current host and kernel accept.
 *
 * AOSP fastboot starts at 256 KiB and halves the transfer size on ENOMEM down to
 * 16 KiB. Android's [UsbDeviceConnection] does not expose errno, so any failed
 * bulk transfer is retried at half size; the bytes that failed are re-sent from
 * the same offset. This keeps the speed of large transfers while remaining
 * compatible with kernels and USB stacks that only accept smaller URBs.
 */
internal class AdaptiveUsbBulkWriter(
    private val minChunkSize: Int = MIN_CHUNK_SIZE,
    private val maxChunkSize: Int = MAX_CHUNK_SIZE,
    private val transfer: (buffer: ByteArray, offset: Int, length: Int) -> Int,
) {
    private var chunkSize = minChunkSize
    private var workingCeiling = maxChunkSize

    fun write(
        buffer: ByteArray,
        offset: Int,
        length: Int,
    ) {
        var written = 0
        while (written < length) {
            val want = minOf(chunkSize, length - written)
            val ret = transfer(buffer, offset + written, want)
            if (ret <= 0) {
                // Small writes are protocol commands; never retry them with a different size
                // because a timed-out command may already have been accepted by the device.
                if (chunkSize <= minChunkSize || length <= minChunkSize) {
                    throw FastbootException.Io("USB bulk write failed ($ret) at $want bytes")
                }
                workingCeiling = maxOf(minChunkSize, chunkSize / 2)
                chunkSize = workingCeiling
                continue
            }
            written += ret
            if (ret == want && want == chunkSize && chunkSize < workingCeiling) {
                chunkSize = minOf(workingCeiling, chunkSize * 4)
            }
        }
    }

    internal val currentChunkSize: Int get() = chunkSize

    companion object {
        const val MIN_CHUNK_SIZE = 16 * 1024
        const val MAX_CHUNK_SIZE = 256 * 1024
    }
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

    private val writer =
        AdaptiveUsbBulkWriter { buffer, offset, length ->
            connection.bulkTransfer(outEndpoint, buffer, offset, length, writeTimeoutMs)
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

    override fun reset() {
        // Reset USB interface if needed
    }

    override fun close() {
        if (isClosed) return
        isClosed = true
        runCatching { connection.releaseInterface(iface) }
        runCatching { connection.close() }
    }

    companion object {
        const val DEFAULT_WRITE_TIMEOUT_MS = 10_000
        const val DEFAULT_READ_TIMEOUT_MS = 30_000
        const val MAX_READ_CHUNK_SIZE = 16 * 1024
    }
}
