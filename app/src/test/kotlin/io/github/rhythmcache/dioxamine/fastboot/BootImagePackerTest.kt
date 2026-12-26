package io.github.rhythmcache.dioxamine.fastboot

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class BootImagePackerTest {
    private fun leInt(
        bytes: ByteArray,
        offset: Int,
    ): Int = ByteBuffer.wrap(bytes, offset, 4).order(ByteOrder.LITTLE_ENDIAN).int

    @Test
    fun `legacy v0 header matches AOSP bootimg_utils layout`() {
        val kernel = byteArrayOf(1, 2, 3, 4, 5)
        val ramdisk = byteArrayOf(9, 8, 7)
        val out = BootImagePacker.build(BootImageOptions(), kernel, ramdisk)

        // header is one 2048-byte page; kernel and ramdisk follow page-aligned.
        assertEquals(2048 * 3, out.size)
        assertEquals("ANDROID!", String(out, 0, 8, Charsets.US_ASCII))
        assertEquals(kernel.size, leInt(out, 8))
        assertEquals(0x10008000, leInt(out, 12))
        assertEquals(ramdisk.size, leInt(out, 16))
        assertEquals(0x11000000, leInt(out, 20))
        assertEquals(0, leInt(out, 24))
        assertEquals(0x10F00000, leInt(out, 28)) // second_addr is still base+offset
        assertEquals(0x10000100, leInt(out, 32))
        assertEquals(2048, leInt(out, 36))
        assertEquals(0, leInt(out, 40))
        // id[] is zero: fastboot's bootimg_utils copies a zeroed header.
        assertArrayEquals(ByteArray(32), out.copyOfRange(576, 608))
        assertArrayEquals(kernel, out.copyOfRange(2048, 2048 + kernel.size))
        assertArrayEquals(ramdisk, out.copyOfRange(4096, 4096 + ramdisk.size))
    }

    @Test
    fun `v2 writes dtb size and address`() {
        val options = BootImageOptions(headerVersion = 2, pageSize = 2048)
        val kernel = ByteArray(10) { 1 }
        val ramdisk = ByteArray(4) { 2 }
        val second = ByteArray(3) { 3 }
        val dtb = ByteArray(6) { 4 }
        val out = BootImagePacker.build(options, kernel, ramdisk, second, dtb)
        assertEquals(2, leInt(out, 40))
        assertEquals(1660, leInt(out, 1644))
        assertEquals(dtb.size, leInt(out, 1648))
        // dtb_addr is a 64-bit field at 1652, base 0x10000000 + 0x01100000.
        val dtbAddr = ByteBuffer.wrap(out, 1652, 8).order(ByteOrder.LITTLE_ENDIAN).long
        assertEquals(0x11100000L, dtbAddr)
    }

    @Test
    fun `v3 uses 4096 page and cmdline at offset 44`() {
        val options = BootImageOptions(headerVersion = 3, cmdline = "console=ttyMSM0")
        val kernel = ByteArray(10) { 1 }
        val ramdisk = ByteArray(5) { 2 }
        val out = BootImagePacker.build(options, kernel, ramdisk)
        assertEquals(4096 * 3, out.size)
        assertEquals(1580, leInt(out, 20))
        assertEquals(3, leInt(out, 40))
        val cmdline = out.copyOfRange(44, 44 + 16).toString(Charsets.US_ASCII).trimEnd('\u0000')
        assertEquals("console=ttyMSM0", cmdline)
        assertArrayEquals(kernel, out.copyOfRange(4096, 4096 + kernel.size))
    }

    @Test
    fun `patch cmdline handles legacy and v3`() {
        val legacy =
            BootImagePacker.build(
                BootImageOptions(headerVersion = 0),
                ByteArray(16) { 1 },
                ByteArray(8) { 2 },
            )
        val patched = BootImagePacker.patchCmdline(legacy, "androidboot.selinux=permissive")
        val cmd = patched.copyOfRange(64, 64 + 40).toString(Charsets.US_ASCII).trimEnd('\u0000')
        assertEquals("androidboot.selinux=permissive", cmd)

        val v3 =
            BootImagePacker.build(
                BootImageOptions(headerVersion = 3),
                ByteArray(16) { 1 },
                ByteArray(8) { 2 },
            )
        val patchedV3 = BootImagePacker.patchCmdline(v3, "console=ttyS0")
        val cmdV3 = patchedV3.copyOfRange(44, 44 + "console=ttyS0".length).toString(Charsets.US_ASCII)
        assertEquals("console=ttyS0", cmdV3)
    }

    @Test
    fun `v3 rejects second and dtb`() {
        val error = org.junit.Assert.assertThrows(FastbootExecException::class.java) {
            BootImagePacker.build(
                BootImageOptions(headerVersion = 3),
                ByteArray(4),
                ByteArray(4),
                second = ByteArray(4),
            )
        }
        assertEquals(FastbootExecCodes.INVALID_ARGUMENT, error.code)
        assertTrue(error.message!!.contains("not supported"))
    }

    @Test
    fun `parse os version and patch level`() {
        assertEquals((12 shl 14) or (1 shl 7) or 2, BootImagePacker.parseOsVersion("12.1.2"))
        assertEquals((13 shl 14), BootImagePacker.parseOsVersion("13"))
        assertEquals((26 shl 4) or 12, BootImagePacker.parseOsPatchLevel("2026-12-05"))
    }

    @Test
    fun `v1 header size matches AOSP bootimg_utils`() {
        val out =
            BootImagePacker.build(
                BootImageOptions(headerVersion = 1, pageSize = 4096),
                ByteArray(16) { 1 },
                ByteArray(8) { 2 },
            )
        assertEquals(1, leInt(out, 40))
        assertEquals(1648, leInt(out, 1644))
        assertEquals(4096 * 3, out.size)
        assertArrayEquals(ByteArray(32), out.copyOfRange(576, 608))
    }

    @Test
    fun `v4 header uses 1584 byte header and zero signature size`() {
        val out =
            BootImagePacker.build(
                BootImageOptions(headerVersion = 4, cmdline = "console=ttyS0"),
                ByteArray(16) { 1 },
                ByteArray(8) { 2 },
            )
        assertEquals(4096 * 3, out.size)
        assertEquals(1584, leInt(out, 20))
        assertEquals(4, leInt(out, 40))
        assertEquals(0, leInt(out, 1580))
        val cmd = out.copyOfRange(44, 44 + "console=ttyS0".length).toString(Charsets.US_ASCII)
        assertEquals("console=ttyS0", cmd)
    }
}
