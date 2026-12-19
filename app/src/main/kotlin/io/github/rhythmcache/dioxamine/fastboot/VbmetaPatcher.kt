package io.github.rhythmcache.dioxamine.fastboot

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Rewrites the AVB vbmeta `flags` field in a temporary copy of an image.
 *
 * AOSP fastboot never sends `--disable-verity` / `--disable-verification` to
 * the device: it patches the vbmeta header before flashing. This class mirrors
 * that behaviour without modifying the source image.
 */
object VbmetaPatcher {
    const val FLAG_DISABLE_VERITY = 1
    const val FLAG_DISABLE_VERIFICATION = 2

    private const val VBMETA_HEADER_SIZE = 256
    private const val VBMETA_FLAGS_OFFSET = 120
    private const val VBMETA_FLAGS_BYTE_OFFSET = VBMETA_FLAGS_OFFSET + 3

    private const val AVB_FOOTER_MAGIC = "AVBf"
    private const val AVB_FOOTER_SIZE = 64
    private const val AVB_FOOTER_ORIGINAL_IMAGE_SIZE_OFFSET = 12

    sealed class PatchResult {
        /** [output] is either the original file or a temporary patched copy. */
        data class Patched(
            val output: File,
            val temporary: Boolean,
            val embedded: Boolean,
        ) : PatchResult()

        data class Unchanged(
            val reason: String,
        ) : PatchResult()
    }

    /** Bytes to overwrite at [offset] while the image is being streamed to the device. */
    data class Patch(
        val offset: Long,
        val bytes: ByteArray,
    )

    sealed class PatchPlan {
        data class Apply(
            val patches: List<Patch>,
            val embedded: Boolean,
        ) : PatchPlan()

        data class Unchanged(
            val reason: String,
        ) : PatchPlan()
    }

    /** AOSP applies the verity flags only when flashing a vbmeta partition. */
    fun isVbmetaPartition(partition: String): Boolean = partition.contains("vbmeta", ignoreCase = true)

    /** AOSP additionally patches boot's embedded vbmeta only when the device has no vbmeta partition. */
    fun isBootPartition(partition: String): Boolean {
        val name = partition.trim().lowercase()
        return name == "boot" || name == "boot_a" || name == "boot_b"
    }

    /**
     * Locates the vbmeta flags and returns the exact bytes to substitute during
     * transfer. No temporary copy of the image is created.
     */
    fun planPatch(
        source: File,
        disableVerity: Boolean,
        disableVerification: Boolean,
    ): PatchPlan {
        if (!disableVerity && !disableVerification) {
            return PatchPlan.Unchanged("No verity flags requested")
        }
        if (!source.isFile || source.length() < 4) {
            return PatchPlan.Unchanged("Image is too small to inspect")
        }
        val location =
            when (val header = findVbmeta(source)) {
                is VbmetaLocation.NotFound -> return PatchPlan.Unchanged(header.reason)
                is VbmetaLocation.Found -> header
            }
        val flagsOffset = location.offset + VBMETA_FLAGS_OFFSET
        val current = ByteArray(4)
        RandomAccessFile(source, "r").use { raf ->
            raf.seek(flagsOffset)
            var readTotal = 0
            while (readTotal < 4) {
                val n = raf.read(current, readTotal, 4 - readTotal)
                if (n < 0) return PatchPlan.Unchanged("Cannot read vbmeta flags")
                readTotal += n
            }
        }
        val mask =
            (if (disableVerity) FLAG_DISABLE_VERITY else 0) or
                (if (disableVerification) FLAG_DISABLE_VERIFICATION else 0)
        val patched = ByteArray(4)
        // Standard images have a zero upper 24 bits; mask and set the low byte in place.
        patched[3] = ((current[3].toInt() and 0xFC) or mask).toByte()
        if (patched.contentEquals(current)) {
            return PatchPlan.Unchanged("Requested verity flags are already set")
        }
        return PatchPlan.Apply(listOf(Patch(flagsOffset, patched)), location.embedded)
    }

    fun patch(
        source: File,
        partition: String,
        disableVerity: Boolean,
        disableVerification: Boolean,
        tempDir: File,
    ): PatchResult {
        val plan = planPatch(source, disableVerity, disableVerification)
        if (plan is PatchPlan.Unchanged) return PatchResult.Unchanged(plan.reason)
        plan as PatchPlan.Apply

        tempDir.mkdirs()
        val temp =
            File.createTempFile(
                "vbmeta-${partition.ifBlank { "image" }}-",
                ".img",
                tempDir,
            ).apply { deleteOnExit() }

        return try {
            source.inputStream().use { input ->
                temp.outputStream().use { output ->
                    input.copyTo(output, 1024 * 1024)
                }
            }
            RandomAccessFile(temp, "rw").use { raf ->
                for (patch in plan.patches) {
                    raf.seek(patch.offset)
                    raf.write(patch.bytes)
                }
            }
            PatchResult.Patched(output = temp, temporary = true, embedded = plan.embedded)
        } catch (e: Exception) {
            temp.delete()
            throw e
        }
    }

    private sealed class VbmetaLocation {
        data class Found(val offset: Long, val embedded: Boolean) : VbmetaLocation()
        data class NotFound(val reason: String) : VbmetaLocation()
    }

    private fun findVbmeta(file: File): VbmetaLocation {
        val head = ByteArray(8)
        RandomAccessFile(file, "r").use { raf ->
            raf.seek(0)
            if (raf.read(head) < 4) return VbmetaLocation.NotFound("Image is too small")
        }
        val headMagic = String(head, 0, 4, Charsets.US_ASCII)
        if (headMagic == "AVB0") {
            if (file.length() < VBMETA_HEADER_SIZE) {
                return VbmetaLocation.NotFound("vbmeta image is smaller than its header")
            }
            return VbmetaLocation.Found(0, embedded = false)
        }

        // boot/boot_a/boot_b and similar images can carry an embedded vbmeta
        // referenced by an AVB footer at the end of the image.
        if (String(head, 0, 8, Charsets.US_ASCII) == "ANDROID!") {
            val footer = readFooter(file) ?: return VbmetaLocation.NotFound("No AVB footer found in boot image")
            val vbmetaOffset = footer.vbmetaOffset
            val vbmetaSize = footer.vbmetaSize
            if (vbmetaOffset < 0 || vbmetaSize < VBMETA_HEADER_SIZE || vbmetaOffset + vbmetaSize > file.length()) {
                return VbmetaLocation.NotFound("AVB footer points to an invalid vbmeta range")
            }
            val magic = ByteArray(4)
            RandomAccessFile(file, "r").use { raf ->
                raf.seek(vbmetaOffset)
                if (raf.read(magic) < 4) return VbmetaLocation.NotFound("Cannot read embedded vbmeta header")
            }
            if (String(magic, Charsets.US_ASCII) == "AVB0") {
                return VbmetaLocation.Found(vbmetaOffset, embedded = true)
            }
            return VbmetaLocation.NotFound("Embedded vbmeta magic not found at offset $vbmetaOffset")
        }

        return VbmetaLocation.NotFound("Not a vbmeta or boot image (magic '$headMagic')")
    }

    private data class AvbFooter(val vbmetaOffset: Long, val vbmetaSize: Long)

    private fun readFooter(file: File): AvbFooter? {
        if (file.length() < AVB_FOOTER_SIZE) return null
        val bytes = ByteArray(AVB_FOOTER_SIZE)
        RandomAccessFile(file, "r").use { raf ->
            raf.seek(file.length() - AVB_FOOTER_SIZE)
            var offset = 0
            while (offset < bytes.size) {
                val read = raf.read(bytes, offset, bytes.size - offset)
                if (read < 0) return null
                offset += read
            }
        }
        if (String(bytes, 0, 4, Charsets.US_ASCII) != AVB_FOOTER_MAGIC) return null
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
        // magic(4), version_major(4), version_minor(4), original_image_size(8),
        // vbmeta_offset(8), vbmeta_size(8), hash(32)
        buffer.position(AVB_FOOTER_ORIGINAL_IMAGE_SIZE_OFFSET)
        buffer.long
        val vbmetaOffset = buffer.long
        val vbmetaSize = buffer.long
        return AvbFooter(vbmetaOffset, vbmetaSize)
    }
}
