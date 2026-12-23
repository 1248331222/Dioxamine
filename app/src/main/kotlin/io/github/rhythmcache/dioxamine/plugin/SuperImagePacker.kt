package io.github.rhythmcache.dioxamine.plugin

import java.io.BufferedOutputStream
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
import java.security.DigestOutputStream
import java.security.MessageDigest

internal object SuperImagePacker {
    private const val SECTOR_SIZE = 512L
    private const val BLOCK_SIZE = 4096
    private const val ALIGNMENT = 1024L * 1024L
    private const val GEOMETRY_OFFSET = 4096L
    private const val GEOMETRY_SIZE = 52
    private const val GEOMETRY_BLOCK_SIZE = 4096
    private const val METADATA_START = 12288L
    private const val HEADER_SIZE = 256
    private const val PARTITION_ENTRY_SIZE = 52
    private const val EXTENT_ENTRY_SIZE = 24
    private const val GROUP_ENTRY_SIZE = 48
    private const val BLOCK_DEVICE_ENTRY_SIZE = 64
    private const val MAX_PREFIX_SIZE = 64L * 1024L * 1024L
    private const val MAX_RAW_CHUNK_BYTES = 64L * 1024L * 1024L
    private const val COPY_BUFFER = 1024 * 1024

    private const val GEOMETRY_MAGIC = 0x616C4467
    private const val HEADER_MAGIC = 0x414C5030
    private const val HEADER_FLAG_VIRTUAL_AB = 1
    private const val PARTITION_ATTR_READONLY = 1
    private const val SPARSE_MAGIC: Int = 0xED26FF3A.toInt()
    private const val SPARSE_HEADER_SIZE = 28
    private const val SPARSE_CHUNK_HEADER_SIZE = 12
    private const val SPARSE_RAW = 0xCAC1
    private const val SPARSE_DONT_CARE = 0xCAC3

    fun pack(
        options: SuperPackOptions,
        reporter: ArchiveTaskReporter,
    ): SuperPackResult {
        val layout = buildLayout(options)
        val output = options.outputPath.absoluteFile
        if (output.exists() && output.isDirectory) {
            throw ArchiveOperationException(ArchiveErrorCodes.INVALID_ARGUMENT, "Output path is a directory: ${output.absolutePath}")
        }
        if (output.exists() && !options.overwrite) {
            throw ArchiveOperationException(ArchiveErrorCodes.OUTPUT_EXISTS, "Output already exists: ${output.absolutePath}")
        }
        output.parentFile?.let { parent ->
            if (!parent.exists() && !parent.mkdirs() && !parent.isDirectory) {
                throw ArchiveOperationException(ArchiveErrorCodes.INVALID_ARGUMENT, "Cannot create output directory: ${parent.absolutePath}")
            }
        }
        val totalImageBytes = layout.images.sumOf { it.size }
        reporter.report("checking", total = totalImageBytes, message = "Checking super parameters", force = true)
        val temp = File.createTempFile("super-${output.name}.", ".part", output.parentFile ?: File("."))
        try {
            val sha: String
            val chunks: Long
            if (options.sparse) {
                sha = writeSparse(temp, layout, reporter, totalImageBytes)
                chunks = layout.chunks.size.toLong()
            } else {
                sha = writeRaw(temp, layout, reporter, totalImageBytes)
                chunks = 0L
            }
            if (!options.sparse && temp.length() != options.superSize) {
                throw ArchiveOperationException(ArchiveErrorCodes.INVALID_SUPER, "Raw super size mismatch")
            }
            reporter.report(
                "verifying",
                current = 0L,
                total = totalImageBytes,
                message = "Verifying super image",
                force = true,
            )
            verifyOutput(temp, layout, options.verify, reporter, totalImageBytes)
            reporter.checkCancelled()
            if (!commitTemp(temp, output)) {
                throw ArchiveOperationException(ArchiveErrorCodes.INVALID_ARGUMENT, "Cannot replace ${output.absolutePath}")
            }
            reporter.report("done", current = totalImageBytes, total = totalImageBytes, message = "Done", force = true)
            return SuperPackResult(
                path = output.absolutePath,
                size = output.length(),
                rawSize = options.superSize,
                sparse = options.sparse,
                chunks = chunks,
                totalBlocks = options.superSize / BLOCK_SIZE,
                sha256 = sha,
                partitions =
                    layout.images.map { image ->
                        SuperPackPartitionResult(
                            name = image.name,
                            slot = options.slot,
                            startSector = image.startSector,
                            sectors = image.sectors,
                            bytes = image.size,
                            source = image.image.file.absolutePath,
                        )
                    },
                warnings = layout.warnings,
            )
        } finally {
            if (temp.exists()) runCatching { temp.delete() }
        }
    }

    private fun buildLayout(options: SuperPackOptions): SuperLayout {
        if (options.slot != "a") {
            throw ArchiveOperationException(ArchiveErrorCodes.INVALID_ARGUMENT, "superPack only supports slot a")
        }
        if (options.superSize <= 0L || options.superSize % BLOCK_SIZE != 0L) {
            throw ArchiveOperationException(ArchiveErrorCodes.INVALID_SUPER, "superSize must be a positive multiple of 4096")
        }
        if (options.groupMaxA < 0L || options.groupMaxB < 0L) {
            throw ArchiveOperationException(ArchiveErrorCodes.INVALID_SUPER, "group limits cannot be negative")
        }
        if (options.metadataMaxSize <= 0 || options.metadataMaxSize % SECTOR_SIZE.toInt() != 0) {
            throw ArchiveOperationException(ArchiveErrorCodes.INVALID_SUPER, "metadataMaxSize must be a positive multiple of 512")
        }
        if (options.metadataSlotCount <= 0) {
            throw ArchiveOperationException(ArchiveErrorCodes.INVALID_SUPER, "metadataSlotCount must be positive")
        }
        if (options.logicalBlockSize != BLOCK_SIZE) {
            throw ArchiveOperationException(ArchiveErrorCodes.INVALID_SUPER, "logicalBlockSize must be 4096")
        }
        parseHeaderVersion(options.headerVersion)
        if (options.images.isEmpty()) {
            throw ArchiveOperationException(ArchiveErrorCodes.INVALID_SUPER, "images cannot be empty")
        }
        val outputCanonical = runCatching { options.outputPath.absoluteFile.canonicalFile }.getOrNull()
        val names = mutableSetOf<String>()
        val warnings = mutableListOf<String>()
        var groupBytes = 0L
        options.images.forEach { image ->
            if (!image.partition.matches(Regex("[A-Za-z0-9_]+")) || image.partition.endsWith("_a") || image.partition.endsWith("_b")) {
                throw ArchiveOperationException(
                    ArchiveErrorCodes.INVALID_ARGUMENT,
                    "Invalid logical partition name: ${image.partition}",
                )
            }
            if (!names.add(image.partition)) {
                throw ArchiveOperationException(ArchiveErrorCodes.INVALID_ARGUMENT, "Duplicate logical partition: ${image.partition}")
            }
            if ("${image.partition}_a".toByteArray(Charsets.US_ASCII).size >= 36) {
                throw ArchiveOperationException(ArchiveErrorCodes.INVALID_ARGUMENT, "Partition name is too long: ${image.partition}")
            }
            if (!image.file.isFile) {
                throw ArchiveOperationException(ArchiveErrorCodes.INVALID_ARGUMENT, "Image does not exist: ${image.file.absolutePath}")
            }
            if (outputCanonical != null) {
                val imageCanonical = runCatching { image.file.canonicalFile }.getOrNull()
                if (imageCanonical == outputCanonical) {
                    throw ArchiveOperationException(ArchiveErrorCodes.INVALID_ARGUMENT, "Output cannot overwrite an input image")
                }
            }
            val size = image.file.length()
            if (size <= 0L || size % SECTOR_SIZE != 0L) {
                throw ArchiveOperationException(
                    ArchiveErrorCodes.INVALID_SUPER,
                    "Image size must be a positive multiple of 512: ${image.file.absolutePath}",
                )
            }
            if (!hasAvbFooter(image.file)) {
                warnings += "${image.partition} 最后 64 字节不是 AVBf"
            }
            groupBytes += size
        }
        if (options.groupMaxA > 0L && groupBytes > options.groupMaxA) {
            throw ArchiveOperationException(
                ArchiveErrorCodes.INVALID_SUPER,
                "Partitions exceed main_a group limit: $groupBytes > ${options.groupMaxA}",
            )
        }
        val partitionCount = options.images.size * 2
        val extentCount = options.images.size
        val tablesSize =
            partitionCount * PARTITION_ENTRY_SIZE +
                extentCount * EXTENT_ENTRY_SIZE +
                3 * GROUP_ENTRY_SIZE +
                BLOCK_DEVICE_ENTRY_SIZE
        if (HEADER_SIZE + tablesSize > options.metadataMaxSize) {
            throw ArchiveOperationException(ArchiveErrorCodes.INVALID_SUPER, "metadataMaxSize is too small for tables")
        }
        val metadataEnd = METADATA_START + 2L * options.metadataSlotCount * options.metadataMaxSize
        if (metadataEnd > MAX_PREFIX_SIZE) {
            throw ArchiveOperationException(ArchiveErrorCodes.INVALID_SUPER, "metadata area is too large")
        }
        val rawPrefixEnd = alignUp(metadataEnd, BLOCK_SIZE.toLong())
        val dataStart = alignUp(metadataEnd, ALIGNMENT)
        if (dataStart > options.superSize) {
            throw ArchiveOperationException(ArchiveErrorCodes.INVALID_SUPER, "superSize is too small for metadata")
        }
        val totalBlocks = options.superSize / BLOCK_SIZE
        if (totalBlocks > 0xFFFFFFFFL) {
            throw ArchiveOperationException(ArchiveErrorCodes.INVALID_SUPER, "superSize is too large for Android sparse")
        }
        var nextStartSector = dataStart / SECTOR_SIZE
        val layouts = mutableListOf<ImageLayout>()
        options.images.forEach { image ->
            val size = image.file.length()
            val sectors = size / SECTOR_SIZE
            val startSector = alignUpSector(nextStartSector)
            val endSector = startSector + sectors
            if (endSector > Long.MAX_VALUE / SECTOR_SIZE || endSector * SECTOR_SIZE > options.superSize) {
                throw ArchiveOperationException(ArchiveErrorCodes.INVALID_SUPER, "Partition ${image.partition} exceeds superSize")
            }
            val rawBlocks = (size + BLOCK_SIZE - 1L) / BLOCK_SIZE
            layouts +=
                ImageLayout(
                    image = image,
                    name = "${image.partition}_a",
                    size = size,
                    sectors = sectors,
                    startSector = startSector,
                    startBlock = startSector / 8L,
                    rawBlocks = rawBlocks,
                )
            nextStartSector = endSector
        }
        val geometry = buildGeometry(options)
        val tables = buildTables(options, layouts, tablesSize, dataStart)
        val tablesChecksum = sha256(tables)
        val header = buildHeader(tablesSize, tablesChecksum, options.virtualAb, partitionCount, extentCount)
        val metadataSlot = ByteArray(options.metadataMaxSize)
        System.arraycopy(header, 0, metadataSlot, 0, header.size)
        System.arraycopy(tables, 0, metadataSlot, HEADER_SIZE, tables.size)
        val prefix = buildPrefix(options, geometry, metadataSlot, rawPrefixEnd)
        val chunks =
            if (options.sparse) {
                buildChunks(layouts, prefix, dataStart, totalBlocks)
            } else {
                emptyList()
            }
        return SuperLayout(
            options = options,
            images = layouts,
            metadataMaxSize = options.metadataMaxSize,
            metadataSlotCount = options.metadataSlotCount,
            tablesSize = tablesSize,
            dataStart = dataStart,
            geometry = geometry,
            metadataSlot = metadataSlot,
            prefix = prefix,
            chunks = chunks,
            totalBlocks = totalBlocks,
            warnings = warnings,
        )
    }

    private fun parseHeaderVersion(version: String) {
        val parts = version.split('.')
        if (parts.size != 2 || parts[0].toIntOrNull() != 10 || parts[1].toIntOrNull() != 2) {
            throw ArchiveOperationException(ArchiveErrorCodes.INVALID_SUPER, "Only super header version 10.2 is supported")
        }
    }

    private fun buildGeometry(options: SuperPackOptions): ByteArray {
        val geometry = ByteArray(GEOMETRY_SIZE)
        val buffer = ByteBuffer.wrap(geometry).order(ByteOrder.LITTLE_ENDIAN)
        buffer.putInt(GEOMETRY_MAGIC)
        buffer.putInt(GEOMETRY_SIZE)
        buffer.put(ByteArray(32))
        buffer.putInt(options.metadataMaxSize)
        buffer.putInt(options.metadataSlotCount)
        buffer.putInt(options.logicalBlockSize)
        val checksumInput = geometry.copyOf()
        checksumInput.fill(0.toByte(), 8, 40)
        System.arraycopy(sha256(checksumInput), 0, geometry, 8, 32)
        return geometry
    }

    private fun buildTables(
        options: SuperPackOptions,
        images: List<ImageLayout>,
        tablesSize: Int,
        dataStart: Long,
    ): ByteArray {
        val tables = ByteArray(tablesSize)
        val buffer = ByteBuffer.wrap(tables).order(ByteOrder.LITTLE_ENDIAN)
        images.forEachIndexed { index, image ->
            writePartitionEntry(buffer, image.name, index.toLong(), 1, 1)
            writePartitionEntry(buffer, "${image.image.partition}_b", (index + 1).toLong(), 0, 2)
        }
        images.forEach { image ->
            buffer.putLong(image.sectors)
            buffer.putInt(0)
            buffer.putLong(image.startSector)
            buffer.putInt(0)
        }
        writeGroupEntry(buffer, "default", 0L, 0L)
        writeGroupEntry(buffer, "main_a", 0L, options.groupMaxA)
        writeGroupEntry(buffer, "main_b", 0L, options.groupMaxB)
        buffer.putLong(dataStart / SECTOR_SIZE)
        buffer.putInt(ALIGNMENT.toInt())
        buffer.putInt(0)
        buffer.putLong(options.superSize)
        writeName(buffer, "super")
        buffer.putInt(0)
        check(buffer.position() == tablesSize) { "Internal error: super tables size mismatch" }
        return tables
    }

    private fun buildHeader(
        tablesSize: Int,
        tablesChecksum: ByteArray,
        virtualAb: Boolean,
        partitionCount: Int,
        extentCount: Int,
    ): ByteArray {
        val partitionsOffset = 0
        val extentsOffset = partitionCount * PARTITION_ENTRY_SIZE
        val groupsOffset = extentsOffset + extentCount * EXTENT_ENTRY_SIZE
        val blockDevicesOffset = groupsOffset + 3 * GROUP_ENTRY_SIZE
        val header = ByteArray(HEADER_SIZE)
        val buffer = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
        buffer.putInt(HEADER_MAGIC)
        buffer.putShort(10.toShort())
        buffer.putShort(2.toShort())
        buffer.putInt(HEADER_SIZE)
        buffer.put(ByteArray(32))
        buffer.putInt(tablesSize)
        buffer.put(tablesChecksum)
        buffer.putInt(partitionsOffset)
        buffer.putInt(partitionCount)
        buffer.putInt(PARTITION_ENTRY_SIZE)
        buffer.putInt(extentsOffset)
        buffer.putInt(extentCount)
        buffer.putInt(EXTENT_ENTRY_SIZE)
        buffer.putInt(groupsOffset)
        buffer.putInt(3)
        buffer.putInt(GROUP_ENTRY_SIZE)
        buffer.putInt(blockDevicesOffset)
        buffer.putInt(1)
        buffer.putInt(BLOCK_DEVICE_ENTRY_SIZE)
        buffer.putInt(if (virtualAb) HEADER_FLAG_VIRTUAL_AB else 0)
        buffer.put(ByteArray(124))
        check(buffer.position() == HEADER_SIZE)
        val checksumInput = header.copyOf()
        checksumInput.fill(0.toByte(), 12, 44)
        System.arraycopy(sha256(checksumInput), 0, header, 12, 32)
        return header
    }

    private fun buildPrefix(
        options: SuperPackOptions,
        geometry: ByteArray,
        metadataSlot: ByteArray,
        rawPrefixEnd: Long,
    ): ByteArray {
        val prefix = ByteArray(rawPrefixEnd.toInt())
        System.arraycopy(geometry, 0, prefix, GEOMETRY_OFFSET.toInt(), geometry.size)
        System.arraycopy(geometry, 0, prefix, GEOMETRY_OFFSET.toInt() + GEOMETRY_BLOCK_SIZE, geometry.size)
        val primaryStart = METADATA_START
        val backupStart = METADATA_START + options.metadataSlotCount.toLong() * options.metadataMaxSize
        for (i in 0 until options.metadataSlotCount) {
            val primary = (primaryStart + i.toLong() * options.metadataMaxSize).toInt()
            val backup = (backupStart + i.toLong() * options.metadataMaxSize).toInt()
            System.arraycopy(metadataSlot, 0, prefix, primary, metadataSlot.size)
            System.arraycopy(metadataSlot, 0, prefix, backup, metadataSlot.size)
        }
        return prefix
    }

    private fun buildChunks(
        images: List<ImageLayout>,
        prefix: ByteArray,
        dataStart: Long,
        totalBlocks: Long,
    ): List<ChunkSpec> {
        val chunks = mutableListOf<ChunkSpec>()
        val prefixBlocks = prefix.size.toLong() / BLOCK_SIZE
        if (prefixBlocks > 0L) {
            chunks += ChunkSpec(type = SPARSE_RAW, blocks = prefixBlocks, prefix = prefix)
        }
        var currentBlock = prefixBlocks
        val dataStartBlock = dataStart / BLOCK_SIZE
        if (currentBlock < dataStartBlock) {
            chunks += ChunkSpec(type = SPARSE_DONT_CARE, blocks = dataStartBlock - currentBlock)
            currentBlock = dataStartBlock
        }
        images.forEach { image ->
            if (currentBlock < image.startBlock) {
                chunks += ChunkSpec(type = SPARSE_DONT_CARE, blocks = image.startBlock - currentBlock)
                currentBlock = image.startBlock
            }
            var remaining = image.size
            var fileOffset = 0L
            var imageBlocks = 0L
            while (remaining > 0L) {
                val dataLength = minOf(remaining, MAX_RAW_CHUNK_BYTES)
                val blocks = (dataLength + BLOCK_SIZE - 1L) / BLOCK_SIZE
                chunks +=
                    ChunkSpec(
                        type = SPARSE_RAW,
                        blocks = blocks,
                        image = image,
                        fileOffset = fileOffset,
                        dataLength = dataLength,
                    )
                remaining -= dataLength
                fileOffset += dataLength
                imageBlocks += blocks
            }
            currentBlock += imageBlocks
        }
        if (currentBlock < totalBlocks) {
            chunks += ChunkSpec(type = SPARSE_DONT_CARE, blocks = totalBlocks - currentBlock)
            currentBlock = totalBlocks
        }
        if (currentBlock != totalBlocks) {
            throw ArchiveOperationException(ArchiveErrorCodes.INVALID_SUPER, "Internal error: sparse block coverage mismatch")
        }
        return chunks
    }

    private fun writeSparse(
        temp: File,
        layout: SuperLayout,
        reporter: ArchiveTaskReporter,
        totalImageBytes: Long,
    ): String {
        val digest = MessageDigest.getInstance("SHA-256")
        var current = 0L
        DigestOutputStream(BufferedOutputStream(FileOutputStream(temp)), digest).use { output ->
            output.write(sparseHeader(layout.totalBlocks, layout.chunks.size.toLong()))
            layout.chunks.forEach { chunk ->
                reporter.checkCancelled()
                val totalSize =
                    when (chunk.type) {
                        SPARSE_RAW -> SPARSE_CHUNK_HEADER_SIZE + chunk.blocks * BLOCK_SIZE
                        SPARSE_DONT_CARE -> SPARSE_CHUNK_HEADER_SIZE.toLong()
                        else -> throw ArchiveOperationException(ArchiveErrorCodes.INVALID_SUPER, "Unknown sparse chunk type")
                    }
                output.write(sparseChunkHeader(chunk.type, chunk.blocks, totalSize))
                when {
                    chunk.prefix != null -> output.write(chunk.prefix)
                    chunk.image != null -> {
                        val image = chunk.image
                        current =
                            copyImageRange(
                                image.image.file,
                                chunk.fileOffset,
                                chunk.dataLength,
                                output,
                                reporter,
                                current,
                                totalImageBytes,
                                image.image.partition,
                            )
                        val padding = chunk.blocks * BLOCK_SIZE - chunk.dataLength
                        if (padding > 0L) writeZeros(output, padding, reporter)
                    }
                }
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xFF) }
    }

    private fun writeRaw(
        temp: File,
        layout: SuperLayout,
        reporter: ArchiveTaskReporter,
        totalImageBytes: Long,
    ): String {
        val digest = MessageDigest.getInstance("SHA-256")
        var current = 0L
        val zeroBuffer = ByteArray(COPY_BUFFER)
        RandomAccessFile(temp, "rw").use { output ->
            output.setLength(layout.options.superSize)
            output.seek(0L)
            output.write(layout.prefix)
            digest.update(layout.prefix)
            var filePosition = layout.prefix.size.toLong()
            val adapter = RandomAccessFileOutputStream(output)
            layout.images.sortedBy { it.startSector }.forEach { image ->
                reporter.checkCancelled()
                val start = image.startSector * SECTOR_SIZE
                if (start > filePosition) {
                    digestZeros(digest, start - filePosition, zeroBuffer)
                    filePosition = start
                }
                output.seek(start)
                current =
                    copyImageRange(
                        image.image.file,
                        0L,
                        image.size,
                        DigestOutputStream(adapter, digest),
                        reporter,
                        current,
                        totalImageBytes,
                        image.image.partition,
                    )
                filePosition += image.size
            }
            val end = layout.options.superSize
            if (filePosition < end) {
                digestZeros(digest, end - filePosition, zeroBuffer)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xFF) }
    }

    /**
     * Feeds [bytes] zero bytes into [digest] without touching the output file.
     * The raw image is pre-sized with [RandomAccessFile.setLength], so gaps are
     * holes that read back as zeros; hashing them keeps the reported SHA-256
     * identical to a plain read of the finished file, while avoiding a second
     * full-file read.
     */
    private fun digestZeros(
        digest: MessageDigest,
        bytes: Long,
        zeroBuffer: ByteArray,
    ) {
        var remaining = bytes
        while (remaining > 0L) {
            val n = minOf(remaining, zeroBuffer.size.toLong()).toInt()
            digest.update(zeroBuffer, 0, n)
            remaining -= n
        }
    }

    private fun copyImageRange(
        source: File,
        fileOffset: Long,
        length: Long,
        output: OutputStream,
        reporter: ArchiveTaskReporter,
        startCurrent: Long,
        total: Long,
        partition: String,
    ): Long {
        var current = startCurrent
        FileInputStream(source).use { input ->
            skipFully(input, fileOffset)
            val buffer = ByteArray(COPY_BUFFER)
            var remaining = length
            while (remaining > 0L) {
                reporter.checkCancelled()
                val read = input.read(buffer, 0, minOf(remaining, buffer.size.toLong()).toInt())
                if (read < 0) throw EOFException("Truncated image: ${source.absolutePath}")
                output.write(buffer, 0, read)
                remaining -= read
                current += read
                reporter.report(
                    "packing",
                    partition = partition,
                    current = current,
                    total = total,
                    message = "Packing $partition",
                )
            }
        }
        return current
    }

    private fun verifyOutput(
        temp: File,
        layout: SuperLayout,
        verifyData: Boolean,
        reporter: ArchiveTaskReporter,
        totalImageBytes: Long,
    ) {
        RawAccess.open(temp, layout.options.sparse, layout.totalBlocks).use { access ->
            val prefix = ByteArray(layout.prefix.size)
            access.readRaw(0L, prefix, 0, prefix.size)
            if (!prefix.contentEquals(layout.prefix)) {
                throw ArchiveOperationException(ArchiveErrorCodes.INVALID_SUPER, "Super metadata prefix mismatch")
            }
            val geometry1 = prefix.copyOfRange(GEOMETRY_OFFSET.toInt(), GEOMETRY_OFFSET.toInt() + GEOMETRY_SIZE)
            val geometry2 =
                prefix.copyOfRange(
                    GEOMETRY_OFFSET.toInt() + GEOMETRY_BLOCK_SIZE,
                    GEOMETRY_OFFSET.toInt() + GEOMETRY_BLOCK_SIZE + GEOMETRY_SIZE,
                )
            if (!geometry1.contentEquals(geometry2)) {
                throw ArchiveOperationException(ArchiveErrorCodes.INVALID_SUPER, "Geometry copies do not match")
            }
            verifyGeometryChecksum(geometry1)
            val primaryStart = METADATA_START
            val backupStart = METADATA_START + layout.metadataSlotCount.toLong() * layout.metadataMaxSize
            for (i in 0 until layout.metadataSlotCount) {
                val offsets =
                    listOf(
                        primaryStart + i.toLong() * layout.metadataMaxSize,
                        backupStart + i.toLong() * layout.metadataMaxSize,
                    )
                offsets.forEach { offset ->
                    val slot =
                        prefix.copyOfRange(
                            offset.toInt(),
                            offset.toInt() + layout.metadataMaxSize,
                        )
                    if (!slot.contentEquals(layout.metadataSlot)) {
                        throw ArchiveOperationException(ArchiveErrorCodes.INVALID_SUPER, "Metadata copy mismatch")
                    }
                    verifyHeaderChecksum(slot)
                    verifyTablesChecksum(slot, layout.tablesSize)
                }
            }
            if (verifyData) {
                var current = 0L
                val outputBuffer = ByteArray(COPY_BUFFER)
                val sourceBuffer = ByteArray(COPY_BUFFER)
                layout.images.forEach { image ->
                    reporter.checkCancelled()
                    FileInputStream(image.image.file).use { source ->
                        var offset = image.startSector * SECTOR_SIZE
                        var remaining = image.size
                        while (remaining > 0L) {
                            reporter.checkCancelled()
                            val length = minOf(remaining, outputBuffer.size.toLong()).toInt()
                            access.readRaw(offset, outputBuffer, 0, length)
                            var expectedRead = 0
                            while (expectedRead < length) {
                                val n = source.read(sourceBuffer, expectedRead, length - expectedRead)
                                if (n < 0) throw EOFException("Truncated source image: ${image.image.file.absolutePath}")
                                expectedRead += n
                            }
                            var same = true
                            var index = 0
                            while (index < length) {
                                if (outputBuffer[index] != sourceBuffer[index]) {
                                    same = false
                                    break
                                }
                                index++
                            }
                            if (!same) {
                                throw ArchiveOperationException(ArchiveErrorCodes.INVALID_SUPER, "Data mismatch for ${image.name}")
                            }
                            offset += length
                            remaining -= length
                            current += length
                            reporter.report(
                                "verifying",
                                partition = image.image.partition,
                                current = current,
                                total = totalImageBytes,
                                message = "Verifying ${image.image.partition}",
                            )
                        }
                    }
                }
            }
        }
    }

    private fun verifyGeometryChecksum(geometry: ByteArray) {
        val stored = geometry.copyOfRange(8, 40)
        val input = geometry.copyOf()
        input.fill(0.toByte(), 8, 40)
        if (!stored.contentEquals(sha256(input))) {
            throw ArchiveOperationException(ArchiveErrorCodes.INVALID_SUPER, "Geometry checksum mismatch")
        }
    }

    private fun verifyHeaderChecksum(slot: ByteArray) {
        val header = slot.copyOfRange(0, HEADER_SIZE)
        val stored = header.copyOfRange(12, 44)
        val input = header.copyOf()
        input.fill(0.toByte(), 12, 44)
        if (!stored.contentEquals(sha256(input))) {
            throw ArchiveOperationException(ArchiveErrorCodes.INVALID_SUPER, "Metadata header checksum mismatch")
        }
    }

    private fun verifyTablesChecksum(
        slot: ByteArray,
        tablesSize: Int,
    ) {
        val stored = slot.copyOfRange(48, 80)
        val tables = slot.copyOfRange(HEADER_SIZE, HEADER_SIZE + tablesSize)
        if (!stored.contentEquals(sha256(tables))) {
            throw ArchiveOperationException(ArchiveErrorCodes.INVALID_SUPER, "Metadata tables checksum mismatch")
        }
    }

    private fun writePartitionEntry(
        buffer: ByteBuffer,
        name: String,
        firstExtentIndex: Long,
        numExtents: Long,
        groupIndex: Long,
    ) {
        writeName(buffer, name)
        buffer.putInt(PARTITION_ATTR_READONLY)
        buffer.putInt(firstExtentIndex.toInt())
        buffer.putInt(numExtents.toInt())
        buffer.putInt(groupIndex.toInt())
    }

    private fun writeGroupEntry(
        buffer: ByteBuffer,
        name: String,
        flags: Long,
        maximumSize: Long,
    ) {
        writeName(buffer, name)
        buffer.putInt(flags.toInt())
        buffer.putLong(maximumSize)
    }

    private fun writeName(
        buffer: ByteBuffer,
        name: String,
    ) {
        val bytes = name.toByteArray(Charsets.US_ASCII)
        if (bytes.size >= 36) throw ArchiveOperationException(ArchiveErrorCodes.INVALID_SUPER, "Name too long: $name")
        buffer.put(bytes)
        buffer.put(ByteArray(36 - bytes.size))
    }

    private fun sparseHeader(
        totalBlocks: Long,
        totalChunks: Long,
    ): ByteArray {
        if (totalBlocks > 0xFFFFFFFFL || totalChunks > 0xFFFFFFFFL) {
            throw ArchiveOperationException(ArchiveErrorCodes.INVALID_SUPER, "Sparse image is too large")
        }
        val header = ByteArray(SPARSE_HEADER_SIZE)
        val buffer = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
        buffer.putInt(SPARSE_MAGIC)
        buffer.putShort(1.toShort())
        buffer.putShort(0.toShort())
        buffer.putShort(SPARSE_HEADER_SIZE.toShort())
        buffer.putShort(SPARSE_CHUNK_HEADER_SIZE.toShort())
        buffer.putInt(BLOCK_SIZE)
        buffer.putInt(totalBlocks.toInt())
        buffer.putInt(totalChunks.toInt())
        buffer.putInt(0)
        return header
    }

    private fun sparseChunkHeader(
        type: Int,
        blocks: Long,
        totalSize: Long,
    ): ByteArray {
        if (blocks > 0xFFFFFFFFL || totalSize > 0xFFFFFFFFL) {
            throw ArchiveOperationException(ArchiveErrorCodes.INVALID_SUPER, "Sparse chunk is too large")
        }
        val header = ByteArray(SPARSE_CHUNK_HEADER_SIZE)
        val buffer = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
        buffer.putShort(type.toShort())
        buffer.putShort(0.toShort())
        buffer.putInt(blocks.toInt())
        buffer.putInt(totalSize.toInt())
        return header
    }

    private fun writeZeros(
        output: OutputStream,
        bytes: Long,
        reporter: ArchiveTaskReporter,
    ) {
        val zeros = ByteArray(COPY_BUFFER)
        var remaining = bytes
        while (remaining > 0L) {
            reporter.checkCancelled()
            val n = minOf(remaining, zeros.size.toLong()).toInt()
            output.write(zeros, 0, n)
            remaining -= n
        }
    }

    private fun hasAvbFooter(file: File): Boolean {
        if (file.length() < 64L) return false
        RandomAccessFile(file, "r").use { input ->
            input.seek(file.length() - 64L)
            val footer = ByteArray(4)
            input.readFully(footer)
            return footer.contentEquals("AVBf".toByteArray(Charsets.US_ASCII))
        }
    }

    private fun alignUp(
        value: Long,
        alignment: Long,
    ): Long {
        if (value <= 0L) return 0L
        val remainder = value % alignment
        return if (remainder == 0L) value else value + (alignment - remainder)
    }

    private fun alignUpSector(value: Long): Long = alignUp(value, 2048L)

    private fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)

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
                if (input.read() < 0) throw EOFException("Unexpected EOF")
                remaining--
            }
        }
    }

    private fun commitTemp(
        temp: File,
        dest: File,
    ): Boolean {
        if (temp.renameTo(dest)) return true
        return runCatching {
            temp.copyTo(dest, overwrite = true)
            temp.delete()
            true
        }.getOrDefault(false)
    }

    private data class ImageLayout(
        val image: SuperPackImage,
        val name: String,
        val size: Long,
        val sectors: Long,
        val startSector: Long,
        val startBlock: Long,
        val rawBlocks: Long,
    )

    private data class ChunkSpec(
        val type: Int,
        val blocks: Long,
        val prefix: ByteArray? = null,
        val image: ImageLayout? = null,
        val fileOffset: Long = 0L,
        val dataLength: Long = 0L,
    )

    private data class SuperLayout(
        val options: SuperPackOptions,
        val images: List<ImageLayout>,
        val metadataMaxSize: Int,
        val metadataSlotCount: Int,
        val tablesSize: Int,
        val dataStart: Long,
        val geometry: ByteArray,
        val metadataSlot: ByteArray,
        val prefix: ByteArray,
        val chunks: List<ChunkSpec>,
        val totalBlocks: Long,
        val warnings: List<String>,
    )

    private class RandomAccessFileOutputStream(
        private val file: RandomAccessFile,
    ) : OutputStream() {
        override fun write(b: Int) {
            file.write(b)
        }

        override fun write(
            b: ByteArray,
            off: Int,
            len: Int,
        ) {
            file.write(b, off, len)
        }
    }

    private interface RawAccess : Closeable {
        fun readRaw(
            offset: Long,
            dest: ByteArray,
            destOffset: Int,
            length: Int,
        )

        companion object {
            fun open(
                file: File,
                sparse: Boolean,
                totalBlocks: Long,
            ): RawAccess =
                if (sparse) {
                    SparseRawAccess(file, totalBlocks)
                } else {
                    RawFileAccess(file)
                }
        }
    }

    private class RawFileAccess(
        file: File,
    ) : RawAccess {
        private val input = RandomAccessFile(file, "r")

        override fun readRaw(
            offset: Long,
            dest: ByteArray,
            destOffset: Int,
            length: Int,
        ) {
            input.seek(offset)
            input.readFully(dest, destOffset, length)
        }

        override fun close() {
            input.close()
        }
    }

    private class SparseRawAccess(
        file: File,
        expectedTotalBlocks: Long,
    ) : RawAccess {
        private val input = RandomAccessFile(file, "r")
        private val chunks = mutableListOf<Chunk>()

        init {
            try {
                val header = ByteArray(SPARSE_HEADER_SIZE)
                input.readFully(header)
                val buffer = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
                if (buffer.int != SPARSE_MAGIC) {
                    throw ArchiveOperationException(ArchiveErrorCodes.INVALID_SUPER, "Sparse magic mismatch")
                }
                val major = buffer.short.toInt() and 0xFFFF
                val minor = buffer.short.toInt() and 0xFFFF
                val fileHeaderSize = buffer.short.toInt() and 0xFFFF
                val chunkHeaderSize = buffer.short.toInt() and 0xFFFF
                val blockSize = buffer.int
                val totalBlocks = buffer.int.toLong() and 0xFFFFFFFFL
                val totalChunks = buffer.int.toLong() and 0xFFFFFFFFL
                if (major != 1 || minor != 0 || fileHeaderSize < SPARSE_HEADER_SIZE || chunkHeaderSize < SPARSE_CHUNK_HEADER_SIZE) {
                    throw ArchiveOperationException(ArchiveErrorCodes.INVALID_SUPER, "Invalid sparse header")
                }
                if (blockSize != BLOCK_SIZE || totalBlocks != expectedTotalBlocks) {
                    throw ArchiveOperationException(ArchiveErrorCodes.INVALID_SUPER, "Sparse block count mismatch")
                }
                var rawBlock = 0L
                var position = fileHeaderSize.toLong()
                var chunkIndex = 0L
                while (chunkIndex < totalChunks) {
                    input.seek(position)
                    val chunkHeader = ByteArray(chunkHeaderSize)
                    input.readFully(chunkHeader)
                    val chunkBuffer = ByteBuffer.wrap(chunkHeader).order(ByteOrder.LITTLE_ENDIAN)
                    val type = chunkBuffer.short.toInt() and 0xFFFF
                    chunkBuffer.short
                    val blocks = chunkBuffer.int.toLong() and 0xFFFFFFFFL
                    val totalSize = chunkBuffer.int.toLong() and 0xFFFFFFFFL
                    if (blocks <= 0L || totalSize < SPARSE_CHUNK_HEADER_SIZE.toLong()) {
                        throw ArchiveOperationException(ArchiveErrorCodes.INVALID_SUPER, "Invalid sparse chunk")
                    }
                    val dataOffset = position + chunkHeaderSize
                    when (type) {
                        SPARSE_RAW -> {
                            if (totalSize != SPARSE_CHUNK_HEADER_SIZE + blocks * BLOCK_SIZE) {
                                throw ArchiveOperationException(ArchiveErrorCodes.INVALID_SUPER, "Sparse RAW chunk size mismatch")
                            }
                        }
                        SPARSE_DONT_CARE -> {
                            if (totalSize != SPARSE_CHUNK_HEADER_SIZE.toLong()) {
                                throw ArchiveOperationException(ArchiveErrorCodes.INVALID_SUPER, "Sparse DONT_CARE chunk size mismatch")
                            }
                        }
                        else -> throw ArchiveOperationException(ArchiveErrorCodes.INVALID_SUPER, "Unsupported sparse chunk type")
                    }
                    chunks += Chunk(rawBlock, blocks, type, dataOffset)
                    rawBlock += blocks
                    if (rawBlock > expectedTotalBlocks) {
                        throw ArchiveOperationException(ArchiveErrorCodes.INVALID_SUPER, "Sparse chunks exceed block count")
                    }
                    position += totalSize
                    chunkIndex++
                }
                if (rawBlock != expectedTotalBlocks || position != file.length()) {
                    throw ArchiveOperationException(ArchiveErrorCodes.INVALID_SUPER, "Sparse chunk coverage mismatch")
                }
            } catch (e: Exception) {
                runCatching { input.close() }
                throw e
            }
        }

        override fun readRaw(
            offset: Long,
            dest: ByteArray,
            destOffset: Int,
            length: Int,
        ) {
            var block = offset / BLOCK_SIZE
            var within = (offset % BLOCK_SIZE).toInt()
            var destPos = destOffset
            var remaining = length
            while (remaining > 0) {
                val chunk = findChunk(block)
                val offsetInChunk = (block - chunk.rawStartBlock) * BLOCK_SIZE + within
                val available = chunk.blocks * BLOCK_SIZE - offsetInChunk
                val take = minOf(remaining.toLong(), available).toInt()
                when (chunk.type) {
                    SPARSE_RAW -> {
                        input.seek(chunk.dataOffset + offsetInChunk)
                        input.readFully(dest, destPos, take)
                    }
                    SPARSE_DONT_CARE -> dest.fill(0.toByte(), destPos, destPos + take)
                }
                destPos += take
                remaining -= take
                val total = within.toLong() + take.toLong()
                block += total / BLOCK_SIZE
                within = (total % BLOCK_SIZE).toInt()
            }
        }

        private fun findChunk(block: Long): Chunk {
            var low = 0
            var high = chunks.size - 1
            while (low <= high) {
                val mid = (low + high) ushr 1
                val chunk = chunks[mid]
                if (block < chunk.rawStartBlock) {
                    high = mid - 1
                } else if (block >= chunk.rawStartBlock + chunk.blocks) {
                    low = mid + 1
                } else {
                    return chunk
                }
            }
            throw ArchiveOperationException(ArchiveErrorCodes.INVALID_SUPER, "Sparse block not mapped: $block")
        }

        override fun close() {
            input.close()
        }

        private data class Chunk(
            val rawStartBlock: Long,
            val blocks: Long,
            val type: Int,
            val dataOffset: Long,
        )
    }
}
