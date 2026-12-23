package io.github.rhythmcache.fastboot

import io.github.rhythmcache.fastboot.sparse.AvbFooterRelocatedSource
import io.github.rhythmcache.fastboot.sparse.ByteArraySource
import io.github.rhythmcache.fastboot.sparse.FileChannelSource
import io.github.rhythmcache.fastboot.sparse.ImageAnalyzer
import io.github.rhythmcache.fastboot.sparse.ImageLayout
import io.github.rhythmcache.fastboot.sparse.RawExtent
import io.github.rhythmcache.fastboot.sparse.RandomAccessSource
import io.github.rhythmcache.fastboot.sparse.SparseFormat
import io.github.rhythmcache.fastboot.sparse.SparseFormatException
import io.github.rhythmcache.fastboot.sparse.SparsePiece
import io.github.rhythmcache.fastboot.sparse.SparsePlanner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import java.io.FileDescriptor
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.channels.FileChannel
import java.nio.file.Path

class FastbootClient(
    private val connection: FastbootConnection,
) : Closeable {
    constructor(transport: FastbootTransport) : this(FastbootConnection(transport))
    enum class RebootTarget(val wire: String?) {
        SYSTEM(null),
        BOOTLOADER("bootloader"),
        RECOVERY("recovery"),
        FASTBOOT("fastboot"),
    }

    enum class LockMode(val wire: String) {
        LOCK(Commands.FLASHING_LOCK),
        UNLOCK(Commands.FLASHING_UNLOCK),
        LOCK_CRITICAL(Commands.FLASHING_LOCK_CRITICAL),
        UNLOCK_CRITICAL(Commands.FLASHING_UNLOCK_CRITICAL),
    }

    enum class SnapshotCommand(val wire: String) { Cancel("cancel"), Merge("merge") }

    companion object {
        /** Connects to a Fastboot over TCP device and returns a [FastbootClient]. */
        fun connectTcp(
            host: String,
            port: Int = TcpFastbootTransport.DEFAULT_PORT,
            timeoutMs: Int = TcpFastbootTransport.DEFAULT_HANDSHAKE_TIMEOUT_MS,
        ): FastbootClient =
            FastbootClient(
                TcpFastbootTransport.connect(
                    host = host,
                    port = port,
                    connectTimeoutMs = timeoutMs,
                    handshakeTimeoutMs = timeoutMs,
                ),
            )

        /** Largest piece ever sent in one download, matching AOSP fastboot's RESPARSE_LIMIT (1 GiB). */
        const val MAX_CHUNK_SIZE: Long = 1L shl 30

        /**
         * Retained for source compatibility. AOSP behavior is to send the image as-is when the
         * device does not report `max-download-size`; this value is no longer used as a fallback.
         */
        const val DEFAULT_CHUNK_SIZE: Long = 256L shl 20

        /** If sampled fill blocks are below this fraction, skip the full scan and send raw chunks. */
        private const val FAST_RAW_FILL_THRESHOLD = 0.125
    }

    // Variables

    suspend fun getVar(key: String): String = connection.rawCommand(Commands.getVar(key)).response

    /**
     * The device's `max-download-size`, or null if it is missing, unparsable or the query fails with FAIL.
     * Parsed like AOSP fastboot: surrounding whitespace is ignored, a `0x` prefix means hex, anything else decimal.
     */
    suspend fun getMaxDownloadSize(): Long? =
        try {
            parseDeviceSize(getVar("max-download-size"))
        } catch (e: FastbootException.DeviceFail) {
            null
        }

    /** The device's `max-fetch-size`, or null if it is missing, unparsable or the query fails with FAIL. */
    suspend fun getMaxFetchSize(): Long? =
        try {
            parseDeviceSize(getVar("max-fetch-size"))
        } catch (e: FastbootException.DeviceFail) {
            null
        }

    suspend fun getAllVars(): Map<String, String> {
        val vars = LinkedHashMap<String, String>()
        connection.rawCommand(Commands.getVar("all"), onInfo = { line ->
            val idx = line.indexOf(':')
            if (idx > 0) vars[line.substring(0, idx).trim()] = line.substring(idx + 1).trim()
        })
        return vars
    }

    // Flashing ->> the main user facing entry points. download() is internal.
    //
    // Every flash() overload asks the device for max-download-size first (unless [maxChunkSize] is given,
    // like `fastboot -S`). An image that fits is sent as is. A larger one is converted/resplit into
    // self-contained Android sparse pieces that each fit, and every piece is downloaded then flashed in order.

    /** Flash [partition] from an in memory image. */
    suspend fun flash(
        partition: String,
        image: ByteArray,
        onInfo: ((String) -> Unit)? = null,
        onProgress: ((Progress) -> Unit)? = null,
        maxChunkSize: Long? = null,
    ): FastbootResult {
        val limit = resolveChunkLimit(maxChunkSize)
        connection.prepareTransfer()
        return withTransportDiagnostics(onInfo) {
            flashSource(partition, ByteArraySource(image), limit, onInfo, onProgress)
        }
    }

    private suspend fun <T> withTransportDiagnostics(
        onInfo: ((String) -> Unit)?,
        block: suspend () -> T,
    ): T =
        try {
            block()
        } finally {
            reportTransportDiagnostics(onInfo)
        }

    private fun reportTransportDiagnostics(onInfo: ((String) -> Unit)?) {
        val summary = connection.takeTransportDiagnostics() ?: return
        onInfo?.invoke(summary)
    }

    /** Flash [partition] by streaming directly from [file] */
    suspend fun flash(
        partition: String,
        file: File,
        onInfo: ((String) -> Unit)? = null,
        onProgress: ((Progress) -> Unit)? = null,
        maxChunkSize: Long? = null,
    ): FastbootResult {
        val limit = resolveChunkLimit(maxChunkSize)
        connection.prepareTransfer()
        return withTransportDiagnostics(onInfo) {
            RandomAccessFile(file, "r").use { raf ->
                flashSource(
                    partition,
                    FileChannelSource(raf.channel, raf.length()),
                    limit,
                    onInfo,
                    onProgress,
                )
            }
        }
    }

    /** Flash [partition] from [path]. */
    suspend fun flash(
        partition: String,
        path: Path,
        onInfo: ((String) -> Unit)? = null,
        onProgress: ((Progress) -> Unit)? = null,
        maxChunkSize: Long? = null,
    ): FastbootResult = flash(partition, path.toFile(), onInfo, onProgress, maxChunkSize)

    /**
     * Flash [partition] from a FileDescriptor (let say resolved from a SAF content:// URI).
     * An image that fits in one download is read sequentially (works on pipes too). A larger image needs
     * positional reads, so the descriptor must be seekable; otherwise this throws [FastbootException.BadArgument].
     */
    suspend fun flash(
        partition: String,
        fd: FileDescriptor,
        size: Long,
        onInfo: ((String) -> Unit)? = null,
        onProgress: ((Progress) -> Unit)? = null,
        maxChunkSize: Long? = null,
    ): FastbootResult {
        val limit = resolveChunkLimit(maxChunkSize)
        connection.prepareTransfer()
        return withTransportDiagnostics(onInfo) {
            FileInputStream(fd).use { stream ->
                val source = seekableSourceOrNull(stream.channel, size)
                if (source != null) {
                    flashSource(partition, source, limit, onInfo, onProgress)
                } else {
                    if (limit != null && size > limit) {
                        throw FastbootException.BadArgument(
                            "This image is larger than the device's download limit and has to be flashed in pieces, " +
                                "but the file is not seekable",
                        )
                    }
                    onInfo?.invoke("Source is not seekable; skipping AOSP logical/AVB preflight checks")
                    download(size, streamSource(stream), onProgress)
                    connection.rawCommand(Commands.flash(partition), onInfo = onInfo)
                }
            }
        }
    }

    /**
     * Flash from any positional data source. Used when the bytes on the wire must be
     * patched on the fly (for example verity flags inside a vbmeta image), without
     * creating a full temporary copy of a large image.
     */
    suspend fun flash(
        partition: String,
        source: RandomAccessSource,
        onInfo: ((String) -> Unit)? = null,
        onProgress: ((Progress) -> Unit)? = null,
        maxChunkSize: Long? = null,
    ): FastbootResult {
        val limit = resolveChunkLimit(maxChunkSize)
        connection.prepareTransfer()
        return withTransportDiagnostics(onInfo) {
            flashSource(partition, source, limit, onInfo, onProgress)
        }
    }

    // Boot stages an image and boots it without flashing. Mirrors 'fastboot boot <image>'.

    /** Boots whatever image is currently staged on the device (no local image supplied). */
    suspend fun boot(onInfo: ((String) -> Unit)? = null): FastbootResult = connection.rawCommand(Commands.BOOT, onInfo = onInfo)

    /** Stages [image] and boots it without flashing... equivalent to 'fastboot boot <image>'. */
    suspend fun boot(
        image: ByteArray,
        onInfo: ((String) -> Unit)? = null,
        onProgress: ((Progress) -> Unit)? = null,
    ): FastbootResult {
        connection.prepareTransfer()
        return withTransportDiagnostics(onInfo) {
            download(image.size.toLong(), byteArraySource(image), onProgress)
            connection.rawCommand(Commands.BOOT, onInfo = onInfo)
        }
    }

    /** Stages [file] and boots it without flashing. */
    suspend fun boot(
        file: File,
        onInfo: ((String) -> Unit)? = null,
        onProgress: ((Progress) -> Unit)? = null,
    ): FastbootResult {
        connection.prepareTransfer()
        return withTransportDiagnostics(onInfo) {
            RandomAccessFile(file, "r").use { raf ->
                download(raf.length(), randomAccessFileSource(raf), onProgress)
                connection.rawCommand(Commands.BOOT, onInfo = onInfo)
            }
        }
    }

    /** Stages [path] and boots it without flashing. */
    suspend fun boot(
        path: Path,
        onInfo: ((String) -> Unit)? = null,
        onProgress: ((Progress) -> Unit)? = null,
    ): FastbootResult = boot(path.toFile(), onInfo, onProgress)

    /** Stages an image from a FileDescriptor (SAF) and boots it without flashing. */
    suspend fun boot(
        fd: FileDescriptor,
        size: Long,
        onInfo: ((String) -> Unit)? = null,
        onProgress: ((Progress) -> Unit)? = null,
    ): FastbootResult {
        connection.prepareTransfer()
        return withTransportDiagnostics(onInfo) {
            FileInputStream(fd).use { stream ->
                download(size, streamSource(stream), onProgress)
                connection.rawCommand(Commands.BOOT, onInfo = onInfo)
            }
        }
    }

    // Stage uploads an image to the device's RAM buffer without flashing or booting. Mirrors 'fastboot stage <image>'.

    /** Stages [image] into device RAM without flashing or booting. */
    suspend fun stage(
        image: ByteArray,
        onProgress: ((Progress) -> Unit)? = null,
    ): FastbootResult {
        connection.prepareTransfer()
        return download(image.size.toLong(), byteArraySource(image), onProgress)
    }

    /** Stages [file] into device RAM without flashing or booting. */
    suspend fun stage(
        file: File,
        onProgress: ((Progress) -> Unit)? = null,
    ): FastbootResult {
        connection.prepareTransfer()
        return RandomAccessFile(file, "r").use { raf ->
            download(raf.length(), randomAccessFileSource(raf), onProgress)
        }
    }

    /** Stages [path] into device RAM without flashing or booting. */
    suspend fun stage(
        path: Path,
        onProgress: ((Progress) -> Unit)? = null,
    ): FastbootResult = stage(path.toFile(), onProgress)

    /** Stages an image from a FileDescriptor (SAF) into device RAM without flashing or booting. */
    suspend fun stage(
        fd: FileDescriptor,
        size: Long,
        onProgress: ((Progress) -> Unit)? = null,
    ): FastbootResult {
        connection.prepareTransfer()
        return FileInputStream(fd).use { stream ->
            download(size, streamSource(stream), onProgress)
        }
    }

    // Internal source adapters + staging

    private fun byteArraySource(image: ByteArray): (Long, ByteArray, Int, Int) -> Int =
        { offset, dest, destOffset, length ->
            System.arraycopy(image, offset.toInt(), dest, destOffset, length)
            length
        }

    /** Sequential read via RandomAccessFile - no seek() since sendChunked() always reads in increasing order. */
    private fun randomAccessFileSource(raf: RandomAccessFile): (Long, ByteArray, Int, Int) -> Int =
        { _, dest, destOffset, length -> raf.read(dest, destOffset, length) }

    private fun streamSource(stream: InputStream): (Long, ByteArray, Int, Int) -> Int =
        { _, dest, destOffset, length -> readFully(stream, dest, destOffset, length) }

    /** Reads exactly [length] bytes looping since a single stream.read() may return fewer. Throws on EOF before [length] is reached. */
    private fun readFully(
        stream: InputStream,
        dest: ByteArray,
        offset: Int,
        length: Int,
    ): Int {
        var total = 0
        while (total < length) {
            val n = stream.read(dest, offset + total, length - total)
            if (n < 0) {
                throw FastbootException.Io(
                    "Unexpected EOF while reading source data (got $total of $length bytes)",
                )
            }
            total += n
        }
        return total
    }

    /**
     * Per-piece limit: the caller's override if given, else the device's max-download-size.
     * A null result matches AOSP fastboot: without a reported limit the image is sent as-is.
     */
    private suspend fun resolveChunkLimit(override: Long?): Long? {
        if (override != null) {
            if (override <= 0) throw FastbootException.BadArgument("maxChunkSize must be greater than 0")
            return minOf(override, MAX_CHUNK_SIZE)
        }
        return getMaxDownloadSize()?.let { minOf(it, MAX_CHUNK_SIZE) }
    }

    private fun seekableSourceOrNull(
        channel: FileChannel,
        size: Long,
    ): RandomAccessSource? {
        try {
            FileChannelSource.requireSeekable(channel)
        } catch (e: IOException) {
            return null
        }
        return FileChannelSource(channel, size)
    }

    private suspend fun flashSource(
        partition: String,
        source: RandomAccessSource,
        limit: Long?,
        onInfo: ((String) -> Unit)?,
        onProgress: ((Progress) -> Unit)?,
    ): FastbootResult {
        val split = limit != null && source.size > limit
        val prepared = prepareFlashSource(partition, source, limit, onInfo)
        if (split) {
            return flashSplit(partition, prepared, limit, onInfo, onProgress)
        }

        download(
            prepared.size,
            { offset, dest, destOffset, length ->
                try {
                    prepared.read(offset, dest, destOffset, length)
                } catch (e: IOException) {
                    throw FastbootException.Io("Failed to read image data at $offset: ${e.message}", e)
                }
            },
            onProgress,
        )
        return connection.rawCommand(Commands.flash(partition), onInfo = onInfo)
    }

    /**
     * Applies the AOSP pre-download policies:
     * - logical partitions are resized to the expanded image size;
     * - raw non-logical images may have their AVB footer moved to the partition end.
     */
    private suspend fun prepareFlashSource(
        partition: String,
        source: RandomAccessSource,
        limit: Long?,
        onInfo: ((String) -> Unit)?,
    ): RandomAccessSource {
        val header =
            try {
                withContext(Dispatchers.IO) { ImageAnalyzer.readSparseHeader(source) }
            } catch (e: SparseFormatException) {
                throw FastbootException.BadArgument("Invalid sparse image: ${e.message}")
            } catch (e: IOException) {
                throw FastbootException.Io("Failed to read image: ${e.message}", e)
            }
        val expandedImageSize =
            header?.let {
                val blockSize = it.blockSize.toLong()
                if (it.totalBlocks > Long.MAX_VALUE / blockSize) {
                    throw FastbootException.BadArgument("Sparse image size overflows a 64-bit size")
                }
                it.totalBlocks * blockSize
            } ?: source.size

        if (isLogicalPartition(partition)) {
            if (expandedImageSize > 0) {
                onInfo?.invoke("Resizing logical partition '$partition' to $expandedImageSize bytes")
                resizeLogicalPartition(partition, expandedImageSize)
            }
            return source
        }

        if (header == null &&
            (limit == null || source.size <= limit) &&
            source.size >= AvbFooterRelocatedSource.FOOTER_SIZE
        ) {
            val partitionSize = getPartitionSize(partition)
            if (partitionSize != null && partitionSize > source.size) {
                val relocated =
                    withContext(Dispatchers.IO) {
                        AvbFooterRelocatedSource.create(source, partitionSize)
                    }
                if (relocated != null) {
                    onInfo?.invoke(
                        "Relocating AVB footer to partition end " +
                            "(${source.size} -> $partitionSize bytes)",
                    )
                    return relocated
                }
            }
        }
        return source
    }

    private suspend fun isLogicalPartition(partition: String): Boolean =
        try {
            getVar("is-logical:$partition").trim() == "yes"
        } catch (_: FastbootException.DeviceFail) {
            false
        }

    private suspend fun getPartitionSize(partition: String): Long? =
        try {
            parseDeviceSize(getVar("partition-size:$partition"))
        } catch (_: FastbootException.DeviceFail) {
            null
        }

    /**
     * Converts/resplits [src] into sparse pieces of at most [limit] bytes and flashes them in order.
     * A failure aborts the loop, like AOSP fastboot; pieces already flashed stay on the device.
     */
    private suspend fun flashSplit(
        partition: String,
        src: RandomAccessSource,
        limit: Long,
        onInfo: ((String) -> Unit)?,
        onProgress: ((Progress) -> Unit)?,
    ): FastbootResult {
        onInfo?.invoke("Scanning image for chunked flash of '$partition' (max ${limit / 1024} KB per chunk)...")
        val userspace =
            try {
                getVar("is-userspace")
            } catch (_: FastbootException.DeviceFail) {
                null
            }
        if (userspace != null) {
            val mode = if (userspace.trim().equals("yes", ignoreCase = true)) "userspace fastbootd" else "bootloader"
            onInfo?.invoke("Fastboot mode: $mode (is-userspace=$userspace)")
        }
        val header =
            try {
                withContext(Dispatchers.IO) { ImageAnalyzer.readSparseHeader(src) }
            } catch (e: SparseFormatException) {
                throw FastbootException.BadArgument("Invalid sparse image: ${e.message}")
            } catch (e: IOException) {
                throw FastbootException.Io("Failed to read image: ${e.message}", e)
            }
        if (header != null) return flashSparseSplit(partition, src, limit, onInfo, onProgress)
        return flashRawSplit(partition, src, limit, onInfo, onProgress)
    }

    private suspend fun flashSparseSplit(
        partition: String,
        src: RandomAccessSource,
        limit: Long,
        onInfo: ((String) -> Unit)?,
        onProgress: ((Progress) -> Unit)?,
    ): FastbootResult {
        val layout =
            try {
                withContext(Dispatchers.IO) { ImageAnalyzer.analyze(src) }
            } catch (e: SparseFormatException) {
                throw FastbootException.BadArgument("Invalid sparse image: ${e.message}")
            } catch (e: IOException) {
                throw FastbootException.Io("Failed to read image: ${e.message}", e)
            }
        val summary =
            try {
                var count = 0
                var totalBytes = 0L
                for (piece in SparsePlanner.planSequence(layout, limit)) {
                    count++
                    totalBytes += piece.size
                }
                count to totalBytes
            } catch (e: IllegalArgumentException) {
                throw FastbootException.BadArgument(e.message ?: "Chunk limit too small")
            }
        val pieceCount = summary.first
        val total = summary.second
        var done = 0L
        var transferNanos = 0L
        var writeNanos = 0L
        val startedAt = System.nanoTime()
        var last = FastbootResult("", emptyList())
        for ((i, piece) in SparsePlanner.planSequence(layout, limit).withIndex()) {
            val n = i + 1
            onInfo?.invoke("Sending sparse '$partition' $n/$pieceCount (${piece.size / 1024} KB)")
            val base = done
            val transferStart = System.nanoTime()
            connection.executeDownload(
                piece.size,
                { offset, dest, destOffset, length ->
                    try {
                        piece.read(src, offset, dest, destOffset, length)
                    } catch (e: IOException) {
                        throw FastbootException.Io("Failed to read image data at $offset: ${e.message}", e)
                    }
                },
                onProgress = { p -> onProgress?.invoke(Progress(base + p.current, total)) },
            )
            transferNanos += System.nanoTime() - transferStart
            done += piece.size
            onInfo?.invoke("Writing '$partition' $n/$pieceCount")
            val writeStart = System.nanoTime()
            last = connection.rawCommand(Commands.flash(partition), onInfo = onInfo)
            writeNanos += System.nanoTime() - writeStart
        }
        onInfo?.invoke(
            "Chunked flash summary: $pieceCount pieces, $total bytes, " +
                "${(System.nanoTime() - startedAt) / 1_000_000} ms total, " +
                "${transferNanos / 1_000_000} ms transfer, ${writeNanos / 1_000_000} ms device write",
        )
        return last
    }

    private data class RawPieceRange(
        val startBlock: Long,
        val blockCount: Long,
    )

    private data class FlashPiece(
        val piece: SparsePiece,
        val startBlock: Long,
        val blockCount: Long,
    )

    /**
     * Streams a raw image piece by piece instead of scanning and planning the whole file first.
     * Each piece covers a fixed block range; a background producer scans the next range while the
     * current piece is being transferred and flashed. The scan keeps fill compression. When the
     * sampled fill ratio is low (compression would save little), the scan is skipped entirely and
     * the range is sent as a single RAW chunk.
     */
    private suspend fun flashRawSplit(
        partition: String,
        src: RandomAccessSource,
        limit: Long,
        onInfo: ((String) -> Unit)?,
        onProgress: ((Progress) -> Unit)?,
    ): FastbootResult {
        val bs = SparseFormat.DEFAULT_BLOCK_SIZE
        val blockSize = bs.toLong()
        val totalBlocks = (src.size + blockSize - 1) / blockSize
        if (totalBlocks <= 0L) throw FastbootException.BadArgument("Image size must be greater than 0 bytes")
        if (totalBlocks > 0xFFFFFFFFL) {
            throw FastbootException.BadArgument("Image has too many blocks for the sparse format")
        }
        val ranges = rawPieceRanges(totalBlocks, limit, blockSize)
        val fillRatio =
            try {
                withContext(Dispatchers.IO) { ImageAnalyzer.sampleFillRatio(src, bs, totalBlocks) }
            } catch (e: IOException) {
                throw FastbootException.Io("Failed to read image: ${e.message}", e)
            }
        val fastRaw = fillRatio < FAST_RAW_FILL_THRESHOLD
        onInfo?.invoke(
            if (fastRaw) {
                "Fast raw slicing: sampled fill ${"%.1f".format(fillRatio * 100)}%, skipping the fill scan"
            } else {
                "Compression slicing: sampled fill ${"%.1f".format(fillRatio * 100)}%, scanning each piece"
            },
        )
        val totalImageBytes = totalBlocks * blockSize
        val startedAt = System.nanoTime()
        return coroutineScope {
            val channel = Channel<FlashPiece>(capacity = 1)
            val producer =
                launch(Dispatchers.IO) {
                    try {
                        for (range in ranges) {
                            channel.send(buildRawPiece(src, bs, totalBlocks, limit, range, compressFills = !fastRaw))
                        }
                        channel.close()
                    } catch (t: Throwable) {
                        channel.close(t)
                    }
                }
            try {
                var index = 0
                var wireBytes = 0L
                var transferNanos = 0L
                var writeNanos = 0L
                var last = FastbootResult("", emptyList())
                for (piece in channel) {
                    index++
                    val n = index
                    val pieceSize = piece.piece.size
                    onInfo?.invoke("Sending sparse '$partition' $n/${ranges.size} (${pieceSize / 1024} KB)")
                    val imageBase = piece.startBlock * blockSize
                    val pieceImageBytes = piece.blockCount * blockSize
                    val transferStart = System.nanoTime()
                    connection.executeDownload(
                        pieceSize,
                        { offset, dest, destOffset, length ->
                            try {
                                piece.piece.read(src, offset, dest, destOffset, length)
                            } catch (e: IOException) {
                                throw FastbootException.Io("Failed to read image data at $offset: ${e.message}", e)
                            }
                        },
                        onProgress = { p ->
                            val inside =
                                if (pieceSize > 0) {
                                    (p.current.toDouble() / pieceSize.toDouble() * pieceImageBytes.toDouble()).toLong()
                                } else {
                                    pieceImageBytes
                                }
                            val imageCurrent = (imageBase + inside).coerceAtMost(imageBase + pieceImageBytes)
                            onProgress?.invoke(Progress(imageCurrent, totalImageBytes))
                        },
                    )
                    transferNanos += System.nanoTime() - transferStart
                    wireBytes += pieceSize
                    onInfo?.invoke("Writing '$partition' $n/${ranges.size}")
                    val writeStart = System.nanoTime()
                    last = connection.rawCommand(Commands.flash(partition), onInfo = onInfo)
                    writeNanos += System.nanoTime() - writeStart
                }
                producer.join()
                onInfo?.invoke(
                    "Chunked flash summary: ${ranges.size} pieces, $wireBytes wire bytes, " +
                        "${(System.nanoTime() - startedAt) / 1_000_000} ms total, " +
                        "${transferNanos / 1_000_000} ms transfer, ${writeNanos / 1_000_000} ms device write",
                )
                last
            } catch (t: Throwable) {
                producer.cancel()
                throw t
            }
        }
    }

    private fun rawPieceRanges(
        totalBlocks: Long,
        limit: Long,
        blockSize: Long,
    ): List<RawPieceRange> {
        val minimum = SparsePlanner.minimumLimit(blockSize.toInt())
        if (limit < minimum) {
            throw FastbootException.BadArgument(
                "Chunk limit $limit is too small for block size $blockSize (need at least $minimum)",
            )
        }
        val ranges = ArrayList<RawPieceRange>()
        var start = 0L
        while (start < totalBlocks) {
            val overhead =
                SparseFormat.FILE_HEADER_SIZE.toLong() +
                    SparseFormat.CHUNK_HEADER_SIZE + // reserved trailing DONT_CARE
                    SparseFormat.CHUNK_HEADER_SIZE + // RAW chunk header
                    (if (start > 0L) SparseFormat.CHUNK_HEADER_SIZE.toLong() else 0L)
            val fit = (limit - overhead) / blockSize
            if (fit <= 0L) {
                throw FastbootException.BadArgument(
                    "Chunk limit $limit is too small for block size $blockSize (need at least $minimum)",
                )
            }
            val count = minOf(fit, totalBlocks - start)
            ranges += RawPieceRange(start, count)
            start += count
        }
        return ranges
    }

    private fun buildRawPiece(
        src: RandomAccessSource,
        blockSize: Int,
        totalBlocks: Long,
        limit: Long,
        range: RawPieceRange,
        compressFills: Boolean,
    ): FlashPiece {
        val bs = blockSize.toLong()
        val endBlock = range.startBlock + range.blockCount
        val extents =
            try {
                if (compressFills) {
                    ImageAnalyzer.scanRawRange(src, blockSize, totalBlocks, range.startBlock, endBlock)
                } else {
                    val dataLength = minOf(range.blockCount * bs, src.size - range.startBlock * bs).coerceAtLeast(0L)
                    listOf(RawExtent(range.startBlock, range.blockCount, range.startBlock * bs, dataLength))
                }
            } catch (e: IOException) {
                throw FastbootException.Io("Failed to read image: ${e.message}", e)
            }
        val layout = ImageLayout(blockSize, totalBlocks, extents, inputWasSparse = false)
        val pieces =
            try {
                SparsePlanner.plan(layout, limit)
            } catch (e: IllegalArgumentException) {
                throw FastbootException.BadArgument(e.message ?: "Chunk limit too small")
            }
        if (pieces.size != 1) {
            throw FastbootException.BadArgument("Internal error: raw piece range produced ${pieces.size} pieces")
        }
        return FlashPiece(pieces[0], range.startBlock, range.blockCount)
    }

    /** Stages an image without flashing/booting it -> shared by flash(), boot(), and stage() overloads. */
    private suspend fun download(
        size: Long,
        source: (offset: Long, dest: ByteArray, destOffset: Int, length: Int) -> Int,
        onProgress: ((Progress) -> Unit)?,
    ): FastbootResult {
        if (size <= 0) throw FastbootException.BadArgument("Image size must be greater than 0 bytes")
        return connection.executeDownload(size, source, onProgress = onProgress)
    }

    // Upload / Fetch

    suspend fun upload(
        sink: (data: ByteArray, length: Int) -> Unit,
        onProgress: ((Progress) -> Unit)? = null,
    ) {
        connection.executeUpload(Commands.UPLOAD, sink, onProgress = onProgress)
    }

    suspend fun fetch(
        partition: String,
        sink: (data: ByteArray, length: Int) -> Unit,
        offset: Long? = null,
        size: Long? = null,
        onProgress: ((Progress) -> Unit)? = null,
    ) {
        connection.executeUpload(Commands.fetch(partition, offset, size), sink, onProgress = onProgress)
    }

    /**
     * Fetches a whole partition the way AOSP fastboot does: query `max-fetch-size` and
     * `partition-size`, then issue `fetch:<part>:<offset>:<size>` commands until complete.
     */
    suspend fun fetchPartition(
        partition: String,
        sink: (data: ByteArray, length: Int) -> Unit,
        onProgress: ((Progress) -> Unit)? = null,
    ): Long {
        val maxFetchSize =
            getMaxFetchSize()
                ?: throw FastbootException.DeviceFail(
                    "Device did not report max-fetch-size; fetch is not supported",
                )
        val partitionSize =
            getPartitionSize(partition)
                ?: throw FastbootException.DeviceFail("Invalid partition size for partition '$partition'")
        if (partitionSize <= 0) {
            throw FastbootException.DeviceFail("Invalid partition size for partition '$partition'")
        }

        var offset = 0L
        while (offset < partitionSize) {
            val chunkSize = minOf(maxFetchSize, partitionSize - offset)
            fetch(
                partition = partition,
                sink = sink,
                offset = offset,
                size = chunkSize,
                onProgress = { progress ->
                    onProgress?.invoke(Progress(offset + progress.current, partitionSize))
                },
            )
            offset += chunkSize
        }
        return partitionSize
    }

    // Erase

    suspend fun erase(
        partition: String,
        onInfo: ((String) -> Unit)? = null,
    ): FastbootResult = connection.rawCommand(Commands.erase(partition), onInfo = onInfo)

    // Boot control (non-staging)

    suspend fun continueBoot(onInfo: ((String) -> Unit)? = null): FastbootResult = connection.rawCommand(Commands.CONTINUE, onInfo = onInfo)

    suspend fun shutdown(onInfo: ((String) -> Unit)? = null): FastbootResult = connection.rawCommand(Commands.SHUTDOWN, onInfo = onInfo)

    suspend fun reboot(
        target: RebootTarget = RebootTarget.SYSTEM,
        onInfo: ((String) -> Unit)? = null,
    ): FastbootResult {
        val cmd = target.wire?.let { Commands.rebootTo(it) } ?: Commands.REBOOT
        return connection.rawCommand(cmd, onInfo = onInfo)
    }

    /** For any reboot target not covered by RebootTarget — vendor modes, or future standard targets. */
    suspend fun reboot(
        target: String,
        onInfo: ((String) -> Unit)? = null,
    ): FastbootResult = connection.rawCommand(Commands.rebootTo(target), onInfo = onInfo)

    // Slots / logical partitions

    suspend fun setActive(
        slot: String,
        onInfo: ((String) -> Unit)? = null,
    ): FastbootResult = connection.rawCommand(Commands.setActive(slot), onInfo = onInfo)

    suspend fun createLogicalPartition(
        partition: String,
        size: Long,
    ): FastbootResult = connection.rawCommand(Commands.createLogicalPartition(partition, size))

    suspend fun deleteLogicalPartition(partition: String): FastbootResult =
        connection.rawCommand(Commands.deleteLogicalPartition(partition))

    suspend fun resizeLogicalPartition(
        partition: String,
        size: Long,
    ): FastbootResult = connection.rawCommand(Commands.resizeLogicalPartition(partition, size))

    suspend fun updateSuper(
        partition: String,
        wipe: Boolean = false,
        onInfo: ((String) -> Unit)? = null,
    ): FastbootResult = connection.rawCommand(Commands.updateSuper(partition, wipe), onInfo = onInfo)

    // Snapshot update

    suspend fun snapshotUpdate(
        command: SnapshotCommand,
        onInfo: ((String) -> Unit)? = null,
    ): FastbootResult = connection.rawCommand(Commands.snapshotUpdate(command.wire), onInfo = onInfo)

    // OEM / GSI

    suspend fun oemCommand(
        cmd: String,
        onInfo: ((String) -> Unit)? = null,
    ): FastbootResult = connection.rawCommand(Commands.oem(cmd), onInfo = onInfo)

    suspend fun gsiCommand(
        cmd: String,
        onInfo: ((String) -> Unit)? = null,
    ): FastbootResult = connection.rawCommand(Commands.gsi(cmd), onInfo = onInfo)

    // Lock state

    suspend fun setLockMode(mode: LockMode): FastbootResult = connection.rawCommand(mode.wire)

    suspend fun flashingGetUnlockAbility(): Boolean = connection.rawCommand(Commands.FLASHING_GET_UNLOCK_ABILITY).response.trim() == "1"

    // Escape hatch

    suspend fun rawCommand(
        cmd: String,
        onInfo: ((String) -> Unit)? = null,
    ): FastbootResult = connection.rawCommand(cmd, onInfo = onInfo)

    /** Requests cancellation of the operation currently in flight. */
    fun cancelCurrentOperation() = connection.cancelCurrentOperation()

    /** Blocks until the device disconnects */
    fun waitForDisconnect() = connection.waitForDisconnect()

    val isClosed: Boolean get() = connection.isClosed

    override fun close() = connection.close()
}
