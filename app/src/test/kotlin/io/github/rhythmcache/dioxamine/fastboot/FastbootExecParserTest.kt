package io.github.rhythmcache.dioxamine.fastboot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FastbootExecParserTest {
    @Test
    fun `parses plain flash with verity flags and chunk size`() {
        val plan = FastbootArgvParser.parse(
            "fastboot --disable-verity --disable-verification -S 64M flash vbmeta /sdcard/Download/vbmeta.img",
        )
        assertEquals(1, plan.steps.size)
        val step = plan.steps.single() as FastbootStep.Flash
        assertEquals("vbmeta", step.partition)
        assertEquals("/sdcard/Download/vbmeta.img", step.file)
        assertTrue(step.disableVerity)
        assertTrue(step.disableVerification)
        assertEquals(64L * 1024 * 1024, plan.chunkSize)
    }

    @Test
    fun `parses quoted paths and argv array`() {
        val tokens = FastbootArgvParser.tokenize("flash boot \"/sdcard/My Folder/boot.img\"")
        assertEquals(listOf("flash", "boot", "/sdcard/My Folder/boot.img"), tokens)

        val plan = FastbootArgvParser.parse(listOf("flash", "boot", "/tmp/boot.img"))
        val step = plan.steps.single() as FastbootStep.Flash
        assertEquals("boot", step.partition)
        assertEquals("/tmp/boot.img", step.file)
    }

    @Test
    fun `wipe and set-active ordering`() {
        val plan = FastbootArgvParser.parse(
            listOf("-w", "--set-active=b", "flash", "boot", "/tmp/boot.img", "reboot"),
        )
        assertEquals(6, plan.steps.size)
        assertEquals("userdata", (plan.steps[0] as FastbootStep.Erase).partition)
        assertEquals("cache", (plan.steps[1] as FastbootStep.Erase).partition)
        assertEquals("metadata", (plan.steps[2] as FastbootStep.Erase).partition)
        assertEquals("boot", (plan.steps[3] as FastbootStep.Flash).partition)
        assertEquals("b", (plan.steps[4] as FastbootStep.SetActive).slot)
        assertEquals("system", (plan.steps[5] as FastbootStep.Reboot).target)
    }

    @Test
    fun `slot all is expanded at execution time`() {
        val plan = FastbootArgvParser.parse(
            listOf("--slot=all", "flash", "vbmeta", "/tmp/v.img", "erase", "boot"),
        )
        assertEquals("all", plan.slot)
        val expanded = plan.steps.flatMap { FastbootSlotResolver.expandStepFallback(it, plan.slot) }
        val partitions = expanded.map { step ->
            when (step) {
                is FastbootStep.Flash -> step.partition
                is FastbootStep.Erase -> step.partition
                else -> error("unexpected step")
            }
        }
        assertEquals(listOf("vbmeta_a", "vbmeta_b", "boot_a", "boot_b"), partitions)
    }

    @Test
    fun `formats degrade to erase`() {
        val plan = FastbootArgvParser.parse("format:ext4 userdata")
        val step = plan.steps.single() as FastbootStep.Erase
        assertEquals("userdata", step.partition)
        assertTrue(step.format)
        assertTrue(plan.warnings.any { it.contains("degrades to erase") })
    }

    @Test
    fun `unknown option is rejected with unsupported arg code`() {
        val error = assertThrows(FastbootExecException::class.java) {
            FastbootArgvParser.parse("--make-it-fast flash boot /tmp/boot.img")
        }
        assertEquals(FastbootExecCodes.UNSUPPORTED_ARG, error.code)
        assertTrue(error.message!!.contains("--make-it-fast"))
    }

    @Test
    fun `unknown command is rejected`() {
        val error = assertThrows(FastbootExecException::class.java) {
            FastbootArgvParser.parse("frobnicate")
        }
        assertEquals(FastbootExecCodes.UNSUPPORTED_ARG, error.code)
    }

    @Test
    fun `boot-only flags are rejected with explicit message`() {
        val error = assertThrows(FastbootExecException::class.java) {
            FastbootArgvParser.parse("boot -c 'androidboot.selinux=permissive' /tmp/boot.img")
        }
        assertEquals(FastbootExecCodes.UNSUPPORTED_ARG, error.code)
        assertTrue(error.message!!.contains("repacking"))
    }

    @Test
    fun `parse size helpers`() {
        assertEquals(64L * 1024 * 1024, FastbootArgvParser.parseSize("64M"))
        assertEquals(4L * 1024 * 1024 * 1024, FastbootArgvParser.parseSize("4G"))
        assertEquals(512L * 1024, FastbootArgvParser.parseSize("512K"))
        assertEquals(12345L, FastbootArgvParser.parseSize("12345"))
    }

    @Test
    fun `set-active without slot rejected`() {
        val error = assertThrows(FastbootExecException::class.java) {
            FastbootArgvParser.parse("--set-active flash boot /tmp/boot.img")
        }
        assertEquals(FastbootExecCodes.INVALID_ARGUMENT, error.code)
    }

    @Test
    fun `slot=other is kept for device-side resolution`() {
        val plan = FastbootArgvParser.parse("--slot=other flash boot /tmp/boot.img")
        assertEquals("other", plan.slot)
        assertEquals("boot", (plan.steps.single() as FastbootStep.Flash).partition)
        assertTrue(plan.warnings.any { it.contains("current-slot") })
    }

    @Test
    fun `set-active inherits slot=other for execution-time resolution`() {
        val plan = FastbootArgvParser.parse("--slot=other --set-active flash boot /tmp/boot.img")
        assertEquals("other", plan.slot)
        assertTrue(plan.steps.any { it is FastbootStep.SetActive && it.slot == "other" })
    }

    @Test
    fun `generic reboot target is accepted`() {
        val plan = FastbootArgvParser.parse("reboot-edl")
        assertEquals("edl", (plan.steps.single() as FastbootStep.Reboot).target)
    }
}
