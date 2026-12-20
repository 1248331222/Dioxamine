package io.github.rhythmcache.dioxamine.plugin

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.Files
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

internal data class ZipPackOptions(
    val sourceDir: File,
    val destFile: File,
    val entries: List<String> = emptyList(),
    val compression: String = "deflate",
    val level: Int = 6,
    val overwrite: Boolean = true,
)

internal data class ZipPackResult(
    val path: String,
    val size: Long,
    val entries: Int,
    val bytes: Long,
    val compression: String,
    val level: Int,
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
            val packed = writeZip(temp, rootCanonical, plan, options, compression, reporter)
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
}
