package io.github.rhythmcache.dioxamine.plugin

import java.io.File

data class FlashImageEntry(
    val entry: String,
    val partition: String?,
    val size: Long,
)

data class FlashPackageInfo(
    val format: ArchiveFormat,
    val packageType: String,
    val device: String?,
    val images: List<FlashImageEntry>,
    val scripts: List<String>,
    val nestedArchives: List<String>,
    val warnings: List<String>,
)

/**
 * Recognises common factory-image ("线刷包") layouts from an archive index so
 * plugins can present a sensible flashing plan without parsing vendor tools.
 */
object FlashPackageInspector {
    private val IMAGE_EXTENSIONS = setOf("img", "bin", "mbn", "elf")
    private val SCRIPT_EXTENSIONS = setOf("sh", "bat", "txt", "xml")

    fun inspect(
        file: File,
        entries: List<ArchiveEntryInfo>,
    ): FlashPackageInfo {
        val format = ArchiveSupport.detect(file)
        val names = entries.map { it.name.normalize() }
        val lowerName = file.name.lowercase()

        val scripts =
            names.filter { name ->
                val ext = name.substringAfterLast('.', "")
                ext in SCRIPT_EXTENSIONS && (
                    name.substringAfterLast('/').startsWith("flash") ||
                        name.contains("scatter", ignoreCase = true) ||
                        name.contains("rawprogram", ignoreCase = true) ||
                        name.contains("partition", ignoreCase = true)
                )
            }

        val nestedArchives =
            names.filter { name ->
                val lower = name.lowercase()
                lower.endsWith(".zip") || lower.endsWith(".tar") || lower.endsWith(".tgz") || lower.endsWith(".tar.gz")
            }

        val images =
            entries.filter { entry ->
                !entry.isDirectory && entry.name.substringAfterLast('.', "").lowercase() in IMAGE_EXTENSIONS
            }.map { entry ->
                FlashImageEntry(
                    entry = entry.name,
                    partition = guessPartition(entry.name),
                    size = entry.size,
                )
            }

        val type =
            when {
                lowerName.endsWith(".tar.md5") -> "odin_tar"
                names.any { it.startsWith("image-") && it.endsWith(".zip") } ||
                    names.any { it.substringAfterLast('/') == "flash-all.sh" } -> "google_factory"
                names.any { it.startsWith("images/") } ||
                    names.any { it.substringAfterLast('/').startsWith("flash_all") } -> "xiaomi_fastboot"
                names.any { it.contains("scatter", ignoreCase = true) && it.endsWith(".txt") } -> "mtk_scatter"
                names.any { it.contains("rawprogram", ignoreCase = true) && it.endsWith(".xml") } -> "qualcomm_rawprogram"
                else -> "generic"
            }

        val device =
            when (type) {
                "google_factory" -> {
                    names.firstNotNullOfOrNull { name ->
                        Regex("""(?:^|/)image-([A-Za-z0-9_]+)-""").find(name)?.groupValues?.getOrNull(1)
                    }
                }

                else -> null
            }

        val warnings = mutableListOf<String>()
        if (format == ArchiveFormat.UNKNOWN) {
            warnings += "Unsupported archive format; only ZIP, TAR, TAR.GZ/TGZ and single-file GZIP are supported."
        }
        if (images.isEmpty()) {
            warnings += "No .img/.bin images were found in this archive."
        }
        if (nestedArchives.isNotEmpty()) {
            warnings += "Nested archives found (${nestedArchives.size}). Extract the outer archive first, then inspect/extract the inner one."
        }
        if (type == "google_factory") {
            warnings += "Google factory images flash bootloader and radio first, then the nested image-*.zip. Unlock the bootloader before flashing."
        }
        if (type == "odin_tar") {
            warnings += "Odin tar packages are meant for a Samsung device; flashing individual partitions with Fastboot may not apply."
        }

        return FlashPackageInfo(
            format = format,
            packageType = type,
            device = device,
            images = images,
            scripts = scripts.take(50),
            nestedArchives = nestedArchives.take(50),
            warnings = warnings,
        )
    }

    fun guessPartition(entryName: String): String? {
        val base = entryName.substringAfterLast('/').lowercase()
        val stem =
            base
                .removeSuffix(".img")
                .removeSuffix(".bin")
                .removeSuffix(".mbn")
                .removeSuffix(".elf")
        return when {
            stem == "boot" -> "boot"
            stem == "init_boot" -> "init_boot"
            stem == "recovery" -> "recovery"
            stem == "vendor_boot" -> "vendor_boot"
            stem == "dtbo" -> "dtbo"
            stem == "dtb" -> "dtb"
            stem.startsWith("vbmeta") -> "vbmeta"
            stem == "super" -> "super"
            stem == "system" -> "system"
            stem.startsWith("system_ext") -> "system_ext"
            stem == "vendor" -> "vendor"
            stem == "product" -> "product"
            stem == "odm" -> "odm"
            stem == "modem" || base == "non-hlos.bin" -> "modem"
            stem == "logo" -> "logo"
            stem == "persist" -> "persist"
            stem == "userdata" -> "userdata"
            stem == "cache" -> "cache"
            stem == "misc" -> "misc"
            stem == "metadata" -> "metadata"
            stem.startsWith("preloader") -> "preloader"
            stem == "lk" -> "lk"
            stem == "uboot" || stem == "u-boot" -> "uboot"
            stem == "bootloader" -> "bootloader"
            stem == "radio" -> "radio"
            else -> null
        }
    }

    private fun String.normalize(): String = replace('\\', '/').trimStart('/')
}