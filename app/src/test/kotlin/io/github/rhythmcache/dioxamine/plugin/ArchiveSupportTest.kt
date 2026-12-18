package io.github.rhythmcache.dioxamine.plugin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.util.zip.GZIPOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ArchiveSupportTest {
    private fun tempDir(): File = Files.createTempDirectory("archive-test").toFile()

    @Test
    fun `extracts zip and keeps entries inside destination`() {
        val dir = tempDir()
        val archive = File(dir, "rom.zip")
        ZipOutputStream(FileOutputStream(archive)).use { zip ->
            zip.putNextEntry(ZipEntry("images/boot.img"))
            zip.write("BOOTDATA".toByteArray())
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("images/"))
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("../escape.txt"))
            zip.write("nope".toByteArray())
            zip.closeEntry()
        }

        val dest = File(dir, "out")
        val stats = ArchiveSupport.extract(archive, dest)

        assertEquals(ArchiveFormat.ZIP, stats.format)
        assertEquals(2, stats.files)
        assertEquals("BOOTDATA", File(dest, "images/boot.img").readText())
        assertTrue(File(dest, "escape.txt").exists())
        assertFalse(File(dir, "escape.txt").exists())
    }

    @Test
    fun `extracts plain tar`() {
        val dir = tempDir()
        val archive = File(dir, "rom.tar")
        archive.writeBytes(tarBytes(listOf(TarTestEntry("images/", "", '5'), TarTestEntry("images/boot.img", "TARDATA", '0'))))

        assertEquals(ArchiveFormat.TAR, ArchiveSupport.detect(archive))
        val dest = File(dir, "out")
        val stats = ArchiveSupport.extract(archive, dest)

        assertEquals(1, stats.files)
        assertEquals(1, stats.directories)
        assertEquals("TARDATA", File(dest, "images/boot.img").readText())
        assertEquals(1, ArchiveSupport.list(archive).count { !it.isDirectory })
    }

    @Test
    fun `detects and extracts tar gz`() {
        val dir = tempDir()
        val archive = File(dir, "rom.tgz")
        val tar = tarBytes(listOf(TarTestEntry("super.img", "SUPER", '0')))
        GZIPOutputStream(FileOutputStream(archive)).use { it.write(tar) }

        assertEquals(ArchiveFormat.TAR_GZ, ArchiveSupport.detect(archive))
        val dest = File(dir, "out")
        val stats = ArchiveSupport.extract(archive, dest)
        assertEquals(1, stats.files)
        assertEquals("SUPER", File(dest, "super.img").readText())
    }

    @Test
    fun `extracts single gzip file`() {
        val dir = tempDir()
        val archive = File(dir, "logo.img.gz")
        GZIPOutputStream(FileOutputStream(archive)).use { it.write("LOGO".toByteArray()) }

        assertEquals(ArchiveFormat.GZIP, ArchiveSupport.detect(archive))
        val dest = File(dir, "out")
        ArchiveSupport.extract(archive, dest)
        assertEquals("LOGO", File(dest, "logo.img").readText())
    }

    @Test
    fun `inspects flash package partitions`() {
        val dir = tempDir()
        val archive = File(dir, "rom.zip")
        ZipOutputStream(FileOutputStream(archive)).use { zip ->
            listOf("images/boot.img", "images/dtbo.img", "images/super.img", "flash_all.sh").forEach { name ->
                zip.putNextEntry(ZipEntry(name))
                zip.write("x".toByteArray())
                zip.closeEntry()
            }
        }
        val info = FlashPackageInspector.inspect(archive, ArchiveSupport.list(archive))
        assertEquals("xiaomi_fastboot", info.packageType)
        assertEquals(
            listOf("boot", "dtbo", "super"),
            info.images.mapNotNull { it.partition },
        )
    }

    private data class TarTestEntry(
        val name: String,
        val content: String,
        val type: Char,
    )

    private fun tarBytes(entries: List<TarTestEntry>): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        entries.forEach { entry ->
            val data = entry.content.toByteArray()
            val header = ByteArray(512)
            entry.name.toByteArray().copyInto(header, 0, 0, minOf(entry.name.length, 100))
            writeOctal(header, 100, 8, 0b111101101) // 0755
            writeOctal(header, 108, 8, 0)
            writeOctal(header, 116, 8, 0)
            writeOctal(header, 124, 12, data.size.toLong())
            writeOctal(header, 136, 12, 1_700_000_000L)
            header[156] = entry.type.code.toByte()
            "ustar".toByteArray().copyInto(header, 257)
            header[263] = '0'.code.toByte()
            header[264] = '0'.code.toByte()
            for (i in 148..155) header[i] = ' '.code.toByte()
            var sum = 0
            header.forEach { sum += it.toInt() and 0xFF }
            writeOctal(header, 148, 6, sum.toLong())
            header[154] = 0.toByte()
            header[155] = ' '.code.toByte()
            out.write(header)
            out.write(data)
            val padding = (512 - data.size % 512) % 512
            if (padding > 0) out.write(ByteArray(padding))
        }
        out.write(ByteArray(1024))
        return out.toByteArray()
    }

    private fun writeOctal(
        header: ByteArray,
        offset: Int,
        length: Int,
        value: Long,
    ) {
        val digits = java.lang.Long.toOctalString(value).padStart(length - 1, '0')
        digits.forEachIndexed { index, c -> header[offset + index] = c.code.toByte() }
        header[offset + length - 1] = 0
    }
}