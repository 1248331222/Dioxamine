package io.github.rhythmcache.dioxamine.core

import io.github.rhythmcache.fastboot.FastbootException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

class AdaptiveUsbBulkWriterTest {
    @Test
    fun `starts at the minimum chunk size`() {
        val writer = AdaptiveUsbBulkWriter { _, _, length -> length }
        assertEquals(AdaptiveUsbBulkWriter.MIN_CHUNK_SIZE, writer.currentChunkSize)
    }

    @Test
    fun `halves a failed chunk and writes all bytes exactly once`() {
        val data = ByteArray(300_000) { (it % 251).toByte() }
        val out = ByteArrayOutputStream()
        val maxAccepted = 64 * 1024
        val usedSizes = ArrayList<Int>()
        val writer =
            AdaptiveUsbBulkWriter { buffer, offset, length ->
                if (length > maxAccepted) {
                    -1
                } else {
                    usedSizes += length
                    out.write(buffer, offset, length)
                    length
                }
            }

        writer.write(data, 0, data.size)

        assertArrayEquals(data, out.toByteArray())
        assertTrue(usedSizes.all { it <= maxAccepted })
        assertEquals(maxAccepted, writer.currentChunkSize)
    }

    @Test
    fun `grows back only within the ceiling learned from failures`() {
        val data = ByteArray(400_000) { it.toByte() }
        val out = ByteArrayOutputStream()
        val writer =
            AdaptiveUsbBulkWriter { buffer, offset, length ->
                if (length > 32 * 1024) {
                    -1
                } else {
                    out.write(buffer, offset, length)
                    length
                }
            }
        writer.write(data, 0, data.size)
        assertArrayEquals(data, out.toByteArray())
        assertEquals(32 * 1024, writer.currentChunkSize)
    }

    @Test
    fun `fails when even the minimum chunk is rejected`() {
        val writer = AdaptiveUsbBulkWriter { _, _, _ -> -1 }
        val data = ByteArray(64 * 1024)
        val error =
            try {
                writer.write(data, 0, data.size)
                null
            } catch (e: FastbootException.Io) {
                e
            }
        assertTrue(error != null && error.message!!.contains("USB bulk write failed"))
        assertEquals(AdaptiveUsbBulkWriter.MIN_CHUNK_SIZE, writer.currentChunkSize)
    }
}
