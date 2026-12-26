package io.github.rhythmcache.dioxamine.plugin

import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.security.MessageDigest

/** Shared low-level IO helpers for the archive and super-image packers. */
internal object ArchiveIo {
    const val COPY_BUFFER = 1024 * 1024

    fun sha256Hex(
        file: File,
        bufferSize: Int = COPY_BUFFER,
    ): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buffer = ByteArray(bufferSize)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun commitTemp(
        temp: File,
        dest: File,
        rejectDirectory: Boolean = false,
    ): Boolean {
        if (rejectDirectory && dest.exists() && dest.isDirectory) return false
        if (temp.renameTo(dest)) return true
        return runCatching {
            temp.copyTo(dest, overwrite = true)
            temp.delete()
            true
        }.getOrDefault(false)
    }

    fun skipFully(
        input: InputStream,
        bytes: Long,
        eofMessage: String = "Unexpected EOF",
    ) {
        var remaining = bytes
        while (remaining > 0L) {
            val skipped = input.skip(remaining)
            if (skipped > 0L) {
                remaining -= skipped
            } else {
                if (input.read() < 0) throw EOFException(eofMessage)
                remaining--
            }
        }
    }

    fun writeChannelFully(
        channel: FileChannel,
        position: Long,
        data: ByteArray,
        offset: Int,
        length: Int,
        errorMessage: String = "Cannot write output",
    ) {
        var current = position
        var sourceOffset = offset
        var remaining = length
        while (remaining > 0) {
            val written = channel.write(ByteBuffer.wrap(data, sourceOffset, remaining), current)
            if (written <= 0) throw java.io.IOException(errorMessage)
            current += written.toLong()
            sourceOffset += written
            remaining -= written
        }
    }
}
