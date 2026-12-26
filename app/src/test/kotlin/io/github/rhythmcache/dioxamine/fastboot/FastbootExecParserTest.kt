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
        assertEquals("b", (plan.steps[0] as FastbootStep.SetActive).slot)
        val wipeSteps = plan.steps.slice(1..3).map { it as FastbootStep.Format }
        assertEquals(listOf("userdata", "cache", "metadata"), wipeSteps.map { it.partition })
        assertTrue(wipeSteps.all { it.wipe })
        assertEquals("boot", (plan.steps[4] as FastbootStep.Flash).partition)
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
    fun `format parses filesystem type and size override`() {
        val plan = FastbootArgvParser.parse("format:ext4:0x4000000 userdata")
        val step = plan.steps.single() as FastbootStep.Format
        assertEquals("userdata", step.partition)
        assertEquals("ext4", step.fsType)
        assertEquals("0x4000000", step.sizeOverride)
    }

    @Test
    fun `bare format keeps both overrides null`() {
        val step = FastbootArgvParser.parse("format userdata").steps.single() as FastbootStep.Format
        assertEquals("userdata", step.partition)
        assertNull(step.fsType)
        assertNull(step.sizeOverride)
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
    fun `boot flags after the command are rejected`() {
        val error = assertThrows(FastbootExecException::class.java) {
            FastbootArgvParser.parse("boot -c 'androidboot.selinux=permissive' /tmp/boot.img")
        }
        assertEquals(FastbootExecCodes.UNSUPPORTED_ARG, error.code)
        assertTrue(error.message!!.contains("before the command"))
    }

    @Test
    fun `boot flags are parsed before the command`() {
        val plan =
            FastbootArgvParser.parse(
                "-c 'androidboot.selinux=permissive' --base 0x20000000 boot /tmp/kernel",
            )
        val step = plan.steps.single() as FastbootStep.Boot
        assertEquals("/tmp/kernel", step.file)
        assertEquals("androidboot.selinux=permissive", step.options.cmdline)
        assertEquals(0x20000000L, step.options.base)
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

    @Test
    fun `flash without a filename is rejected like AOSP`() {
        val error = assertThrows(FastbootExecException::class.java) {
            FastbootArgvParser.parse("stage /tmp/boot.img flash boot")
        }
        assertEquals(FastbootExecCodes.INVALID_ARGUMENT, error.code)
    }

    @Test
    fun `boot without a kernel is rejected like AOSP`() {
        val error = assertThrows(FastbootExecException::class.java) {
            FastbootArgvParser.parse("boot")
        }
        assertEquals(FastbootExecCodes.INVALID_ARGUMENT, error.code)
        val withFile = FastbootArgvParser.parse("boot /tmp/boot.img")
        assertEquals("/tmp/boot.img", (withFile.steps.single() as FastbootStep.Boot).file)
    }

    @Test
    fun `fetch requires an output file like AOSP`() {
        val plan = FastbootArgvParser.parse("fetch boot /tmp/out.img")
        val step = plan.steps.single() as FastbootStep.Fetch
        assertEquals("boot", step.partition)
        assertEquals("/tmp/out.img", step.file)
        val error = assertThrows(FastbootExecException::class.java) {
            FastbootArgvParser.parse("fetch boot")
        }
        assertEquals(FastbootExecCodes.INVALID_ARGUMENT, error.code)
    }

    @Test
    fun `flash raw parses kernel ramdisk second and boot options`() {
        val plan =
            FastbootArgvParser.parse(
                "--cmdline 'console=ttyMSM0' flash:raw boot /tmp/kernel /tmp/ramdisk /tmp/second",
            )
        val step = plan.steps.single() as FastbootStep.FlashRaw
        assertEquals("boot", step.partition)
        assertEquals("/tmp/kernel", step.kernel)
        assertEquals("/tmp/ramdisk", step.ramdisk)
        assertEquals("/tmp/second", step.second)
        assertEquals("console=ttyMSM0", step.options.cmdline)
    }

    @Test
    fun `flashall and update attach their flags and implicit reboot`() {
        val flashall =
            FastbootArgvParser.parse("--skip-reboot --skip-secondary flashall /tmp/product_out")
        assertEquals(1, flashall.steps.size)
        val flashallStep = flashall.steps.single() as FastbootStep.FlashAll
        assertEquals("/tmp/product_out", flashallStep.directory)
        assertTrue(flashallStep.options.skipSecondary)
        assertTrue(flashallStep.options.skipReboot)

        val update = FastbootArgvParser.parse("-w update /tmp/update.zip")
        assertEquals(5, update.steps.size)
        val wipeStep = update.steps[0] as FastbootStep.Format
        assertEquals("userdata", wipeStep.partition)
        assertTrue(wipeStep.wipe)
        val updateStep = update.steps[3] as FastbootStep.Update
        assertEquals("/tmp/update.zip", updateStep.file)
        assertTrue(updateStep.options.wipe)
        assertTrue(update.steps[4] is FastbootStep.Reboot)
    }
}
