package io.github.rhythmcache.dioxamine.fastboot

import io.github.rhythmcache.fastboot.FastbootClient
import io.github.rhythmcache.fastboot.FastbootConnection
import io.github.rhythmcache.fastboot.FastbootTransport
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test

class FastbootTargetChecksTest {
    private class VarTransport(
        private val vars: Map<String, String>,
    ) : FastbootTransport {
        private val reads = ArrayDeque<ByteArray>()

        override fun write(
            buffer: ByteArray,
            offset: Int,
            length: Int,
        ) {
            val key = String(buffer, offset, length, Charsets.UTF_8).removePrefix("getvar:")
            val value = vars[key]
            reads.addLast((if (value != null) "OKAY$value" else "FAILunknown variable").toByteArray())
        }

        override fun read(
            buffer: ByteArray,
            offset: Int,
            length: Int,
        ): Int {
            val data = reads.removeFirst()
            System.arraycopy(data, 0, buffer, offset, data.size)
            return data.size
        }

        override fun close() {}
    }

    private fun client(vars: Map<String, String>) = FastbootClient(FastbootConnection(VarTransport(vars)))

    @Test
    fun `image larger than partition is rejected unless force`() =
        runBlocking {
            val client = client(mapOf("partition-size:boot" to "0x10", "partition-type:boot" to "raw"))
            val error =
                assertThrows(FastbootExecException::class.java) {
                    runBlocking { FastbootTargetChecks.validateFlash(client, "boot", 0x20, force = false) }
                }
            assertEquals(FastbootExecCodes.IMAGE_TOO_LARGE, error.code)
            FastbootTargetChecks.validateFlash(client, "boot", 0x20, force = true)
        }

    @Test
    fun `implicit hex partition size accepts a normal 20 MiB boot image`() =
        runBlocking {
            // Bootloaders such as hammerhead report partition-size as bare hex:
            // "4000000" means 0x4000000 (64 MiB), not 4,000,000 bytes.
            val client = client(mapOf("partition-size:boot_a" to "4000000", "partition-type:boot_a" to "raw"))
            FastbootTargetChecks.validateFlash(client, "boot_a", 21164032L, force = false)
        }

    @Test
    fun `logical partition in bootloader mode requires fastbootd`() =
        runBlocking {
            val client =
                client(
                    mapOf(
                        "partition-size:system" to "0x1000",
                        "partition-type:system" to "raw",
                        "is-logical:system" to "yes",
                        "is-userspace" to "no",
                    ),
                )
            val error =
                assertThrows(FastbootExecException::class.java) {
                    runBlocking { FastbootTargetChecks.validateFlash(client, "system", 0x10, force = false) }
                }
            assertEquals(FastbootExecCodes.FASTBOOTD_REQUIRED, error.code)
        }

    @Test
    fun `force bypasses the fastbootd gate for logical partitions`() =
        runBlocking {
            val client =
                client(
                    mapOf(
                        "partition-size:system" to "0x1000",
                        "partition-type:system" to "raw",
                        "is-logical:system" to "yes",
                        "is-userspace" to "no",
                    ),
                )
            FastbootTargetChecks.validateFlash(client, "system", 0x10, force = true)
        }

    @Test
    fun `logical partition in fastbootd skips the size check`() =
        runBlocking {
            val client =
                client(
                    mapOf(
                        "partition-size:system" to "0x10",
                        "partition-type:system" to "raw",
                        "is-logical:system" to "yes",
                        "is-userspace" to "yes",
                    ),
                )
            // fastbootd resizes logical partitions, so a larger image is allowed.
            FastbootTargetChecks.validateFlash(client, "system", 0x1000, force = false)
        }

    @Test
    fun `missing partition is rejected`() =
        runBlocking {
            val client = client(emptyMap())
            val error =
                assertThrows(FastbootExecException::class.java) {
                    runBlocking { FastbootTargetChecks.validateFlash(client, "does-not-exist", 1, force = false) }
                }
            assertEquals(FastbootExecCodes.PARTITION_NOT_FOUND, error.code)
        }

    @Test
    fun `expanded size of a raw file is its length`() {
        val file = kotlin.io.path.createTempFile().toFile()
        try {
            file.writeBytes(ByteArray(123))
            assertEquals(123L, FastbootTargetChecks.expandedSize(file))
        } finally {
            file.delete()
        }
    }
}
