package io.github.rhythmcache.fastboot

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class FastbootTimeoutTest {
    private class RecordingTransport(
        private val delegate: MockTransport,
    ) : FastbootTransport by delegate {
        val timeouts = ArrayList<Int>()

        override fun setReadTimeout(timeoutMs: Int) {
            timeouts += timeoutMs
        }
    }

    @Test
    fun `normal and flash commands use their phase timeouts`() =
        runTest {
            val mock = MockTransport()
            val transport = RecordingTransport(mock)
            val conn = FastbootConnection(transport)

            mock.expectWrite("getvar:version")
            mock.enqueueRead("OKAY0.4")
            conn.rawCommand("getvar:version")
            assertEquals(listOf(FastbootConst.RESPONSE_TIMEOUT_MS.toInt()), transport.timeouts)

            mock.expectWrite("flash:boot")
            mock.enqueueRead("OKAY")
            conn.rawCommand("flash:boot")
            assertEquals(FastbootConst.LONG_OPERATION_TIMEOUT_MS.toInt(), transport.timeouts.last())
            mock.assertAllConsumed()
        }

    @Test
    fun `download waits with the long timeout for the terminal status`() =
        runTest {
            val mock = MockTransport()
            val transport = RecordingTransport(mock)
            val conn = FastbootConnection(transport)
            mock.expectWrite("download:00000010")
            mock.enqueueRead("DATA00000010")
            mock.enqueueRead("OKAY")
            conn.executeDownload(
                size = 16,
                source = { offset, dest, destOffset, length ->
                    java.util.Arrays.fill(dest, destOffset, destOffset + length, 0)
                    length
                },
                chunkSize = 16,
            )
            assertEquals(FastbootConst.RESPONSE_TIMEOUT_MS.toInt(), transport.timeouts.first())
            assertEquals(FastbootConst.LONG_OPERATION_TIMEOUT_MS.toInt(), transport.timeouts.last())
            mock.assertAllConsumed()
        }

    @Test
    fun `cancel aborts a blocked read and surfaces Cancelled`() =
        runBlocking {
            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)
            val transport =
                object : FastbootTransport {
                    override fun write(buffer: ByteArray, offset: Int, length: Int) {}

                    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                        entered.countDown()
                        release.await(5, TimeUnit.SECONDS)
                        throw FastbootException.Io("USB read aborted")
                    }

                    override fun abortPendingIo() {
                        release.countDown()
                    }

                    override fun close() {}
                }
            val conn = FastbootConnection(transport)
            val job =
                async(Dispatchers.Default) {
                    assertFailsWith<FastbootException.Cancelled> {
                        conn.rawCommand("getvar:version")
                    }
                }
            assertTrue(entered.await(2, TimeUnit.SECONDS), "operation did not reach the blocked read")
            conn.cancelCurrentOperation()
            job.await()
            assertTrue(release.count == 0L)
        }
}
