package io.github.rhythmcache.dioxamine.plugin

import java.io.File
import java.nio.file.Files
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ZipPackerTest {
    private lateinit var tempDir: File
    private lateinit var sourceDir: File

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("dioxamine-zip-test").toFile()
        sourceDir = File(tempDir, "source").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    @Test
    fun deflatePacksNestedDirectoriesEmptyDirectoriesAndUnicode() {
        val data = ByteArray(64 * 1024) { index -> ((index * 31) % 251).toByte() }
        write("boot.img", data)
        write("images/中文 目录/系统.img", ByteArray(8192) { index -> (index % 17).toByte() })
        write("empty.bin", ByteArray(0))
        assertTrue(File(sourceDir, "empty-dir").mkdirs())
        val destination = File(tempDir, "flash ROM.zip")
        val progress = mutableListOf<ArchiveTaskProgress>()
        val result =
            ZipPacker.pack(
                ZipPackOptions(
                    sourceDir = sourceDir,
                    destFile = destination,
                    compression = "deflate",
                    level = 6,
                ),
                ArchiveTaskReporter("zip-deflate", { progress += it }, throttleMs = 0L),
            )
        assertEquals(destination.absolutePath, result.path)
        assertEquals(destination.length(), result.size)
        assertEquals(6, result.entries)
        assertEquals(data.size + 8192L, result.bytes)
        assertEquals("deflate", result.compression)
        assertEquals(6, result.level)
        assertTrue(result.warnings.isEmpty())
        ZipFile(destination).use { zip ->
            assertEquals(
                setOf("boot.img", "empty.bin", "empty-dir/", "images/", "images/中文 目录/", "images/中文 目录/系统.img"),
                zip.entries().asSequence().map { it.name }.toSet(),
            )
            assertArrayEquals(data, readEntry(zip, "boot.img"))
            assertArrayEquals(ByteArray(0), readEntry(zip, "empty.bin"))
            assertEquals(ZipEntry.DEFLATED, zip.getEntry("boot.img").method)
            assertEquals(ZipEntry.STORED, zip.getEntry("empty-dir/").method)
            assertArrayEquals(ByteArray(8192) { (it % 17).toByte() }, readEntry(zip, "images/中文 目录/系统.img"))
            zip.entries().asSequence().forEach { entry ->
                val crc = CRC32()
                if (!entry.isDirectory) crc.update(readEntry(zip, entry.name))
                assertEquals(crc.value, entry.crc)
            }
        }
        assertFalse(File(tempDir, "flash ROM.zip.part").exists())
        assertTrue(progress.any { it.phase == "checking" && it.entriesTotal == 6 })
        val packing = progress.filter { it.phase == "packing" }
        assertTrue(packing.isNotEmpty())
        assertTrue(packing.all { it.entriesTotal == 6 })
        assertTrue(packing.last().entriesDone == 6)
        assertEquals("done", progress.last().phase)
        assertEquals(6, progress.last().entriesDone)
    }


    @Test
    fun parallelDeflateMatchesSequentialContentAndLeavesNoTempFiles() {
        val files = (0 until 8).map { index ->
            val bytes = ByteArray(256 * 1024 + index * 17) { value ->
                ((value * 31 + index * 13) % 251).toByte()
            }
            write("images/part-$index.img", bytes)
            "images/part-$index.img" to bytes
        }
        write("boot.img", ByteArray(64 * 1024) { (it % 23).toByte() })
        val sequential = File(tempDir, "sequential.zip")
        val parallel = File(tempDir, "parallel.zip")
        ZipPacker.pack(
            ZipPackOptions(sourceDir, sequential, level = 1, threads = 1),
            ArchiveTaskReporter("zip-seq", {}),
        )
        val result =
            ZipPacker.pack(
                ZipPackOptions(sourceDir, parallel, level = 1, threads = 4),
                ArchiveTaskReporter("zip-par", {}),
            )
        assertEquals(4, result.threads)
        assertEquals(ZipFile(sequential).use { it.size() }, ZipFile(parallel).use { it.size() })
        ZipFile(parallel).use { zip ->
            files.forEach { (name, expected) ->
                assertEquals(ZipEntry.DEFLATED, zip.getEntry(name).method)
                assertArrayEquals(expected, readEntry(zip, name))
            }
        }
        assertTrue(tempDir.listFiles().orEmpty().none { it.name.startsWith("zip-entry-") })
    }

    @Test
    fun autoCompressionStoresLikelyIncompressibleFilesAndDeflatesText() {
        val imageBytes = ByteArray(64 * 1024) { index -> ((index * 31) % 251).toByte() }
        val textBytes = "hello creative workshop ".repeat(1000).toByteArray()
        write("system.img", imageBytes)
        write("notes.txt", textBytes)
        listOf(1, 4).forEach { threads ->
            val destination = File(tempDir, "auto-$threads.zip")
            val result =
                ZipPacker.pack(
                    ZipPackOptions(
                        sourceDir = sourceDir,
                        destFile = destination,
                        compression = "auto",
                        level = 1,
                        threads = threads,
                    ),
                    ArchiveTaskReporter("zip-auto-$threads", {}),
                )
            assertEquals("auto", result.compression)
            assertEquals(1, result.storedEntries)
            assertEquals(1, result.deflatedEntries)
            ZipFile(destination).use { zip ->
                assertEquals(ZipEntry.STORED, zip.getEntry("system.img").method)
                assertEquals(ZipEntry.DEFLATED, zip.getEntry("notes.txt").method)
                assertArrayEquals(imageBytes, readEntry(zip, "system.img"))
                assertArrayEquals(textBytes, readEntry(zip, "notes.txt"))
            }
        }
    }

    @Test
    fun threadCountIsValidated() {
        write("boot.img", ByteArray(1024))
        val errors =
            listOf(-1, 5).map { threads ->
                expectThrows<ArchiveOperationException> {
                    ZipPacker.pack(
                        ZipPackOptions(sourceDir, File(tempDir, "thread-$threads.zip"), threads = threads),
                        ArchiveTaskReporter("zip-threads", {}),
                    )
                }.code
            }
        assertEquals(listOf(ArchiveErrorCodes.INVALID_ARGUMENT, ArchiveErrorCodes.INVALID_ARGUMENT), errors)
    }

    @Test
    fun storePacksWithoutChangingEntrySizes() {
        val data = ByteArray(128 * 1024) { index -> ((index * 7) % 251).toByte() }
        write("payload.bin", data)
        val destination = File(tempDir, "stored.zip")
        val result =
            ZipPacker.pack(
                ZipPackOptions(
                    sourceDir = sourceDir,
                    destFile = destination,
                    compression = "store",
                    level = 1,
                ),
                ArchiveTaskReporter("zip-store", {}),
            )
        assertEquals("store", result.compression)
        ZipFile(destination).use { zip ->
            val entry = zip.getEntry("payload.bin")
            assertEquals(ZipEntry.STORED, entry.method)
            assertEquals(data.size.toLong(), entry.size)
            assertEquals(data.size.toLong(), entry.compressedSize)
            assertArrayEquals(data, readEntry(zip, "payload.bin"))
        }
    }

    @Test
    fun entriesSelectFilesAndDirectories() {
        write("boot.img", ByteArray(100) { it.toByte() })
        write("images/vendor.img", ByteArray(200) { it.toByte() })
        write("images/system.img", ByteArray(300) { (it * 2).toByte() })
        write("readme.txt", "hello".toByteArray())
        val destination = File(tempDir, "selected.zip")
        val result =
            ZipPacker.pack(
                ZipPackOptions(
                    sourceDir = sourceDir,
                    destFile = destination,
                    entries = listOf("images/", "boot.img"),
                ),
                ArchiveTaskReporter("zip-selected", {}),
            )
        assertEquals(4, result.entries)
        ZipFile(destination).use { zip ->
            assertEquals(
                setOf("boot.img", "images/", "images/vendor.img", "images/system.img"),
                zip.entries().asSequence().map { it.name }.toSet(),
            )
        }
    }

    @Test
    fun symlinkIsSkippedAndReported() {
        write("boot.img", ByteArray(10))
        val link = File(sourceDir, "link.img")
        runCatching {
            Files.createSymbolicLink(link.toPath(), File(sourceDir, "boot.img").toPath())
        }.onFailure {
            return
        }
        val destination = File(tempDir, "symlink.zip")
        val result =
            ZipPacker.pack(
                ZipPackOptions(sourceDir = sourceDir, destFile = destination),
                ArchiveTaskReporter("zip-symlink", {}),
            )
        assertEquals(1, result.entries)
        assertTrue(result.warnings.any { it.contains("link.img") })
        ZipFile(destination).use { zip ->
            assertNotNull(zip.getEntry("boot.img"))
            assertEquals(null, zip.getEntry("link.img"))
        }
    }

    @Test
    fun rejectsInvalidCompressionLevelPathAndOutputInsideSource() {
        write("boot.img", ByteArray(10))
        val destination = File(tempDir, "bad.zip")
        val reporter = ArchiveTaskReporter("zip-errors", {})
        assertEquals(
            ArchiveErrorCodes.INVALID_ARGUMENT,
            expectThrows<ArchiveOperationException> {
                ZipPacker.pack(ZipPackOptions(sourceDir, destination, compression = "zstd"), reporter)
            }.code,
        )
        assertEquals(
            ArchiveErrorCodes.INVALID_ARGUMENT,
            expectThrows<ArchiveOperationException> {
                ZipPacker.pack(ZipPackOptions(sourceDir, destination, level = 10), reporter)
            }.code,
        )
        assertEquals(
            ArchiveErrorCodes.INVALID_ARGUMENT,
            expectThrows<ArchiveOperationException> {
                ZipPacker.pack(ZipPackOptions(sourceDir, destination, entries = listOf("../escape")), reporter)
            }.code,
        )
        assertEquals(
            ArchiveErrorCodes.INVALID_ARGUMENT,
            expectThrows<ArchiveOperationException> {
                ZipPacker.pack(ZipPackOptions(sourceDir, File(sourceDir, "inside.zip")), reporter)
            }.code,
        )
        assertFalse(destination.exists())
        assertFalse(File(sourceDir, "inside.zip").exists())
        assertEquals(
            ArchiveErrorCodes.OUTPUT_EXISTS,
            expectThrows<ArchiveOperationException> {
                destination.writeBytes(ByteArray(1))
                ZipPacker.pack(ZipPackOptions(sourceDir, destination, overwrite = false), reporter)
            }.code,
        )
    }

    @Test
    fun cancellationLeavesNoFinalArchive() {
        write("boot.img", ByteArray(64 * 1024))
        val destination = File(tempDir, "cancelled.zip")
        val reporter = ArchiveTaskReporter("zip-cancel", {})
        reporter.cancel()
        assertEquals(
            ArchiveErrorCodes.CANCELLED,
            expectThrows<ArchiveOperationException> {
                ZipPacker.pack(ZipPackOptions(sourceDir, destination), reporter)
            }.code,
        )
        assertFalse(destination.exists())
    }

    private fun write(
        relative: String,
        bytes: ByteArray,
    ) {
        val file = File(sourceDir, relative)
        file.parentFile?.mkdirs()
        file.writeBytes(bytes)
    }

    private fun readEntry(
        zip: ZipFile,
        name: String,
    ): ByteArray = zip.getInputStream(zip.getEntry(name)).use { it.readBytes() }

    private inline fun <reified T : Throwable> expectThrows(block: () -> Unit): T {
        try {
            block()
        } catch (e: Throwable) {
            if (e is T) return e
            throw AssertionError("Unexpected exception type: ${e::class.java.name}", e)
        }
        throw AssertionError("Expected ${T::class.java.name} but nothing was thrown")
    }
}
