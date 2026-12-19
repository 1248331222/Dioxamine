package io.github.rhythmcache.dioxamine.core

import io.github.rhythmcache.fastboot.FastbootException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

class AdaptiveUsbBulkWriterTest {
    private class FakeQueue(
        var maxAccepted: Int = Int.MAX_VALUE,
        var failSubmits: Int = 0,
        var failFirstCompletion: Boolean = false,
    ) : BulkOutQueue {
        val received = ByteArrayOutputStream()
        val submittedSizes = ArrayList<Int>()
        private val inflight = ArrayDeque<Pair<Int, ByteArray>>()
        var maxInFlight = 0
        var submissions = 0

        override fun submit(
            buffer: ByteArray,
            offset: Int,
            length: Int,
        ): Boolean {
            if (failSubmits > 0) {
                failSubmits--
                return false
            }
            if (length > maxAccepted) return false
            submissions++
            submittedSizes += length
            inflight.addLast(length to buffer.copyOfRange(offset, offset + length))
            maxInFlight = maxOf(maxInFlight, inflight.size)
            return true
        }

        override fun waitForCompletion(): BulkCompletion {
            val (requested, data) = inflight.removeFirst()
            if (failFirstCompletion) {
                failFirstCompletion = false
                return BulkCompletion(requested, 0)
            }
            received.write(data)
            return BulkCompletion(requested, requested)
        }
    }

    @Test
    fun `starts at the aosp maximum chunk size`() {
        val writer = AdaptiveUsbBulkWriter(FakeQueue())
        assertEquals(AdaptiveUsbBulkWriter.MAX_CHUNK_SIZE, writer.currentChunkSize)
    }

    @Test
    fun `halves only a rejected submission and keeps data in order`() {
        val data = ByteArray(300_000) { (it % 251).toByte() }
        val queue = FakeQueue(maxAccepted = 64 * 1024)
        val writer = AdaptiveUsbBulkWriter(queue)

        writer.write(data, 0, data.size)

        assertArrayEquals(data, queue.received.toByteArray())
        assertTrue(queue.submittedSizes.all { it <= 64 * 1024 })
        assertEquals(64 * 1024, writer.currentChunkSize)
        assertEquals(2, queue.maxInFlight)
        val summary = writer.takeDiagnostics()
        assertTrue("summary=$summary", summary != null && summary.contains("USB write:"))
        assertTrue("summary=$summary", summary != null && summary.contains("2 fallback(s)"))
    }

    @Test
    fun `resets chunk size for the next top level transfer`() {
        val data = ByteArray(300_000) { it.toByte() }
        val queue = FakeQueue(maxAccepted = 64 * 1024)
        val writer = AdaptiveUsbBulkWriter(queue)
        writer.write(data, 0, data.size)
        assertEquals(64 * 1024, writer.currentChunkSize)

        queue.maxAccepted = Int.MAX_VALUE
        queue.submittedSizes.clear()
        queue.received.reset()
        writer.resetForOperation()
        assertEquals(AdaptiveUsbBulkWriter.MAX_CHUNK_SIZE, writer.currentChunkSize)

        writer.write(data, 0, data.size)
        assertEquals(AdaptiveUsbBulkWriter.MAX_CHUNK_SIZE, queue.submittedSizes.first())
        assertArrayEquals(data, queue.received.toByteArray())
    }

    @Test
    fun `a failed completion is fatal and does not lower the chunk size`() {
        val queue = FakeQueue(failFirstCompletion = true)
        val writer = AdaptiveUsbBulkWriter(queue)
        val error =
            try {
                writer.write(ByteArray(300_000), 0, 300_000)
                null
            } catch (e: FastbootException.Io) {
                e
            }
        assertTrue(error != null && error.message!!.contains("USB bulk write failed"))
        assertEquals(AdaptiveUsbBulkWriter.MAX_CHUNK_SIZE, writer.currentChunkSize)
        // Both chunks were already submitted by the double-buffered writer before
        // the first completion reported an error.
        assertEquals(2, queue.submissions)
    }

    @Test
    fun `small protocol writes are not retried at smaller sizes`() {
        val queue = FakeQueue(failSubmits = 1)
        val writer = AdaptiveUsbBulkWriter(queue)
        val error =
            try {
                writer.write(ByteArray(32), 0, 32)
                null
            } catch (e: FastbootException.Io) {
                e
            }
        assertTrue(error != null)
        assertEquals(AdaptiveUsbBulkWriter.MAX_CHUNK_SIZE, writer.currentChunkSize)
        assertEquals(0, queue.submissions)
    }

    @Test
    fun `a transient submit failure retries the same size before falling back`() {
        val data = ByteArray(300_000) { it.toByte() }
        val queue = FakeQueue(failSubmits = 1)
        val writer = AdaptiveUsbBulkWriter(queue)

        writer.write(data, 0, data.size)

        assertArrayEquals(data, queue.received.toByteArray())
        assertEquals(AdaptiveUsbBulkWriter.MAX_CHUNK_SIZE, writer.currentChunkSize)
        assertEquals(AdaptiveUsbBulkWriter.MAX_CHUNK_SIZE, queue.submittedSizes.first())
        val summary = writer.takeDiagnostics()
        assertTrue("summary=$summary", summary != null && summary.contains("no fallback"))
    }

    @Test
    fun `single in flight mode keeps at most one transfer pending`() {
        val data = ByteArray(1_000_000) { it.toByte() }
        val queue = FakeQueue()
        val writer = AdaptiveUsbBulkWriter(queue, maxInFlight = 1)
        writer.write(data, 0, data.size)
        assertArrayEquals(data, queue.received.toByteArray())
        assertEquals(1, queue.maxInFlight)
    }

    @Test
    fun `diagnostics are empty until a write happens`() {
        val writer = AdaptiveUsbBulkWriter(FakeQueue())
        assertTrue(writer.takeDiagnostics() == null)
        assertFalse(writer.currentChunkSize < AdaptiveUsbBulkWriter.MIN_CHUNK_SIZE)
    }
}
