package io.github.rhythmcache.dioxamine.fastboot

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Boot image repacking options shared by `flash:raw`, `boot` and
 * `bootFile` options. Defaults match AOSP fastboot's `g_boot_img_hdr`.
 */
data class BootImageOptions(
    val base: Long = 0x10000000L,
    val kernelOffset: Long = 0x00008000L,
    val ramdiskOffset: Long = 0x01000000L,
    val secondOffset: Long = 0x00f00000L,
    val tagsOffset: Long = 0x00000100L,
    val dtbOffset: Long = 0x01100000L,
    val pageSize: Int = 2048,
    val headerVersion: Int = 0,
    val osVersion: Int = 0,
    val osPatchLevel: Int = 0,
    val cmdline: String = "",
    val board: String = "",
    val dtbPath: String? = null,
    val ramdiskPath: String? = null,
)

/**
 * Pure Kotlin implementation of AOSP's boot image layout (mkbootimg semantics
 * for header versions 0-4). Matches `fastboot/bootimg_utils.cpp` and
 * `system/tools/mkbootimg/mkbootimg.py`:
 *
 * - v0-v2: page-aligned header + kernel + ramdisk + second (+ dtb for v2),
 *   zeroed `id[]` (matching fastboot's bootimg_utils.cpp), optional cmdline
 *   split across `cmdline` and `extra_cmdline`;
 * - v3-v4: fixed 4096-byte page, header 1580/1584 bytes, cmdline at offset 44.
 */
object BootImagePacker {
    const val BOOT_MAGIC = "ANDROID!"
    private const val BOOT_NAME_SIZE = 16
    private const val BOOT_ARGS_SIZE = 512
    private const val BOOT_EXTRA_ARGS_SIZE = 1024
    private const val V1_HEADER_SIZE = 1648
    private const val V2_HEADER_SIZE = 1660
    private const val V3_PAGE_SIZE = 4096
    private const val V3_HEADER_SIZE = 1580
    private const val V4_HEADER_SIZE = 1584
    private const val V3_CMDLINE_SIZE = 1536
    private const val HEADER_VERSION_OFFSET = 40
    private const val LEGACY_CMDLINE_OFFSET = 64
    private const val V3_CMDLINE_OFFSET = 44

    fun isBootImage(bytes: ByteArray): Boolean =
        bytes.size >= 8 && String(bytes, 0, 8, Charsets.US_ASCII) == BOOT_MAGIC

    /** Header version field; offset 40 is shared by v0-v4. */
    fun headerVersion(bytes: ByteArray): Int {
        if (!isBootImage(bytes) || bytes.size < HEADER_VERSION_OFFSET + 4) return -1
        return ByteBuffer.wrap(bytes, HEADER_VERSION_OFFSET, 4).order(ByteOrder.LITTLE_ENDIAN).int
    }

    /** AOSP `ParseOsVersion`: `MAJOR[.MINOR[.PATCH]]`, each field 7 bits. */
    fun parseOsVersion(raw: String): Int {
        val parts = raw.trim().split('.')
        if (parts.isEmpty() || parts.size > 3) {
            throw FastbootExecException(FastbootExecCodes.INVALID_ARGUMENT, "Bad OS version: $raw")
        }
        val values = IntArray(3)
        parts.forEachIndexed { index, part ->
            val value = part.toIntOrNull()
            if (value == null || value < 0 || value > 0x7f) {
                throw FastbootExecException(FastbootExecCodes.INVALID_ARGUMENT, "Bad OS version: $raw")
            }
            values[index] = value
        }
        return (values[0] shl 14) or (values[1] shl 7) or values[2]
    }

    /** AOSP `ParseOsPatchLevel`: `YYYY-MM-DD`, year 2000-2127, month 1-12. */
    fun parseOsPatchLevel(raw: String): Int {
        val parts = raw.trim().split('-')
        if (parts.size != 3) {
            throw FastbootExecException(
                FastbootExecCodes.INVALID_ARGUMENT,
                "OS patch level should be YYYY-MM-DD: $raw",
            )
        }
        val year = parts[0].toIntOrNull()
        val month = parts[1].toIntOrNull()
        val day = parts[2].toIntOrNull()
        if (year == null || month == null || day == null) {
            throw FastbootExecException(
                FastbootExecCodes.INVALID_ARGUMENT,
                "OS patch level should be YYYY-MM-DD: $raw",
            )
        }
        if (year < 2000 || year >= 2128) {
            throw FastbootExecException(FastbootExecCodes.INVALID_ARGUMENT, "Year out of range: $year")
        }
        if (month < 1 || month > 12) {
            throw FastbootExecException(FastbootExecCodes.INVALID_ARGUMENT, "Month out of range: $month")
        }
        if (day < 1 || day > 31) {
            throw FastbootExecException(FastbootExecCodes.INVALID_ARGUMENT, "Day out of range: $day")
        }
        return ((year - 2000) shl 4) or month
    }

    fun build(
        options: BootImageOptions,
        kernel: ByteArray,
        ramdisk: ByteArray = ByteArray(0),
        second: ByteArray = ByteArray(0),
        dtb: ByteArray = ByteArray(0),
    ): ByteArray {
        val version = options.headerVersion
        if (version < 0 || version > 4) {
            throw FastbootExecException(
                FastbootExecCodes.INVALID_ARGUMENT,
                "Unsupported boot image header version $version",
            )
        }
        if (version >= 3) {
            if (second.isNotEmpty() || dtb.isNotEmpty()) {
                throw FastbootExecException(
                    FastbootExecCodes.INVALID_ARGUMENT,
                    "Second stage bootloader and dtb not supported in v$version boot image",
                )
            }
            return buildV3(options, kernel, ramdisk)
        }
        return buildLegacy(options, kernel, ramdisk, second, dtb)
    }

    /** Patches the command line of an existing boot image in place (copy). */
    fun patchCmdline(image: ByteArray, cmdline: String): ByteArray {
        if (!isBootImage(image)) {
            throw FastbootExecException(FastbootExecCodes.INVALID_ARGUMENT, "Not a boot image")
        }
        val version = headerVersion(image)
        val bytes = cmdline.toByteArray(Charsets.UTF_8)
        val out = image.copyOf()
        if (version >= 3) {
            if (bytes.size >= V3_CMDLINE_SIZE) {
                throw FastbootExecException(
                    FastbootExecCodes.INVALID_ARGUMENT,
                    "Command line too large: ${bytes.size}",
                )
            }
            if (out.size < V3_CMDLINE_OFFSET + V3_CMDLINE_SIZE) {
                throw FastbootExecException(FastbootExecCodes.INVALID_ARGUMENT, "Boot image header is truncated")
            }
            out.fill(0, V3_CMDLINE_OFFSET, V3_CMDLINE_OFFSET + V3_CMDLINE_SIZE)
            System.arraycopy(bytes, 0, out, V3_CMDLINE_OFFSET, bytes.size)
        } else {
            if (bytes.size >= BOOT_ARGS_SIZE) {
                throw FastbootExecException(
                    FastbootExecCodes.INVALID_ARGUMENT,
                    "Command line too large: ${bytes.size}",
                )
            }
            if (out.size < LEGACY_CMDLINE_OFFSET + BOOT_ARGS_SIZE) {
                throw FastbootExecException(FastbootExecCodes.INVALID_ARGUMENT, "Boot image header is truncated")
            }
            out.fill(0, LEGACY_CMDLINE_OFFSET, LEGACY_CMDLINE_OFFSET + BOOT_ARGS_SIZE)
            System.arraycopy(bytes, 0, out, LEGACY_CMDLINE_OFFSET, bytes.size)
        }
        return out
    }

    private fun buildLegacy(
        options: BootImageOptions,
        kernel: ByteArray,
        ramdisk: ByteArray,
        second: ByteArray,
        dtb: ByteArray,
    ): ByteArray {
        val page = options.pageSize
        if (page <= 0 || (page and (page - 1)) != 0) {
            throw FastbootExecException(FastbootExecCodes.INVALID_ARGUMENT, "Invalid page size $page")
        }
        val version = options.headerVersion
        val headerBytes =
            when (version) {
                0 -> 1632
                1 -> V1_HEADER_SIZE
                else -> V2_HEADER_SIZE
            }
        val headerActual = align(headerBytes.toLong(), page).toInt()
        val kernelActual = align(kernel.size.toLong(), page).toInt()
        val ramdiskActual = align(ramdisk.size.toLong(), page).toInt()
        val secondActual = align(second.size.toLong(), page).toInt()
        val dtbActual = if (version > 1) align(dtb.size.toLong(), page).toInt() else 0
        val total =
            headerActual.toLong() + kernelActual + ramdiskActual + secondActual + dtbActual
        if (total > Int.MAX_VALUE) {
            throw FastbootExecException(FastbootExecCodes.INVALID_ARGUMENT, "Boot image is too large")
        }
        val out = ByteArray(total.toInt())
        val bb = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)

        bb.put(BOOT_MAGIC.toByteArray(Charsets.US_ASCII))
        bb.putInt(kernel.size)
        bb.putInt((options.base + options.kernelOffset).toInt())
        bb.putInt(ramdisk.size)
        bb.putInt((options.base + options.ramdiskOffset).toInt())
        bb.putInt(second.size)
        bb.putInt((options.base + options.secondOffset).toInt())
        bb.putInt((options.base + options.tagsOffset).toInt())
        bb.putInt(page)
        bb.putInt(version)
        bb.putInt((options.osVersion shl 11) or options.osPatchLevel)
        bb.put(asciiZ(options.board, BOOT_NAME_SIZE))

        val cmd = options.cmdline.toByteArray(Charsets.UTF_8)
        if (cmd.size > BOOT_ARGS_SIZE + BOOT_EXTRA_ARGS_SIZE - 1) {
            throw FastbootExecException(
                FastbootExecCodes.INVALID_ARGUMENT,
                "Command line too large: ${cmd.size}",
            )
        }
        val cmdField = ByteArray(BOOT_ARGS_SIZE)
        System.arraycopy(cmd, 0, cmdField, 0, minOf(cmd.size, BOOT_ARGS_SIZE - 1))
        bb.put(cmdField)

        // AOSP fastboot's bootimg_utils.cpp copies a zero-initialized
        // boot_img_hdr_v2, so the legacy `id` field stays zero. (The standalone
        // mkbootimg tool fills in a SHA-1, but `fastboot boot/flash:raw` does not.)
        bb.put(ByteArray(32))

        val extra = ByteArray(BOOT_EXTRA_ARGS_SIZE)
        if (cmd.size > BOOT_ARGS_SIZE - 1) {
            val rest = cmd.copyOfRange(BOOT_ARGS_SIZE - 1, cmd.size)
            System.arraycopy(rest, 0, extra, 0, minOf(rest.size, BOOT_EXTRA_ARGS_SIZE))
        }
        bb.put(extra)

        if (version > 0) {
            bb.putInt(0) // recovery_dtbo_size
            bb.putLong(0) // recovery_dtbo_offset
            bb.putInt(if (version == 1) V1_HEADER_SIZE else V2_HEADER_SIZE)
        }
        if (version > 1) {
            bb.putInt(dtb.size)
            bb.putLong(options.base + options.dtbOffset)
        }

        var pos = headerActual
        System.arraycopy(kernel, 0, out, pos, kernel.size)
        pos += kernelActual
        System.arraycopy(ramdisk, 0, out, pos, ramdisk.size)
        pos += ramdiskActual
        System.arraycopy(second, 0, out, pos, second.size)
        pos += secondActual
        if (version > 1) {
            System.arraycopy(dtb, 0, out, pos, dtb.size)
        }
        return out
    }

    private fun buildV3(
        options: BootImageOptions,
        kernel: ByteArray,
        ramdisk: ByteArray,
    ): ByteArray {
        val version = options.headerVersion
        val headerSize = if (version >= 4) V4_HEADER_SIZE else V3_HEADER_SIZE
        val kernelActual = align(kernel.size.toLong(), V3_PAGE_SIZE).toInt()
        val ramdiskActual = align(ramdisk.size.toLong(), V3_PAGE_SIZE).toInt()
        val out = ByteArray(V3_PAGE_SIZE + kernelActual + ramdiskActual)
        val bb = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
        bb.put(BOOT_MAGIC.toByteArray(Charsets.US_ASCII))
        bb.putInt(kernel.size)
        bb.putInt(ramdisk.size)
        bb.putInt((options.osVersion shl 11) or options.osPatchLevel)
        bb.putInt(headerSize)
        bb.putInt(0)
        bb.putInt(0)
        bb.putInt(0)
        bb.putInt(0)
        bb.putInt(version)
        val cmd = options.cmdline.toByteArray(Charsets.UTF_8)
        if (cmd.size >= V3_CMDLINE_SIZE) {
            throw FastbootExecException(
                FastbootExecCodes.INVALID_ARGUMENT,
                "Command line too large: ${cmd.size}",
            )
        }
        val cmdField = ByteArray(V3_CMDLINE_SIZE)
        System.arraycopy(cmd, 0, cmdField, 0, cmd.size)
        bb.put(cmdField)
        if (version >= 4) bb.putInt(0) // signature_size
        System.arraycopy(kernel, 0, out, V3_PAGE_SIZE, kernel.size)
        System.arraycopy(ramdisk, 0, out, V3_PAGE_SIZE + kernelActual, ramdisk.size)
        return out
    }

    private fun asciiZ(
        value: String,
        size: Int,
    ): ByteArray {
        val out = ByteArray(size)
        val bytes = value.toByteArray(Charsets.UTF_8)
        System.arraycopy(bytes, 0, out, 0, minOf(bytes.size, size - 1))
        return out
    }

    private fun align(
        value: Long,
        page: Int,
    ): Long = ((value + page - 1) / page) * page
}
