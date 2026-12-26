package io.github.rhythmcache.dioxamine.fastboot

import java.io.File
import java.io.IOException
import java.util.zip.ZipFile

/**
 * One entry of AOSP fastboot's `images` table (`fastboot.cpp`).
 *
 * [secondary] is true for `*_other.img`, which AOSP flashes to the slot that
 * is *not* selected (`secondary_slot`).
 */
data class AospImage(
    val imgName: String,
    val partName: String,
    val optionalIfNoImage: Boolean,
    val bootCritical: Boolean,
    val secondary: Boolean = imgName.endsWith("_other.img"),
    val extra: Boolean = false,
)

object AospImageTable {
    /** Mirrors the `images` vector in AOSP `fastboot/fastboot.cpp`. */
    val images: List<AospImage> =
        listOf(
            AospImage("boot.img", "boot", optionalIfNoImage = false, bootCritical = true),
            AospImage("bootloader.img", "bootloader", optionalIfNoImage = true, bootCritical = false, extra = true),
            AospImage("init_boot.img", "init_boot", optionalIfNoImage = true, bootCritical = true),
            AospImage("boot_other.img", "boot", optionalIfNoImage = true, bootCritical = false),
            AospImage("cache.img", "cache", optionalIfNoImage = true, bootCritical = false, extra = true),
            AospImage("dtbo.img", "dtbo", optionalIfNoImage = true, bootCritical = true),
            AospImage("dt.img", "dts", optionalIfNoImage = true, bootCritical = true),
            AospImage("odm.img", "odm", optionalIfNoImage = true, bootCritical = false),
            AospImage("odm_dlkm.img", "odm_dlkm", optionalIfNoImage = true, bootCritical = false),
            AospImage("product.img", "product", optionalIfNoImage = true, bootCritical = false),
            AospImage("pvmfw.img", "pvmfw", optionalIfNoImage = true, bootCritical = true),
            AospImage("radio.img", "radio", optionalIfNoImage = true, bootCritical = false, extra = true),
            AospImage("recovery.img", "recovery", optionalIfNoImage = true, bootCritical = true),
            AospImage("super.img", "super", optionalIfNoImage = true, bootCritical = false, extra = true),
            AospImage("system.img", "system", optionalIfNoImage = false, bootCritical = false),
            AospImage("system_dlkm.img", "system_dlkm", optionalIfNoImage = true, bootCritical = false),
            AospImage("system_ext.img", "system_ext", optionalIfNoImage = true, bootCritical = false),
            AospImage("system_other.img", "system", optionalIfNoImage = true, bootCritical = false),
            AospImage("userdata.img", "userdata", optionalIfNoImage = true, bootCritical = false, extra = true),
            AospImage("vbmeta.img", "vbmeta", optionalIfNoImage = true, bootCritical = true),
            AospImage("vbmeta_system.img", "vbmeta_system", optionalIfNoImage = true, bootCritical = true),
            AospImage("vbmeta_vendor.img", "vbmeta_vendor", optionalIfNoImage = true, bootCritical = true),
            AospImage("vendor.img", "vendor", optionalIfNoImage = true, bootCritical = false),
            AospImage("vendor_boot.img", "vendor_boot", optionalIfNoImage = true, bootCritical = true),
            AospImage("vendor_dlkm.img", "vendor_dlkm", optionalIfNoImage = true, bootCritical = false),
            AospImage(
                "vendor_kernel_boot.img",
                "vendor_kernel_boot",
                optionalIfNoImage = true,
                bootCritical = true,
            ),
            AospImage("vendor_other.img", "vendor", optionalIfNoImage = true, bootCritical = false),
        )
}

/** A read-only image source for `flashall` (directory) or `update` (zip). */
interface UpdateImageSource : AutoCloseable {
    val description: String

    fun has(name: String): Boolean

    fun readText(name: String): String?

    fun readBytes(name: String): ByteArray?

    /** Returns a local file containing [name]; zip entries may be extracted to [tempDir]. */
    fun materialize(
        name: String,
        tempDir: File,
    ): File?

    override fun close() {}
}

class DirectoryUpdateSource(
    private val root: File,
) : UpdateImageSource {
    override val description: String
        get() = "directory ${root.absolutePath}"

    override fun has(name: String): Boolean = File(root, name).isFile

    override fun readText(name: String): String? =
        readBytes(name)?.toString(Charsets.UTF_8)

    override fun readBytes(name: String): ByteArray? {
        val file = File(root, name)
        if (!file.isFile || file.length() > MAX_SMALL_FILE) return null
        return try {
            file.readBytes()
        } catch (_: IOException) {
            null
        }
    }

    override fun materialize(
        name: String,
        tempDir: File,
    ): File? = File(root, name).takeIf { it.isFile }
}

class ZipUpdateSource(
    private val zip: ZipFile,
) : UpdateImageSource {
    override val description: String
        get() = "zip ${zip.name}"

    override fun has(name: String): Boolean = entry(name) != null

    private fun entry(name: String): java.util.zip.ZipEntry? {
        if (name.startsWith("/") || name.contains("..")) return null
        val entry = zip.getEntry(name) ?: return null
        return if (entry.isDirectory) null else entry
    }

    override fun readText(name: String): String? =
        readBytes(name)?.toString(Charsets.UTF_8)

    override fun readBytes(name: String): ByteArray? {
        val entry = entry(name) ?: return null
        if (entry.size > MAX_SMALL_FILE) return null
        return try {
            zip.getInputStream(entry).use { it.readBytes() }
        } catch (_: IOException) {
            null
        }
    }

    override fun materialize(
        name: String,
        tempDir: File,
    ): File? {
        val entry = entry(name) ?: return null
        tempDir.mkdirs()
        val safeName = name.replace('/', '_').replace('\\', '_')
        val dest = File(tempDir, safeName)
        if (dest.isFile && dest.length() == entry.size) return dest
        return try {
            zip.getInputStream(entry).use { input ->
                dest.outputStream().use { output -> input.copyTo(output) }
            }
            dest
        } catch (_: IOException) {
            dest.delete()
            null
        }
    }

    override fun close() {
        try {
            zip.close()
        } catch (_: IOException) {
        }
    }
}

private const val MAX_SMALL_FILE = 64L * 1024 * 1024

interface UpdateDevice {
    /** AOSP getvar; null means the variable was not available (FAIL). */
    suspend fun getVar(name: String): String?
}

sealed class UpdateTask {
    data class Flash(
        val partition: String,
        val imageName: String,
        val slot: String?,
        val dynamic: Boolean,
        val applyVbmeta: Boolean = false,
    ) : UpdateTask()

    data class Resize(
        val partition: String,
        val slot: String?,
    ) : UpdateTask()

    data class UpdateSuper(
        val superName: String,
        val imageName: String,
        val wipe: Boolean,
    ) : UpdateTask()

    data class Erase(val partition: String) : UpdateTask()

    data class Reboot(val target: String = "") : UpdateTask()

    object CancelSnapshot : UpdateTask()
}

data class UpdatePlan(
    val setActiveSlot: String?,
    val tasks: List<UpdateTask>,
    val warnings: List<String>,
    val supportsAb: Boolean,
    val currentSlot: String?,
)

/**
 * Plans an AOSP-compatible `flashall` / `update <zip>` run. Pure Kotlin and
 * suspend-only on [UpdateDevice.getVar], so it can be unit tested with a fake
 * device.
 */
object FastbootUpdatePlanner {
    private const val LP_PARTITION_ATTR_SLOT_SUFFIXED = 1 shl 1

    suspend fun plan(
        source: UpdateImageSource,
        options: FastbootStep.UpdateOptions,
        device: UpdateDevice,
        onInfo: (String) -> Unit = {},
    ): UpdatePlan {
        val infoText =
            source.readText("android-info.txt")
                ?: throw FastbootExecException(
                    FastbootExecCodes.ZIP_INVALID,
                    "could not read android-info.txt from $source",
                )
        val requirements = AndroidInfo.parse(infoText, onWarning = onInfo)
        AndroidInfoChecker.check(
            requirements = requirements,
            getVar = { device.getVar(it) },
            force = options.force,
            onInfo = onInfo,
        )
        // AOSP HandlePartitionExists(): partition-exists overrides optional_if_no_image
        // for the matching image and rejects names unknown to the image table.
        val requiredImages = mutableSetOf<String>()
        for (requirement in requirements) {
            if (!requirement.partitionExists) continue
            val name = requirement.options.first()
            val known = AospImageTable.images.any { !it.secondary && it.partName == name }
            if (!known) {
                throw FastbootExecException(
                    FastbootExecCodes.ANDROID_INFO_MISMATCH,
                    "device requires partition $name which is not known to this version of fastboot",
                )
            }
            requiredImages += name
        }

        val warnings = mutableListOf<String>()
        val slotCount = device.getVar("slot-count")?.trim()?.toIntOrNull() ?: 0
        val supportsAb = slotCount >= 2
        val currentSlot = device.getVar("current-slot")?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        var slotOverride =
            when (val raw = options.slot?.lowercase()) {
                null, "" -> null
                "other" -> otherSlot(currentSlot, slotCount)
                else -> raw
            }
        if (slotOverride != null && slotOverride != "all") {
            val index = slotOverride.firstOrNull()?.minus('a') ?: -1
            if (index < 0 || index >= maxOf(slotCount, 1)) {
                throw FastbootExecException(
                    FastbootExecCodes.INVALID_ARGUMENT,
                    "Invalid slot '$slotOverride' for this device (slot-count=$slotCount)",
                )
            }
        }
        var skipSecondary = options.skipSecondary
        if (slotOverride == "all") {
            skipSecondary = true
            warnings += "--slot=all is not supported for flashall/update; only slot 'a' will be set active"
        }
        var secondarySlot: String? = null
        if (!skipSecondary) {
            secondarySlot =
                when {
                    slotOverride != null && slotOverride != "all" -> otherSlot(slotOverride, slotCount)
                    else -> otherSlot(currentSlot, slotCount)
                }
            if (secondarySlot == null) {
                if (supportsAb) {
                    warnings += "Could not determine slot for secondary images. Ignoring."
                }
                skipSecondary = true
            }
        }

        val setActiveSlot =
            when {
                !supportsAb -> null
                slotOverride == "all" -> "a"
                slotOverride != null -> slotOverride
                else -> currentSlot
            }

        val tasks = mutableListOf<UpdateTask>()
        val snapshotStatus = device.getVar("snapshot-update-status")?.trim()
        if (!snapshotStatus.isNullOrEmpty() && !snapshotStatus.equals("none", ignoreCase = true)) {
            tasks += UpdateTask.CancelSnapshot
        }

        val metadata =
            source.readBytes("super_empty.img")?.let { LpMetadataReader.parsePartitions(it) }
        fun isDynamic(
            base: String,
            slot: String?,
        ): Boolean {
            val partitions = metadata ?: return false
            val names =
                when (slot) {
                    "all" -> listOf("${base}_a", "${base}_b", base)
                    null, "" -> listOfNotNull(base, currentSlot?.let { "${base}_$it" })
                    else -> listOf("${base}_$slot", base)
                }
            return partitions.any { partition ->
                if ((partition.attributes and LP_PARTITION_ATTR_SLOT_SUFFIXED) != 0) {
                    "${partition.name}_a" in names || "${partition.name}_b" in names
                } else {
                    partition.name in names
                }
            }
        }

        val ordered = tasks.toMutableList()
        val fastbootInfoText =
            if (!options.disableFastbootInfo) source.readText("fastboot-info.txt") else null
        if (fastbootInfoText != null) {
            fun addResizesForFastbootInfo(tasks: MutableList<UpdateTask>) {
                val resizeTasks =
                    tasks.filterIsInstance<UpdateTask.Flash>()
                        .filter { it.dynamic }
                        .map { UpdateTask.Resize(it.partition, it.slot) }
                if (resizeTasks.isNotEmpty()) {
                    val index = tasks.indexOfFirst { it is UpdateTask.Flash && it.dynamic }
                    if (index >= 0) tasks.addAll(index, resizeTasks)
                }
            }

            var invalid = false
            for (raw in fastbootInfoText.lines()) {
                var parts = raw.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
                if (parts.isEmpty() || parts[0].startsWith("#")) continue
                if (parts[0] == "if-wipe") {
                    if (!options.wipe) continue
                    parts = parts.drop(1)
                    if (parts.isEmpty()) continue
                }
                when (parts[0]) {
                    "version" -> {
                        val version = parts.getOrNull(1)?.toIntOrNull()
                        if (parts.size != 2 || version == null || version > 1) {
                            onInfo("unknown command parsing fastboot-info.txt line: ${raw.trim()}")
                            invalid = true
                        }
                    }
                    "flash" -> {
                        var applyVbmeta = false
                        var useOtherSlot = false
                        var partition: String? = null
                        var imageName: String? = null
                        var bad = false
                        for (part in parts.drop(1)) {
                            when {
                                part == "--apply-vbmeta" -> applyVbmeta = true
                                part == "--slot-other" -> useOtherSlot = true
                                partition == null -> partition = part
                                imageName == null -> imageName = part
                                else -> bad = true
                            }
                        }
                        if (bad || partition == null) {
                            onInfo("unknown command parsing fastboot-info.txt line: ${raw.trim()}")
                            invalid = true
                        } else {
                            val image = imageName ?: "${partition}.img"
                            if (!source.has(image)) {
                                throw FastbootExecException(
                                    FastbootExecCodes.FILE_NOT_FOUND,
                                    "could not load '$image' from $source",
                                )
                            }
                            val slot = if (useOtherSlot) secondarySlot else slotOverride
                            ordered += UpdateTask.Flash(
                                partition = partition,
                                imageName = image,
                                slot = slot,
                                dynamic = isDynamic(partition, slot),
                                applyVbmeta = applyVbmeta,
                            )
                        }
                    }
                    "reboot" -> {
                        if (parts.size > 2) {
                            onInfo("unknown command parsing fastboot-info.txt line: ${raw.trim()}")
                            invalid = true
                        } else {
                            ordered += UpdateTask.Reboot(parts.getOrNull(1) ?: "")
                        }
                    }
                    "update-super" -> {
                        if (parts.size != 1) {
                            onInfo("unknown command parsing fastboot-info.txt line: ${raw.trim()}")
                            invalid = true
                        } else if (source.has("super_empty.img")) {
                            val superName =
                                device.getVar("super-partition-name")?.trim()?.takeIf { it.isNotEmpty() }
                                    ?: "super"
                            ordered += UpdateTask.UpdateSuper(superName, "super_empty.img", options.wipe)
                        }
                    }
                    "erase" -> {
                        if (parts.size != 2) {
                            onInfo("unknown command parsing fastboot-info.txt line: ${raw.trim()}")
                            invalid = true
                        } else {
                            ordered += UpdateTask.Erase(parts[1])
                        }
                    }
                    else -> {
                        onInfo("unknown command parsing fastboot-info.txt line: ${raw.trim()}")
                        invalid = true
                    }
                }
                if (invalid) break
            }
            if (invalid) {
                ordered.clear()
                ordered += tasks
            } else {
                if (options.excludeDynamicPartitions) {
                    ordered.removeAll { it is UpdateTask.Flash && it.dynamic }
                }
                addResizesForFastbootInfo(ordered)
            }
        } else {
            val bootTasks = mutableListOf<UpdateTask.Flash>()
            val osTasks = mutableListOf<UpdateTask.Flash>()
            for (image in AospImageTable.images) {
                if (image.extra) continue
                var slot = slotOverride
                if (image.secondary) {
                    if (skipSecondary) continue
                    slot = secondarySlot
                }
                if (!source.has(image.imgName)) {
                    val forced = !image.secondary && image.partName in requiredImages
                    if (image.optionalIfNoImage && !forced) continue
                    throw FastbootExecException(
                        FastbootExecCodes.FILE_NOT_FOUND,
                        "could not load '${image.imgName}' from $source",
                    )
                }
                val task =
                    UpdateTask.Flash(
                        partition = image.partName,
                        imageName = image.imgName,
                        slot = slot,
                        dynamic = isDynamic(image.partName, slot),
                    )
                if (image.bootCritical) bootTasks += task else osTasks += task
            }
            fun keep(task: UpdateTask.Flash): Boolean =
                !(options.excludeDynamicPartitions && task.dynamic)
            ordered += bootTasks.filter(::keep)
            if (source.has("super_empty.img")) {
                val superName =
                    device.getVar("super-partition-name")?.trim()?.takeIf { it.isNotEmpty() } ?: "super"
                ordered += UpdateTask.UpdateSuper(superName, "super_empty.img", options.wipe)
            }
            ordered += osTasks.filter(::keep)
            val resizeTasks =
                ordered.filterIsInstance<UpdateTask.Flash>()
                    .filter { it.dynamic }
                    .map { UpdateTask.Resize(it.partition, it.slot) }
            if (resizeTasks.isNotEmpty()) {
                val index = ordered.indexOfFirst { it is UpdateTask.Flash && it.dynamic }
                if (index >= 0) ordered.addAll(index, resizeTasks)
            }
        }

        return UpdatePlan(
            setActiveSlot = setActiveSlot,
            tasks = ordered,
            warnings = warnings,
            supportsAb = supportsAb,
            currentSlot = currentSlot,
        )
    }

    private fun otherSlot(
        current: String?,
        slotCount: Int,
    ): String? {
        if (slotCount < 2) return null
        val index = current?.firstOrNull()?.minus('a') ?: return null
        if (index < 0 || index >= slotCount) return null
        return ('a' + ((index + 1) % slotCount)).toString()
    }
}
