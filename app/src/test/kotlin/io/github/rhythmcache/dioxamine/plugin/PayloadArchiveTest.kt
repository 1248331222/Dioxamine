package io.github.rhythmcache.dioxamine.plugin

import com.github.luben.zstd.ZstdOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.tukaani.xz.LZMA2Options
import org.tukaani.xz.XZOutputStream

class PayloadArchiveTest {
    private val blockSize = 4096
    private lateinit var tempDir: File

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("dioxamine-payload-test").toFile()
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    @Test
    fun inspectAndExtractFullPayload() {
        val built = buildPayload()
        val payload = File(tempDir, "payload.bin").apply { writeBytes(built.bytes) }
        val inspection = PayloadArchive.inspect(payload)
        assertTrue(inspection.manifest.isFull)
        assertEquals(2, inspection.version)
        assertEquals(blockSize, inspection.manifest.blockSize)
        assertEquals(built.images.keys, inspection.manifest.partitions.map { it.name }.toSet())
        assertEquals("none", inspection.manifest.partitions.first { it.name == "raw" }.compression.single())
        assertEquals("bzip2", inspection.manifest.partitions.first { it.name == "bz" }.compression.single())
        assertEquals("xz", inspection.manifest.partitions.first { it.name == "xz" }.compression.single())
        assertEquals("zstd", inspection.manifest.partitions.first { it.name == "zstd" }.compression.single())
        assertEquals(listOf("none", "xz"), inspection.manifest.partitions.first { it.name == "mix" }.compression)
        assertEquals(4, inspection.manifest.partitions.first { it.name == "mix" }.operations.size)
        assertEquals(inspection.manifest.partitions.sumOf { it.sha256?.length ?: 0 }, 64 * inspection.manifest.partitions.size)

        val dest = File(tempDir, "out")
        val reporter = ArchiveTaskReporter("inspect-extract", {})
        val result = PayloadArchive.extract(payload, dest, PayloadExtractOptions(overwrite = true, verify = true), reporter)
        assertEquals(built.images.size, result.files)
        assertEquals(built.images.values.sumOf { it.size.toLong() }, result.bytes)
        built.images.forEach { (name, expected) ->
            val actual = File(dest, "$name.img").readBytes()
            assertTrue("image mismatch: $name", actual.contentEquals(expected))
        }
        val expectedTotal = built.images.values.sumOf { it.size.toLong() }
        assertEquals(expectedTotal, result.bytes)
    }

    @Test
    fun extractSelectedPartitionsAndSkipExisting() {
        val built = buildPayload()
        val payload = File(tempDir, "payload.bin").apply { writeBytes(built.bytes) }
        val dest = File(tempDir, "out")
        val reporter = ArchiveTaskReporter("selected", {})
        val selected = listOf("zstd", "mix")
        val first =
            PayloadArchive.extract(
                payload,
                dest,
                PayloadExtractOptions(partitions = selected, overwrite = true, verify = true),
                reporter,
            )
        assertEquals(selected.toSet(), first.partitions.map { it.name }.toSet())
        val second =
            PayloadArchive.extract(
                payload,
                dest,
                PayloadExtractOptions(partitions = selected, overwrite = false, verify = true),
                reporter,
            )
        assertEquals(selected.toSet(), second.skipped.toSet())
        assertTrue(second.partitions.isEmpty())
        assertEquals(0, second.files)
        selected.forEach { name ->
            assertTrue(File(dest, "$name.img").readBytes().contentEquals(built.images.getValue(name)))
        }
    }

    @Test
    fun inspectAndExtractFromOtaZip() {
        val built = buildPayload()
        val zip = File(tempDir, "ota.zip")
        writeStoredZip(zip, "payload.bin", built.bytes)
        val inspection = PayloadArchive.inspect(zip)
        assertTrue(inspection.payloadPath.endsWith("!/payload.bin"))
        assertTrue(inspection.manifest.isFull)
        val dest = File(tempDir, "zip-out")
        val reporter = ArchiveTaskReporter("zip", {})
        val result =
            PayloadArchive.extract(
                zip,
                dest,
                PayloadExtractOptions(partitions = listOf("zstd", "multi"), overwrite = true, verify = true),
                reporter,
            )
        assertEquals(2, result.files)
        assertTrue(File(dest, "zstd.img").readBytes().contentEquals(built.images.getValue("zstd")))
        assertTrue(File(dest, "multi.img").readBytes().contentEquals(built.images.getValue("multi")))
    }


    @Test
    fun parallelExtractionMatchesSequentialForDirectAndStoredZipPayloads() {
        val built = buildPayload()
        val payload = File(tempDir, "payload.bin").apply { writeBytes(built.bytes) }
        val zip = File(tempDir, "parallel-ota.zip")
        writeStoredZip(zip, "payload.bin", built.bytes)
        listOf(payload to "direct", zip to "zip").forEach { (source, label) ->
            val sequentialDest = File(tempDir, "$label-sequential")
            val parallelDest = File(tempDir, "$label-parallel")
            val sequential =
                PayloadArchive.extract(
                    source,
                    sequentialDest,
                    PayloadExtractOptions(overwrite = true, verify = true, threads = 1),
                    ArchiveTaskReporter("$label-seq", {}),
                )
            val parallel =
                PayloadArchive.extract(
                    source,
                    parallelDest,
                    PayloadExtractOptions(overwrite = true, verify = true, threads = 4),
                    ArchiveTaskReporter("$label-par", {}),
                )
            assertEquals(1, sequential.threads)
            assertEquals(4, parallel.threads)
            assertEquals(sequential.partitions.map { it.name }.toSet(), parallel.partitions.map { it.name }.toSet())
            built.images.forEach { (name, expected) ->
                assertTrue(File(parallelDest, "$name.img").readBytes().contentEquals(expected))
            }
        }
    }

    @Test
    fun singlePartitionRunsOperationsInParallel() {
        val built = buildLargePartitionPayload()
        val payload = File(tempDir, "large-payload.bin").apply { writeBytes(built.bytes) }
        val dest = File(tempDir, "large-parallel-out")
        val result =
            PayloadArchive.extract(
                payload,
                dest,
                PayloadExtractOptions(
                    partitions = listOf("large"),
                    overwrite = true,
                    verify = true,
                    threads = 4,
                ),
                ArchiveTaskReporter("large-parallel", {}),
            )
        assertEquals(4, result.threads)
        assertEquals(1, result.files)
        assertTrue(File(dest, "large.img").readBytes().contentEquals(built.images.getValue("large")))
    }

    @Test
    fun singleOperationPartitionStillReportsOneThread() {
        val built = buildPayload()
        val payload = File(tempDir, "single-op.bin").apply { writeBytes(built.bytes) }
        val dest = File(tempDir, "single-op-out")
        val result =
            PayloadArchive.extract(
                payload,
                dest,
                PayloadExtractOptions(
                    partitions = listOf("zstd"),
                    overwrite = true,
                    verify = true,
                    threads = 4,
                ),
                ArchiveTaskReporter("single-op", {}),
            )
        assertEquals(1, result.threads)
        assertTrue(File(dest, "zstd.img").readBytes().contentEquals(built.images.getValue("zstd")))
    }

    @Test
    fun parallelOperationFailureLeavesNoFinalFile() {
        val built = buildLargePartitionPayload(badDataHashFor = "large")
        val payload = File(tempDir, "large-bad-data.bin").apply { writeBytes(built.bytes) }
        val dest = File(tempDir, "large-bad-data-out")
        val error =
            expectThrows<ArchiveOperationException> {
                PayloadArchive.extract(
                    payload,
                    dest,
                    PayloadExtractOptions(
                        partitions = listOf("large"),
                        overwrite = true,
                        verify = true,
                        threads = 4,
                    ),
                    ArchiveTaskReporter("large-bad-data", {}),
                )
            }
        assertEquals(ArchiveErrorCodes.HASH_MISMATCH, error.code)
        assertFalse(File(dest, "large.img").exists())
    }

    @Test
    fun compressedZipEntryIsDecompressedForParallelExtractionAndTempCleaned() {
        val built = buildPayload()
        val zip = File(tempDir, "deflated-ota.zip")
        writeDeflatedZip(zip, "payload.bin", built.bytes)
        val inspection = PayloadArchive.inspect(zip)
        assertEquals("deflated", inspection.payloadCompression)
        assertFalse(inspection.payloadStored)
        val tempPayloadDir = File(tempDir, "payload-tmp")
        val dest = File(tempDir, "deflated-out")
        val result =
            PayloadArchive.extract(
                zip,
                dest,
                PayloadExtractOptions(partitions = listOf("raw", "mix"), overwrite = true, verify = true, threads = 4),
                ArchiveTaskReporter("deflated", {}),
                tempDir = tempPayloadDir,
            )
        assertEquals(4, result.threads)
        assertTrue(File(dest, "raw.img").readBytes().contentEquals(built.images.getValue("raw")))
        assertTrue(File(dest, "mix.img").readBytes().contentEquals(built.images.getValue("mix")))
        assertTrue(tempPayloadDir.listFiles().orEmpty().none { it.name.startsWith("payload-") })
    }

    @Test
    fun payloadInspectReportsStoredCompressionForDirectAndStoredZip() {
        val built = buildPayload()
        val payload = File(tempDir, "plain.bin").apply { writeBytes(built.bytes) }
        val storedZip = File(tempDir, "stored.zip")
        writeStoredZip(storedZip, "payload.bin", built.bytes)
        listOf(payload, storedZip).forEach { source ->
            val inspection = PayloadArchive.inspect(source)
            assertEquals("stored", inspection.payloadCompression)
            assertTrue(inspection.payloadStored)
        }
    }

    @Test
    fun payloadToSuperMatchesExtractThenSuperPackAndLeavesNoLogicalImages() {
        val built = buildPayload()
        val payload = File(tempDir, "p2s.bin").apply { writeBytes(built.bytes) }
        val logical = listOf("raw", "bz", "xz")
        val physical = listOf("zstd", "mix")
        val superSize = 8L * 1024 * 1024
        listOf(true, false).forEach { sparse ->
            val label = if (sparse) "sparse" else "raw"
            val oldOut = File(tempDir, "old-out-$label")
            PayloadArchive.extract(
                payload,
                oldOut,
                PayloadExtractOptions(partitions = logical + physical, overwrite = true, verify = true, threads = 4),
                ArchiveTaskReporter("old-extract-$label", {}),
            )
            val oldSuper = File(tempDir, "old-super-$label.img")
            SuperImagePacker.pack(
                SuperPackOptions(
                    outputPath = oldSuper,
                    superSize = superSize,
                    slot = "a",
                    groupMaxA = 8L * 1024 * 1024,
                    groupMaxB = 8L * 1024 * 1024,
                    metadataMaxSize = 65536,
                    metadataSlotCount = 3,
                    logicalBlockSize = 4096,
                    headerVersion = "10.2",
                    virtualAb = true,
                    sparse = sparse,
                    verify = true,
                    overwrite = true,
                    images = logical.map { SuperPackImage(it, File(oldOut, "$it.img")) },
                ),
                ArchiveTaskReporter("old-super-$label", {}),
            )
            val newOut = File(tempDir, "new-out-$label")
            val newSuper = File(tempDir, "new-super-$label.img")
            val result =
                PayloadArchive.payloadToSuper(
                    payload,
                    PayloadToSuperOptions(
                        outputPath = newSuper,
                        superSize = superSize,
                        groupMaxA = 8L * 1024 * 1024,
                        groupMaxB = 8L * 1024 * 1024,
                        destDir = newOut,
                        logicalPartitions = logical,
                        physicalPartitions = physical,
                        sparse = sparse,
                        verify = true,
                        threads = 4,
                    ),
                    ArchiveTaskReporter("new-$label", {}),
                )
            assertTrue("$label super mismatch", oldSuper.readBytes().contentEquals(newSuper.readBytes()))
            physical.forEach { name ->
                assertTrue(File(newOut, "$name.img").readBytes().contentEquals(built.images.getValue(name)))
            }
            logical.forEach { name -> assertFalse("$label logical image should not exist: $name", File(newOut, "$name.img").exists()) }
            assertEquals(logical.toSet(), result.partitions.map { it.name }.toSet())
            assertEquals(physical.toSet(), result.physical.map { it.name }.toSet())
            assertEquals(4, result.threads)
            assertEquals(sparse, result.sparse)
            val expectedSuperSha =
                MessageDigest.getInstance("SHA-256").digest(newSuper.readBytes())
                    .joinToString("") { "%02x".format(it.toInt() and 0xFF) }
            assertEquals(expectedSuperSha, result.sha256)
            assertTrue(newOut.listFiles().orEmpty().none { it.name.endsWith(".part") })
            assertTrue(tempDir.listFiles().orEmpty().none { it.name.startsWith("super-new-super") && it.name.endsWith(".part") })
        }
    }

    @Test
    fun payloadToSuperMatchesForDeflatedZipAndCleansTempPayload() {
        val built = buildPayload()
        val plain = File(tempDir, "p2s-plain.bin").apply { writeBytes(built.bytes) }
        val zip = File(tempDir, "p2s-deflated.zip")
        writeDeflatedZip(zip, "payload.bin", built.bytes)
        val superSize = 4L * 1024 * 1024
        val options =
            listOf("raw", "zstd").let { logical ->
                PayloadToSuperOptions(
                    outputPath = File(tempDir, "unused.img"),
                    superSize = superSize,
                    groupMaxA = 4L * 1024 * 1024,
                    groupMaxB = 4L * 1024 * 1024,
                    logicalPartitions = logical,
                    physicalPartitions = emptyList(),
                    verify = true,
                    threads = 4,
                )
            }
        val plainSuper = File(tempDir, "plain-super.img")
        val zipSuper = File(tempDir, "zip-super.img")
        val payloadTempDir = File(tempDir, "zip-payload-tmp")
        PayloadArchive.payloadToSuper(
            plain,
            options.copy(outputPath = plainSuper),
            ArchiveTaskReporter("p2s-plain", {}),
        )
        val result =
            PayloadArchive.payloadToSuper(
                zip,
                options.copy(outputPath = zipSuper),
                ArchiveTaskReporter("p2s-zip", {}),
                tempDir = payloadTempDir,
            )
        assertTrue(plainSuper.readBytes().contentEquals(zipSuper.readBytes()))
        assertEquals(2, result.threads)
        assertTrue(payloadTempDir.listFiles().orEmpty().none { it.name.startsWith("payload-") })
    }

    @Test
    fun payloadToSuperHashMismatchAndCancellationLeaveNoOutput() {
        val badDataPayload =
            File(tempDir, "p2s-bad-data.bin").apply { writeBytes(buildPayload(badDataHashFor = "raw").bytes) }
        val badPartitionPayload =
            File(tempDir, "p2s-bad-partition.bin").apply { writeBytes(buildPayload(badPartitionHashFor = "raw").bytes) }
        listOf(badDataPayload, badPartitionPayload).forEachIndexed { index, payload ->
            val output = File(tempDir, "p2s-bad-$index.img")
            val error =
                expectThrows<ArchiveOperationException> {
                    PayloadArchive.payloadToSuper(
                        payload,
                        PayloadToSuperOptions(
                            outputPath = output,
                            superSize = 4L * 1024 * 1024,
                            groupMaxA = 4L * 1024 * 1024,
                            groupMaxB = 4L * 1024 * 1024,
                            logicalPartitions = listOf("raw"),
                            physicalPartitions = emptyList(),
                            verify = true,
                            threads = 4,
                        ),
                        ArchiveTaskReporter("p2s-bad-$index", {}),
                    )
                }
            assertEquals(ArchiveErrorCodes.HASH_MISMATCH, error.code)
            assertFalse(output.exists())
            assertTrue(tempDir.listFiles().orEmpty().none { it.name.startsWith("super-p2s-bad-$index") && it.name.endsWith(".part") })
        }

        val cancelledPayload = File(tempDir, "p2s-cancel.bin").apply { writeBytes(buildPayload().bytes) }
        val cancelOutput = File(tempDir, "p2s-cancel.img")
        val reporter = ArchiveTaskReporter("p2s-cancel", {})
        reporter.cancel()
        val error =
            expectThrows<ArchiveOperationException> {
                PayloadArchive.payloadToSuper(
                    cancelledPayload,
                    PayloadToSuperOptions(
                        outputPath = cancelOutput,
                        superSize = 8L * 1024 * 1024,
                        groupMaxA = 8L * 1024 * 1024,
                        groupMaxB = 8L * 1024 * 1024,
                        logicalPartitions = listOf("raw", "bz"),
                        physicalPartitions = emptyList(),
                        verify = true,
                        threads = 4,
                    ),
                    reporter,
                )
            }
        assertEquals(ArchiveErrorCodes.CANCELLED, error.code)
        assertFalse(cancelOutput.exists())
    }

    @Test
    fun payloadThreadCountIsValidated() {
        val built = buildPayload()
        val payload = File(tempDir, "threads-invalid.bin").apply { writeBytes(built.bytes) }
        val error =
            expectThrows<ArchiveOperationException> {
                PayloadArchive.extract(
                    payload,
                    File(tempDir, "threads-invalid-out"),
                    PayloadExtractOptions(partitions = listOf("raw"), threads = 5),
                    ArchiveTaskReporter("threads-invalid", {}),
                )
            }
        assertEquals(ArchiveErrorCodes.INVALID_ARGUMENT, error.code)
    }

    @Test
    fun incrementalPayloadIsRejectedForExtraction() {
        val built = buildPayload(minorVersion = 1)
        val payload = File(tempDir, "incremental.bin").apply { writeBytes(built.bytes) }
        val inspection = PayloadArchive.inspect(payload)
        assertFalse(inspection.manifest.isFull)
        val error =
            expectThrows<ArchiveOperationException> {
                PayloadArchive.extract(
                    payload,
                    File(tempDir, "incremental-out"),
                    PayloadExtractOptions(overwrite = true, verify = true),
                    ArchiveTaskReporter("incremental", {}),
                )
            }
        assertEquals(ArchiveErrorCodes.UNSUPPORTED_PAYLOAD, error.code)
    }

    @Test
    fun unsupportedOperationIsRejected() {
        val built = buildPayload(includeUnsupportedOperation = true)
        val payload = File(tempDir, "unsupported.bin").apply { writeBytes(built.bytes) }
        val inspection = PayloadArchive.inspect(payload)
        assertFalse(inspection.manifest.isFull)
        assertTrue(inspection.warnings.any { it.contains("SOURCE_COPY") })
        val error =
            expectThrows<ArchiveOperationException> {
                PayloadArchive.extract(
                    payload,
                    File(tempDir, "unsupported-out"),
                    PayloadExtractOptions(overwrite = true, verify = true),
                    ArchiveTaskReporter("unsupported", {}),
                )
            }
        assertEquals(ArchiveErrorCodes.UNSUPPORTED_PAYLOAD, error.code)
    }

    @Test
    fun dataHashMismatchFailsAndLeavesNoFinalFile() {
        val built = buildPayload(badDataHashFor = "zstd")
        val payload = File(tempDir, "bad-data-hash.bin").apply { writeBytes(built.bytes) }
        val dest = File(tempDir, "bad-data-out")
        val error =
            expectThrows<ArchiveOperationException> {
                PayloadArchive.extract(
                    payload,
                    dest,
                    PayloadExtractOptions(partitions = listOf("zstd"), overwrite = true, verify = true),
                    ArchiveTaskReporter("bad-data", {}),
                )
            }
        assertEquals(ArchiveErrorCodes.HASH_MISMATCH, error.code)
        assertFalse(File(dest, "zstd.img").exists())
    }

    @Test
    fun partitionHashMismatchFailsAndLeavesNoFinalFile() {
        val built = buildPayload(badPartitionHashFor = "raw")
        val payload = File(tempDir, "bad-partition-hash.bin").apply { writeBytes(built.bytes) }
        val dest = File(tempDir, "bad-partition-out")
        val error =
            expectThrows<ArchiveOperationException> {
                PayloadArchive.extract(
                    payload,
                    dest,
                    PayloadExtractOptions(partitions = listOf("raw"), overwrite = true, verify = true),
                    ArchiveTaskReporter("bad-partition", {}),
                )
            }
        assertEquals(ArchiveErrorCodes.HASH_MISMATCH, error.code)
        assertFalse(File(dest, "raw.img").exists())
    }

    @Test
    fun cancellationLeavesNoFinalFile() {
        val built = buildPayload()
        val payload = File(tempDir, "cancel.bin").apply { writeBytes(built.bytes) }
        val dest = File(tempDir, "cancel-out")
        val reporter = ArchiveTaskReporter("cancel", {})
        reporter.cancel()
        val error =
            expectThrows<ArchiveOperationException> {
                PayloadArchive.extract(
                    payload,
                    dest,
                    PayloadExtractOptions(partitions = listOf("mix"), overwrite = true, verify = true),
                    reporter,
                )
            }
        assertEquals(ArchiveErrorCodes.CANCELLED, error.code)
        assertFalse(File(dest, "mix.img").exists())
    }

    @Test
    fun truncatedManifestIsRejected() {
        val built = buildPayload()
        val payload = File(tempDir, "truncated.bin").apply { writeBytes(built.bytes.copyOf(40)) }
        val error =
            expectThrows<ArchiveOperationException> {
                PayloadArchive.inspect(payload)
            }
        assertEquals(ArchiveErrorCodes.INVALID_PAYLOAD, error.code)
    }

    private fun buildPayload(
        minorVersion: Int = 0,
        badDataHashFor: String? = null,
        badPartitionHashFor: String? = null,
        includeUnsupportedOperation: Boolean = false,
    ): BuiltPayload {
        val builder = TestPayloadBuilder(blockSize, minorVersion, badDataHashFor, badPartitionHashFor)
        builder.addPartition("raw", listOf(OpSpec(0, pattern(2, 0x11), listOf(0L to 2L))))
        builder.addPartition("bz", listOf(OpSpec(1, pattern(2, 0x22), listOf(0L to 2L))))
        builder.addPartition("xz", listOf(OpSpec(8, pattern(2, 0x33), listOf(0L to 2L))))
        builder.addPartition("zstd", listOf(OpSpec(14, pattern(2, 0x44), listOf(0L to 2L))))
        builder.addPartition(
            "mix",
            listOf(
                OpSpec(0, pattern(2, 0x55), listOf(0L to 2L)),
                OpSpec(6, null, listOf(2L to 2L)),
                OpSpec(7, null, listOf(4L to 2L)),
                OpSpec(8, pattern(2, 0x66), listOf(6L to 2L)),
            ),
        )
        builder.addPartition(
            "multi",
            listOf(OpSpec(0, pattern(2, 0x77), listOf(0L to 1L, 2L to 1L))),
        )
        if (includeUnsupportedOperation) {
            builder.addPartition(
                "source",
                listOf(OpSpec(4, null, listOf(0L to 1L))),
            )
        }
        return builder.build()
    }

    private fun buildLargePartitionPayload(badDataHashFor: String? = null): BuiltPayload {
        val builder = TestPayloadBuilder(blockSize, 0, badDataHashFor, null)
        val count = 8
        val blocksPerOperation = 64
        val ops =
            (0 until count).map { index ->
                OpSpec(
                    type = if (index % 2 == 0) 0 else 14,
                    data = pattern(blocksPerOperation, 0x90 + index),
                    extents =
                        listOf(
                            ((count - 1 - index) * blocksPerOperation).toLong() to blocksPerOperation.toLong(),
                        ),
                )
            }
        builder.addPartition("large", ops)
        return builder.build()
    }

    private fun pattern(
        blocks: Int,
        seed: Int,
    ): ByteArray =
        ByteArray(blocks * blockSize) { index ->
            ((index * 31) + seed).toByte()
        }

    private fun writeDeflatedZip(
        file: File,
        entryName: String,
        bytes: ByteArray,
    ) {
        ZipOutputStream(FileOutputStream(file)).use { output ->
            val entry = ZipEntry(entryName).apply { method = ZipEntry.DEFLATED }
            output.putNextEntry(entry)
            output.write(bytes)
            output.closeEntry()
        }
    }

    private fun writeStoredZip(
        file: File,
        entryName: String,
        bytes: ByteArray,
    ) {
        ZipOutputStream(FileOutputStream(file)).use { output ->
            val entry =
                ZipEntry(entryName).apply {
                    method = ZipEntry.STORED
                    size = bytes.size.toLong()
                    compressedSize = bytes.size.toLong()
                    crc = CRC32().apply { update(bytes) }.value
                }
            output.putNextEntry(entry)
            output.write(bytes)
            output.closeEntry()
        }
    }

    private data class BuiltPayload(
        val bytes: ByteArray,
        val images: Map<String, ByteArray>,
    )

    private data class OpSpec(
        val type: Int,
        val data: ByteArray?,
        val extents: List<Pair<Long, Long>>,
    )

    private inner class TestPayloadBuilder(
        private val blockSize: Int,
        private val minorVersion: Int,
        private val badDataHashFor: String?,
        private val badPartitionHashFor: String?,
    ) {
        private val dataBlobs = ByteArrayOutputStream()
        private val partitionMessages = mutableListOf<ByteArray>()
        private val images = linkedMapOf<String, ByteArray>()

        fun addPartition(
            name: String,
            ops: List<OpSpec>,
        ) {
            val totalBlocks = ops.flatMap { it.extents }.maxOf { it.first + it.second }
            val image = ByteArray((totalBlocks * blockSize).toInt())
            val operationMessages = mutableListOf<ByteArray>()
            ops.forEach { op ->
                var cursor = 0
                if (op.data != null) {
                    op.extents.forEach { (startBlock, numBlocks) ->
                        val length = (numBlocks * blockSize).toInt()
                        require(cursor + length <= op.data.size)
                        System.arraycopy(op.data, cursor, image, (startBlock * blockSize).toInt(), length)
                        cursor += length
                    }
                }
                val compressed = op.data?.let { compress(op.type, it) }
                val dataOffset = if (compressed != null) dataBlobs.size().toLong() else null
                if (compressed != null) dataBlobs.write(compressed)
                val dataHash =
                    if (compressed != null) {
                        val actual = sha256(compressed)
                        if (name == badDataHashFor) ByteArray(32) { 0x7F } else actual
                    } else {
                        null
                    }
                operationMessages += operationMessage(op.type, dataOffset, compressed?.size?.toLong(), dataHash, op.extents)
            }
            val info = ByteArrayOutputStream()
            info.varintField(1, image.size.toLong())
            val hash = if (name == badPartitionHashFor) ByteArray(32) { 0x7E } else sha256(image)
            info.bytesField(2, hash)
            val partition = ByteArrayOutputStream()
            partition.bytesField(1, name.toByteArray(Charsets.UTF_8))
            partition.messageField(7, info.toByteArray())
            operationMessages.forEach { partition.messageField(8, it) }
            partitionMessages += partition.toByteArray()
            images[name] = image
        }

        fun build(): BuiltPayload {
            val manifest = ByteArrayOutputStream()
            manifest.varintField(3, blockSize.toLong())
            manifest.varintField(12, minorVersion.toLong())
            partitionMessages.forEach { manifest.messageField(13, it) }
            val manifestBytes = manifest.toByteArray()
            val header = ByteBuffer.allocate(24).order(ByteOrder.BIG_ENDIAN)
            header.put("CrAU".toByteArray(Charsets.US_ASCII))
            header.putLong(2L)
            header.putLong(manifestBytes.size.toLong())
            header.putInt(0)
            val output = ByteArrayOutputStream()
            output.write(header.array())
            output.write(manifestBytes)
            output.write(dataBlobs.toByteArray())
            return BuiltPayload(output.toByteArray(), images)
        }

        private fun compress(
            type: Int,
            data: ByteArray,
        ): ByteArray {
            val out = ByteArrayOutputStream()
            when (type) {
                0 -> return data
                1 -> BZip2CompressorOutputStream(out).use { it.write(data) }
                8 -> XZOutputStream(out, LZMA2Options()).use { it.write(data) }
                14 -> ZstdOutputStream(out).use { it.write(data) }
                else -> return data
            }
            return out.toByteArray()
        }
    }

    private fun operationMessage(
        type: Int,
        dataOffset: Long?,
        dataLength: Long?,
        dataHash: ByteArray?,
        extents: List<Pair<Long, Long>>,
    ): ByteArray {
        val output = ByteArrayOutputStream()
        output.varintField(1, type.toLong())
        if (dataOffset != null && dataLength != null) {
            output.varintField(2, dataOffset)
            output.varintField(3, dataLength)
            dataHash?.let { output.bytesField(8, it) }
        }
        extents.forEach { (start, count) ->
            val extent = ByteArrayOutputStream()
            extent.varintField(1, start)
            extent.varintField(2, count)
            output.messageField(6, extent.toByteArray())
        }
        return output.toByteArray()
    }

    private fun ByteArrayOutputStream.varintField(
        field: Int,
        value: Long,
    ) {
        varint(((field shl 3) or 0).toLong())
        varint(value)
    }

    private fun ByteArrayOutputStream.bytesField(
        field: Int,
        value: ByteArray,
    ) {
        varint(((field shl 3) or 2).toLong())
        varint(value.size.toLong())
        write(value)
    }

    private fun ByteArrayOutputStream.messageField(
        field: Int,
        value: ByteArray,
    ) {
        bytesField(field, value)
    }

    private fun ByteArrayOutputStream.varint(value: Long) {
        var current = value
        while (true) {
            if (current and 0x7FL.inv() == 0L) {
                write(current.toInt())
                return
            }
            write(((current and 0x7FL) or 0x80L).toInt())
            current = current ushr 7
        }
    }

    private fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)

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
