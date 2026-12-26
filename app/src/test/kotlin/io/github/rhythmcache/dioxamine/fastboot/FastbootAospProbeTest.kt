package io.github.rhythmcache.dioxamine.fastboot

import io.github.rhythmcache.dioxamine.dsh.DioxFlashOptions
import io.github.rhythmcache.dioxamine.dsh.DioxOps
import io.github.rhythmcache.fastboot.FastbootClient
import io.github.rhythmcache.fastboot.FastbootConnection
import io.github.rhythmcache.fastboot.FastbootTransport
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * Stage-0 AOSP evidence probes.
 *
 * These tests do not change production behavior. They script a fake bootloader
 * and record the wire commands emitted by the app/parser layer so the evidence
 * report can cite concrete transcripts instead of assumptions.
 */
class FastbootAospProbeTest {
    private class RecordingTransport(
        private val vars: Map<String, String> = emptyMap(),
        private val rejectGetVar: Boolean = true,
    ) : FastbootTransport {
        private val reads = ArrayDeque<ByteArray>()
        val writes = mutableListOf<String>()
        private var pendingDataBytes = 0

        override fun write(
            buffer: ByteArray,
            offset: Int,
            length: Int,
        ) {
            val text = String(buffer, offset, length, Charsets.UTF_8)
            if (length > 0) {
                writes += if (text.all { it.code in 32..126 }) text else "<binary:${length}>"
            }
            when {
                pendingDataBytes > 0 -> {
                    pendingDataBytes -= length
                    if (pendingDataBytes <= 0) reads.addLast("OKAY".toByteArray())
                }
                text.startsWith("getvar:") -> {
                    val key = text.removePrefix("getvar:")
                    val value = vars[key]
                    reads.addLast(
                        if (value != null) "OKAY$value".toByteArray()
                        else if (rejectGetVar) "FAILunknown variable".toByteArray()
                        else "OKAY".toByteArray(),
                    )
                }
                text.startsWith("download:") -> {
                    val size = text.removePrefix("download:").toLong(16)
                    pendingDataBytes = size.toInt()
                    reads.addLast("DATA${text.removePrefix("download:")}".toByteArray())
                }
                text.startsWith("flash:") || text.startsWith("erase:") -> {
                    reads.addLast("OKAY".toByteArray())
                }
            }
        }

        override fun read(
            buffer: ByteArray,
            offset: Int,
            length: Int,
        ): Int {
            val data = reads.removeFirst()
            val n = minOf(data.size, length)
            System.arraycopy(data, 0, buffer, offset, n)
            return n
        }

        override fun close() {}
    }

    private fun slotProbe(vars: Map<String, String>): Pair<FastbootClient, RecordingTransport> {
        val transport = RecordingTransport(vars, rejectGetVar = true)
        return FastbootClient(FastbootConnection(transport)) to transport
    }

    @Test
    fun `probe partition_ab does not query has-slot boot or expand suffix`() =
        runBlocking {
            val (client, transport) =
                slotProbe(mapOf("has-slot:boot_ab" to "no", "slot-count" to "2"))
            assertEquals(
                listOf("boot_ab"),
                FastbootSlotResolver.partitionsFor(client, "boot_ab", "a"),
            )
            assertEquals(
                listOf("getvar:slot-count", "getvar:has-slot:boot_ab"),
                transport.writes,
            )
        }

    @Test
    fun `probe slot all with failed has-slot query fails like AOSP`() =
        runBlocking {
            val (client, transport) = slotProbe(emptyMap())
            val result = runCatching {
                FastbootSlotResolver.partitionsFor(client, "boot", "all")
            }
            assertTrue(result.isFailure)
            assertEquals(listOf("getvar:has-slot:boot"), transport.writes)
        }

    @Test
    fun `probe slot-count three expands all slots and validates explicit slot`() =
        runBlocking {
            val vars = mapOf("has-slot:boot" to "yes", "slot-count" to "3", "current-slot" to "b")
            val (client, _) = slotProbe(vars)
            assertEquals(
                listOf("boot_a", "boot_b", "boot_c"),
                FastbootSlotResolver.partitionsFor(client, "boot", "all"),
            )
            assertEquals(
                listOf("boot_c"),
                FastbootSlotResolver.partitionsFor(client, "boot", "c"),
            )
        }

    @Test
    fun `probe DioxOps flash boot_ab sends flash without partition-type failure`() =
        runBlocking {
            val transport = RecordingTransport(rejectGetVar = true)
            val client = FastbootClient(FastbootConnection(transport))
            val ops =
                DioxOps(
                    pathResolver = { File(it) },
                    adbClientProvider = { null },
                    fastbootClientProvider = { client },
                )
            val file = Files.createTempFile("probe-boot-ab-", ".img").toFile()
            try {
                file.writeBytes(ByteArray(32) { it.toByte() })
                ops.flashFile(file, "boot_ab", DioxFlashOptions())
                assertFalse(
                    "AOSP flash must not require getvar partition-type",
                    transport.writes.any { it.startsWith("getvar:partition-type:boot_ab") },
                )
                assertTrue(
                    "flash:boot_ab must be sent to the bootloader",
                    transport.writes.contains("flash:boot_ab"),
                )
                assertTrue(
                    "download must precede flash",
                    transport.writes.indexOf("flash:boot_ab") >
                        transport.writes.indexOfFirst { it.startsWith("download:") },
                )
            } finally {
                file.delete()
            }
        }

    @Test
    fun `probe wipe parser emits three AOSP wipe steps`() {
        val plan = FastbootArgvParser.parse("-w --force format userdata")
        val first = plan.steps.take(3).map { it as FastbootStep.Format }
        assertEquals(listOf("userdata", "cache", "metadata"), first.map { it.partition })
        assertTrue(first.all { it.wipe && it.force })
    }

    @Test
    fun `probe fs-options are parsed into Format step`() {
        val step =
            FastbootArgvParser.parse("--fs-options casefold,projid format userdata")
                .steps.single() as FastbootStep.Format
        assertEquals((1 shl 0) or (1 shl 1), step.fsOptions)
        val error = org.junit.Assert.assertThrows(FastbootExecException::class.java) {
            FastbootArgvParser.parse("--fs-options unknown format userdata")
        }
        assertEquals(FastbootExecCodes.INVALID_ARGUMENT, error.code)
    }

    @Test
    fun `probe flash and boot require AOSP arguments`() {
        val flashError = org.junit.Assert.assertThrows(FastbootExecException::class.java) {
            FastbootArgvParser.parse("flash boot")
        }
        assertEquals(FastbootExecCodes.INVALID_ARGUMENT, flashError.code)
        val bootError = org.junit.Assert.assertThrows(FastbootExecException::class.java) {
            FastbootArgvParser.parse("boot")
        }
        assertEquals(FastbootExecCodes.INVALID_ARGUMENT, bootError.code)
    }

    @Test
    fun `probe android-info syntax error is reported`() {
        val warnings = mutableListOf<String>()
        val parsed = AndroidInfo.parse("not a valid requirement\nrequire product=alpha", warnings::add)
        assertEquals(1, parsed.size)
        assertEquals(1, warnings.size)
        assertTrue(warnings.single().startsWith("android-info.txt syntax error:"))
    }

    @Test
    fun `probe cli supports devices long listing help and verbose`() {
        val longListing = FastbootArgvParser.parse("-v -l devices").steps.single() as FastbootStep.Devices
        assertTrue(longListing.longListing)
        assertTrue(FastbootArgvParser.parse("-h").steps.single() is FastbootStep.Help)
        assertTrue(FastbootArgvParser.parse("help").steps.single() is FastbootStep.Help)
    }

    @Test
    fun `probe update without path keeps AOSP default update zip`() {
        val step = FastbootArgvParser.parse("update").steps.first() as FastbootStep.Update
        org.junit.Assert.assertNull(step.file)
    }

    @Test
    fun `probe set-active follows AOSP immediate then set-active then queued order`() {
        val flashPlan = FastbootArgvParser.parse("--set-active=b flash boot /tmp/boot.img reboot")
        val flashOrder = flashPlan.steps.map { it::class.simpleName }
        assertEquals(listOf("SetActive", "Flash", "Reboot"), flashOrder)

        val erasePlan = FastbootArgvParser.parse("--set-active=b erase userdata")
        assertEquals(
            listOf("Erase", "SetActive"),
            erasePlan.steps.map { it::class.simpleName },
        )

        val flashAllPlan = FastbootArgvParser.parse("--set-active=b flashall /tmp/out")
        assertEquals(
            listOf("FlashAll", "SetActive", "Reboot"),
            flashAllPlan.steps.map { it::class.simpleName },
        )

        val wipePlan = FastbootArgvParser.parse("-w --set-active=b flash boot /tmp/boot.img")
        assertEquals(
            listOf("SetActive", "Format", "Format", "Format", "Flash"),
            wipePlan.steps.map { it::class.simpleName },
        )
    }
}
