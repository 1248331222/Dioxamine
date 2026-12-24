package io.github.rhythmcache.dioxamine.plugin

import com.github.luben.zstd.ZstdInputStream
import java.io.Closeable
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.util.concurrent.Callable
import java.util.concurrent.ExecutorCompletionService
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import org.tukaani.xz.XZInputStream

internal class PayloadSource private constructor(
    private val file: File,
    private val zipFile: ZipFile?,
    private val zipEntry: ZipEntry?,
    val length: Long,
    val displayPath: String,
    val payloadCompression: String = "stored",
    val payloadStored: Boolean = true,
    private var deleteOnClose: Boolean = false,
) : Closeable {
    fun openStream(): InputStream =
        if (zipFile != null && zipEntry != null) {
            zipFile.getInputStream(zipEntry)
        } else {
            FileInputStream(file)
        }

    /**
     * Returns a source whose payload data can be read with random access. Plain payloads
     * and STORED root entries are already seekable. A compressed (for example DEFLATED)
     * payload.bin is streamed once into a temporary file owned by the host so the parallel
     * random-access extractor can be reused; the temporary file is deleted on close.
     */
    fun materializeForRandomAccess(
        tempDir: File,
        reporter: ArchiveTaskReporter,
    ): PayloadSource {
        if (payloadStored) return this
        if (!tempDir.exists() && !tempDir.mkdirs() && !tempDir.isDirectory) {
            throw ArchiveOperationException(
                ArchiveErrorCodes.IO_ERROR,
                "Cannot create temporary directory: ${tempDir.absolutePath}",
            )
        }
        val needed = length.coerceAtLeast(0L)
        val usable = tempDir.usableSpace
        if (usable in 1L until needed) {
            throw ArchiveOperationException(
                ArchiveErrorCodes.IO_ERROR,
                "Not enough temporary storage for compressed payload.bin (need $needed bytes)",
            )
        }
        val temp = File.createTempFile("payload-", ".bin", tempDir)
        try {
            reporter.report(
                "preparingPayload",
                current = 0L,
                total = length,
                message = "Extracting payload.bin from zip",
                force = true,
            )
            var copied = 0L
            openStream().use { input ->
                FileOutputStream(temp).use { output ->
                    val buffer = ByteArray(1024 * 1024)
                    while (true) {
                        reporter.checkCancelled()
                        val read = input.read(buffer)
                        if (read < 0) break
                        if (read == 0) continue
                        output.write(buffer, 0, read)
                        copied += read
                        reporter.report(
                            "preparingPayload",
                            current = copied,
                            total = length,
                            message = "Extracting payload.bin from zip",
                        )
                    }
                }
            }
            if (length >= 0L && temp.length() != length) {
                throw ArchiveOperationException(
                    ArchiveErrorCodes.INVALID_PAYLOAD,
                    "Decompressed payload.bin size mismatch: ${temp.length()} != $length",
                )
            }
            return PayloadSource(
                file = temp,
                zipFile = null,
                zipEntry = null,
                length = temp.length(),
                displayPath = "$displayPath (temporary)",
                payloadCompression = payloadCompression,
                payloadStored = true,
                deleteOnClose = true,
            )
        } catch (e: Throwable) {
            runCatching { temp.delete() }
            throw e
        }
    }

    /**
     * Returns a random-access view of the payload data blobs when the
     * container allows direct seeks (a plain payload.bin or a STORED root
     * payload.bin in an OTA zip). Compressed ZIP entries return null and
     * the sequential path is used instead.
     */
    fun parallelDataAccess(dataBlobOffset: Long): PayloadFileDataAccess? {
        if (zipFile == null || zipEntry == null) {
            return PayloadFileDataAccess(file, dataBlobOffset)
        }
        val entryName = zipEntry.name
        val commonsZip =
            try {
                org.apache.commons.compress.archivers.zip.ZipFile.builder().setPath(file.toPath()).get()
            } catch (_: IOException) {
                return null
            }
        try {
            val entry = commonsZip.getEntry(entryName) ?: return null
            if (entry.method != ZipEntry.STORED) return null
            val bits = entry.generalPurposeBit
            if (bits != null && (bits.usesEncryption() || bits.usesStrongEncryption())) return null
            val dataOffset = entry.dataOffset
            if (dataOffset < 0L || dataOffset > file.length()) return null
            return PayloadFileDataAccess(file, dataOffset + dataBlobOffset)
        } finally {
            runCatching { commonsZip.close() }
        }
    }

    override fun close() {
        runCatching { zipFile?.close() }
        if (deleteOnClose) {
            runCatching { file.delete() }
        }
    }

    companion object {
        fun open(file: File): PayloadSource {
            if (!file.isFile) {
                throw ArchiveOperationException(ArchiveErrorCodes.INVALID_PAYLOAD, "Payload file does not exist: ${file.absolutePath}")
            }
            val head = ByteArray(4)
            val count = FileInputStream(file).use { it.read(head) }
            if (count >= 2 && head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte()) {
                val zip =
                    try {
                        ZipFile(file)
                    } catch (e: IOException) {
                        throw ArchiveOperationException(
                            ArchiveErrorCodes.INVALID_PAYLOAD,
                            "Cannot open OTA zip: ${e.message ?: file.name}",
                        )
                    }
                val entry =
                    zip.getEntry("payload.bin")
                        ?: zip.entries().asSequence().firstOrNull {
                            it.name.equals("payload.bin", ignoreCase = true) && !it.isDirectory
                        }
                if (entry == null || entry.isDirectory || entry.size < 0L) {
                    zip.close()
                    throw ArchiveOperationException(
                        ArchiveErrorCodes.INVALID_PAYLOAD,
                        "OTA zip does not contain a root payload.bin",
                    )
                }
                return PayloadSource(
                    file = file,
                    zipFile = zip,
                    zipEntry = entry,
                    length = entry.size,
                    displayPath = "${file.absolutePath}!/payload.bin",
                    payloadCompression =
                        when (entry.method) {
                            ZipEntry.STORED -> "stored"
                            ZipEntry.DEFLATED -> "deflated"
                            else -> "other"
                        },
                    payloadStored = entry.method == ZipEntry.STORED,
                )
            }
            if (count < 4 || !head.contentEquals(byteArrayOf('C'.code.toByte(), 'r'.code.toByte(), 'A'.code.toByte(), 'U'.code.toByte()))) {
                throw ArchiveOperationException(
                    ArchiveErrorCodes.INVALID_PAYLOAD,
                    "Not an OTA zip or payload.bin (missing CrAU magic): ${file.absolutePath}",
                )
            }
            return PayloadSource(
                file = file,
                zipFile = null,
                zipEntry = null,
                length = file.length(),
                displayPath = file.absolutePath,
                payloadCompression = "stored",
                payloadStored = true,
            )
        }
    }
}

internal class PayloadFileDataAccess(
    val file: File,
    val dataBaseOffset: Long,
)

private data class ParsedPayload(
    val source: PayloadSource,
    val version: Int,
    val manifest: ParsedPayloadManifest,
    val dataBlobOffset: Long,
)

internal object PayloadArchive {
    private const val HEADER_SIZE = 24L
    private const val MAX_MANIFEST_SIZE = 64L * 1024L * 1024L
    private const val COPY_BUFFER = 1024 * 1024

    fun inspect(file: File): PayloadInspection {
        val source = PayloadSource.open(file)
        try {
            val parsed = parse(source)
            return PayloadInspection(
                source = file.absolutePath,
                payloadPath = source.displayPath,
                version = parsed.version,
                manifest = parsed.manifest,
                warnings = parsed.manifest.warnings,
                payloadCompression = source.payloadCompression,
                payloadStored = source.payloadStored,
            )
        } finally {
            source.close()
        }
    }

    fun extract(
        file: File,
        destDir: File,
        options: PayloadExtractOptions,
        reporter: ArchiveTaskReporter,
        tempDir: File? = null,
    ): PayloadExtractResult {
        val source = PayloadSource.open(file)
        var activeSource = source
        val rafs = mutableMapOf<String, RandomAccessFile>()
        val temps = mutableMapOf<String, File>()
        try {
            val parsed = parse(source)
            if (!parsed.manifest.isFull) {
                val detail = parsed.manifest.warnings.joinToString("；").ifBlank { "payload 不是完整 OTA" }
                throw ArchiveOperationException(ArchiveErrorCodes.UNSUPPORTED_PAYLOAD, "只支持完整 OTA：$detail")
            }
            if (destDir.exists() && !destDir.isDirectory) {
                throw ArchiveOperationException(ArchiveErrorCodes.INVALID_ARGUMENT, "Destination is not a directory: ${destDir.absolutePath}")
            }
            if (!destDir.exists() && !destDir.mkdirs() && !destDir.isDirectory) {
                throw ArchiveOperationException(ArchiveErrorCodes.INVALID_ARGUMENT, "Cannot create destination directory: ${destDir.absolutePath}")
            }
            val byName = parsed.manifest.partitions.associateBy { it.name }
            val requested = options.partitions.orEmpty().map { it.trim() }.filter { it.isNotEmpty() }
            val selectedNames =
                if (requested.isEmpty()) {
                    parsed.manifest.partitions.map { it.name }
                } else {
                    requested.distinct().map { name ->
                        name.takeIf { byName.containsKey(it) }
                            ?: throw ArchiveOperationException(
                                ArchiveErrorCodes.INVALID_ARGUMENT,
                                "Payload partition not found: $name",
                            )
                    }
                }
            if (selectedNames.isEmpty()) {
                throw ArchiveOperationException(ArchiveErrorCodes.INVALID_PAYLOAD, "payload has no partitions")
            }
            val selected = selectedNames.map { byName.getValue(it) }
            selected.forEach { validatePartition(it, parsed.manifest.blockSize, source.length, parsed.dataBlobOffset) }
            val skipped =
                if (options.overwrite) {
                    emptyList()
                } else {
                    selected.filter { File(destDir, outputName(it.name)).exists() }.map { it.name }
                }
            val toWrite = selected.filterNot { it.name in skipped }
            val totalBytes = toWrite.sumOf { it.effectiveSize(parsed.manifest.blockSize) }
            val jobs = maxOf(1, toWrite.sumOf { it.operations.size })
            val threads = ArchiveConcurrency.resolve(options.threads, jobs)
            reporter.report("checking", current = 0L, total = totalBytes, message = "Checking payload", force = true)
            if (toWrite.isEmpty()) {
                reporter.report("done", current = 0L, total = 0L, message = "Done", force = true)
                return PayloadExtractResult(
                    destDir = destDir.absolutePath,
                    partitions = emptyList(),
                    skipped = skipped,
                    warnings = parsed.manifest.warnings,
                    threads = threads,
                )
            }
            toWrite.forEach { partition ->
                    val temp = File.createTempFile("archive-${partition.name}.", ".part", destDir)
                    temps[partition.name] = temp
                }
            if (!source.payloadStored && threads > 1) {
                activeSource =
                    source.materializeForRandomAccess(
                        tempDir ?: defaultArchiveTempDir(),
                        reporter,
                    )
            }
            val parallelAccess = if (threads > 1) activeSource.parallelDataAccess(parsed.dataBlobOffset) else null
            val effectiveThreads = if (parallelAccess != null) threads else 1
            var written = 0L
            if (parallelAccess != null && effectiveThreads > 1) {
                written = extractParallel(parsed, toWrite, temps, parallelAccess, reporter, totalBytes, effectiveThreads, options.verify)
            } else {
                toWrite.forEach { partition ->
                    val raf = RandomAccessFile(temps.getValue(partition.name), "rw")
                    rafs[partition.name] = raf
                    raf.setLength(partition.effectiveSize(parsed.manifest.blockSize))
                }
                val dataOps =
                    toWrite.flatMap { partition ->
                        partition.operations
                            .filter { it.type.isDataOperation }
                            .map { op ->
                                DataOperation(
                                    partition = partition,
                                    operation = op,
                                    raf = rafs.getValue(partition.name),
                                    expectedOutput = op.outputBytes(parsed.manifest.blockSize),
                                )
                            }
                    }.sortedBy { it.operation.dataOffset ?: Long.MAX_VALUE }
                if (dataOps.isNotEmpty()) {
                    activeSource.openStream().use { rawStream ->
                        var position = 0L
                        skipFully(rawStream, parsed.dataBlobOffset)
                        position = parsed.dataBlobOffset
                        dataOps.forEach { dataOp ->
                            reporter.checkCancelled()
                            val op = dataOp.operation
                            val dataOffset =
                                op.dataOffset
                                    ?: throw ArchiveOperationException(ArchiveErrorCodes.INVALID_PAYLOAD, "operation missing data_offset")
                            val dataLength =
                                op.dataLength
                                    ?: throw ArchiveOperationException(ArchiveErrorCodes.INVALID_PAYLOAD, "operation missing data_length")
                            val targetPosition = parsed.dataBlobOffset + dataOffset
                            if (targetPosition < position) {
                                throw ArchiveOperationException(
                                    ArchiveErrorCodes.INVALID_PAYLOAD,
                                    "operation data offsets are not strictly increasing",
                                )
                            }
                            skipFully(rawStream, targetPosition - position)
                            position = targetPosition
                            val bounded = BoundedDigestInputStream(rawStream, dataLength)
                            val output = ExtentOutputStream(dataOp.raf, parsed.manifest.blockSize, op.dstExtents)
                            if (dataOp.expectedOutput == 0L && dataLength == 0L) {
                                bounded.drain()
                            } else {
                                val decoder = openDecoder(op.type, bounded)
                                try {
                                    copyWithProgress(
                                        input = decoder,
                                        output = output,
                                        reporter = reporter,
                                        partition = dataOp.partition.name,
                                        current = written,
                                        total = totalBytes,
                                    ) { delta ->
                                        written += delta
                                    }
                                } finally {
                                    bounded.drain()
                                    runCatching { decoder.close() }
                                }
                            }
                            if (output.written != dataOp.expectedOutput) {
                                throw ArchiveOperationException(
                                    ArchiveErrorCodes.INVALID_PAYLOAD,
                                    "operation output size mismatch for ${dataOp.partition.name}: ${output.written} != ${dataOp.expectedOutput}",
                                )
                            }
                            if (options.verify && op.dataSha256 != null) {
                                val actual = bounded.digestHex()
                                if (!actual.equals(op.dataSha256, ignoreCase = true)) {
                                    throw ArchiveOperationException(
                                        ArchiveErrorCodes.HASH_MISMATCH,
                                        "data SHA-256 mismatch in ${dataOp.partition.name}",
                                    )
                                }
                            }
                            position += dataLength
                        }
                    }
                }
                toWrite.forEach { partition ->
                    partition.operations
                        .filter { it.type == PayloadOperationType.ZERO || it.type == PayloadOperationType.DISCARD }
                        .forEach { op ->
                            reporter.checkCancelled()
                            val output = ExtentOutputStream(rafs.getValue(partition.name), parsed.manifest.blockSize, op.dstExtents)
                            val expected = op.outputBytes(parsed.manifest.blockSize)
                            writeZeros(output, expected, reporter, partition.name, written, totalBytes) { delta ->
                                written += delta
                            }
                            if (output.written != expected) {
                                throw ArchiveOperationException(
                                    ArchiveErrorCodes.INVALID_PAYLOAD,
                                    "zero operation output size mismatch for ${partition.name}",
                                )
                            }
                        }
                }
                rafs.values.forEach { runCatching { it.close() } }
                rafs.clear()
            }
            toWrite.forEach { partition ->
                val temp = temps.getValue(partition.name)
                val expectedSize = partition.effectiveSize(parsed.manifest.blockSize)
                if (temp.length() != expectedSize) {
                    throw ArchiveOperationException(
                        ArchiveErrorCodes.INVALID_PAYLOAD,
                        "partition size mismatch for ${partition.name}: ${temp.length()} != $expectedSize",
                    )
                }
            }
            reporter.report(
                "verifying",
                current = written,
                total = totalBytes,
                message = "Verifying partitions",
                force = true,
            )
            val hashes = hashPartitionsInParallel(toWrite, temps, reporter)
            val partitions =
                toWrite.map { partition ->
                    val expectedSize = partition.effectiveSize(parsed.manifest.blockSize)
                    val sha = hashes.getValue(partition.name)
                    if (options.verify && partition.sha256 != null && !sha.equals(partition.sha256, ignoreCase = true)) {
                        throw ArchiveOperationException(
                            ArchiveErrorCodes.HASH_MISMATCH,
                            "partition SHA-256 mismatch for ${partition.name}",
                        )
                    }
                    PayloadExtractedPartition(
                        name = partition.name,
                        path = File(destDir, outputName(partition.name)).absolutePath,
                        size = expectedSize,
                        sha256 = sha,
                    )
                }
                toWrite.forEach { partition ->
                        val temp = temps.getValue(partition.name)
                        val finalFile = File(destDir, outputName(partition.name))
                        if (!commitTemp(temp, finalFile)) {
                            throw ArchiveOperationException(
                                ArchiveErrorCodes.INVALID_ARGUMENT,
                                "Cannot replace ${finalFile.absolutePath}",
                            )
                        }
                }
                reporter.report("done", current = totalBytes, total = totalBytes, message = "Done", force = true)
                val warnings = parsed.manifest.warnings.toMutableList()
                if (!options.verify) warnings += "已关闭哈希校验"
                return PayloadExtractResult(
                    destDir = destDir.absolutePath,
                    partitions = partitions,
                    skipped = skipped,
                    warnings = warnings,
                    threads = effectiveThreads,
                )
        } finally {
            rafs.values.forEach { runCatching { it.close() } }
            temps.values.forEach { runCatching { it.delete() } }
            if (activeSource !== source) {
                runCatching { activeSource.close() }
            }
            source.close()
        }
    }

    internal fun defaultArchiveTempDir(): File =
        File(System.getProperty("java.io.tmpdir") ?: "/tmp", "dioxamine-archive").apply { mkdirs() }

    fun payloadToSuper(
        file: File,
        options: PayloadToSuperOptions,
        reporter: ArchiveTaskReporter,
        tempDir: File? = null,
    ): PayloadToSuperResult {
        val source = PayloadSource.open(file)
        var activeSource = source
        var session: SuperImagePacker.SuperStreamSession? = null
        val physicalTemps = LinkedHashMap<String, File>()
        val outputChannels = LinkedHashMap<String, FileChannel>()
        var sourceChannel: FileChannel? = null
        var executor: java.util.concurrent.ExecutorService? = null
        try {
            val parsed = parse(source)
            if (!parsed.manifest.isFull) {
                val detail = parsed.manifest.warnings.joinToString("；").ifBlank { "payload 不是完整 OTA" }
                throw ArchiveOperationException(ArchiveErrorCodes.UNSUPPORTED_PAYLOAD, "只支持完整 OTA：$detail")
            }
            val blockSize = parsed.manifest.blockSize
            val byName = parsed.manifest.partitions.associateBy { it.name }
            val logicalNames = options.logicalPartitions.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
            if (logicalNames.isEmpty()) {
                throw ArchiveOperationException(ArchiveErrorCodes.INVALID_ARGUMENT, "logicalPartitions cannot be empty")
            }
            logicalNames.forEach { name ->
                if (!byName.containsKey(name)) {
                    throw ArchiveOperationException(ArchiveErrorCodes.INVALID_ARGUMENT, "Payload partition not found: $name")
                }
            }
            val physicalNames =
                (if (options.physicalPartitions == null) {
                    parsed.manifest.partitions.map { it.name }.filterNot { it in logicalNames.toSet() }
                } else {
                    options.physicalPartitions.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
                }).also { names ->
                    names.forEach { name ->
                        if (!byName.containsKey(name)) {
                            throw ArchiveOperationException(ArchiveErrorCodes.INVALID_ARGUMENT, "Payload partition not found: $name")
                        }
                    }
                }
            val overlap = logicalNames.intersect(physicalNames.toSet())
            if (overlap.isNotEmpty()) {
                throw ArchiveOperationException(
                    ArchiveErrorCodes.INVALID_ARGUMENT,
                    "Partitions cannot be both logical and physical: ${overlap.joinToString(", ")}",
                )
            }
            val logicalPartitions = logicalNames.map { byName.getValue(it) }
            val physicalPartitions = physicalNames.map { byName.getValue(it) }
            (logicalPartitions + physicalPartitions).forEach {
                validatePartition(it, blockSize, source.length, parsed.dataBlobOffset)
            }
            val destDir = options.destDir
            if (physicalPartitions.isNotEmpty()) {
                if (destDir == null) {
                    throw ArchiveOperationException(
                        ArchiveErrorCodes.INVALID_ARGUMENT,
                        "destDir is required to extract physical partitions",
                    )
                }
                if (destDir.exists() && !destDir.isDirectory) {
                    throw ArchiveOperationException(
                        ArchiveErrorCodes.INVALID_ARGUMENT,
                        "Destination is not a directory: ${destDir.absolutePath}",
                    )
                }
                if (!destDir.exists() && !destDir.mkdirs() && !destDir.isDirectory) {
                    throw ArchiveOperationException(
                        ArchiveErrorCodes.INVALID_ARGUMENT,
                        "Cannot create destination directory: ${destDir.absolutePath}",
                    )
                }
            }
            val physicalToWrite =
                if (destDir == null) {
                    emptyList()
                } else {
                    physicalPartitions.filter { partition ->
                        options.overwrite || !File(destDir, outputName(partition.name)).exists()
                    }
                }
            val skippedPhysical = physicalPartitions.filterNot { it in physicalToWrite }.map { it.name }
            if (!source.payloadStored) {
                activeSource =
                    source.materializeForRandomAccess(
                        tempDir ?: defaultArchiveTempDir(),
                        reporter,
                    )
            }
            val totalBytes =
                physicalToWrite.sumOf { it.effectiveSize(blockSize) } +
                    logicalPartitions.sumOf { it.effectiveSize(blockSize) }
            val jobCount =
                maxOf(1, physicalToWrite.sumOf { it.operations.size } + logicalPartitions.sumOf { it.operations.size })
            val threads = ArchiveConcurrency.resolve(options.threads, jobCount)
            reporter.report("checking", current = 0L, total = totalBytes, message = "Checking payload", force = true)
            val stream =
                SuperImagePacker.openStream(
                    options =
                        SuperStreamOptions(
                            outputPath = options.outputPath,
                            superSize = options.superSize,
                            slot = options.slot,
                            groupMaxA = options.groupMaxA,
                            groupMaxB = options.groupMaxB,
                            metadataMaxSize = options.metadataMaxSize,
                            metadataSlotCount = options.metadataSlotCount,
                            logicalBlockSize = options.logicalBlockSize,
                            headerVersion = options.headerVersion,
                            virtualAb = options.virtualAb,
                            sparse = options.sparse,
                            verify = options.verify,
                            overwrite = options.overwrite,
                        ),
                    partitions = logicalPartitions.map { SuperStreamImageSpec(it.name, it.effectiveSize(blockSize)) },
                    reporter = reporter,
                )
            session = stream
            physicalToWrite.forEach { partition ->
                val temp = File.createTempFile("archive-${partition.name}.", ".part", destDir!!)
                physicalTemps[partition.name] = temp
                RandomAccessFile(temp, "rw").use { it.setLength(partition.effectiveSize(blockSize)) }
                outputChannels[partition.name] = FileChannel.open(temp.toPath(), StandardOpenOption.WRITE)
            }
            val access =
                activeSource.parallelDataAccess(parsed.dataBlobOffset)
                    ?: throw ArchiveOperationException(ArchiveErrorCodes.IO_ERROR, "Payload data is not randomly accessible")
            val srcChannel = FileChannel.open(access.file.toPath(), StandardOpenOption.READ)
            sourceChannel = srcChannel

            val tasks = mutableListOf<CombinedOperation>()
            physicalToWrite.forEach { partition ->
                partition.operations.forEach { operation ->
                    tasks += CombinedOperation(partition, false, operation, operation.outputBytes(blockSize))
                }
            }
            logicalPartitions.forEach { partition ->
                partition.operations.forEach { operation ->
                    tasks += CombinedOperation(partition, true, operation, operation.outputBytes(blockSize))
                }
            }
            val ordered = tasks.sortedByDescending { it.expectedOutput }
            val written = AtomicLong(0L)
            val taskExecutor = Executors.newFixedThreadPool(minOf(threads, maxOf(1, ordered.size)))
            executor = taskExecutor
            val completion = ExecutorCompletionService<Unit>(taskExecutor)
            val futures =
                ordered.map { task ->
                    completion.submit(
                        Callable {
                            reporter.checkCancelled()
                            if (Thread.currentThread().isInterrupted) throw ArchiveCancelledException()
                            executeCombinedOperation(
                                task = task,
                                blockSize = blockSize,
                                access = access,
                                sourceChannel = srcChannel,
                                outputChannel = if (task.logical) null else outputChannels.getValue(task.partition.name),
                                session = if (task.logical) stream else null,
                                reporter = reporter,
                                written = written,
                                total = totalBytes,
                                verify = options.verify,
                            )
                        },
                    )
                }
            try {
                repeat(ordered.size) {
                    try {
                        completion.take().get()
                    } catch (e: ExecutionException) {
                        futures.forEach { it.cancel(true) }
                        val cause = e.cause
                        when (cause) {
                            is ArchiveOperationException -> throw cause
                            is IOException -> throw ArchiveOperationException(
                                ArchiveErrorCodes.IO_ERROR,
                                cause.message ?: "payload extraction failed",
                            )
                            else -> throw ArchiveOperationException(
                                ArchiveErrorCodes.IO_ERROR,
                                cause?.message ?: "payload extraction failed",
                            )
                        }
                    } catch (e: InterruptedException) {
                        futures.forEach { it.cancel(true) }
                        Thread.currentThread().interrupt()
                        throw ArchiveCancelledException()
                    }
                }
            } finally {
                taskExecutor.shutdownNow()
                runCatching { taskExecutor.awaitTermination(5, TimeUnit.SECONDS) }
                executor = null
            }
            outputChannels.values.forEach { runCatching { it.close() } }
            outputChannels.clear()

            reporter.report("verifying", current = written.get(), total = totalBytes, message = "Verifying partitions", force = true)
            val physicalHashes = hashPartitionsInParallel(physicalToWrite, physicalTemps, reporter)
            val logicalHashes = hashLogicalPartitions(logicalPartitions, stream, reporter)
            val warnings = parsed.manifest.warnings.toMutableList()
            if (!options.verify) warnings += "已关闭哈希校验"
            val physicalResult =
                physicalToWrite.map { partition ->
                    val expectedSize = partition.effectiveSize(blockSize)
                    val sha = physicalHashes.getValue(partition.name)
                    if (options.verify && partition.sha256 != null && !sha.equals(partition.sha256, ignoreCase = true)) {
                        throw ArchiveOperationException(
                            ArchiveErrorCodes.HASH_MISMATCH,
                            "partition SHA-256 mismatch for ${partition.name}",
                        )
                    }
                    PayloadExtractedPartition(
                        name = partition.name,
                        path = File(destDir, outputName(partition.name)).absolutePath,
                        size = expectedSize,
                        sha256 = sha,
                    )
                }
            val layoutImages = stream.images
            val logicalResult =
                logicalPartitions.mapIndexed { index, partition ->
                    val expectedSize = partition.effectiveSize(blockSize)
                    val sha = logicalHashes.getValue(partition.name)
                    if (options.verify && partition.sha256 != null && !sha.equals(partition.sha256, ignoreCase = true)) {
                        throw ArchiveOperationException(
                            ArchiveErrorCodes.HASH_MISMATCH,
                            "partition SHA-256 mismatch for ${partition.name}",
                        )
                    }
                    val layoutImage = layoutImages[index]
                    PayloadToSuperLogicalPartition(
                        name = partition.name,
                        superName = layoutImage.name,
                        slot = options.slot,
                        startSector = layoutImage.startSector,
                        sectors = layoutImage.sectors,
                        bytes = expectedSize,
                        sha256 = sha,
                    )
                }
            reporter.report("verifying", current = 0L, total = totalBytes, message = "Verifying super image", force = true)
            stream.verifyStructure(reporter, logicalPartitions.sumOf { it.effectiveSize(blockSize) })
            reporter.checkCancelled()
            val superSha = stream.sha256Output()
            warnings += stream.superWarnings()
            physicalToWrite.forEach { partition ->
                val temp = physicalTemps.getValue(partition.name)
                val finalFile = File(destDir, outputName(partition.name))
                if (!commitTemp(temp, finalFile)) {
                    throw ArchiveOperationException(
                        ArchiveErrorCodes.INVALID_ARGUMENT,
                        "Cannot replace ${finalFile.absolutePath}",
                    )
                }
            }
            if (!stream.commit()) {
                throw ArchiveOperationException(
                    ArchiveErrorCodes.INVALID_ARGUMENT,
                    "Cannot replace ${options.outputPath.absolutePath}",
                )
            }
            reporter.report("done", current = totalBytes, total = totalBytes, message = "Done", force = true)
            return PayloadToSuperResult(
                path = options.outputPath.absolutePath,
                size = options.outputPath.length(),
                rawSize = options.superSize,
                sparse = options.sparse,
                chunks = stream.chunks,
                totalBlocks = stream.totalBlocks,
                sha256 = superSha,
                physical = physicalResult,
                partitions = logicalResult,
                skipped = skippedPhysical,
                warnings = warnings,
                threads = threads,
            )
        } finally {
            executor?.shutdownNow()
            outputChannels.values.forEach { runCatching { it.close() } }
            runCatching { sourceChannel?.close() }
            runCatching { session?.close() }
            physicalTemps.values.forEach { runCatching { it.delete() } }
            if (activeSource !== source) {
                runCatching { activeSource.close() }
            }
            source.close()
        }
    }

    private data class CombinedOperation(
        val partition: PayloadPartition,
        val logical: Boolean,
        val operation: PayloadOperation,
        val expectedOutput: Long,
    )

    private fun executeCombinedOperation(
        task: CombinedOperation,
        blockSize: Int,
        access: PayloadFileDataAccess,
        sourceChannel: FileChannel,
        outputChannel: FileChannel?,
        session: SuperImagePacker.SuperStreamSession?,
        reporter: ArchiveTaskReporter,
        written: AtomicLong,
        total: Long,
        verify: Boolean,
    ) {
        val partition = task.partition
        val operation = task.operation
        reporter.checkCancelled()
        if (Thread.currentThread().isInterrupted) throw ArchiveCancelledException()
        when {
            operation.type == PayloadOperationType.ZERO || operation.type == PayloadOperationType.DISCARD -> {
                if (task.logical) {
                    // Fresh temp output reads as zero in unwritten regions; just account progress.
                    var remaining = task.expectedOutput
                    while (remaining > 0L) {
                        reporter.checkCancelled()
                        if (Thread.currentThread().isInterrupted) throw ArchiveCancelledException()
                        val step = minOf(remaining, COPY_BUFFER.toLong())
                        remaining -= step
                        val current = written.addAndGet(step)
                        reporter.report(
                            "packing",
                            partition = partition.name,
                            current = current,
                            total = total,
                            message = "Packing ${partition.name}",
                        )
                    }
                } else {
                    val output = channelExtentOutputStream(blockSize, operation.dstExtents, outputChannel!!)
                    writeZerosAtomic(output, task.expectedOutput, reporter, partition.name, written, total)
                    if (output.written != task.expectedOutput) {
                        throw ArchiveOperationException(
                            ArchiveErrorCodes.INVALID_PAYLOAD,
                            "zero operation output size mismatch for ${partition.name}",
                        )
                    }
                }
            }
            operation.type.isDataOperation -> {
                val dataOffset =
                    operation.dataOffset
                        ?: throw ArchiveOperationException(ArchiveErrorCodes.INVALID_PAYLOAD, "operation missing data_offset")
                val dataLength =
                    operation.dataLength
                        ?: throw ArchiveOperationException(ArchiveErrorCodes.INVALID_PAYLOAD, "operation missing data_length")
                if (access.dataBaseOffset > Long.MAX_VALUE - dataOffset ||
                    dataLength > Long.MAX_VALUE - access.dataBaseOffset - dataOffset
                ) {
                    throw ArchiveOperationException(ArchiveErrorCodes.INVALID_PAYLOAD, "operation data offset overflow in ${partition.name}")
                }
                val bounded =
                    BoundedDigestInputStream(
                        PositionalChannelInputStream(sourceChannel, access.dataBaseOffset + dataOffset),
                        dataLength,
                    )
                val output =
                    if (task.logical) {
                        ExtentOutputStream(blockSize, operation.dstExtents) { position, data, offset, length ->
                            session!!.writeAt(partition.name, position, data, offset, length)
                        }
                    } else {
                        channelExtentOutputStream(blockSize, operation.dstExtents, outputChannel!!)
                    }
                if (task.expectedOutput == 0L && dataLength == 0L) {
                    bounded.drain()
                } else {
                    val decoder = openDecoder(operation.type, bounded)
                    try {
                        copyWithProgressAtomic(
                            input = decoder,
                            output = output,
                            reporter = reporter,
                            partition = partition.name,
                            written = written,
                            total = total,
                            phase = if (task.logical) "packing" else "extracting",
                        )
                    } finally {
                        bounded.drain()
                        runCatching { decoder.close() }
                    }
                }
                if (output.written != task.expectedOutput) {
                    throw ArchiveOperationException(
                        ArchiveErrorCodes.INVALID_PAYLOAD,
                        "operation output size mismatch for ${partition.name}: ${output.written} != ${task.expectedOutput}",
                    )
                }
                if (verify && operation.dataSha256 != null) {
                    val actual = bounded.digestHex()
                    if (!actual.equals(operation.dataSha256, ignoreCase = true)) {
                        throw ArchiveOperationException(
                            ArchiveErrorCodes.HASH_MISMATCH,
                            "data SHA-256 mismatch in ${partition.name}",
                        )
                    }
                }
            }
        }
    }

    private fun hashLogicalPartitions(
        partitions: List<PayloadPartition>,
        session: SuperImagePacker.SuperStreamSession,
        reporter: ArchiveTaskReporter,
    ): Map<String, String> {
        if (partitions.isEmpty()) return emptyMap()
        val workers = minOf(ArchiveConcurrency.MAX_THREADS, partitions.size).coerceAtLeast(1)
        if (workers == 1) {
            reporter.checkCancelled()
            return partitions.associate { it.name to digestLogicalPartition(session, it.name, reporter) }
        }
        val executor = Executors.newFixedThreadPool(workers)
        try {
            val futures =
                partitions.map { partition ->
                    partition.name to
                        executor.submit(
                            Callable {
                                reporter.checkCancelled()
                                digestLogicalPartition(session, partition.name, reporter)
                            },
                        )
                }
            val hashes = LinkedHashMap<String, String>(partitions.size)
            futures.forEach { (name, future) ->
                hashes[name] =
                    try {
                        future.get()
                    } catch (e: ExecutionException) {
                        val cause = e.cause
                        when (cause) {
                            is ArchiveOperationException -> throw cause
                            is RuntimeException -> throw cause
                            else -> throw ArchiveOperationException(
                                ArchiveErrorCodes.IO_ERROR,
                                cause?.message ?: "partition hash failed",
                            )
                        }
                    } catch (e: InterruptedException) {
                        Thread.currentThread().interrupt()
                        throw ArchiveCancelledException()
                    }
            }
            return hashes
        } finally {
            executor.shutdownNow()
        }
    }

    private fun digestLogicalPartition(
        session: SuperImagePacker.SuperStreamSession,
        partition: String,
        reporter: ArchiveTaskReporter,
    ): String {
        val digest = MessageDigest.getInstance("SHA-256")
        session.digestPartition(partition, digest) { reporter.checkCancelled() }
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xFF) }
    }

    private fun extractParallel(
        parsed: ParsedPayload,
        partitions: List<PayloadPartition>,
        temps: Map<String, File>,
        access: PayloadFileDataAccess,
        reporter: ArchiveTaskReporter,
        totalBytes: Long,
        threads: Int,
        verify: Boolean,
    ): Long {
        val blockSize = parsed.manifest.blockSize
        val operations = mutableListOf<ParallelOperation>()
        partitions.forEach { partition ->
            val temp = temps.getValue(partition.name)
            RandomAccessFile(temp, "rw").use { it.setLength(partition.effectiveSize(blockSize)) }
            partition.operations.forEach { operation ->
                operations +=
                    ParallelOperation(
                        partition = partition.name,
                        operation = operation,
                        expectedOutput = operation.outputBytes(blockSize),
                    )
            }
        }
        if (operations.isEmpty()) return 0L
        val written = AtomicLong(0L)
        val sourceChannel =
            try {
                FileChannel.open(access.file.toPath(), StandardOpenOption.READ)
            } catch (e: IOException) {
                throw ArchiveOperationException(ArchiveErrorCodes.IO_ERROR, e.message ?: "Cannot open payload source")
            }
        val outputChannels = mutableMapOf<String, FileChannel>()
        try {
            partitions.forEach { partition ->
                outputChannels[partition.name] =
                    try {
                        FileChannel.open(temps.getValue(partition.name).toPath(), StandardOpenOption.WRITE)
                    } catch (e: IOException) {
                        throw ArchiveOperationException(
                            ArchiveErrorCodes.IO_ERROR,
                            e.message ?: "Cannot open output partition ${partition.name}",
                        )
                    }
            }
            val ordered = operations.sortedByDescending { it.expectedOutput }
            val executor = Executors.newFixedThreadPool(minOf(threads, ordered.size))
            val completion = ExecutorCompletionService<Unit>(executor)
            val futures =
                ordered.map { task ->
                    completion.submit(
                        Callable {
                            reporter.checkCancelled()
                            if (Thread.currentThread().isInterrupted) throw ArchiveCancelledException()
                            executeParallelOperation(
                                task = task,
                                blockSize = blockSize,
                                access = access,
                                sourceChannel = sourceChannel,
                                outputChannel = outputChannels.getValue(task.partition),
                                reporter = reporter,
                                written = written,
                                total = totalBytes,
                                verify = verify,
                            )
                        },
                    )
                }
            try {
                repeat(ordered.size) {
                    try {
                        completion.take().get()
                    } catch (e: ExecutionException) {
                        futures.forEach { it.cancel(true) }
                        val cause = e.cause
                        when (cause) {
                            is ArchiveOperationException -> throw cause
                            is IOException -> throw ArchiveOperationException(
                                ArchiveErrorCodes.IO_ERROR,
                                cause.message ?: "payload extraction failed",
                            )
                            else -> throw ArchiveOperationException(
                                ArchiveErrorCodes.IO_ERROR,
                                cause?.message ?: "payload extraction failed",
                            )
                        }
                    } catch (e: InterruptedException) {
                        futures.forEach { it.cancel(true) }
                        Thread.currentThread().interrupt()
                        throw ArchiveCancelledException()
                    }
                }
            } finally {
                executor.shutdownNow()
                runCatching { executor.awaitTermination(5, TimeUnit.SECONDS) }
            }
        } finally {
            outputChannels.values.forEach { runCatching { it.close() } }
            runCatching { sourceChannel.close() }
        }
        return written.get()
    }

    private fun executeParallelOperation(
        task: ParallelOperation,
        blockSize: Int,
        access: PayloadFileDataAccess,
        sourceChannel: FileChannel,
        outputChannel: FileChannel,
        reporter: ArchiveTaskReporter,
        written: AtomicLong,
        total: Long,
        verify: Boolean,
    ) {
        val partition = task.partition
        val operation = task.operation
        reporter.checkCancelled()
        if (Thread.currentThread().isInterrupted) throw ArchiveCancelledException()
        when {
            operation.type == PayloadOperationType.ZERO || operation.type == PayloadOperationType.DISCARD -> {
                val output = channelExtentOutputStream(blockSize, operation.dstExtents, outputChannel)
                writeZerosAtomic(output, task.expectedOutput, reporter, partition, written, total)
                if (output.written != task.expectedOutput) {
                    throw ArchiveOperationException(
                        ArchiveErrorCodes.INVALID_PAYLOAD,
                        "zero operation output size mismatch for $partition",
                    )
                }
            }
            operation.type.isDataOperation -> {
                val dataOffset =
                    operation.dataOffset
                        ?: throw ArchiveOperationException(ArchiveErrorCodes.INVALID_PAYLOAD, "operation missing data_offset")
                val dataLength =
                    operation.dataLength
                        ?: throw ArchiveOperationException(ArchiveErrorCodes.INVALID_PAYLOAD, "operation missing data_length")
                if (access.dataBaseOffset > Long.MAX_VALUE - dataOffset ||
                    dataLength > Long.MAX_VALUE - access.dataBaseOffset - dataOffset
                ) {
                    throw ArchiveOperationException(ArchiveErrorCodes.INVALID_PAYLOAD, "operation data offset overflow in $partition")
                }
                val bounded =
                    BoundedDigestInputStream(
                        PositionalChannelInputStream(sourceChannel, access.dataBaseOffset + dataOffset),
                        dataLength,
                    )
                val output = channelExtentOutputStream(blockSize, operation.dstExtents, outputChannel)
                if (task.expectedOutput == 0L && dataLength == 0L) {
                    bounded.drain()
                } else {
                    val decoder = openDecoder(operation.type, bounded)
                    try {
                        copyWithProgressAtomic(
                            input = decoder,
                            output = output,
                            reporter = reporter,
                            partition = partition,
                            written = written,
                            total = total,
                        )
                    } finally {
                        bounded.drain()
                        runCatching { decoder.close() }
                    }
                }
                if (output.written != task.expectedOutput) {
                    throw ArchiveOperationException(
                        ArchiveErrorCodes.INVALID_PAYLOAD,
                        "operation output size mismatch for $partition: ${output.written} != ${task.expectedOutput}",
                    )
                }
                if (verify && operation.dataSha256 != null) {
                    val actual = bounded.digestHex()
                    if (!actual.equals(operation.dataSha256, ignoreCase = true)) {
                        throw ArchiveOperationException(
                            ArchiveErrorCodes.HASH_MISMATCH,
                            "data SHA-256 mismatch in $partition",
                        )
                    }
                }
            }
        }
    }

    private fun channelExtentOutputStream(
        blockSize: Int,
        extents: List<PayloadExtent>,
        channel: FileChannel,
    ): ExtentOutputStream =
        ExtentOutputStream(blockSize, extents) { position, data, offset, length ->
            writeChannelFully(channel, position, data, offset, length)
        }

    private fun copyWithProgressAtomic(
        input: InputStream,
        output: ExtentOutputStream,
        reporter: ArchiveTaskReporter,
        partition: String,
        written: AtomicLong,
        total: Long,
        phase: String = "extracting",
    ) {
        val buffer = ByteArray(COPY_BUFFER)
        while (true) {
            reporter.checkCancelled()
            if (Thread.currentThread().isInterrupted) throw ArchiveCancelledException()
            val read = input.read(buffer)
            if (read < 0) break
            if (read == 0) continue
            output.write(buffer, 0, read)
            val current = written.addAndGet(read.toLong())
            reporter.report(
                phase,
                partition = partition,
                current = current,
                total = total,
                message = if (phase == "packing") "Packing $partition" else "Extracting $partition",
            )
        }
    }

    private fun writeZerosAtomic(
        output: ExtentOutputStream,
        bytes: Long,
        reporter: ArchiveTaskReporter,
        partition: String,
        written: AtomicLong,
        total: Long,
    ) {
        if (bytes <= 0L) return
        val zero = ByteArray(minOf(COPY_BUFFER.toLong(), bytes).toInt())
        var remaining = bytes
        while (remaining > 0L) {
            reporter.checkCancelled()
            if (Thread.currentThread().isInterrupted) throw ArchiveCancelledException()
            val n = minOf(remaining, zero.size.toLong()).toInt()
            output.write(zero, 0, n)
            remaining -= n
            val current = written.addAndGet(n.toLong())
            reporter.report(
                "extracting",
                partition = partition,
                current = current,
                total = total,
                message = "Zeroing $partition",
            )
        }
    }

    private class RandomAccessFileInputStream(
        private val source: RandomAccessFile,
    ) : InputStream() {
        override fun read(): Int = source.read()

        override fun read(
            b: ByteArray,
            off: Int,
            len: Int,
        ): Int = source.read(b, off, len)
    }

    private class PositionalChannelInputStream(
        private val channel: FileChannel,
        private var position: Long,
    ) : InputStream() {
        override fun read(): Int {
            val buffer = ByteArray(1)
            return if (read(buffer, 0, 1) < 0) -1 else buffer[0].toInt() and 0xFF
        }

        override fun read(
            b: ByteArray,
            off: Int,
            len: Int,
        ): Int {
            if (len == 0) return 0
            while (true) {
                val buffer = ByteBuffer.wrap(b, off, len)
                val read = channel.read(buffer, position)
                if (read < 0) return -1
                if (read > 0) {
                    position += read
                    return read
                }
                if (Thread.currentThread().isInterrupted) throw ArchiveCancelledException()
            }
        }
    }

    private fun writeChannelFully(
        channel: FileChannel,
        position: Long,
        data: ByteArray,
        offset: Int,
        length: Int,
    ) {
        var current = position
        var sourceOffset = offset
        var remaining = length
        while (remaining > 0) {
            val written = channel.write(ByteBuffer.wrap(data, sourceOffset, remaining), current)
            if (written <= 0) throw IOException("Cannot write output during payload extraction")
            current += written.toLong()
            sourceOffset += written
            remaining -= written
        }
    }

    private fun parse(source: PayloadSource): ParsedPayload {

        try {
            source.openStream().use { input ->
                val header = readExact(input, HEADER_SIZE.toInt())
                if (!header.copyOfRange(0, 4).contentEquals(byteArrayOf('C'.code.toByte(), 'r'.code.toByte(), 'A'.code.toByte(), 'U'.code.toByte()))) {
                    throw ArchiveOperationException(ArchiveErrorCodes.INVALID_PAYLOAD, "payload.bin magic is not CrAU")
                }
                val headerBuffer = ByteBuffer.wrap(header).order(ByteOrder.BIG_ENDIAN)
                headerBuffer.position(4)
                val version = headerBuffer.long
                if (version != 2L) {
                    throw ArchiveOperationException(
                        ArchiveErrorCodes.UNSUPPORTED_PAYLOAD,
                        "只支持 payload major version 2（当前 $version）",
                    )
                }
                val manifestSize = headerBuffer.long
                val signatureSize = headerBuffer.int.toLong() and 0xFFFFFFFFL
                if (manifestSize <= 0L || manifestSize > MAX_MANIFEST_SIZE || manifestSize > source.length) {
                    throw ArchiveOperationException(ArchiveErrorCodes.INVALID_PAYLOAD, "invalid payload manifest size: $manifestSize")
                }
                val dataBlobOffset = HEADER_SIZE + manifestSize + signatureSize
                if (dataBlobOffset < HEADER_SIZE || dataBlobOffset > source.length) {
                    throw ArchiveOperationException(ArchiveErrorCodes.INVALID_PAYLOAD, "payload data offset exceeds file size")
                }
                val manifestBytes = readExact(input, manifestSize.toInt())
                val manifest =
                    try {
                        PayloadManifestParser.parse(manifestBytes)
                    } catch (e: IOException) {
                        throw ArchiveOperationException(
                            ArchiveErrorCodes.INVALID_PAYLOAD,
                            "Cannot parse payload manifest: ${e.message ?: "malformed protobuf"}",
                        )
                    }
                return ParsedPayload(
                    source = source,
                    version = version.toInt(),
                    manifest = manifest,
                    dataBlobOffset = dataBlobOffset,
                )
            }
        } catch (e: ArchiveOperationException) {
            throw e
        } catch (e: IOException) {
            throw ArchiveOperationException(ArchiveErrorCodes.INVALID_PAYLOAD, e.message ?: "payload read failed")
        }
    }

    private fun validatePartition(
        partition: PayloadPartition,
        blockSize: Int,
        sourceLength: Long,
        dataBlobOffset: Long,
    ) {
        if (partition.name.isBlank() || !partition.name.matches(Regex("[A-Za-z0-9_.-]+")) || partition.name.length > 96) {
            throw ArchiveOperationException(ArchiveErrorCodes.INVALID_PAYLOAD, "invalid partition name: ${partition.name}")
        }
        if (partition.hasUnsupportedOperations) {
            throw ArchiveOperationException(
                ArchiveErrorCodes.UNSUPPORTED_PAYLOAD,
                "partition ${partition.name} contains unsupported operations",
            )
        }
        val partitionSize = partition.effectiveSize(blockSize)
        if (partitionSize < 0L) {
            throw ArchiveOperationException(ArchiveErrorCodes.INVALID_PAYLOAD, "invalid partition size: ${partition.name}")
        }
        val intervals = mutableListOf<LongRange>()
        partition.operations.forEach { op ->
            if (!op.type.supportsFullOta) {
                throw ArchiveOperationException(
                    ArchiveErrorCodes.UNSUPPORTED_PAYLOAD,
                    "partition ${partition.name} contains ${op.type.label}",
                )
            }
            op.dstExtents.forEach { extent ->
                if (extent.startBlock < 0L || extent.numBlocks < 0L) {
                    throw ArchiveOperationException(ArchiveErrorCodes.INVALID_PAYLOAD, "negative extent in ${partition.name}")
                }
                val endBlock =
                    if (extent.numBlocks > Long.MAX_VALUE - extent.startBlock) {
                        throw ArchiveOperationException(ArchiveErrorCodes.INVALID_PAYLOAD, "extent overflow in ${partition.name}")
                    } else {
                        extent.startBlock + extent.numBlocks
                    }
                val startByte = extent.startBlock * blockSize.toLong()
                val endByte = endBlock * blockSize.toLong()
                if (startByte < 0L || endByte < startByte || endByte > partitionSize) {
                    throw ArchiveOperationException(
                        ArchiveErrorCodes.INVALID_PAYLOAD,
                        "extent out of range in ${partition.name}",
                    )
                }
                if (extent.numBlocks > 0L) intervals += startByte until endByte
            }
            if (op.type.isDataOperation) {
                val dataOffset = op.dataOffset
                val dataLength = op.dataLength
                if (dataOffset == null || dataLength == null || dataOffset < 0L || dataLength < 0L) {
                    throw ArchiveOperationException(ArchiveErrorCodes.INVALID_PAYLOAD, "invalid data range in ${partition.name}")
                }
                val expectedOutput = op.outputBytes(blockSize)
                if (expectedOutput > 0L && dataLength == 0L) {
                    throw ArchiveOperationException(ArchiveErrorCodes.INVALID_PAYLOAD, "empty data blob in ${partition.name}")
                }
                val end =
                    if (dataLength > Long.MAX_VALUE - dataOffset ||
                        dataOffset > Long.MAX_VALUE - dataBlobOffset ||
                        dataLength > Long.MAX_VALUE - dataBlobOffset - dataOffset
                    ) {
                        throw ArchiveOperationException(ArchiveErrorCodes.INVALID_PAYLOAD, "data range overflow in ${partition.name}")
                    } else {
                        dataBlobOffset + dataOffset + dataLength
                    }
                if (end > sourceLength) {
                    throw ArchiveOperationException(ArchiveErrorCodes.INVALID_PAYLOAD, "data range exceeds payload in ${partition.name}")
                }
            }
        }
        intervals.sortBy { it.first }
        for (i in 1 until intervals.size) {
            if (intervals[i].first < intervals[i - 1].last) {
                throw ArchiveOperationException(ArchiveErrorCodes.INVALID_PAYLOAD, "overlapping output extents in ${partition.name}")
            }
        }
    }

    private fun openDecoder(
        type: PayloadOperationType,
        input: InputStream,
    ): InputStream =
        when (type) {
            PayloadOperationType.REPLACE -> input
            PayloadOperationType.REPLACE_BZ -> BZip2CompressorInputStream(input, true)
            PayloadOperationType.REPLACE_XZ ->
                if (NativeXz.isAvailable) NativeXzInputStream(input) else XZInputStream(input)
            PayloadOperationType.ZSTD -> ZstdInputStream(input)
            else -> throw ArchiveOperationException(
                ArchiveErrorCodes.UNSUPPORTED_PAYLOAD,
                "Unsupported payload operation: ${type.label}",
            )
        }

    private fun copyWithProgress(
        input: InputStream,
        output: ExtentOutputStream,
        reporter: ArchiveTaskReporter,
        partition: String,
        current: Long,
        total: Long,
        onBytes: (Long) -> Unit,
    ) {
        val buffer = ByteArray(COPY_BUFFER)
        var currentBytes = current
        while (true) {
            reporter.checkCancelled()
            val read = input.read(buffer)
            if (read < 0) break
            if (read == 0) continue
            output.write(buffer, 0, read)
            currentBytes += read
            onBytes(read.toLong())
            reporter.report(
                "extracting",
                partition = partition,
                current = currentBytes,
                total = total,
                message = "Extracting $partition",
            )
        }
    }

    private fun writeZeros(
        output: ExtentOutputStream,
        bytes: Long,
        reporter: ArchiveTaskReporter,
        partition: String,
        current: Long,
        total: Long,
        onBytes: (Long) -> Unit,
    ) {
        if (bytes <= 0L) return
        val zero = ByteArray(minOf(COPY_BUFFER.toLong(), bytes).toInt())
        var remaining = bytes
        var currentBytes = current
        while (remaining > 0L) {
            reporter.checkCancelled()
            val n = minOf(remaining, zero.size.toLong()).toInt()
            output.write(zero, 0, n)
            remaining -= n
            currentBytes += n
            onBytes(n.toLong())
            reporter.report(
                "extracting",
                partition = partition,
                current = currentBytes,
                total = total,
                message = "Zeroing $partition",
            )
        }
    }

    private fun outputName(partition: String): String = "$partition.img"

    /**
     * Hashes the extracted partition files with up to [ArchiveConcurrency.MAX_THREADS]
     * workers. The final integrity pass is CPU-bound SHA-256 over data that is
     * already in the page cache, so hashing partitions in parallel shortens the
     * tail of every multi-partition extraction without changing any verification
     * semantics (every byte is still hashed and compared).
     */
    private fun hashPartitionsInParallel(
        partitions: List<PayloadPartition>,
        temps: Map<String, File>,
        reporter: ArchiveTaskReporter,
    ): Map<String, String> {
        if (partitions.size <= 1) {
            val only = partitions.firstOrNull() ?: return emptyMap()
            reporter.checkCancelled()
            return mapOf(only.name to sha256File(temps.getValue(only.name)))
        }
        val workers = minOf(ArchiveConcurrency.MAX_THREADS, partitions.size).coerceAtLeast(1)
        val executor = Executors.newFixedThreadPool(workers)
        try {
            val futures =
                partitions.map { partition ->
                    partition.name to
                        executor.submit(
                            Callable {
                                reporter.checkCancelled()
                                sha256File(temps.getValue(partition.name))
                            },
                        )
                }
            val hashes = LinkedHashMap<String, String>(partitions.size)
            futures.forEach { (name, future) ->
                hashes[name] =
                    try {
                        future.get()
                    } catch (e: ExecutionException) {
                        val cause = e.cause
                        when (cause) {
                            is ArchiveOperationException -> throw cause
                            is RuntimeException -> throw cause
                            else -> throw ArchiveOperationException(
                                ArchiveErrorCodes.IO_ERROR,
                                cause?.message ?: "partition hash failed",
                            )
                        }
                    } catch (e: InterruptedException) {
                        Thread.currentThread().interrupt()
                        throw ArchiveCancelledException()
                    }
            }
            return hashes
        } finally {
            executor.shutdownNow()
        }
    }

    private fun sha256File(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buffer = ByteArray(COPY_BUFFER)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xFF) }
    }

    private fun commitTemp(
        temp: File,
        dest: File,
    ): Boolean {
        if (dest.exists() && dest.isDirectory) return false
        if (temp.renameTo(dest)) return true
        return runCatching {
            temp.copyTo(dest, overwrite = true)
            temp.delete()
            true
        }.getOrDefault(false)
    }

    private fun readExact(
        input: InputStream,
        size: Int,
    ): ByteArray {
        val result = ByteArray(size)
        var offset = 0
        while (offset < size) {
            val read = input.read(result, offset, size - offset)
            if (read < 0) throw EOFException("Unexpected end of payload")
            offset += read
        }
        return result
    }

    private fun skipFully(
        input: InputStream,
        bytes: Long,
    ) {
        var remaining = bytes
        while (remaining > 0L) {
            val skipped = input.skip(remaining)
            if (skipped > 0L) {
                remaining -= skipped
            } else {
                if (input.read() < 0) throw EOFException("Unexpected end of payload while seeking")
                remaining--
            }
        }
    }

    private data class DataOperation(
        val partition: PayloadPartition,
        val operation: PayloadOperation,
        val raf: RandomAccessFile,
        val expectedOutput: Long,
    )

    private data class ParallelOperation(
        val partition: String,
        val operation: PayloadOperation,
        val expectedOutput: Long,
    )

    private class BoundedDigestInputStream(
        private val input: InputStream,
        private var remaining: Long,
    ) : InputStream() {
        private val digest = MessageDigest.getInstance("SHA-256")

        override fun read(): Int {
            if (remaining <= 0L) return -1
            val value = input.read()
            if (value >= 0) {
                digest.update(value.toByte())
                remaining--
            }
            return value
        }

        override fun read(
            b: ByteArray,
            off: Int,
            len: Int,
        ): Int {
            if (remaining <= 0L) return -1
            val want = minOf(len.toLong(), remaining).toInt()
            val read = input.read(b, off, want)
            if (read > 0) {
                digest.update(b, off, read)
                remaining -= read
            }
            return read
        }

        fun drain() {
            val buffer = ByteArray(COPY_BUFFER)
            while (remaining > 0L) {
                val read = read(buffer)
                if (read < 0) break
            }
            if (remaining > 0L) {
                throw EOFException("Truncated operation data (remaining=$remaining)")
            }
        }

        fun digestHex(): String = digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xFF) }
    }

    private class ExtentOutputStream(
        private val blockSize: Int,
        private val extents: List<PayloadExtent>,
        private val writeAt: (Long, ByteArray, Int, Int) -> Unit,
    ) : OutputStream() {
        constructor(
            raf: RandomAccessFile,
            blockSize: Int,
            extents: List<PayloadExtent>,
        ) : this(
            blockSize,
            extents,
            { position, data, offset, length ->
                raf.seek(position)
                raf.write(data, offset, length)
            },
        )

        private var extentIndex = 0
        private var offsetInExtent = 0L
        var written: Long = 0L
            private set

        override fun write(b: Int) {
            write(byteArrayOf(b.toByte()), 0, 1)
        }

        override fun write(
            b: ByteArray,
            off: Int,
            len: Int,
        ) {
            var offset = off
            var remaining = len
            while (remaining > 0) {
                while (extentIndex < extents.size) {
                    val size = extents[extentIndex].numBlocks * blockSize.toLong()
                    if (offsetInExtent < size) break
                    extentIndex++
                    offsetInExtent = 0L
                }
                if (extentIndex >= extents.size) throw IOException("output exceeds destination extents")
                val extent = extents[extentIndex]
                val extentSize = extent.numBlocks * blockSize.toLong()
                val available = extentSize - offsetInExtent
                val take = minOf(remaining.toLong(), available).toInt()
                writeAt(extent.startBlock * blockSize.toLong() + offsetInExtent, b, offset, take)
                offset += take
                remaining -= take
                offsetInExtent += take
                written += take
            }
        }
    }
}
