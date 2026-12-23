package io.github.rhythmcache.dioxamine.plugin

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.security.MessageDigest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SuperImagePackerTest {
    private lateinit var tempDir: File

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("dioxamine-super-test").toFile()
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    @Test
    fun sparseSuperHasValidDefaultLayoutAndSixMetadataCopies() {
        val names =
            listOf(
                "system",
                "vendor",
                "product",
                "odm",
                "system_ext",
                "vendor_dlkm",
                "odm_dlkm",
                "system_dlkm",
                "mi_ext",
                "mi_product",
            )
        val images = names.mapIndexed { index, name -> createImage(name, 8192L, 0x40 + index) }
        val output = File(tempDir, "super.img")
        val reporter = ArchiveTaskReporter("super-layout", {})
        val result =
            SuperImagePacker.pack(
                options(
                    output = output,
                    superSize = 32L * 1024L * 1024L,
                    groupMaxA = 4L * 1024L * 1024L,
                    groupMaxB = 4L * 1024L * 1024L,
                    sparse = true,
                    images = images,
                ),
                reporter,
            )
        assertTrue(output.isFile)
        assertEquals(32L * 1024L * 1024L, result.rawSize)
        assertEquals(32L * 1024L * 1024L, result.totalBlocks * 4096L)
        assertEquals(names.map { "${it}_a" }, result.partitions.map { it.name })
        assertEquals(names.map { it to 8192L }, result.partitions.map { it.name.removeSuffix("_a") to it.bytes })
        assertTrue(images.all { it.file.isFile })

        val raw = decodeSparse(output)
        assertEquals(32L * 1024L * 1024L, raw.size.toLong())
        val geometry1 = raw.copyOfRange(4096, 4096 + 52)
        val geometry2 = raw.copyOfRange(8192, 8192 + 52)
        assertArrayEquals(geometry1, geometry2)
        assertEquals(0x616C4467L, geometry1.u32(0))
        assertEquals(52L, geometry1.u32(4))
        assertEquals(65536L, geometry1.u32(40))
        assertEquals(3L, geometry1.u32(44))
        assertEquals(4096L, geometry1.u32(48))
        assertArrayEquals(geometry1.copyOfRange(8, 40), sha256(geometry1.copyOf().also { it.fill(0, 8, 40) }))

        val metadata = raw.copyOfRange(12288, 12288 + 65536)
        val header = metadata.copyOfRange(0, 256)
        assertEquals(0x414C5030, header.u32(0))
        assertEquals(10, header.u16(4))
        assertEquals(2, header.u16(6))
        assertEquals(256L, header.u32(8))
        assertEquals(1488L, header.u32(44))
        assertEquals(1L, header.u32(128))
        assertArrayEquals(header.copyOfRange(12, 44), sha256(header.copyOf().also { it.fill(0, 12, 44) }))
        val tables = metadata.copyOfRange(256, 256 + 1488)
        assertArrayEquals(header.copyOfRange(48, 80), sha256(tables))

        val descriptors =
            (0 until 4).map {
                val base = 80 + it * 12
                Triple(header.u32(base), header.u32(base + 4), header.u32(base + 8))
            }
        assertEquals(
            listOf(
                Triple(0L, 20L, 52L),
                Triple(1040L, 10L, 24L),
                Triple(1280L, 3L, 48L),
                Triple(1424L, 1L, 64L),
            ),
            descriptors,
        )

        val firstPartition = tables.copyOfRange(0, 52)
        assertEquals("system_a", firstPartition.name36())
        assertEquals(1L, firstPartition.u32(36))
        assertEquals(0L, firstPartition.u32(40))
        assertEquals(1L, firstPartition.u32(44))
        assertEquals(1L, firstPartition.u32(48))
        val secondPartition = tables.copyOfRange(52, 104)
        assertEquals("system_b", secondPartition.name36())
        assertEquals(1L, secondPartition.u32(40))
        assertEquals(0L, secondPartition.u32(44))
        assertEquals(2L, secondPartition.u32(48))
        val firstExtent = tables.copyOfRange(1040, 1064)
        assertEquals(16L, firstExtent.u64(0))
        assertEquals(0L, firstExtent.u32(8))
        assertEquals(2048L, firstExtent.u64(12))
        assertEquals(0L, firstExtent.u32(20))
        val lastExtent = tables.copyOfRange(1040 + 9 * 24, 1040 + 10 * 24)
        assertEquals(2048L + 9L * 2048L, lastExtent.u64(12))

        assertEquals("default", tables.copyOfRange(1280, 1316).name36())
        assertEquals("main_a", tables.copyOfRange(1280 + 48, 1280 + 84).name36())
        assertEquals(4L * 1024L * 1024L, tables.copyOfRange(1280 + 48 + 40, 1280 + 48 + 48).u64(0))
        assertEquals("main_b", tables.copyOfRange(1280 + 96, 1280 + 132).name36())
        val blockDevice = tables.copyOfRange(1424, 1488)
        assertEquals(2048L, blockDevice.u64(0))
        assertEquals(1024L * 1024L, blockDevice.u32(8))
        assertEquals(0L, blockDevice.u32(12))
        assertEquals(32L * 1024L * 1024L, blockDevice.u64(16))
        assertEquals("super", blockDevice.copyOfRange(24, 60).name36())
        assertEquals(0L, blockDevice.u32(60))

        val metadataOffsets =
            (0 until 3).flatMap { slot ->
                listOf(
                    12288L + slot * 65536L,
                    208896L + slot * 65536L,
                )
            }
        metadataOffsets.forEach { offset ->
            assertArrayEquals(metadata, raw.copyOfRange(offset.toInt(), offset.toInt() + 65536))
        }
        assertEquals(result.sha256, sha256File(output))
    }

    @Test
    fun nonBlockAlignedImageIsPaddedInSparseOutput() {
        val image = createImage("boot", 8704L, 0x70)
        val output = File(tempDir, "super-sparse.img")
        val result =
            SuperImagePacker.pack(
                options(
                    output = output,
                    superSize = 4L * 1024L * 1024L,
                    groupMaxA = 2L * 1024L * 1024L,
                    groupMaxB = 2L * 1024L * 1024L,
                    sparse = true,
                    images = listOf(image),
                ),
                ArchiveTaskReporter("super-padding", {}),
            )
        assertEquals(8704L, result.partitions.single().bytes)
        val raw = decodeSparse(output)
        val dataStart = 1024 * 1024
        val source = image.file.readBytes()
        assertArrayEquals(source, raw.copyOfRange(dataStart, dataStart + source.size))
        assertTrue(raw.copyOfRange(dataStart + source.size, dataStart + 3 * 4096).all { it == 0.toByte() })
    }

    @Test
    fun sparseVerificationReadsLargeImageAcrossBufferBoundaries() {
        val size = 1024L * 1024L + 512L
        val image = createImage("system", size, 0x73)
        val output = File(tempDir, "super-large.img")
        val result =
            SuperImagePacker.pack(
                options(
                    output = output,
                    superSize = 4L * 1024L * 1024L,
                    groupMaxA = 2L * 1024L * 1024L,
                    groupMaxB = 2L * 1024L * 1024L,
                    sparse = true,
                    images = listOf(image),
                ),
                ArchiveTaskReporter("super-large", {}),
            )
        assertEquals(size, result.partitions.single().bytes)
        val raw = decodeSparse(output)
        val start = result.partitions.single().startSector * 512L
        val source = image.file.readBytes()
        assertArrayEquals(source, raw.copyOfRange(start.toInt(), start.toInt() + source.size))
    }

    @Test
    fun rawSuperAndMissingAvbFooterWarning() {
        val image = createImage("boot", 8192L, 0x71, withAvbFooter = false)
        val output = File(tempDir, "super-raw.img")
        val result =
            SuperImagePacker.pack(
                options(
                    output = output,
                    superSize = 4L * 1024L * 1024L,
                    groupMaxA = 2L * 1024L * 1024L,
                    groupMaxB = 2L * 1024L * 1024L,
                    sparse = false,
                    images = listOf(image),
                ),
                ArchiveTaskReporter("super-raw", {}),
            )
        assertEquals(4L * 1024L * 1024L, output.length())
        assertEquals(4L * 1024L * 1024L, result.size)
        assertFalse(result.sparse)
        assertEquals(0L, result.chunks)
        assertEquals(sha256File(output), result.sha256)
        assertTrue(result.warnings.any { it.contains("boot") && it.contains("AVBf") })
        assertTrue(image.file.isFile)
    }

    @Test
    fun existingOutputAndGroupLimitAreRejected() {
        val image = createImage("boot", 8192L, 0x72)
        val output = File(tempDir, "super-exists.img").apply { writeBytes(ByteArray(1)) }
        val existsError =
            expectThrows<ArchiveOperationException> {
                SuperImagePacker.pack(
                    options(
                        output = output,
                        superSize = 4L * 1024L * 1024L,
                        groupMaxA = 2L * 1024L * 1024L,
                        groupMaxB = 2L * 1024L * 1024L,
                        sparse = true,
                        overwrite = false,
                        images = listOf(image),
                    ),
                    ArchiveTaskReporter("super-exists", {}),
                )
            }
        assertEquals(ArchiveErrorCodes.OUTPUT_EXISTS, existsError.code)
        val groupError =
            expectThrows<ArchiveOperationException> {
                SuperImagePacker.pack(
                    options(
                        output = File(tempDir, "super-group.img"),
                        superSize = 4L * 1024L * 1024L,
                        groupMaxA = 4096L,
                        groupMaxB = 2L * 1024L * 1024L,
                        sparse = true,
                        images = listOf(image),
                    ),
                    ArchiveTaskReporter("super-group", {}),
                )
            }
        assertEquals(ArchiveErrorCodes.INVALID_SUPER, groupError.code)
    }

    @Test
    fun cancellationLeavesNoOutput() {
        val image = createImage("boot", 8192L, 0x73)
        val output = File(tempDir, "super-cancelled.img")
        val reporter = ArchiveTaskReporter("super-cancel", {})
        reporter.cancel()
        val error =
            expectThrows<ArchiveOperationException> {
                SuperImagePacker.pack(
                    options(
                        output = output,
                        superSize = 4L * 1024L * 1024L,
                        groupMaxA = 2L * 1024L * 1024L,
                        groupMaxB = 2L * 1024L * 1024L,
                        sparse = true,
                        images = listOf(image),
                    ),
                    reporter,
                )
            }
        assertEquals(ArchiveErrorCodes.CANCELLED, error.code)
        assertFalse(output.exists())
    }

    private fun options(
        output: File,
        superSize: Long,
        groupMaxA: Long,
        groupMaxB: Long,
        sparse: Boolean,
        images: List<SuperPackImage>,
        overwrite: Boolean = true,
    ): SuperPackOptions =
        SuperPackOptions(
            outputPath = output,
            superSize = superSize,
            slot = "a",
            groupMaxA = groupMaxA,
            groupMaxB = groupMaxB,
            metadataMaxSize = 65536,
            metadataSlotCount = 3,
            logicalBlockSize = 4096,
            headerVersion = "10.2",
            virtualAb = true,
            sparse = sparse,
            verify = true,
            overwrite = overwrite,
            images = images,
        )

    private fun createImage(
        name: String,
        size: Long,
        seed: Int,
        withAvbFooter: Boolean = true,
    ): SuperPackImage {
        val file = File(tempDir, "$name.img")
        RandomAccessFile(file, "rw").use { output ->
            output.setLength(size)
            output.seek(0L)
            val block = ByteArray(4096) { index -> ((index * 17) + seed).toByte() }
            var remaining = size
            while (remaining > 0L) {
                val length = minOf(remaining, block.size.toLong()).toInt()
                output.write(block, 0, length)
                remaining -= length
            }
            if (withAvbFooter) {
                output.seek(size - 64L)
                output.write("AVBf".toByteArray(Charsets.US_ASCII))
            }
        }
        return SuperPackImage(name, file)
    }

    private fun decodeSparse(file: File): ByteArray {
        val bytes = file.readBytes()
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0xED26FF3A.toInt(), buffer.getInt(0))
        assertEquals(1, buffer.getShort(4).toInt())
        assertEquals(0, buffer.getShort(6).toInt())
        assertEquals(28, buffer.getShort(8).toInt())
        assertEquals(12, buffer.getShort(10).toInt())
        assertEquals(4096, buffer.getInt(12))
        val totalBlocks = buffer.getInt(16).toLong() and 0xFFFFFFFFL
        val totalChunks = buffer.getInt(20).toLong() and 0xFFFFFFFFL
        val output = ByteArray((totalBlocks * 4096L).toInt())
        var position = 28L
        var outputBlock = 0L
        var chunkIndex = 0L
        while (chunkIndex < totalChunks) {
            val type = buffer.getShort(position.toInt()).toInt() and 0xFFFF
            val blocks = buffer.getInt(position.toInt() + 4).toLong() and 0xFFFFFFFFL
            val totalSize = buffer.getInt(position.toInt() + 8).toLong() and 0xFFFFFFFFL
            val dataOffset = (position + 12L).toInt()
            if (type == 0xCAC1) {
                val length = (blocks * 4096L).toInt()
                System.arraycopy(bytes, dataOffset, output, (outputBlock * 4096L).toInt(), length)
            } else {
                assertEquals(0xCAC3, type)
            }
            outputBlock += blocks
            position += totalSize
            chunkIndex++
        }
        assertEquals(bytes.size.toLong(), position)
        assertEquals(totalBlocks, outputBlock)
        return output
    }

    private fun ByteArray.u16(offset: Int): Int = (this[offset].toInt() and 0xFF) or ((this[offset + 1].toInt() and 0xFF) shl 8)

    private fun ByteArray.u32(offset: Int): Long {
        var value = 0L
        for (i in 0 until 4) {
            value = value or ((this[offset + i].toLong() and 0xFFL) shl (8 * i))
        }
        return value
    }

    private fun ByteArray.u64(offset: Int): Long {
        var value = 0L
        for (i in 0 until 8) {
            value = value or ((this[offset + i].toLong() and 0xFFL) shl (8 * i))
        }
        return value
    }

    private fun ByteArray.name36(): String = copyOfRange(0, 36).takeWhile { it != 0.toByte() }.toByteArray().toString(Charsets.US_ASCII)

    private fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)

    private fun sha256File(file: File): String =
        sha256(file.readBytes()).joinToString("") { "%02x".format(it.toInt() and 0xFF) }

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
