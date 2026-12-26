package io.github.rhythmcache.dioxamine.fastboot

import io.github.rhythmcache.fastboot.FastbootClient
import io.github.rhythmcache.fastboot.FastbootConnection
import io.github.rhythmcache.fastboot.FastbootTransport
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class FastbootSlotResolverTest {
    /** Transport that answers getvar from a map; unknown variables FAIL like a bootloader. */
    private class VarTransport(
        private val vars: Map<String, String>,
    ) : FastbootTransport {
        private val reads = ArrayDeque<ByteArray>()

        override fun write(
            buffer: ByteArray,
            offset: Int,
            length: Int,
        ) {
            val command = String(buffer, offset, length, Charsets.UTF_8)
            check(command.startsWith("getvar:")) { "unexpected command $command" }
            val key = command.removePrefix("getvar:")
            val value = vars[key]
            reads.addLast((if (value != null) "OKAY$value" else "FAILunknown variable").toByteArray())
        }

        override fun read(
            buffer: ByteArray,
            offset: Int,
            length: Int,
        ): Int {
            val data = reads.removeFirst()
            check(data.size <= length)
            System.arraycopy(data, 0, buffer, offset, data.size)
            return data.size
        }

        override fun close() {}
    }

    private fun client(vars: Map<String, String>) = FastbootClient(FastbootConnection(VarTransport(vars)))

    @Test
    fun `slot other resolves to the opposite active slot`() =
        runBlocking {
            val client = client(mapOf("current-slot" to "a", "slot-count" to "2", "has-slot:vbmeta" to "yes"))
            assertEquals(listOf("vbmeta_b"), FastbootSlotResolver.partitionsFor(client, "vbmeta", "other"))
        }

    @Test
    fun `has-slot no leaves unslotted partition unchanged`() =
        runBlocking {
            val client = client(mapOf("has-slot:data" to "no", "slot-count" to "2"))
            assertEquals(listOf("data"), FastbootSlotResolver.partitionsFor(client, "data", "all"))
        }

    @Test
    fun `has-slot failure means the partition is treated as unslotted`() =
        runBlocking {
            val client = client(mapOf("slot-count" to "2"))
            assertEquals(listOf("boot"), FastbootSlotResolver.partitionsFor(client, "boot", "a"))
        }

    @Test
    fun `dry-run fallback applies explicit and all slots`() {
        assertEquals(listOf("vbmeta_a", "vbmeta_b"), FastbootArgvParser.applySlot("vbmeta", "all"))
        assertEquals(listOf("vbmeta_b"), FastbootArgvParser.applySlot("vbmeta", "b"))
        assertEquals(listOf("vbmeta_a"), FastbootArgvParser.applySlot("vbmeta_a", "a"))
        assertEquals(listOf("data"), FastbootArgvParser.applySlot("data", "all"))
    }

    @Test
    fun `fetch step follows the slot override`() =
        runBlocking {
            val client = client(mapOf("has-slot:boot" to "yes", "current-slot" to "a", "slot-count" to "2"))
            val expanded = FastbootSlotResolver.expandStep(client, FastbootStep.Fetch("boot", "/tmp/b.img"), "other")
            val step = expanded.single() as FastbootStep.Fetch
            assertEquals("boot_b", step.partition)
            assertEquals("/tmp/b.img", step.file)
        }

    @Test
    fun `partition_ab is passed through like AOSP without host slot expansion`() =
        runBlocking {
            val client = client(mapOf("has-slot:boot_ab" to "no", "slot-count" to "2"))
            assertEquals(listOf("boot_ab"), FastbootSlotResolver.partitionsFor(client, "boot_ab", "a"))
        }

    @Test
    fun `wipe steps keep literal partition names like AOSP WipeTask`() =
        runBlocking {
            val client = client(emptyMap())
            val expanded =
                FastbootSlotResolver.expandStep(
                    client,
                    FastbootStep.Format("userdata", wipe = true),
                    "a",
                )
            val step = expanded.single() as FastbootStep.Format
            assertEquals("userdata", step.partition)
        }

    @Test
    fun `slot-count beyond two supports additional single-letter slots`() =
        runBlocking {
            val vars = mapOf("has-slot:boot" to "yes", "slot-count" to "3", "current-slot" to "b")
            assertEquals(listOf("boot_c"), FastbootSlotResolver.partitionsFor(client(vars), "boot", "c"))
            assertEquals(listOf("boot_a", "boot_b", "boot_c"), FastbootSlotResolver.partitionsFor(client(vars), "boot", "all"))
        }

    @Test
    fun `slot all with failed has-slot query fails like AOSP`() =
        runBlocking {
            val result = runCatching {
                FastbootSlotResolver.partitionsFor(client(emptyMap()), "boot", "all")
            }
            org.junit.Assert.assertTrue(result.isFailure)
        }
}
