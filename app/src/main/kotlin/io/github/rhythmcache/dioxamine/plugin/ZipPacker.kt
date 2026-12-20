package io.github.rhythmcache.dioxamine.plugin

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.apache.commons.compress.archivers.zip.Zip64Mode
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream

internal data class ZipPackOptions(
    val sourceDir: File,
    val destFile: File,
    val entries: List<String> = emptyList(),
    val compression: String = "deflate",
    val level: Int = 1,
    val overwrite: Boolean = true,
    val threads: Int = 0,
)

internal data class ZipPackResult(
    val path: String,
    val size: Long,
    val entries: Int,
    val bytes: Long,
    val compression: String,
    val level: Int,
    val threads: Int = 1,
    val warnings: List<String>,
)

internal object ZipPacker {
    private const val COPY_BUFFER = 512 * 1024
    private const val MAX_ENTRIES = 100_000

    fun pack(
        options: ZipPackOptions,
        reporter: ArchiveTaskReporter,
    ): ZipPackResult {
        val root = options.sourceDir.absoluteFile
        if (!root.isDirectory) {
            throw ArchiveOperationException(
                ArchiveErrorCodes.FILE_NOT_FOUND,
                "Source directory does not exist: ${root.absolutePath}",
            )
        }
        val compression = options.compression.trim().lowercase()
        if (compression != "deflate" && compression != "store") {
            throw ArchiveOperationException(
                ArchiveErrorCodes.INVALID_ARGUMENT,
                "compression must be deflate or store",
            )
        }
        if (options.level !in 1..9) {
            throw ArchiveOperationException(ArchiveErrorCodes.INVALID_ARGUMENT, "level must be between 1 and 9")
        }
        val rootCanonical = root.canonicalFile
        val dest = options.destFile.absoluteFile
        val destParent = dest.parentFile
        if (destParent == null) {
            throw ArchiveOperationException(ArchiveErrorCodes.INVALID_ARGUMENT, "Output path has no parent directory")
        }
        if (!destParent.exists() && !destParent.mkdirs() && !destParent.isDirectory) {
            throw ArchiveOperationException(
                ArchiveErrorCodes.IO_ERROR,
                "Cannot create output directory: ${destParent.absolutePath}",
            )
        }
        val destCanonical = destParent.canonicalFile.resolve(dest.name).canonicalFile
        if (destCanonical == rootCanonical || destCanonical.path.startsWith(rootCanonical.path + File.separator)) {
            throw ArchiveOperationException(
                ArchiveErrorCodes.INVALID_ARGUMENT,
                "Output archive must be outside the source directory",
            )
        }
        if (dest.exists() && dest.isDirectory) {
            throw ArchiveOperationException(ArchiveErrorCodes.INVALID_ARGUMENT, "Output path is a directory: ${dest.absolutePath}")
        }
        if (dest.exists() && dest == rootCanonical) {
            throw ArchiveOperationException(
                ArchiveErrorCodes.INVALID_ARGUMENT,
                "Output archive must be outside the source directory",
            )
        }
        if (dest.exists() && !options.overwrite) {
            throw ArchiveOperationException(ArchiveErrorCodes.OUTPUT_EXISTS, "Output already exists: ${dest.absolutePath}")
        }
        val plan = buildPlan(rootCanonical, options.entries)
        if (plan.files.isEmpty() && plan.directories.isEmpty()) {
            throw ArchiveOperationException(ArchiveErrorCodes.INVALID_ARGUMENT, "No matching entries to pack")
        }
        val threads =
            if (compression == "deflate") {
                ArchiveConcurrency.resolve(options.threads, plan.files.size)
            } else {
                1
            }
        reporter.report(
            phase = "checking",
            current = 0L,
            total = plan.totalBytes,
            message = "Checking files",
            force = true,
            entriesDone = 0,
            entriesTotal = plan.files.size + plan.directories.size,
        )
        val temp = File.createTempFile("zip-${dest.name}.", ".part", destParent)
        try {
            val packed = writeZip(temp, rootCanonical, plan, options, compression, reporter, threads)
            reporter.checkCancelled()
            if (!commitTemp(temp, dest)) {
                throw ArchiveOperationException(ArchiveErrorCodes.IO_ERROR, "Cannot replace ${dest.absolutePath}")
            }
            reporter.report(
                phase = "done",
                current = packed.bytes,
                total = packed.bytes,
                message = "Done",
                force = true,
                entriesDone = packed.entries,
                entriesTotal = packed.entries,
            )
            return ZipPackResult(
                path = dest.absolutePath,
                size = dest.length(),
                entries = packed.entries,
                bytes = packed.bytes,
                compression = compression,
                level = options.level,
                threads = threads,
                warnings = plan.warnings,
            )
        } finally {
            if (temp.exists()) runCatching { temp.delete() }
        }
    }

    private fun writeZip(
        temp: File,
        root: File,
        plan: ZipPlan,
        options: ZipPackOptions,
        compression: String,
        reporter: ArchiveTaskReporter,
        threads: Int,
    ): Packed {
        val deflate = compression == "deflate"
        if (deflate && threads > 1 && plan.files.size > 1) {
            return writeZipParallel(temp, root, plan, options, reporter, threads)
        }
        return writeZipSequential(temp, root, plan, options, compression, reporter)
    }

    private fun writeZipSequential(
        temp: File,
        root: File,
        plan: ZipPlan,
        options: ZipPackOptions,
        compression: String,
        reporter: ArchiveTaskReporter,
    ): Packed {
        var bytes = 0L
        var entries = 0
        val deflate = compression == "deflate"
        ZipOutputStream(BufferedOutputStream(FileOutputStream(temp), COPY_BUFFER)).use { zip ->
            if (deflate) zip.setLevel(options.level)
            plan.directories.forEach { directory ->
                reporter.checkCancelled()
                val name = "${directory.relativeTo(root).path.replace(File.separatorChar, '/')}/"
                val entry = ZipEntry(name)
                entry.method = ZipEntry.STORED
                entry.size = 0L
                entry.compressedSize = 0L
                entry.crc = 0L
                entry.time = directory.lastModified()
                zip.putNextEntry(entry)
                zip.closeEntry()
                entries++
                reporter.report(
                    phase = "packing",
                    current = bytes,
                    total = plan.totalBytes,
                    message = "Packing ${entry.name}",
                    entry = name,
                    entriesDone = entries,
                    entriesTotal = plan.files.size + plan.directories.size,
                )
            }
            plan.files.forEach { file ->
                reporter.checkCancelled()
                val relative = file.relativeTo(root).path.replace(File.separatorChar, '/')
                val name = relative
                val stat = if (deflate) null else fileStat(file)
                val entry = ZipEntry(name)
                entry.time = file.lastModified()
                if (deflate) {
                    entry.method = ZipEntry.DEFLATED
                } else {
                    entry.method = ZipEntry.STORED
                    entry.size = stat!!.size
                    entry.compressedSize = stat.size
                    entry.crc = stat.crc
                }
                zip.putNextEntry(entry)
                BufferedInputStream(FileInputStream(file), COPY_BUFFER).use { input ->
                    val buffer = ByteArray(COPY_BUFFER)
                    while (true) {
                        reporter.checkCancelled()
                        val read = input.read(buffer)
                        if (read < 0) break
                        if (read == 0) continue
                        zip.write(buffer, 0, read)
                        bytes += read
                        reporter.report(
                            phase = "packing",
                            current = bytes,
                            total = plan.totalBytes,
                            message = "Packing $name",
                            entry = name,
                            entriesDone = entries,
                            entriesTotal = plan.files.size + plan.directories.size,
                        )
                    }
                }
                zip.closeEntry()
                entries++
                reporter.report(
                    phase = "packing",
                    current = bytes,
                    total = plan.totalBytes,
                    message = "Packing $name",
                    entry = name,
                    entriesDone = entries,
                    entriesTotal = plan.files.size + plan.directories.size,
                )
            }
        }
        return Packed(entries = entries, bytes = bytes)
    }

    private fun writeZipParallel(
        temp: File,
        root: File,
        plan: ZipPlan,
        options: ZipPackOptions,
        reporter: ArchiveTaskReporter,
        threads: Int,
    ): Packed {
        val totalEntries = plan.files.size + plan.directories.size
        val bytesDone = AtomicLong(0L)
        val entriesDone = AtomicInteger(plan.directories.size)
        val tempParent = temp.parentFile ?: File(".")
        val tempFiles = ConcurrentLinkedQueue<File>()
        val executor = Executors.newFixedThreadPool(threads)
        try {
            val futures =
                plan.files.mapIndexed { index, file ->
                    val relative = file.relativeTo(root).path.replace(File.separatorChar, '/')
                    executor.submit(
                        Callable {
                            reporter.checkCancelled()
                            val compressed = compressFile(file, options.level, tempParent, tempFiles) { delta ->
                                reporter.checkCancelled()
                                if (Thread.currentThread().isInterrupted) throw ArchiveCancelledException()
                                val current = bytesDone.addAndGet(delta)
                                reporter.report(
                                    phase = "packing",
                                    current = current,
                                    total = plan.totalBytes,
                                    message = "Compressing $relative",
                                    entry = relative,
                                    entriesDone = entriesDone.get(),
                                    entriesTotal = totalEntries,
                                )
                            }
                            entriesDone.incrementAndGet()
                            reporter.report(
                                phase = "packing",
                                current = bytesDone.get(),
                                total = plan.totalBytes,
                                message = "Compressed $relative",
                                entry = relative,
                                entriesDone = entriesDone.get(),
                                entriesTotal = totalEntries,
                            )
                            CompressedFile(
                                index = index,
                                file = file,
                                relative = relative,
                                metadata = compressed,
                            )
                        },
                    )
                }
            val compressedFiles =
                try {
                    futures.map { future ->
                        try {
                            future.get()
                        } catch (e: ExecutionException) {
                            futures.forEach { it.cancel(true) }
                            val cause = e.cause
                            when (cause) {
                                is ArchiveOperationException -> throw cause
                                is IOException -> throw ArchiveOperationException(ArchiveErrorCodes.IO_ERROR, cause.message ?: "zip compression failed")
                                else -> throw ArchiveOperationException(
                                    ArchiveErrorCodes.IO_ERROR,
                                    cause?.message ?: "zip compression failed",
                                )
                            }
                        }
                    }
                } catch (e: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw ArchiveCancelledException()
                }
            reporter.checkCancelled()
            ZipArchiveOutputStream(BufferedOutputStream(FileOutputStream(temp), COPY_BUFFER)).use { zip ->
                zip.setEncoding("UTF-8")
                zip.setFallbackToUTF8(true)
                zip.setUseZip64(Zip64Mode.AsNeeded)
                plan.directories.forEach { directory ->
                    reporter.checkCancelled()
                    val name = "${directory.relativeTo(root).path.replace(File.separatorChar, '/')}/"
                    val entry = ZipArchiveEntry(name)
                    entry.method = ZipEntry.STORED
                    entry.size = 0L
                    entry.compressedSize = 0L
                    entry.crc = 0L
                    entry.time = directory.lastModified()
                    zip.putArchiveEntry(entry)
                    zip.closeArchiveEntry()
                }
                compressedFiles.sortedBy { it.index }.forEach { result ->
                    reporter.checkCancelled()
                    val entry = ZipArchiveEntry(result.relative)
                    entry.method = ZipEntry.DEFLATED
                    entry.size = result.metadata.size
                    entry.compressedSize = result.metadata.compressedSize
                    entry.crc = result.metadata.crc
                    entry.time = result.file.lastModified()
                    FileInputStream(result.metadata.compressed).use { input ->
                        zip.addRawArchiveEntry(entry, input)
                    }
                }
            }
            return Packed(
                entries = totalEntries,
                bytes = bytesDone.get(),
            )
        } finally {
            executor.shutdownNow()
            runCatching { executor.awaitTermination(5, TimeUnit.SECONDS) }
            tempFiles.forEach { runCatching { it.delete() } }
        }
    }

    private fun compressFile(
        source: File,
        level: Int,
        tempParent: File,
        tempFiles: ConcurrentLinkedQueue<File>,
        onBytes: (Long) -> Unit,
    ): CompressedFileData {
        val temp = File.createTempFile("zip-entry-", ".part", tempParent)
        tempFiles += temp
        val crc = CRC32()
        var size = 0L
        var compressedSize = 0L
        val deflater = Deflater(level, true)
        try {
            FileOutputStream(temp).use { output ->
                BufferedInputStream(FileInputStream(source), COPY_BUFFER).use { input ->
                    val buffer = ByteArray(COPY_BUFFER)
                    val outBuffer = ByteArray(COPY_BUFFER)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        if (read == 0) continue
                        crc.update(buffer, 0, read)
                        size += read
                        onBytes(read.toLong())
                        deflater.setInput(buffer, 0, read)
                        while (!deflater.needsInput()) {
                            val written = deflater.deflate(outBuffer)
                            if (written > 0) {
                                output.write(outBuffer, 0, written)
                                compressedSize += written
                            }
                        }
                    }
                    deflater.finish()
                    while (!deflater.finished()) {
                        val written = deflater.deflate(outBuffer)
                        if (written > 0) {
                            output.write(outBuffer, 0, written)
                            compressedSize += written
                        }
                    }
                }
            }
        } finally {
            deflater.end()
        }
        return CompressedFileData(
            compressed = temp,
            size = size,
            compressedSize = compressedSize,
            crc = crc.value,
        )
    }

    private fun buildPlan(
        root: File,
        requested: List<String>,
    ): ZipPlan {
        val normalizedRequested =
            requested
                .map { it.trim().replace('\\', '/') }
                .filter { it.isNotEmpty() }
                .map { it.trimEnd('/') }
                .filter { it.isNotEmpty() }
        if (normalizedRequested.any { path ->
                path.startsWith("/") ||
                    path.split('/').any { part ->
                        part == ".." || part == "." || part.isEmpty()
                    }
            }
        ) {
            throw ArchiveOperationException(ArchiveErrorCodes.INVALID_ARGUMENT, "entries must be relative paths inside the source directory")
        }
        val normalizedEntries = normalizedRequested
        val rootPath = root.canonicalPath
        val files = mutableListOf<File>()
        val directories = mutableListOf<File>()
        val warnings = mutableListOf<String>()
        val seen = mutableSetOf<String>()

        fun addFile(file: File) {
            val canonical = file.canonicalFile
            if (!canonical.path.startsWith(rootPath + File.separator)) {
                throw ArchiveOperationException(
                    ArchiveErrorCodes.INVALID_ARGUMENT,
                    "Entry escapes source directory: ${file.path}",
                )
            }
            if (!file.isFile && !file.isDirectory) {
                warnings += "Skipped non-regular file: ${file.relativeTo(root).path}"
                return
            }
            if (file.isFile) {
                if (seen.add(canonical.path)) files += file
            }
        }

        fun walk(directory: File) {
            if (!directory.isDirectory) return
            val children =
                directory.listFiles()
                    ?: throw ArchiveOperationException(
                        ArchiveErrorCodes.IO_ERROR,
                        "Cannot list directory: ${directory.absolutePath}",
                    )
            children.sortedBy { it.name }.forEach { child ->
                if (Files.isSymbolicLink(child.toPath())) {
                    warnings += "Skipped symbolic link: ${child.relativeTo(root).path}"
                    return@forEach
                }
                if (child.isDirectory) {
                    if (seen.add(child.canonicalPath)) {
                        directories += child
                        walk(child)
                    }
                } else {
                    if (child.isFile) {
                        if (seen.add(child.canonicalPath)) {
                            files += child
                        }
                    } else {
                        warnings += "Skipped non-regular file: ${child.relativeTo(root).path}"
                    }
                }
            }
        }

        if (normalizedEntries.isEmpty()) {
            walk(root)
        } else {
            normalizedEntries.forEach { requestedPath ->
                val candidate = File(root, requestedPath)
                val canonical = candidate.canonicalFile
                if (!canonical.path.startsWith(rootPath + File.separator)) {
                    throw ArchiveOperationException(
                        ArchiveErrorCodes.INVALID_ARGUMENT,
                        "Entry escapes source directory: $requestedPath",
                    )
                }
                if (!candidate.exists()) {
                    throw ArchiveOperationException(
                        ArchiveErrorCodes.FILE_NOT_FOUND,
                        "Entry does not exist: $requestedPath",
                    )
                }
                if (Files.isSymbolicLink(candidate.toPath())) {
                    warnings += "Skipped symbolic link: $requestedPath"
                    return@forEach
                }
                if (candidate.isDirectory) {
                    if (seen.add(canonical.path)) directories += candidate
                    walk(candidate)
                } else {
                    addFile(candidate)
                }
            }
        }
        if (files.size + directories.size > MAX_ENTRIES) {
            throw ArchiveOperationException(
                ArchiveErrorCodes.INVALID_ARGUMENT,
                "Too many entries to pack (limit $MAX_ENTRIES)",
            )
        }
        return ZipPlan(
            files = files,
            directories = directories,
            totalBytes = files.sumOf { it.length() },
            warnings = warnings,
        )
    }

    private fun fileStat(file: File): Stat {
        val crc = CRC32()
        var size = 0L
        FileInputStream(file).use { input ->
            val buffer = ByteArray(COPY_BUFFER)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                crc.update(buffer, 0, read)
                size += read
            }
        }
        return Stat(size = size, crc = crc.value)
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

    private data class ZipPlan(
        val files: List<File>,
        val directories: List<File>,
        val totalBytes: Long,
        val warnings: List<String>,
    )

    private data class Packed(
        val entries: Int,
        val bytes: Long,
    )

    private data class Stat(
        val size: Long,
        val crc: Long,
    )

    private data class CompressedFileData(
        val compressed: File,
        val size: Long,
        val compressedSize: Long,
        val crc: Long,
    )

    private data class CompressedFile(
        val index: Int,
        val file: File,
        val relative: String,
        val metadata: CompressedFileData,
    )
}
