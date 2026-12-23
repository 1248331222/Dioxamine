package io.github.rhythmcache.dioxamine.fastboot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files

class VbmetaPatcherTest {
    private fun tempDir(): File = Files.createTempDirectory("vbmeta-test").toFile()

    private fun writeVbmeta(file: File, flags: Int = 0) {
        val bytes = ByteArray(512)
        "AVB0".toByteArray().copyInto(bytes, 0)
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
        buffer.putInt(120, flags)
        file.writeBytes(bytes)
    }

    private fun writeBootWithEmbeddedVbmeta(file: File, flags: Int = 0) {
        val header = ByteArray(2048)
        "ANDROID!".toByteArray().copyInto(header, 0)
        val vbmetaOffset = 2048L
        val vbmetaSize = 512L
        val vbmeta = ByteArray(vbmetaSize.toInt())
        "AVB0".toByteArray().copyInto(vbmeta, 0)
        ByteBuffer.wrap(vbmeta).order(ByteOrder.BIG_ENDIAN).putInt(120, flags)
        val totalSize = vbmetaOffset + vbmetaSize + 64
        val bytes = ByteArray(totalSize.toInt())
        header.copyInto(bytes, 0)
        vbmeta.copyInto(bytes, vbmetaOffset.toInt())
        // AVB footer: magic(4), version_major(4), version_minor(4),
        // original_image_size(8), vbmeta_offset(8), vbmeta_size(8), hash(32)
        val footer = ByteBuffer.wrap(bytes, totalSize.toInt() - 64, 64).order(ByteOrder.BIG_ENDIAN)
        footer.put("AVBf".toByteArray())
        footer.putInt(1)
        footer.putInt(0)
        footer.putLong(totalSize - 64)
        footer.putLong(vbmetaOffset)
        footer.putLong(vbmetaSize)
        file.writeBytes(bytes)
    }

    @Test
    fun `patches vbmeta flags without touching source`() {
        val dir = tempDir()
        val source = File(dir, "vbmeta.img")
        writeVbmeta(source, flags = 0)
        val original = source.readBytes()

        val result = VbmetaPatcher.patch(
            source = source,
            partition = "vbmeta",
            disableVerity = true,
            disableVerification = true,
            tempDir = File(dir, "tmp"),
        )
        val patched = result as VbmetaPatcher.PatchResult.Patched
        assertTrue(patched.temporary)
        assertFalse(patched.embedded)

        val bytes = patched.output.readBytes()
        val flags = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN).getInt(120)
        assertEquals(VbmetaPatcher.FLAG_DISABLE_VERITY or VbmetaPatcher.FLAG_DISABLE_VERIFICATION, flags)
        assertTrue(source.readBytes().contentEquals(original))
        patched.output.delete()
    }

    @Test
    fun `preserves existing vbmeta flag bits`() {
        val dir = tempDir()
        val source = File(dir, "vbmeta.img")
        writeVbmeta(source, flags = 0x00000005)

        val plan =
            VbmetaPatcher.planPatch(
                source = source,
                disableVerity = false,
                disableVerification = true,
            )
        val apply = plan as VbmetaPatcher.PatchPlan.Apply
        val patched = ByteArray(4)
        apply.patches.single().bytes.copyInto(patched)
        assertEquals(0x00000007, ByteBuffer.wrap(patched).order(ByteOrder.BIG_ENDIAN).int)
    }

    @Test
    fun `patches embedded vbmeta in boot image via AVB footer`() {
        val dir = tempDir()
        val source = File(dir, "boot.img")
        writeBootWithEmbeddedVbmeta(source, flags = 0)
        val original = source.readBytes()

        val patchResult = VbmetaPatcher.patch(
            source = source,
            partition = "boot",
            disableVerity = true,
            disableVerification = false,
            tempDir = File(dir, "tmp"),
        )
        assertTrue(
            "expected Patched but got $patchResult",
            patchResult is VbmetaPatcher.PatchResult.Patched,
        )
        val result = patchResult as VbmetaPatcher.PatchResult.Patched
        assertTrue(result.embedded)
        val bytes = result.output.readBytes()
        val offset = 2048
        val flags = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN).getInt(offset + 120)
        assertEquals(VbmetaPatcher.FLAG_DISABLE_VERITY, flags)
        assertTrue(source.readBytes().contentEquals(original))
        result.output.delete()
    }

    @Test
    fun `non avb image is left unchanged with reason`() {
        val dir = tempDir()
        val source = File(dir, "random.img")
        source.writeBytes("not-an-avb-image".toByteArray())
        val result = VbmetaPatcher.patch(
            source = source,
            partition = "vbmeta",
            disableVerity = true,
            disableVerification = true,
            tempDir = File(dir, "tmp"),
        )
        assertTrue(result is VbmetaPatcher.PatchResult.Unchanged)
    }

    @Test
    fun `boot without footer is unchanged`() {
        val dir = tempDir()
        val source = File(dir, "boot.img")
        val bytes = ByteArray(4096)
        "ANDROID!".toByteArray().copyInto(bytes, 0)
        source.writeBytes(bytes)
        val result = VbmetaPatcher.patch(
            source = source,
            partition = "boot",
            disableVerity = true,
            disableVerification = true,
            tempDir = File(dir, "tmp"),
        )
        assertTrue(result is VbmetaPatcher.PatchResult.Unchanged)
    }

    @Test
    fun `planPatch returns only the flag bytes without copying the image`() {
        val dir = tempDir()
        val source = File(dir, "vbmeta.img")
        writeVbmeta(source, flags = 0)
        val plan = VbmetaPatcher.planPatch(source, disableVerity = true, disableVerification = true)
        assertTrue(plan is VbmetaPatcher.PatchPlan.Apply)
        val apply = plan as VbmetaPatcher.PatchPlan.Apply
        assertFalse(apply.embedded)
        assertEquals(1, apply.patches.size)
        assertEquals(120L, apply.patches[0].offset)
        assertTrue(apply.patches[0].bytes.contentEquals(byteArrayOf(0, 0, 0, 3)))
        assertEquals(512, source.length())
    }

    @Test
    fun `verity flags apply to vbmeta partitions and boot fallback only`() {
        assertTrue(VbmetaPatcher.isVbmetaPartition("vbmeta"))
        assertTrue(VbmetaPatcher.isVbmetaPartition("vbmeta_a"))
        assertTrue(VbmetaPatcher.isVbmetaPartition("guest_vbmeta_b"))
        assertFalse(VbmetaPatcher.isVbmetaPartition("vbmeta_system"))
        assertFalse(VbmetaPatcher.isVbmetaPartition("my_vbmeta_backup"))
        assertFalse(VbmetaPatcher.isVbmetaPartition("system"))
        assertTrue(VbmetaPatcher.isBootPartition("boot"))
        assertTrue(VbmetaPatcher.isBootPartition("boot_b"))
        assertFalse(VbmetaPatcher.isBootPartition("init_boot"))
    }

    @Test
    fun `patched source substitutes only the requested bytes`() {
        val original = ByteArray(64) { it.toByte() }
        val base = io.github.rhythmcache.fastboot.sparse.ByteArraySource(original)
        val patch = VbmetaPatcher.Patch(10L, byteArrayOf(9, 8, 7))
        val source = VbmetaPatchedSource(base, listOf(patch))
        val out = ByteArray(64)
        var offset = 0
        while (offset < out.size) {
            val n = source.read(offset.toLong(), out, offset, 5)
            if (n <= 0) break
            offset += n
        }
        val expected = original.copyOf()
        byteArrayOf(9, 8, 7).copyInto(expected, 10)
        assertTrue(out.contentEquals(expected))
    }
}
