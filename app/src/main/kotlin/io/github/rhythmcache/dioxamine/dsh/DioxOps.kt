package io.github.rhythmcache.dioxamine.dsh

import android.content.Context
import io.github.rhythmcache.adb.AdbClient
import io.github.rhythmcache.adb.ShellResult
import io.github.rhythmcache.dioxamine.core.DeviceConnection
import io.github.rhythmcache.dioxamine.fastboot.FastbootExecCodes
import io.github.rhythmcache.dioxamine.fastboot.FastbootExecException
import io.github.rhythmcache.dioxamine.fastboot.FastbootSlotResolver
import io.github.rhythmcache.dioxamine.fastboot.FastbootTargetChecks
import io.github.rhythmcache.dioxamine.fastboot.FastbootDevice
import io.github.rhythmcache.dioxamine.fastboot.VbmetaPatchedSource
import io.github.rhythmcache.dioxamine.fastboot.VbmetaPatcher
import io.github.rhythmcache.dioxamine.plugin.ArchiveExtractOptions
import io.github.rhythmcache.dioxamine.plugin.ArchiveSupport
import io.github.rhythmcache.dioxamine.plugin.FlashPackageInspector
import io.github.rhythmcache.dioxamine.plugin.PluginDeviceControls
import io.github.rhythmcache.fastboot.FastbootClient
import io.github.rhythmcache.fastboot.FastbootException
import io.github.rhythmcache.fastboot.Progress
import io.github.rhythmcache.fastboot.sparse.FileChannelSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.io.FileInputStream
import java.io.RandomAccessFile

/**
 * UI-free host operations shared by the WebView plugin bridge and the DSH HTTP
 * bridge. It deliberately contains no Android UI or WebView types so a
 * foreground service can call exactly the same implementation as a plugin.
 */
class DioxOps(
    private val context: Context,
    private val pathResolver: (String) -> File,
    private val adbClientProvider: () -> AdbClient?,
    private val adbDeviceProvider: () -> DeviceConnection?,
    private val fastbootClientProvider: () -> FastbootClient?,
    private val fastbootDeviceProvider: () -> FastbootDevice?,
    private val controls: PluginDeviceControls = PluginDeviceControls(),
) {
    companion object {
        /**
         * Fastboot is a single-session protocol. Plugin flashes and DSH jobs
         * must not overlap even though they enter through different bridges.
         */
        val fastbootMutex = Mutex()

        private const val DEFAULT_READ_LIMIT = 1024 * 1024
        private const val MAX_READ_LIMIT = 4 * 1024 * 1024
    }

    fun resolve(path: String): File =
        try {
            pathResolver(path)
        } catch (e: Exception) {
            throw DioxException(FastbootExecCodes.FILE_NOT_FOUND, e.message ?: "Invalid path: $path")
        }

    private fun requireFastboot(): FastbootClient =
        fastbootClientProvider() ?: throw DioxException(FastbootExecCodes.NO_DEVICE, "No active fastboot device")

    suspend fun getVar(name: String): String =
        withContext(Dispatchers.IO) {
            requireFastboot().getVar(name)
        }

    suspend fun rawCommand(cmd: String): JsonElement =
        withContext(Dispatchers.IO) {
            val info = mutableListOf<String>()
            val result = requireFastboot().rawCommand(cmd) { info += it }
            buildJsonObject {
                put("response", result.response)
                put("info", buildJsonArray { info.forEach { add(JsonPrimitive(it)) } })
            }
        }

    suspend fun flashFile(
        file: File,
        partition: String,
        options: DioxFlashOptions = DioxFlashOptions(),
        onProgress: (DioxProgress) -> Unit = {},
        onInfo: (String) -> Unit = {},
    ): JsonElement =
        withContext(Dispatchers.IO) {
            if (!file.isFile || file.length() <= 0L) {
                throw DioxException(FastbootExecCodes.FILE_NOT_FOUND, "Cannot flash an empty or missing file: ${file.absolutePath}")
            }
            selectFastbootDevice(options.serial)
            val client = requireFastboot()
            val targetPartitions =
                try {
                    FastbootSlotResolver.partitionsFor(client, partition, options.slot)
                } catch (e: FastbootExecException) {
                    throw DioxException(e.code, e.message ?: e.code)
                }
            val imageSize = FastbootTargetChecks.expandedSize(file)
            val warnings = StringBuilder()
            val infos = mutableListOf<String>()
            val infoSink: (String) -> Unit = { line ->
                infos += line
                onInfo(line)
            }
            val progressSink: (Progress) -> Unit = { progress ->
                onProgress(DioxProgress(progress.current, progress.total))
            }
            fastbootMutex.withLock {
                targetPartitions.forEach { target ->
                    try {
                        FastbootTargetChecks.validateFlash(client, target, imageSize, options.force, infoSink)
                    } catch (e: FastbootExecException) {
                        throw DioxException(e.code, e.message ?: e.code)
                    }
                    val patchPlan = resolveVbmetaPatch(client, target, file, options, warnings)
                    if (patchPlan != null) {
                        RandomAccessFile(file, "r").use { raf ->
                            client.flash(
                                partition = target,
                                source = VbmetaPatchedSource(FileChannelSource(raf.channel, raf.length()), patchPlan.patches),
                                onInfo = infoSink,
                                onProgress = progressSink,
                                maxChunkSize = options.maxChunkSize,
                            )
                        }
                    } else {
                        client.flash(
                            partition = target,
                            file = file,
                            onInfo = infoSink,
                            onProgress = progressSink,
                            maxChunkSize = options.maxChunkSize,
                        )
                    }
                }
            }
            buildJsonObject {
                put("success", true)
                put("bytesTransferred", file.length())
                put("info", buildJsonArray { infos.forEach { add(JsonPrimitive(it)) } })
                put("warnings", warnings.toString())
            }
        }

    suspend fun bootFile(
        file: File,
        onProgress: (DioxProgress) -> Unit = {},
        onInfo: (String) -> Unit = {},
    ): JsonElement =
        withContext(Dispatchers.IO) {
            if (!file.isFile || file.length() <= 0L) {
                throw DioxException(FastbootExecCodes.FILE_NOT_FOUND, "Cannot boot an empty or missing file: ${file.absolutePath}")
            }
            val client = requireFastboot()
            fastbootMutex.withLock {
                client.boot(
                    file = file,
                    onInfo = onInfo,
                    onProgress = { progress -> onProgress(DioxProgress(progress.current, progress.total)) },
                )
            }
            buildJsonObject {
                put("success", true)
                put("bytesTransferred", file.length())
            }
        }

    suspend fun erase(partition: String): JsonElement =
        withContext(Dispatchers.IO) {
            fastbootMutex.withLock {
                val info = mutableListOf<String>()
                requireFastboot().erase(partition) { info += it }
                buildJsonObject {
                    put("success", true)
                    put("info", buildJsonArray { info.forEach { add(JsonPrimitive(it)) } })
                }
            }
        }

    suspend fun setActiveSlot(slot: String): JsonElement =
        withContext(Dispatchers.IO) {
            fastbootMutex.withLock {
                val client = requireFastboot()
                val target =
                    try {
                        if (slot == "other") FastbootSlotResolver.resolveOther(client) else slot
                    } catch (e: FastbootExecException) {
                        throw DioxException(e.code, e.message ?: e.code)
                    }
                val info = mutableListOf<String>()
                client.setActive(target) { info += it }
                buildJsonObject {
                    put("success", true)
                    put("info", buildJsonArray { info.forEach { add(JsonPrimitive(it)) } })
                }
            }
        }

    suspend fun reboot(target: String?): JsonElement =
        withContext(Dispatchers.IO) {
            fastbootMutex.withLock {
                val client = requireFastboot()
                val info = mutableListOf<String>()
                val normalized = target?.trim()?.lowercase().orEmpty()
                val rebootTarget =
                    when (normalized) {
                        "", "system" -> FastbootClient.RebootTarget.SYSTEM
                        "bootloader" -> FastbootClient.RebootTarget.BOOTLOADER
                        "recovery" -> FastbootClient.RebootTarget.RECOVERY
                        "fastboot" -> FastbootClient.RebootTarget.FASTBOOT
                        else -> null
                    }
                if (rebootTarget != null) {
                    client.reboot(rebootTarget) { info += it }
                } else {
                    client.reboot(normalized) { info += it }
                }
                buildJsonObject {
                    put("success", true)
                    put("info", buildJsonArray { info.forEach { add(JsonPrimitive(it)) } })
                }
            }
        }

    suspend fun inspect(file: File): JsonElement =
        withContext(Dispatchers.IO) {
            if (!file.isFile) throw DioxException(FastbootExecCodes.FILE_NOT_FOUND, "Not a file: ${file.absolutePath}")
            val entries = ArchiveSupport.list(file)
            val info = FlashPackageInspector.inspect(file, entries)
            buildJsonObject {
                put("format", info.format.id)
                put("packageType", info.packageType)
                put("device", info.device)
                put(
                    "images",
                    buildJsonArray {
                        info.images.forEach { image ->
                            add(
                                buildJsonObject {
                                    put("entry", image.entry)
                                    put("partition", image.partition)
                                    put("size", image.size)
                                },
                            )
                        }
                    },
                )
                put("scripts", buildJsonArray { info.scripts.forEach { add(JsonPrimitive(it)) } })
                put("nestedArchives", buildJsonArray { info.nestedArchives.forEach { add(JsonPrimitive(it)) } })
                put("warnings", buildJsonArray { info.warnings.forEach { add(JsonPrimitive(it)) } })
            }
        }

    suspend fun extract(
        file: File,
        destDir: File,
        entries: Set<String>? = null,
        overwrite: Boolean = true,
        onProgress: (DioxExtractProgress) -> Unit = {},
    ): JsonElement =
        withContext(Dispatchers.IO) {
            if (!file.isFile) throw DioxException(FastbootExecCodes.FILE_NOT_FOUND, "Not a file: ${file.absolutePath}")
            val entryCount = runCatching { ArchiveSupport.list(file).size }.getOrDefault(0).toLong()
            var lastEmit = 0L
            val stats =
                ArchiveSupport.extract(
                    file = file,
                    destDir = destDir,
                    options = ArchiveExtractOptions(entries = entries, overwrite = overwrite),
                    onProgress = { progress ->
                        val now = System.currentTimeMillis()
                        if (now - lastEmit >= 200L) {
                            lastEmit = now
                            onProgress(
                                DioxExtractProgress(
                                    filesDone = progress.filesDone,
                                    bytesOut = progress.bytesOut,
                                    currentEntry = progress.currentEntry,
                                    entriesTotal = entryCount.toInt(),
                                ),
                            )
                        }
                    },
                )
            buildJsonObject {
                put("format", stats.format.id)
                put("destDir", stats.destDir)
                put("files", stats.files)
                put("directories", stats.directories)
                put("skipped", stats.skipped)
                put("bytes", stats.bytes)
            }
        }

    suspend fun readText(
        file: File,
        maxBytes: Int = DEFAULT_READ_LIMIT,
    ): JsonElement =
        withContext(Dispatchers.IO) {
            if (!file.isFile) throw DioxException(FastbootExecCodes.FILE_NOT_FOUND, "Not a file: ${file.absolutePath}")
            val limit = maxBytes.coerceIn(1, MAX_READ_LIMIT)
            val size = file.length()
            val readSize = minOf(size, limit.toLong()).toInt()
            val buffer = ByteArray(readSize)
            var total = 0
            FileInputStream(file).use { input ->
                while (total < readSize) {
                    val read = input.read(buffer, total, readSize - total)
                    if (read < 0) break
                    total += read
                }
            }
            buildJsonObject {
                put("text", String(buffer, 0, total, Charsets.UTF_8))
                put("size", size)
                put("truncated", size > total)
            }
        }

    suspend fun stat(file: File): JsonElement =
        withContext(Dispatchers.IO) {
            buildJsonObject {
                put("exists", file.exists())
                if (file.exists()) {
                    put(
                        "entry",
                        buildJsonObject {
                            put("name", file.name)
                            put("path", file.absolutePath)
                            put("isDirectory", file.isDirectory)
                            put("isFile", file.isFile)
                            put("size", if (file.isFile) file.length() else 0L)
                            put("lastModified", file.lastModified())
                            put("readable", file.canRead())
                            put("writable", file.canWrite())
                        },
                    )
                }
            }
        }

    /**
     * Waits for the target to reappear in ADB and reports sys.boot_completed.
     * DSH Go calls this after a reboot; evidence keeps the raw getprop value.
     */
    suspend fun bootCheck(timeoutMs: Int = 60_000): JsonElement =
        withContext(Dispatchers.IO) {
            val deadline = System.currentTimeMillis() + timeoutMs.coerceIn(1_000, 600_000)
            var lastEvidence = "no adb device"
            while (System.currentTimeMillis() < deadline) {
                val devices = controls.listAdbDevices()
                val activeId = controls.getActiveAdbDeviceId()
                val candidate =
                    devices.firstOrNull { it.state == "connected" && it.id == activeId }
                        ?: devices.firstOrNull { it.state == "connected" }
                if (candidate != null) {
                    if (controls.getActiveAdbDeviceId() != candidate.id) {
                        controls.selectAdbDevice(candidate.id)
                    }
                    val client = adbClientProvider()
                    if (client == null) {
                        lastEvidence = "device ${candidate.id} connected, adb client not ready"
                        delay(250)
                        continue
                    }
                    val result: ShellResult =
                        runCatching { client.shell("getprop sys.boot_completed") }
                            .getOrElse { e ->
                                lastEvidence = "shell failed: ${e.message}"
                                delay(250)
                                return@getOrElse null
                            } ?: return@withContext buildJsonObject {
                            put("booted", false)
                            put("evidence", lastEvidence)
                        }
                    val value = String(result.stdout, Charsets.UTF_8).trim()
                    lastEvidence = "device=${candidate.id}; sys.boot_completed=$value"
                    if (value == "1") {
                        return@withContext buildJsonObject {
                            put("booted", true)
                            put("evidence", lastEvidence)
                        }
                    }
                }
                delay(250)
            }
            buildJsonObject {
                put("booted", false)
                put("evidence", lastEvidence)
            }
        }

    private suspend fun selectFastbootDevice(serial: String?) {
        val wanted = serial?.trim().orEmpty()
        if (wanted.isEmpty()) return
        val device =
            controls.listFastbootDevices().firstOrNull {
                it.id == wanted || it.deviceName == wanted || it.label == wanted
            } ?: throw DioxException(FastbootExecCodes.NO_DEVICE, "No fastboot device matched '$wanted'")
        controls.selectFastbootDevice(device.id)
        val deadline = System.currentTimeMillis() + 20_000
        while (System.currentTimeMillis() < deadline) {
            val current = controls.getActiveFastbootDeviceId()
            val active = controls.listFastbootDevices().firstOrNull { it.id == current }
            if (current == device.id && active?.connected == true) return
            delay(200)
        }
        throw DioxException(FastbootExecCodes.NO_DEVICE, "Failed to switch to fastboot device '${device.id}'")
    }

    private suspend fun hasVbmetaPartition(client: FastbootClient): Boolean {
        for (name in listOf("vbmeta", "vbmeta_a", "vbmeta_b")) {
            val exists =
                try {
                    client.getVar("partition-type:$name")
                    true
                } catch (_: FastbootException.DeviceFail) {
                    false
                }
            if (exists) return true
        }
        return false
    }

    private suspend fun resolveVbmetaPatch(
        client: FastbootClient,
        partition: String,
        file: File,
        options: DioxFlashOptions,
        warnings: StringBuilder,
    ): VbmetaPatcher.PatchPlan.Apply? {
        if (!options.disableVerity && !options.disableVerification) return null
        val appliesToPartition =
            when {
                VbmetaPatcher.isVbmetaPartition(partition) -> true
                VbmetaPatcher.isBootPartition(partition) -> !hasVbmetaPartition(client)
                else -> false
            }
        if (!appliesToPartition) {
            warnings.appendLine(
                "WARNING: --disable-verity/--disable-verification only apply to vbmeta partitions; flashing $partition unchanged",
            )
            return null
        }
        val plan =
            try {
                VbmetaPatcher.planPatch(
                    source = file,
                    disableVerity = options.disableVerity,
                    disableVerification = options.disableVerification,
                )
            } catch (e: Exception) {
                throw DioxException(FastbootExecCodes.IO_ERROR, "Failed to patch vbmeta flags: ${e.message}")
            }
        return when (plan) {
            is VbmetaPatcher.PatchPlan.Apply -> {
                val target = if (plan.embedded) "embedded vbmeta" else "vbmeta"
                warnings.appendLine(
                    "WARNING: patched $target flags on $partition (verity=${!options.disableVerity}, verification=${!options.disableVerification})",
                )
                plan
            }
            is VbmetaPatcher.PatchPlan.Unchanged -> {
                warnings.appendLine(
                    "WARNING: --disable-verity/--disable-verification requested but ${plan.reason}; flashing original image",
                )
                null
            }
        }
    }
}
