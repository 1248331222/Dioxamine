package io.github.rhythmcache.dioxamine.plugin

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream

enum class ArchiveFormat(
    val id: String,
    val label: String,
) {
    ZIP("zip", "ZIP"),
    TAR("tar", "TAR"),
    TAR_GZ("tar.gz", "TAR.GZ"),
    GZIP("gzip", "GZIP"),
    UNKNOWN("unknown", "Unknown"),
}

data class ArchiveEntryInfo(
    val name: String,
    val size: Long,
    val isDirectory: Boolean,
)

data class ArchiveExtractStats(
    val format: ArchiveFormat,
    val destDir: String,
    val files: Int,
    val directories: Int,
    val skipped: Int,
    val bytes: Long,
)

data class ArchiveProgressInfo(
    val currentEntry: String,
    val filesDone: Int,
    val bytesOut: Long,
)

data class ArchiveExtractOptions(
    val entries: Set<String>? = null,
    val overwrite: Boolean = true,
)

/**
 * Zero-dependency archive support for factory images ("线刷包").
 *
 * Supported containers: ZIP, TAR, TAR.GZ/TGZ and single-file GZIP. TAR also
 * covers Samsung-style `.tar.md5` files because the trailing MD5 digest sits
 * after the end-of-archive marker and is therefore ignored by the reader.
 */
object ArchiveSupport {
    private const val BLOCK = 512
    private const val BUFFER = 128 * 1024
    private const val LIST_LIMIT = 20_000

    fun detect(file: File): ArchiveFormat {
        require(file.exists() && file.isFile) { "Archive does not exist: ${file.absolutePath}" }
        if (file.length() == 0L) return ArchiveFormat.UNKNOWN

        val header = ByteArray(BLOCK)
        val count = FileInputStream(file).use { it.read(header) }

        if (count >= 4 && header.isZipMagic()) return ArchiveFormat.ZIP

        if (count >= 2 && header[0] == 0x1F.toByte() && header[1] == 0x8B.toByte()) {
            val sample = ByteArray(BLOCK)
            val sampleCount =
                runCatching {
                    GZIPInputStream(BufferedInputStream(FileInputStream(file))).use { it.read(sample) }
                }.getOrDefault(0)
            return if (sampleCount > 0 && looksLikeTar(sample, sampleCount)) {
                ArchiveFormat.TAR_GZ
            } else {
                ArchiveFormat.GZIP
            }
        }

        if (looksLikeTar(header, count)) return ArchiveFormat.TAR

        val name = file.name.lowercase()
        return when {
            name.endsWith(".zip") -> ArchiveFormat.ZIP
            name.endsWith(".tar.md5") || name.endsWith(".tar") -> ArchiveFormat.TAR
            name.endsWith(".tgz") || name.endsWith(".tar.gz") -> ArchiveFormat.TAR_GZ
            name.endsWith(".gz") -> ArchiveFormat.GZIP
            else -> ArchiveFormat.UNKNOWN
        }
    }

    fun list(file: File, limit: Int = LIST_LIMIT): List<ArchiveEntryInfo> {
        val format = detect(file)
        return when (format) {
            ArchiveFormat.ZIP -> listZip(file, limit)
            ArchiveFormat.TAR -> listTar(FileInputStream(file), limit)
            ArchiveFormat.TAR_GZ -> listTar(GZIPInputStream(BufferedInputStream(FileInputStream(file))), limit)
            ArchiveFormat.GZIP -> listOf(ArchiveEntryInfo(gzipOutputName(file.name), file.length(), false))
            ArchiveFormat.UNKNOWN -> throw IOException("Unsupported archive format: ${file.name}")
        }
    }

    fun extract(
        file: File,
        destDir: File,
        options: ArchiveExtractOptions = ArchiveExtractOptions(),
        onProgress: (ArchiveProgressInfo) -> Unit = {},
    ): ArchiveExtractStats {
        val format = detect(file)
        if (format == ArchiveFormat.UNKNOWN) {
            throw IOException(
                "Unsupported archive format: ${file.name}. " +
                    "Supported: .zip, .tar, .tar.gz/.tgz, .tar.md5, .gz (single file).",
            )
        }

        destDir.mkdirs()
        if (!destDir.isDirectory) throw IOException("Cannot create extraction directory: ${destDir.absolutePath}")

        val wanted = options.entries?.takeIf { it.isNotEmpty() }
        val counters = Counters()

        return when (format) {
            ArchiveFormat.ZIP -> extractZip(file, destDir, wanted, options.overwrite, counters, onProgress)
            ArchiveFormat.TAR -> extractTar(FileInputStream(file), file, destDir, wanted, options.overwrite, counters, onProgress)
            ArchiveFormat.TAR_GZ ->
                extractTar(
                    GZIPInputStream(BufferedInputStream(FileInputStream(file))),
                    file,
                    destDir,
                    wanted,
                    options.overwrite,
                    counters,
                    onProgress,
                )
            ArchiveFormat.GZIP -> extractGzip(file, destDir, options.overwrite, counters, onProgress)
            ArchiveFormat.UNKNOWN -> throw IOException("Unsupported archive format")
        }
    }

    // ---------------------------------------------------------------------
    // ZIP
    // ---------------------------------------------------------------------

    private fun listZip(file: File, limit: Int): List<ArchiveEntryInfo> {
        val fromCentralDirectory =
            runCatching {
                ZipFile(file).use { zip ->
                    zip.entries().asSequence().take(limit).map {
                        ArchiveEntryInfo(it.name, it.size.coerceAtLeast(0L), it.isDirectory)
                    }.toList()
                }
            }.getOrNull()
        if (fromCentralDirectory != null) return fromCentralDirectory

        // Fallback for archives the platform ZipFile cannot parse (e.g. ZIP64).
        val result = mutableListOf<ArchiveEntryInfo>()
        ZipInputStream(BufferedInputStream(FileInputStream(file))).use { zip ->
            while (result.size < limit) {
                val entry = zip.nextEntry ?: break
                result += ArchiveEntryInfo(entry.name, entry.size.coerceAtLeast(0L), entry.isDirectory)
                zip.closeEntry()
            }
        }
        return result
    }

    private fun extractZip(
        file: File,
        destDir: File,
        wanted: Set<String>?,
        overwrite: Boolean,
        counters: Counters,
        onProgress: (ArchiveProgressInfo) -> Unit,
    ): ArchiveExtractStats {
        ZipInputStream(BufferedInputStream(FileInputStream(file))).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val name = entry.name.normalizeEntryName()
                if (name.isEmpty()) {
                    zip.closeEntry()
                    continue
                }
                if (wanted != null && name !in wanted) {
                    counters.skipped++
                    zip.closeEntry()
                    continue
                }

                val target = safeTarget(destDir, name)
                if (entry.isDirectory) {
                    target.mkdirs()
                    counters.directories++
                } else {
                    if (!overwrite && target.exists()) {
                        counters.skipped++
                    } else {
                        target.parentFile?.mkdirs()
                        BufferedOutputStream(FileOutputStream(target)).use { out ->
                            counters.bytes += copyStream(zip, out)
                        }
                        runCatching { target.setLastModified(entry.time) }
                        counters.files++
                    }
                }
                zip.closeEntry()
                onProgress(ArchiveProgressInfo(name, counters.files, counters.bytes))
            }
        }
        return counters.toStats(ArchiveFormat.ZIP, destDir)
    }

    // ---------------------------------------------------------------------
    // TAR
    // ---------------------------------------------------------------------

    private fun listTar(
        input: InputStream,
        limit: Int,
    ): List<ArchiveEntryInfo> {
        val result = mutableListOf<ArchiveEntryInfo>()
        BufferedInputStream(input).use { buffered ->
            val tar = TarReader(buffered)
            while (result.size < limit) {
                val entry = tar.nextEntry() ?: break
                result += ArchiveEntryInfo(entry.name.normalizeEntryName(), entry.size, entry.type == '5')
                tar.skipCurrentEntry()
            }
        }
        return result
    }

    private fun extractTar(
        input: InputStream,
        archive: File,
        destDir: File,
        wanted: Set<String>?,
        overwrite: Boolean,
        counters: Counters,
        onProgress: (ArchiveProgressInfo) -> Unit,
    ): ArchiveExtractStats {
        BufferedInputStream(input).use { buffered ->
            val tar = TarReader(buffered)
            while (true) {
                val entry = tar.nextEntry() ?: break
                val name = entry.name.normalizeEntryName()
                if (name.isEmpty()) {
                    tar.skipCurrentEntry()
                    continue
                }
                if (wanted != null && name !in wanted) {
                    counters.skipped++
                    tar.skipCurrentEntry()
                    continue
                }

                if (entry.type == '2') {
                    // Symlinks are intentionally not materialised: they could point
                    // outside the extraction directory.
                    counters.skipped++
                    tar.skipCurrentEntry()
                    continue
                }

                val target = safeTarget(destDir, name)
                if (entry.type == '5') {
                    target.mkdirs()
                    counters.directories++
                    tar.skipCurrentEntry()
                } else if (entry.type == '0' || entry.type == '\u0000' || entry.type == '7') {
                    if (!overwrite && target.exists()) {
                        counters.skipped++
                        tar.skipCurrentEntry()
                    } else {
                        target.parentFile?.mkdirs()
                        BufferedOutputStream(FileOutputStream(target)).use { out ->
                            counters.bytes += tar.copyCurrentEntry(out)
                        }
                        runCatching { target.setLastModified(entry.modified * 1000L) }
                        counters.files++
                    }
                } else {
                    counters.skipped++
                    tar.skipCurrentEntry()
                }
                onProgress(ArchiveProgressInfo(name, counters.files, counters.bytes))
            }
        }
        if (archive.length() == 0L) throw IOException("Archive is empty")
        return counters.toStats(ArchiveFormat.TAR, destDir)
    }

    // ---------------------------------------------------------------------
    // GZIP (single file)
    // ---------------------------------------------------------------------

    private fun extractGzip(
        file: File,
        destDir: File,
        overwrite: Boolean,
        counters: Counters,
        onProgress: (ArchiveProgressInfo) -> Unit,
    ): ArchiveExtractStats {
        val name = gzipOutputName(file.name).normalizeEntryName()
        val target = safeTarget(destDir, name)
        if (!overwrite && target.exists()) {
            counters.skipped++
        } else {
            target.parentFile?.mkdirs()
            GZIPInputStream(BufferedInputStream(FileInputStream(file))).use { gzip ->
                BufferedOutputStream(FileOutputStream(target)).use { out ->
                    counters.bytes += copyStream(gzip, out)
                }
            }
            counters.files++
        }
        onProgress(ArchiveProgressInfo(name, counters.files, counters.bytes))
        return counters.toStats(ArchiveFormat.GZIP, destDir)
    }

    // ---------------------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------------------

    private fun gzipOutputName(archiveName: String): String {
        val lower = archiveName.lowercase()
        return when {
            lower.endsWith(".tar.gz") -> archiveName.dropLast(3)
            lower.endsWith(".tgz") -> archiveName.dropLast(4) + ".tar"
            lower.endsWith(".gz") -> archiveName.dropLast(3)
            else -> "$archiveName.out"
        }
    }

    private fun safeTarget(destDir: File, entryName: String): File {
        val cleaned = entryName.replace('\\', '/').trimStart('/')
        val target = File(destDir, cleaned).canonicalFile
        val base = destDir.canonicalFile
        if (target != base && !target.path.startsWith(base.path + File.separator)) {
            throw IOException("Blocked archive entry outside destination: $entryName")
        }
        return target
    }

    private fun copyStream(
        input: InputStream,
        output: OutputStream,
    ): Long {
        val buffer = ByteArray(BUFFER)
        var total = 0L
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            output.write(buffer, 0, read)
            total += read
        }
        return total
    }

    private fun ByteArray.isZipMagic(): Boolean =
        this[0] == 0x50.toByte() &&
            this[1] == 0x4B.toByte() &&
            (
                (this[2] == 0x03.toByte() && this[3] == 0x04.toByte()) ||
                    (this[2] == 0x05.toByte() && this[3] == 0x06.toByte()) ||
                    (this[2] == 0x07.toByte() && this[3] == 0x08.toByte())
            )

    private fun looksLikeTar(
        header: ByteArray,
        count: Int,
    ): Boolean {
        if (count < 512) return false
        if (count >= 262 && header[257] == 'u'.code.toByte() && header[258] == 's'.code.toByte() &&
            header[259] == 't'.code.toByte() && header[260] == 'a'.code.toByte() && header[261] == 'r'.code.toByte()
        ) {
            return true
        }
        val stored = parseOctal(header, 148, 8) ?: return false
        var sum = 0L
        for (i in 0 until 512) {
            sum += if (i in 148..155) 32L else (header[i].toInt() and 0xFF).toLong()
        }
        return sum == stored
    }

    internal fun parseOctal(
        block: ByteArray,
        offset: Int,
        length: Int,
    ): Long? {
        var start = offset
        var end = offset + length
        while (start < end && (block[start] == 0.toByte() || block[start] == ' '.code.toByte())) start++
        while (end > start && (block[end - 1] == 0.toByte() || block[end - 1] == ' '.code.toByte())) end--
        if (start >= end) return 0L
        var value = 0L
        for (i in start until end) {
            val digit = block[i].toInt() and 0xFF
            if (digit < '0'.code || digit > '7'.code) {
                if (i == start && (digit and 0x80) != 0) {
                    // GNU base-256 encoding for large values.
                    var big = 0L
                    for (j in start until offset + length) {
                        big = (big shl 8) or (block[j].toLong() and 0xFF)
                    }
                    return big and Long.MAX_VALUE
                }
                return null
            }
            value = value * 8 + (digit - '0'.code)
        }
        return value
    }

    internal fun readString(
        block: ByteArray,
        offset: Int,
        length: Int,
    ): String {
        var end = offset
        while (end < offset + length && block[end] != 0.toByte()) end++
        return String(block, offset, end - offset, Charsets.UTF_8)
    }


    private class Counters {
        var files = 0
        var directories = 0
        var skipped = 0
        var bytes = 0L

        fun toStats(
            format: ArchiveFormat,
            destDir: File,
        ): ArchiveExtractStats =
            ArchiveExtractStats(
                format = format,
                destDir = destDir.absolutePath,
                files = files,
                directories = directories,
                skipped = skipped,
                bytes = bytes,
            )
    }
}

private fun String.normalizeEntryName(): String {
    val slashed = replace('\\', '/')
    val parts = ArrayDeque<String>()
    slashed.split('/').forEach { part ->
        when (part) {
            "", "." -> Unit
            ".." -> if (parts.isNotEmpty()) parts.removeLast()
            else -> parts.addLast(part)
        }
    }
    val normalized = parts.joinToString("/")
    return if (endsWith("/") && normalized.isNotEmpty()) "$normalized/" else normalized
}

internal class TarEntry(
    val name: String,
    val size: Long,
    val type: Char,
    val modified: Long,
)

/**
 * Minimal streaming TAR reader with GNU long-name and PAX header support.
 */
internal class TarReader(private val input: InputStream) {
    private var remainingData = 0L
    private var padding = 0

    fun nextEntry(): TarEntry? {
        skipCurrentEntry()
        var pendingName: String? = null
        var pendingLink: String? = null
        val pax = mutableMapOf<String, String>()

        while (true) {
            val header = readBlock() ?: return null
            if (header.all { it == 0.toByte() }) return null

            val type = header[156].toInt().toChar()
            val rawSize = ArchiveSupport.parseOctal(header, 124, 12) ?: 0L
            val modified = ArchiveSupport.parseOctal(header, 136, 12) ?: 0L
            var name = ArchiveSupport.readString(header, 0, 100)
            val prefix = ArchiveSupport.readString(header, 345, 155)
            if (prefix.isNotEmpty()) name = "$prefix/$name"

            when (type) {
                'L' -> {
                    pendingName = readDataAsString(rawSize)
                    continue
                }
                'K' -> {
                    pendingLink = readDataAsString(rawSize)
                    continue
                }
                'x', 'g' -> {
                    parsePax(readDataAsString(rawSize), pax)
                    continue
                }
                else -> Unit
            }

            val finalName = pax["path"] ?: pendingName ?: name
            val finalSize = pax["size"]?.toLongOrNull() ?: rawSize
            remainingData = finalSize
            padding = ((BLOCK - (finalSize % BLOCK)) % BLOCK).toInt()
            return TarEntry(
                name = finalName,
                size = finalSize,
                type = when (type) {
                    '\u0000' -> '0'
                    else -> type
                },
                modified = modified,
            )
        }
    }

    fun copyCurrentEntry(output: OutputStream): Long {
        val buffer = ByteArray(BUFFER)
        var copied = 0L
        while (remainingData > 0) {
            val want = minOf(buffer.size.toLong(), remainingData).toInt()
            val read = input.read(buffer, 0, want)
            if (read < 0) throw IOException("Unexpected end of TAR stream")
            output.write(buffer, 0, read)
            remainingData -= read
            copied += read
        }
        skipPadding()
        return copied
    }

    fun skipCurrentEntry() {
        skipBytes(remainingData)
        remainingData = 0
        skipPadding()
    }

    private fun skipPadding() {
        if (padding > 0) skipBytes(padding.toLong())
        padding = 0
    }

    private fun skipBytes(count: Long) {
        var left = count
        val buffer = ByteArray(8 * 1024)
        while (left > 0) {
            val read = input.read(buffer, 0, minOf(buffer.size.toLong(), left).toInt())
            if (read < 0) break
            left -= read
        }
    }

    private fun readBlock(): ByteArray? {
        val block = ByteArray(BLOCK)
        var offset = 0
        while (offset < BLOCK) {
            val read = input.read(block, offset, BLOCK - offset)
            if (read < 0) {
                return if (offset == 0) null else throw IOException("Truncated TAR header")
            }
            offset += read
        }
        return block
    }

    private fun readDataAsString(size: Long): String {
        if (size <= 0 || size > 1024 * 1024) {
            skipBytes(size)
            skipBytes((BLOCK - (size % BLOCK)) % BLOCK)
            return ""
        }
        val bytes = ByteArray(size.toInt())
        var offset = 0
        while (offset < bytes.size) {
            val read = input.read(bytes, offset, bytes.size - offset)
            if (read < 0) throw IOException("Unexpected end of TAR stream")
            offset += read
        }
        skipBytes((BLOCK - (size % BLOCK)) % BLOCK)
        return String(bytes, Charsets.UTF_8).trimEnd('\u0000')
    }

    private fun parsePax(
        payload: String,
        target: MutableMap<String, String>,
    ) {
        var index = 0
        while (index < payload.length) {
            val space = payload.indexOf(' ', index)
            if (space < 0) break
            val length = payload.substring(index, space).toIntOrNull() ?: break
            if (length <= 0 || index + length > payload.length) break
            val record = payload.substring(space + 1, index + length - 1)
            val eq = record.indexOf('=')
            if (eq > 0) {
                val key = record.substring(0, eq)
                val value = record.substring(eq + 1)
                if (key == "path" || key == "linkpath" || key == "size") {
                    target[key] = value
                }
            }
            index += length
        }
    }

    private companion object {
        const val BLOCK = 512
        const val BUFFER = 128 * 1024
    }
}