package io.github.rhythmcache.dioxamine.fastboot

import android.os.ParcelFileDescriptor
import io.github.rhythmcache.fastboot.FastbootClient
import io.github.rhythmcache.fastboot.FastbootException
import io.github.rhythmcache.fastboot.sparse.FileChannelSource
import io.github.rhythmcache.fastboot.sparse.ImageAnalyzer
import java.io.File
import java.io.FileDescriptor
import java.io.FileInputStream
import java.io.RandomAccessFile

/**
 * AOSP-style flash preflight checks.
 *
 * AOSP fastboot queries the target partition before writing, rejects an image
 * that is larger than the partition unless `--force` was supplied, and only
 * resizes logical partitions when the device is in userspace fastboot
 * (fastbootd). Doing this before `download:` avoids leaving a device half
 * flashed when the bootloader would reject the write anyway.
 */
object FastbootTargetChecks {
    /** Expanded (block-count * block-size) size for sparse images, otherwise file length. */
    fun expandedSize(file: File): Long? =
        runCatching {
            RandomAccessFile(file, "r").use { raf ->
                val header = ImageAnalyzer.readSparseHeader(FileChannelSource(raf.channel, raf.length()))
                header?.let { it.totalBlocks * it.blockSize } ?: raf.length()
            }
        }.getOrNull()

    /** Same as [expandedSize], but works on a SAF file descriptor without taking ownership of it. */
    fun expandedSize(
        fd: FileDescriptor,
        size: Long,
    ): Long? =
        runCatching {
            ParcelFileDescriptor.dup(fd).use { dup ->
                FileInputStream(dup.fileDescriptor).use { input ->
                    val header = ImageAnalyzer.readSparseHeader(FileChannelSource(input.channel, size))
                    header?.let { it.totalBlocks * it.blockSize } ?: size
                }
            }
        }.getOrNull()

    suspend fun validateFlash(
        client: FastbootClient,
        partition: String,
        imageSize: Long?,
        force: Boolean,
        onInfo: (String) -> Unit = {},
    ) {
        val partitionSize = client.getPartitionSize(partition)
        val partitionType = client.getPartitionType(partition)
        if (partitionSize == null && partitionType == null) {
            throw FastbootExecException(
                FastbootExecCodes.PARTITION_NOT_FOUND,
                "Partition '$partition' was not found on the device",
            )
        }

        val logical = client.getIsLogical(partition) == true
        if (logical && client.getIsUserspace() != true && !force) {
            throw FastbootExecException(
                FastbootExecCodes.FASTBOOTD_REQUIRED,
                "Partition '$partition' is a logical partition; flashing it requires fastbootd. " +
                    "Run 'fastboot reboot fastboot' first, or use --force to overwrite a fixed partition",
            )
        }

        // AOSP FlashTask does not compare partition-size for logical partitions:
        // fastbootd resizes them as needed. The size check only applies to fixed
        // partitions and is skipped by --force.
        if (!force && !logical && partitionSize != null && imageSize != null && imageSize > partitionSize) {
            throw FastbootExecException(
                FastbootExecCodes.IMAGE_TOO_LARGE,
                "Image is $imageSize bytes but partition '$partition' is only $partitionSize bytes. " +
                    "Use --force to override",
            )
        }
        if (partitionSize == null) {
            onInfo("WARNING: device did not report partition-size for '$partition'; skipping size check")
        }
    }
}
