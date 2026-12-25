package io.github.rhythmcache.dioxamine.plugin

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Base64
import android.webkit.JavascriptInterface
import android.widget.Toast
import io.github.rhythmcache.dioxamine.BuildConfig
import io.github.rhythmcache.dioxamine.R
import io.github.rhythmcache.adb.AdbClient
import io.github.rhythmcache.adb.AdbInteractiveSession
import io.github.rhythmcache.dioxamine.core.AppLogger
import io.github.rhythmcache.dioxamine.adb.pairing.AdbPairingController
import io.github.rhythmcache.dioxamine.adb.pairing.AdbPairingSessionState
import io.github.rhythmcache.dioxamine.adb.pairing.PairingPortCandidate
import io.github.rhythmcache.dioxamine.adb.pairing.WirelessDiscoveryResult
import io.github.rhythmcache.dioxamine.adb.pairing.WirelessStatusSnapshot
import io.github.rhythmcache.dioxamine.core.DeviceConnection
import io.github.rhythmcache.dioxamine.dsh.DioxException
import io.github.rhythmcache.dioxamine.dsh.DioxFlashOptions
import io.github.rhythmcache.dioxamine.dsh.DioxOps
import io.github.rhythmcache.adb.AdbStream
import io.github.rhythmcache.dioxamine.fastboot.BootImageOptions
import io.github.rhythmcache.dioxamine.fastboot.BootImagePacker
import io.github.rhythmcache.dioxamine.fastboot.DirectoryUpdateSource
import io.github.rhythmcache.dioxamine.fastboot.FastbootArgvParser
import io.github.rhythmcache.dioxamine.fastboot.FastbootDevice
import io.github.rhythmcache.dioxamine.fastboot.FastbootExecCodes
import io.github.rhythmcache.dioxamine.fastboot.FastbootExecException
import io.github.rhythmcache.dioxamine.fastboot.FastbootPlan
import io.github.rhythmcache.dioxamine.fastboot.FastbootSlotResolver
import io.github.rhythmcache.dioxamine.fastboot.FastbootStep
import io.github.rhythmcache.dioxamine.fastboot.FastbootTargetChecks
import io.github.rhythmcache.dioxamine.fastboot.FastbootUpdatePlanner
import io.github.rhythmcache.dioxamine.fastboot.UpdateDevice
import io.github.rhythmcache.dioxamine.fastboot.UpdateImageSource
import io.github.rhythmcache.dioxamine.fastboot.UpdateTask
import io.github.rhythmcache.dioxamine.fastboot.VbmetaPatcher
import io.github.rhythmcache.dioxamine.fastboot.ZipUpdateSource
import io.github.rhythmcache.fastboot.FastbootClient
import io.github.rhythmcache.fastboot.FastbootException
import io.github.rhythmcache.fastboot.FastbootResult
import io.github.rhythmcache.fastboot.Progress
import io.github.rhythmcache.fastboot.sparse.FileChannelSource
import io.github.rhythmcache.dioxamine.fastboot.VbmetaPatchedSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.withLock
import kotlin.coroutines.coroutineContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.json.JSONException
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.FileNotFoundException
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipFile

@Serializable
private data class DialogRequestPayload(
    val title: String = "",
    val message: String = "",
    val buttons: List<String> = emptyList(),
)

private data class TrackedForward(val client: AdbClient, val local: String)
private data class TrackedReverse(val client: AdbClient, val remote: String)
private const val MAX_STAGE_DATA_BASE64_LENGTH = 24 * 1024 * 1024 // ~16MB decoded payload limit

class DioxaminePluginBridge(
    private val context: Context,
    private val pluginId: String,
    private val pluginName: String,
    private val declaredPermissions: List<PluginPermission>,
    private val getActiveClient: () -> AdbClient?,
    private val getActiveDevice: () -> DeviceConnection? = { null },
    private val getActiveFastbootClient: () -> FastbootClient? = { null },
    private val getActiveFastbootDevice: () -> FastbootDevice? = { null },
    private val deviceControls: PluginDeviceControls = PluginDeviceControls(),
    private val pluginRepository: PluginRepository,
    private val permissionGate: PluginPermissionGate,
    private val dialogGate: PluginDialogGate,
    private val safBridge: PluginSafBridge,
    private val scope: CoroutineScope,
    private val evaluateJs: (String) -> Unit,
    private val onFullScreenChanged: (Boolean) -> Unit = {},
    private val onClosePlugin: () -> Unit = {},
    private val onDefaultBack: () -> Unit = {},
    initialInterceptBackButton: Boolean = false,
    initialInterceptVolumeButtons: Boolean = false,
    private val onInterceptBackButtonChanged: (Boolean) -> Unit = {},
    private val onInterceptVolumeButtonsChanged: (Boolean) -> Unit = {},
) {

    private var interceptBackButton: Boolean = initialInterceptBackButton
    private var interceptVolumeButtons: Boolean = initialInterceptVolumeButtons

    private val logTimestamps = ArrayDeque<Long>()
    private val toastTimestamps = ArrayDeque<Long>()
    private val activeShellSessions = mutableMapOf<String, Pair<AdbInteractiveSession, Job>>()
    @Volatile private var fastbootCancelRequested = false
    private val fastbootOperationMutex = DioxOps.fastbootMutex
    private val fastbootProgressLock = Any()
    private var fastbootProgressOpId: String? = null
    private var fastbootProgressLastEmitMs = 0L
    private val selfUpdateLock = Any()
    @Volatile private var selfUpdateJob: Job? = null
    private val tempFilesCreated = mutableListOf<File>()
    private val archiveTasks = ConcurrentHashMap<String, ArchiveTaskReporter>()

    private val dioxOps: DioxOps by lazy {
        DioxOps(
            context = context,
            pathResolver = { path -> PluginStorage.resolve(context, path) },
            adbClientProvider = getActiveClient,
            adbDeviceProvider = getActiveDevice,
            fastbootClientProvider = getActiveFastbootClient,
            fastbootDeviceProvider = getActiveFastbootDevice,
            controls = deviceControls,
        )
    }

    val tempFileBridge =
        TempFileBridge(
            context = context,
            pluginId = pluginId,
            pluginName = pluginName,
            dialogGate = dialogGate,
            scope = scope,
            onResolve = ::resolve,
            onReject = ::reject,
        )

    fun closeAllSessions() {
        archiveTasks.values.forEach { it.cancel() }
        val sessions =
            synchronized(activeShellSessions) {
                val list = activeShellSessions.values.toList()
                activeShellSessions.clear()
                list
            }
        sessions.forEach { (session, job) ->
            job.cancel()
            runCatching { session.close() }
        }
        tempFileBridge.deleteAllForSession()
        synchronized(tempFilesCreated) {
            tempFilesCreated.forEach { runCatching { it.delete() } }
            tempFilesCreated.clear()
        }
    }


    private fun resolve(
        callbackId: String,
        result: JsonElement,
    ) {
        val encodedId = Json.encodeToString(String.serializer(), callbackId)
        val encodedResult = Json.encodeToString(JsonElement.serializer(), result)
        evaluateJs("window.__dioxamine_resolve($encodedId, $encodedResult)")
    }

    private fun reject(
        callbackId: String,
        message: String,
    ) {
        val encodedId = Json.encodeToString(String.serializer(), callbackId)
        val encodedMessage = Json.encodeToString(String.serializer(), message)
        evaluateJs("window.__dioxamine_reject($encodedId, $encodedMessage)")
    }

    private fun reject(
        callbackId: String,
        code: String,
        message: String,
    ) {
        reject(callbackId, "[$code] $message")
    }

    private fun errorCodeOf(e: Exception): String =
        when {
            e is FastbootExecException -> e.code
            e is FastbootException.Cancelled -> FastbootExecCodes.CANCELLED
            e is FastbootException.Timeout -> FastbootExecCodes.TIMEOUT
            e is FastbootException.BadArgument -> FastbootExecCodes.INVALID_ARGUMENT
            e is FastbootException.DeviceFail -> FastbootExecCodes.DEVICE_FAIL
            e is FastbootException.Io -> FastbootExecCodes.IO_ERROR
            e is FastbootException.Protocol -> FastbootExecCodes.IO_ERROR
            e is SecurityException -> FastbootExecCodes.PERMISSION_DENIED
            e is java.io.FileNotFoundException -> FastbootExecCodes.FILE_NOT_FOUND
            else -> FastbootExecCodes.IO_ERROR
        }

    private suspend fun storageAllowed(path: String): Boolean {
        val file = File(path)
        if (isAppSandboxPath(file)) return true
        return permissionGate.checkPermission(
            pluginId = pluginId,
            pluginName = pluginName,
            declaredPermissions = declaredPermissions,
            required = PluginPermission.STORAGE,
        )
    }

    private suspend fun resolveFlashFile(path: String): File {
        val file =
            runCatching { PluginStorage.resolve(context, path) }.getOrElse {
                throw FastbootExecException(
                    FastbootExecCodes.FILE_NOT_FOUND,
                    it.message ?: "Invalid file path: $path",
                )
            }
        if (!storageAllowed(path)) {
            throw FastbootExecException(FastbootExecCodes.PERMISSION_DENIED, "Permission denied: storage")
        }
        if (!file.isFile || file.length() <= 0L) {
            throw FastbootExecException(
                FastbootExecCodes.FILE_NOT_FOUND,
                "Cannot use an empty or missing file: ${file.absolutePath}",
            )
        }
        return file
    }

    private fun rememberTempFile(file: File) {
        synchronized(tempFilesCreated) { tempFilesCreated += file }
    }

    private fun emitFastbootOutput(
        opId: String,
        text: String,
    ) {
        val encodedOpId = Json.encodeToString(String.serializer(), opId)
        val encodedText = Json.encodeToString(String.serializer(), text)
        evaluateJs("window.__dioxamine_on_fastboot_output($encodedOpId, $encodedText)")
    }

    private fun emitFastbootProgress(
        opId: String,
        current: Long,
        total: Long,
        status: String,
    ) {
        val percentage = if (total > 0) (current.toDouble() / total * 100).toInt() else 0
        val now = android.os.SystemClock.elapsedRealtime()
        val isFinal = total > 0 && current >= total
        val shouldEmit =
            synchronized(fastbootProgressLock) {
                when {
                    opId != fastbootProgressOpId -> {
                        fastbootProgressOpId = opId
                        fastbootProgressLastEmitMs = now
                        true
                    }
                    isFinal -> {
                        fastbootProgressLastEmitMs = now
                        true
                    }
                    now - fastbootProgressLastEmitMs >= PROGRESS_THROTTLE_MS -> {
                        fastbootProgressLastEmitMs = now
                        true
                    }
                    else -> false
                }
            }
        if (!shouldEmit) return
        val encodedOpId = Json.encodeToString(String.serializer(), opId)
        val encodedStatus = Json.encodeToString(String.serializer(), status)
        evaluateJs(
            "window.__dioxamine_on_fastboot_progress($encodedOpId, $current, $total, $percentage, $encodedStatus)",
        )
    }

    private companion object {
        const val PROGRESS_THROTTLE_MS = 200L
    }

    private fun stepPartitionWithSlot(
        partition: String,
        slot: String?,
    ): List<String> {
        if (slot == null) return listOf(partition)
        return FastbootArgvParser.applySlot(partition, slot)
    }

    @JavascriptInterface
    fun getActiveDevice(callbackId: String) {
        scope.launch(Dispatchers.IO) {
            try {
                val client = getActiveClient()
                val device = getActiveDevice()
                if (client == null) {
                    resolve(callbackId, JsonNull)
                } else {
                    resolve(
                        callbackId,
                        buildJsonObject {
                            put("connected", true)
                            if (device != null) {
                                put("id", device.id)
                                put("label", device.label)
                                device.model?.let { put("model", it) }
                                device.androidVersion?.let { put("androidVersion", it) }
                                device.apiLevel?.let { put("apiLevel", it) }
                                device.uniqueId?.let { put("uniqueId", it) }
                                put("isRoot", device.isRoot)
                                put("transport", device.transport.name)
                                put("mode", device.mode.name)
                                put("supportsShellV2", device.supportsShellV2)
                            }
                        },
                    )
                }
            } catch (e: Exception) {
                reject(callbackId, e.message ?: e.toString())
            }
        }
    }

    @JavascriptInterface
    fun shellExec(
        cmd: String,
        callbackId: String,
    ) {
        scope.launch(Dispatchers.IO) {
            try {
                val granted =
                    permissionGate.checkPermission(
                        pluginId = pluginId,
                        pluginName = pluginName,
                        declaredPermissions = declaredPermissions,
                        required = PluginPermission.SHELL,
                    )
                if (!granted) {
                    reject(callbackId, "Permission denied: shell")
                    return@launch
                }

                val client = getActiveClient()
                if (client == null) {
                    reject(callbackId, "No active device")
                    return@launch
                }

                val result = client.shell(cmd)
                resolve(
                    callbackId,
                    buildJsonObject {
                        put("exitCode", result.exitCode)
                        put("stdout", result.stdoutText)
                        put("stderr", result.stderrText)
                    },
                )
            } catch (e: Exception) {
                reject(callbackId, e.message ?: e.toString())
            }
        }
    }

    @JavascriptInterface
    fun openInteractiveShell(callbackId: String) {
        scope.launch(Dispatchers.IO) {
            try {
                val granted =
                    permissionGate.checkPermission(
                        pluginId = pluginId,
                        pluginName = pluginName,
                        declaredPermissions = declaredPermissions,
                        required = PluginPermission.SHELL,
                    )
                if (!granted) {
                    reject(callbackId, "Permission denied: shell")
                    return@launch
                }

                val client = getActiveClient()
                if (client == null) {
                    reject(callbackId, "No active device")
                    return@launch
                }

                val session = client.openInteractiveShell(terminalType = "xterm-256color")
                val sessionId = UUID.randomUUID().toString()

                val readJob =
                    scope.launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
                        try {
                            session.outputFlow.collect { bytes ->
                                val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
                                val encodedSessionId = Json.encodeToString(String.serializer(), sessionId)
                                val encodedB64 = Json.encodeToString(String.serializer(), b64)
                                evaluateJs("window.__dioxamine_shell_data($encodedSessionId, $encodedB64)")
                            }
                            // flow completed normally = EOF/remote closed
                            val encodedSessionId = Json.encodeToString(String.serializer(), sessionId)
                            evaluateJs("window.__dioxamine_shell_closed($encodedSessionId, null)")
                        } catch (e: CancellationException) {
                            throw e // don't treat our own closeInteractiveShell() cancellation as an error
                        } catch (e: Exception) {
                            val encodedSessionId = Json.encodeToString(String.serializer(), sessionId)
                            val encodedMsg = Json.encodeToString(String.serializer(), e.message ?: e.toString())
                            evaluateJs("window.__dioxamine_shell_closed($encodedSessionId, $encodedMsg)")
                        } finally {
                            synchronized(activeShellSessions) {
                                activeShellSessions.remove(sessionId)
                            }
                            runCatching { session.close() }
                        }
                    }

                synchronized(activeShellSessions) {
                    activeShellSessions[sessionId] = session to readJob
                }
                
                readJob.start()

                resolve(callbackId, buildJsonObject { put("sessionId", sessionId) })
            } catch (e: Exception) {
                reject(callbackId, e.message ?: "Failed to open shell")
            }
        }
    }

    @JavascriptInterface
    fun writeInteractiveShell(
        sessionId: String,
        base64Data: String,
        callbackId: String,
    ) {
        scope.launch(Dispatchers.IO) {
            try {
                val entry =
                    synchronized(activeShellSessions) {
                        activeShellSessions[sessionId]
                    } ?: run {
                        reject(callbackId, "Invalid or closed session")
                        return@launch
                    }

                val bytes =
                    try {
                        Base64.decode(base64Data, Base64.NO_WRAP)
                    } catch (e: IllegalArgumentException) {
                        reject(callbackId, "Invalid base64 data")
                        return@launch
                    }

                entry.first.write(bytes)
                resolve(callbackId, JsonNull)
            } catch (e: Exception) {
                reject(callbackId, e.message ?: "Write failed")
            }
        }
    }

    @JavascriptInterface
    fun resizeInteractiveShell(
        sessionId: String,
        cols: Int,
        rows: Int,
        callbackId: String,
    ) {
        scope.launch(Dispatchers.IO) {
            try {
                val entry =
                    synchronized(activeShellSessions) {
                        activeShellSessions[sessionId]
                    } ?: run {
                        reject(callbackId, "Invalid or closed session")
                        return@launch
                    }

                entry.first.resize(cols = cols, rows = rows)
                resolve(callbackId, JsonNull)
            } catch (e: Exception) {
                reject(callbackId, e.message ?: "Resize failed")
            }
        }
    }

    @JavascriptInterface
    fun closeInteractiveShell(
        sessionId: String,
        callbackId: String,
    ) {
        scope.launch(Dispatchers.IO) {
            try {
                val entry =
                    synchronized(activeShellSessions) {
                        activeShellSessions.remove(sessionId)
                    }
                if (entry == null) {
                    resolve(callbackId, JsonNull)
                    return@launch
                }

                entry.second.cancel()
                runCatching { entry.first.close() }
                resolve(callbackId, JsonNull)
            } catch (e: Exception) {
                reject(callbackId, e.message ?: "Close failed")
            }
        }
    }


    @JavascriptInterface
    fun requestFilePicker(
        mode: String,
        callbackId: String,
    ) {
        scope.launch(Dispatchers.IO) {
            try {
                val requestId =
                    when (mode.lowercase().trim()) {
                        "open" -> safBridge.requestOpenDocument()
                        "create" -> safBridge.requestCreateDocument()
                        else -> throw IllegalArgumentException("Invalid file picker mode: '$mode'")
                    }
                resolve(callbackId, buildJsonObject { put("requestId", requestId) })
            } catch (e: Exception) {
                reject(callbackId, e.message ?: e.toString())
            }
        }
    }

    @JavascriptInterface
    fun pull(
        remotePath: String,
        safRequestId: String,
        callbackId: String,
    ) {
        scope.launch(Dispatchers.IO) {
            try {
                val granted =
                    permissionGate.checkPermission(
                        pluginId = pluginId,
                        pluginName = pluginName,
                        declaredPermissions = declaredPermissions,
                        required = PluginPermission.PULL,
                    )
                if (!granted) {
                    reject(callbackId, "Permission denied: pull")
                    return@launch
                }

                val client = getActiveClient()
                if (client == null) {
                    reject(callbackId, "No active device")
                    return@launch
                }

                val outputStream =
                    safBridge.resolveOutputStream(safRequestId)
                        ?: run {
                            reject(callbackId, "Invalid or expired safRequestId")
                            return@launch
                        }

                var bytesTransferred = 0L
                try {
                    client.sync.pull(
                        remotePath = remotePath,
                        output = outputStream,
                        onProgress = { bytesDone -> bytesTransferred = bytesDone },
                    )
                    resolve(callbackId, buildJsonObject { put("bytesTransferred", bytesTransferred) })
                } finally {
                    try {
                        outputStream.close()
                    } catch (_: Exception) {
                    }
                }
            } catch (e: Exception) {
                reject(callbackId, e.message ?: e.toString())
            }
        }
    }

    @JavascriptInterface
    fun push(
        localSafRequestId: String,
        remotePath: String,
        callbackId: String,
    ) {
        scope.launch(Dispatchers.IO) {
            try {
                val granted =
                    permissionGate.checkPermission(
                        pluginId = pluginId,
                        pluginName = pluginName,
                        declaredPermissions = declaredPermissions,
                        required = PluginPermission.PUSH,
                    )
                if (!granted) {
                    reject(callbackId, "Permission denied: push")
                    return@launch
                }

                val client = getActiveClient()
                if (client == null) {
                    reject(callbackId, "No active device")
                    return@launch
                }

                val inputStream =
                    safBridge.resolveInputStream(localSafRequestId)
                        ?: run {
                            reject(callbackId, "Invalid or expired localSafRequestId")
                            return@launch
                        }

                var bytesTransferred = 0L
                try {
                    client.sync.push(
                        input = inputStream,
                        remotePath = remotePath,
                        onProgress = { bytesDone -> bytesTransferred = bytesDone },
                    )
                    resolve(callbackId, buildJsonObject { put("bytesTransferred", bytesTransferred) })
                } finally {
                    try {
                        inputStream.close()
                    } catch (_: Exception) {
                    }
                }
            } catch (e: Exception) {
                reject(callbackId, e.message ?: e.toString())
            }
        }
    }

    private val portMappingsMutex = Mutex()
    private val activeForwardMappings = mutableSetOf<TrackedForward>()
    private val activeReverseMappings = mutableSetOf<TrackedReverse>()

    suspend fun closeAllPortMappings() {
        val (forwards, reverses) =
            portMappingsMutex.withLock {
                val fList = activeForwardMappings.toList()
                val rList = activeReverseMappings.toList()
                activeForwardMappings.clear()
                activeReverseMappings.clear()
                fList to rList
            }

        forwards.forEach { entry ->
            runCatching { entry.client.forward.remove(entry.local) }
        }
        reverses.forEach { entry ->
            runCatching { entry.client.reverse.remove(entry.remote) }
        }
    }

    @JavascriptInterface
    fun forwardAdd(
        local: String,
        remote: String,
        callbackId: String,
    ) {
        scope.launch(Dispatchers.IO) {
            try {
                val granted =
                    permissionGate.checkPermission(
                        pluginId = pluginId,
                        pluginName = pluginName,
                        declaredPermissions = declaredPermissions,
                        required = PluginPermission.FORWARD,
                    )
                if (!granted) {
                    reject(callbackId, "Permission denied: forward")
                    return@launch
                }

                val client = getActiveClient()
                if (client == null) {
                    reject(callbackId, "No active device")
                    return@launch
                }

                client.forward.add(local = local, remote = remote)
                portMappingsMutex.withLock {
                    activeForwardMappings.add(TrackedForward(client, local))
                }
                resolve(callbackId, buildJsonObject {})
            } catch (e: Exception) {
                reject(callbackId, e.message ?: e.toString())
            }
        }
    }

    @JavascriptInterface
    fun reverseAdd(
        remote: String,
        local: String,
        callbackId: String,
    ) {
        scope.launch(Dispatchers.IO) {
            try {
                val granted =
                    permissionGate.checkPermission(
                        pluginId = pluginId,
                        pluginName = pluginName,
                        declaredPermissions = declaredPermissions,
                        required = PluginPermission.REVERSE,
                    )
                if (!granted) {
                    reject(callbackId, "Permission denied: reverse")
                    return@launch
                }

                val client = getActiveClient()
                if (client == null) {
                    reject(callbackId, "No active device")
                    return@launch
                }

                client.reverse.add(local = remote, remote = local)
                portMappingsMutex.withLock {
                    activeReverseMappings.add(TrackedReverse(client, remote))
                }
                resolve(callbackId, buildJsonObject {})
            } catch (e: Exception) {
                reject(callbackId, e.message ?: e.toString())
            }
        }
    }

    @JavascriptInterface
    fun forwardRemove(
        local: String,
        callbackId: String,
    ) {
        scope.launch(Dispatchers.IO) {
            try {
                val granted =
                    permissionGate.checkPermission(
                        pluginId = pluginId,
                        pluginName = pluginName,
                        declaredPermissions = declaredPermissions,
                        required = PluginPermission.FORWARD,
                    )
                if (!granted) {
                    reject(callbackId, "Permission denied: forward")
                    return@launch
                }

                val client = getActiveClient()
                if (client == null) {
                    reject(callbackId, "No active device")
                    return@launch
                }

                client.forward.remove(local)
                portMappingsMutex.withLock {
                    activeForwardMappings.removeAll { it.client == client && it.local == local }
                }
                resolve(callbackId, buildJsonObject {})
            } catch (e: Exception) {
                reject(callbackId, e.message ?: e.toString())
            }
        }
    }

    @JavascriptInterface
    fun reverseRemove(
        remote: String,
        callbackId: String,
    ) {
        scope.launch(Dispatchers.IO) {
            try {
                val granted =
                    permissionGate.checkPermission(
                        pluginId = pluginId,
                        pluginName = pluginName,
                        declaredPermissions = declaredPermissions,
                        required = PluginPermission.REVERSE,
                    )
                if (!granted) {
                    reject(callbackId, "Permission denied: reverse")
                    return@launch
                }

                val client = getActiveClient()
                if (client == null) {
                    reject(callbackId, "No active device")
                    return@launch
                }

                client.reverse.remove(remote)
                portMappingsMutex.withLock {
                    activeReverseMappings.removeAll { it.client == client && it.remote == remote }
                }
                resolve(callbackId, buildJsonObject {})
            } catch (e: Exception) {
                reject(callbackId, e.message ?: e.toString())
            }
        }
    }

    @JavascriptInterface
    fun showToast(
        message: String,
        duration: String,
    ) {
        val truncated = if (message.length > 200) message.take(200) + "..." else message
        val now = System.currentTimeMillis()
        val shouldShow =
            synchronized(toastTimestamps) {
                while (toastTimestamps.isNotEmpty() && now - toastTimestamps.first() > 2000L) {
                    toastTimestamps.removeFirst()
                }
                if (toastTimestamps.size < 3) {
                    toastTimestamps.addLast(now)
                    true
                } else {
                    false
                }
            }
        if (!shouldShow) return

        val mainHandler = Handler(Looper.getMainLooper())
        mainHandler.post {
            val len = if (duration == "long") Toast.LENGTH_LONG else Toast.LENGTH_SHORT
            Toast.makeText(context, truncated, len).show()
        }
    }

    @JavascriptInterface
    fun showDialog(
        requestJson: String,
        callbackId: String,
    ) {
        scope.launch(Dispatchers.IO) {
            try {
                val payload =
                    try {
                        Json.decodeFromString(DialogRequestPayload.serializer(), requestJson)
                    } catch (e: Exception) {
                        reject(callbackId, "Invalid dialog request")
                        return@launch
                    }

                if (payload.title.length > 100) {
                    reject(callbackId, "Title exceeds 100 characters limit")
                    return@launch
                }

                if (payload.message.length > 1000) {
                    reject(callbackId, "Message exceeds 1000 characters limit")
                    return@launch
                }

                val effectiveButtons = if (payload.buttons.isEmpty()) listOf("OK") else payload.buttons

                if (effectiveButtons.size !in 1..3) {
                    reject(callbackId, "Buttons count must be between 1 and 3")
                    return@launch
                }

                if (effectiveButtons.any { it.isBlank() || it.length > 30 }) {
                    reject(callbackId, "Button text must be non-blank and max 30 characters")
                    return@launch
                }

                val buttonIndex =
                    dialogGate.showDialog(
                        pluginId = pluginId,
                        pluginName = pluginName,
                        title = payload.title,
                        message = payload.message,
                        buttons = effectiveButtons,
                    )

                resolve(callbackId, buildJsonObject { put("buttonIndex", buttonIndex) })
            } catch (e: Exception) {
                reject(callbackId, e.message ?: e.toString())
            }
        }
    }

    @JavascriptInterface
    fun logMessage(level: String, tag: String, message: String) {
        val now = System.currentTimeMillis()
        val shouldLog =
            synchronized(logTimestamps) {
                while (logTimestamps.isNotEmpty() && now - logTimestamps.first() > 2000L) {
                    logTimestamps.removeFirst()
                }
                if (logTimestamps.size < 50) {
                    logTimestamps.addLast(now)
                    true
                } else {
                    false
                }
            }
        if (!shouldLog) return

        val truncated = if (message.length > 2000) message.take(2000) else message
        val pluginTag = "Plugin:$pluginId/$tag"

        when (level.uppercase()) {
            "V" -> AppLogger.v(pluginTag, truncated)
            "D" -> AppLogger.d(pluginTag, truncated)
            "I" -> AppLogger.i(pluginTag, truncated)
            "W" -> AppLogger.w(pluginTag, truncated)
            "E" -> AppLogger.e(pluginTag, truncated)
            else -> AppLogger.d(pluginTag, truncated)
        }
    }

    @JavascriptInterface
    fun setFullScreen(enable: Boolean) {
        scope.launch(Dispatchers.Main) {
            onFullScreenChanged(enable)
        }
    }

    @JavascriptInterface
    fun fullScreen(enable: Boolean) {
        setFullScreen(enable)
    }

    @JavascriptInterface
    fun exitPlugin() {
        scope.launch(Dispatchers.Main) {
            onClosePlugin()
        }
    }

    @JavascriptInterface
    fun closePlugin() {
        exitPlugin()
    }

    @JavascriptInterface
    fun setInterceptBackButton(enable: Boolean) {
        interceptBackButton = enable
        scope.launch(Dispatchers.Main) {
            onInterceptBackButtonChanged(enable)
        }
    }

    @JavascriptInterface
    fun isInterceptingBackButton(): Boolean = interceptBackButton

    @JavascriptInterface
    fun setInterceptVolumeButtons(enable: Boolean) {
        interceptVolumeButtons = enable
        scope.launch(Dispatchers.Main) {
            onInterceptVolumeButtonsChanged(enable)
        }
    }

    @JavascriptInterface
    fun isInterceptingVolumeButtons(): Boolean = interceptVolumeButtons

    @JavascriptInterface
    fun defaultBack() {
        scope.launch(Dispatchers.Main) {
            onDefaultBack()
        }
    }

    fun dispatchBackButton() {
        evaluateJs("window.__dioxamine_on_back_button && window.__dioxamine_on_back_button();")
    }

    fun dispatchVolumeButton(
        button: String,
        action: String,
        keyCode: Int,
        repeatCount: Int,
    ) {
        val escapedButton = JSONObject.quote(button)
        val escapedAction = JSONObject.quote(action)
        evaluateJs("window.__dioxamine_on_volume_button && window.__dioxamine_on_volume_button($escapedButton, $escapedAction, $keyCode, $repeatCount);")
    }

    @JavascriptInterface
    fun getLocaleInfo(): String {
        val info = getPluginLocaleInfo(context)
        return Json.encodeToString(info)
    }

    /** True when the app's liquid glass interface is switched on (Android 12+ and the setting enabled). */
    @JavascriptInterface
    fun isLiquidGlassEnabled(): Boolean {
        return runCatching {
            android.os.Build.VERSION.SDK_INT >= 31 &&
                context.getSharedPreferences("settings", android.content.Context.MODE_PRIVATE)
                    .getBoolean("liquid_glass_enabled", true)
        }.getOrDefault(false)
    }

    @JavascriptInterface
    fun getLanguage(): String {
        return getLocaleInfo()
    }

    @JavascriptInterface
    fun getLocale(): String {
        return getLocaleInfo()
    }

    @JavascriptInterface
    fun getLocaleInfoAsync(callbackId: String) {
        try {
            val info = getPluginLocaleInfo(context)
            resolve(
                callbackId,
                buildJsonObject {
                    put("language", info.language)
                    put("languageTag", info.languageTag)
                    put("isRtl", info.isRtl)
                    put("displayName", info.displayName)
                },
            )
        } catch (e: Exception) {
            reject(callbackId, e.message ?: e.toString())
        }
    }

    @JavascriptInterface
    fun getLanguageAsync(callbackId: String) {
        getLocaleInfoAsync(callbackId)
    }

    @JavascriptInterface
    fun getLocaleAsync(callbackId: String) {
        getLocaleInfoAsync(callbackId)
    }

    @JavascriptInterface
    fun getAppVersion(): String {
        return buildJsonObject {
            put("versionName", BuildConfig.VERSION_NAME)
            put("versionCode", BuildConfig.VERSION_CODE)
            put("version", BuildConfig.VERSION_NAME)
            put("appName", context.getString(R.string.app_name))
            put("applicationId", BuildConfig.APPLICATION_ID)
        }.toString()
    }

    @JavascriptInterface
    fun getVersion(): String = getAppVersion()

    @JavascriptInterface
    fun getAppVersionAsync(callbackId: String) {
        try {
            resolve(
                callbackId,
                buildJsonObject {
                    put("versionName", BuildConfig.VERSION_NAME)
                    put("versionCode", BuildConfig.VERSION_CODE)
                    put("version", BuildConfig.VERSION_NAME)
                    put("appName", context.getString(R.string.app_name))
                    put("applicationId", BuildConfig.APPLICATION_ID)
                },
            )
        } catch (e: Exception) {
            reject(callbackId, e.message ?: e.toString())
        }
    }

    @JavascriptInterface
    fun getVersionAsync(callbackId: String) {
        getAppVersionAsync(callbackId)
    }

    private val vibrator: Vibrator by lazy {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val manager = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
            manager.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
        }
    }

    @JavascriptInterface
    fun vibrate(durationMs: Long) {
        if (!vibrator.hasVibrator()) return
        val clamped = durationMs.coerceIn(1L, 3000L)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            vibrator.vibrate(VibrationEffect.createOneShot(clamped, VibrationEffect.DEFAULT_AMPLITUDE))
        } else {
            @Suppress("DEPRECATION")
            vibrator.vibrate(clamped)
        }
    }

    @JavascriptInterface
    fun performHaptic(type: String) {
        if (!vibrator.hasVibrator()) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val effectId = when (type.lowercase()) {
                "click" -> VibrationEffect.EFFECT_CLICK
                "heavy_click", "heavy" -> VibrationEffect.EFFECT_HEAVY_CLICK
                "double_click" -> VibrationEffect.EFFECT_DOUBLE_CLICK
                "tick" -> VibrationEffect.EFFECT_TICK
                else -> VibrationEffect.EFFECT_CLICK
            }
            vibrator.vibrate(VibrationEffect.createPredefined(effectId))
        } else {
            val duration = when (type.lowercase()) {
                "tick" -> 10L
                "heavy_click", "heavy" -> 50L
                else -> 25L
            }
            @Suppress("DEPRECATION")
            vibrator.vibrate(duration)
        }
    }

    @JavascriptInterface
    fun cancelVibration() {
        if (vibrator.hasVibrator()) {
            vibrator.cancel()
        }
    }

    @JavascriptInterface
    fun openBrowser(
        url: String,
        callbackId: String,
    ) {
        scope.launch(Dispatchers.Main) {
            try {
                val trimmed = url.trim()
                if (trimmed.isEmpty()) {
                    reject(callbackId, "URL cannot be empty")
                    return@launch
                }
                if (trimmed.length > 2048) {
                    reject(callbackId, "URL exceeds maximum length of 2048 characters")
                    return@launch
                }
                val uri = runCatching { Uri.parse(trimmed) }.getOrNull()
                val scheme = uri?.scheme?.lowercase()
                if (scheme != "http" && scheme != "https") {
                    reject(callbackId, "Unsupported URL scheme: Only http:// and https:// URLs are allowed")
                    return@launch
                }
                if (uri.host.isNullOrBlank()) {
                    reject(callbackId, "Invalid URL: Missing host")
                    return@launch
                }

                val buttonIndex =
                    dialogGate.showDialog(
                        pluginId = pluginId,
                        pluginName = pluginName,
                        title = context.getString(R.string.plugin_open_browser_title),
                        message = context.getString(R.string.plugin_open_browser_msg, trimmed),
                        buttons = listOf(
                            context.getString(R.string.btn_cancel),
                            context.getString(R.string.plugin_open_browser_btn_open),
                        ),
                    )

                if (buttonIndex != 1) {
                    reject(callbackId, "User cancelled opening external link")
                    return@launch
                }

                val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
                resolve(callbackId, buildJsonObject { put("success", true) })
            } catch (e: Exception) {
                reject(callbackId, e.message ?: "Failed to open browser")
            }
        }
    }

    @JavascriptInterface
    fun openUrl(
        url: String,
        callbackId: String,
    ) {
        openBrowser(url, callbackId)
    }

    @JavascriptInterface
    fun httpRequest(requestJson: String, callbackId: String) {
        scope.launch(Dispatchers.IO) {
            try {
                val granted = permissionGate.checkPermission(
                    pluginId = pluginId,
                    pluginName = pluginName,
                    declaredPermissions = declaredPermissions,
                    required = PluginPermission.NETWORK,
                )
                if (!granted) {
                    reject(callbackId, "Permission denied: network")
                    return@launch
                }

                val req = JSONObject(requestJson)
                val urlString = req.getString("url").trim()
                val method = req.optString("method", "GET").uppercase().trim()
                val body = if (req.isNull("body")) null else req.optString("body")
                val timeoutMs = req.optInt("timeoutMs", 15000).coerceIn(1000, 60000)
                val headersObj = req.optJSONObject("headers")

                val parsedUrl = runCatching { URL(urlString) }.getOrElse {
                    reject(callbackId, "Malformed URL: $urlString")
                    return@launch
                }

                val protocol = parsedUrl.protocol.lowercase()
                if (protocol != "http" && protocol != "https") {
                    reject(callbackId, "Unsupported URL scheme '$protocol'. Only http and https are allowed.")
                    return@launch
                }

                val rawHost = parsedUrl.host.lowercase()
                if (rawHost.isBlank()) {
                    reject(callbackId, "URL host cannot be empty")
                    return@launch
                }

                // SSRF Protection: Block cloud metadata service endpoints (AWS/GCP/Azure link-local 169.254.169.254)
                if (rawHost == "169.254.169.254" || rawHost == "metadata.google.internal" || rawHost.endsWith(".metadata.google.internal")) {
                    reject(callbackId, "Access to cloud metadata endpoints is blocked")
                    return@launch
                }

                // Verify resolved IP address is not pointing to cloud metadata service
                val resolvedIp = runCatching { InetAddress.getByName(rawHost) }.getOrNull()
                if (resolvedIp?.hostAddress == "169.254.169.254") {
                    reject(callbackId, "Access to cloud metadata endpoints is blocked")
                    return@launch
                }

                val connection = (parsedUrl.openConnection() as HttpURLConnection).apply {
                    requestMethod = method
                    connectTimeout = timeoutMs
                    readTimeout = timeoutMs
                    instanceFollowRedirects = true
                    if (headersObj != null) {
                        val keys = headersObj.keys()
                        while (keys.hasNext()) {
                            val key = keys.next()
                            setRequestProperty(key, headersObj.getString(key))
                        }
                    }
                }

                if (body != null && (method == "POST" || method == "PUT" || method == "PATCH")) {
                    connection.doOutput = true
                    val bytes = body.toByteArray(Charsets.UTF_8)
                    connection.setFixedLengthStreamingMode(bytes.size)
                    connection.outputStream.use { out ->
                        out.write(bytes)
                        out.flush()
                    }
                }

                val statusCode = connection.responseCode
                val statusMessage = runCatching { connection.responseMessage }.getOrNull() ?: ""

                val encoding = req.optString("encoding", "text").lowercase().trim()
                val responseText = runCatching {
                    val stream = if (statusCode >= 400) {
                        connection.errorStream ?: connection.inputStream
                    } else {
                        connection.inputStream
                    } ?: return@runCatching ""
                    if (encoding == "base64") {
                        val bytes = stream.use { it.readBytes() }
                        if (bytes.size > 32 * 1024 * 1024) {
                            throw IllegalStateException("Binary response exceeds the 32 MB limit; use dioxamine.http.download()")
                        }
                        Base64.encodeToString(bytes, Base64.NO_WRAP)
                    } else {
                        stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                    }
                }.getOrDefault("")

                val responseHeaders = buildJsonObject {
                    connection.headerFields.forEach { (k, v) ->
                        if (k != null && v.isNotEmpty()) {
                            put(k, v.joinToString(", "))
                        }
                    }
                }

                connection.disconnect()

                resolve(
                    callbackId,
                    buildJsonObject {
                        put("status", statusCode)
                        put("statusText", statusMessage)
                        put("data", responseText)
                        put("encoding", encoding)
                        put("headers", responseHeaders)
                    }
                )
            } catch (e: Exception) {
                AppLogger.e("PluginBridge", "httpRequest failed for $pluginId", e)
                reject(callbackId, e.message ?: e.toString())
            }
        }
    }

    // -----------------------------------------------------------------
    // Host storage APIs: filesystem, archive extraction and downloads
    // -----------------------------------------------------------------

    private suspend fun requirePermission(
        permission: PluginPermission,
        callbackId: String,
    ): Boolean {
        val granted =
            permissionGate.checkPermission(
                pluginId = pluginId,
                pluginName = pluginName,
                declaredPermissions = declaredPermissions,
                required = permission,
            )
        if (!granted) {
            reject(callbackId, "Permission denied: ${permission.name.lowercase()}")
        }
        return granted
    }

    private fun isAppSandboxPath(file: File): Boolean {
        val dirs =
            listOfNotNull(
                context.filesDir,
                context.cacheDir,
                context.getExternalFilesDir(null),
                context.getExternalCacheDir(),
            )
        val canonical = runCatching { file.canonicalPath }.getOrNull() ?: return false
        return dirs.any { dir ->
            val base = dir.canonicalPath
            canonical == base || canonical.startsWith(base.trimEnd(File.separatorChar) + File.separator)
        }
    }

    private fun fileEntryJson(file: File): JsonObject =
        buildJsonObject {
            put("name", file.name)
            put("path", file.absolutePath)
            put("isDirectory", file.isDirectory)
            put("isFile", file.isFile)
            put("size", if (file.isFile) file.length() else 0L)
            put("lastModified", file.lastModified())
            put("readable", file.canRead())
            put("writable", file.canWrite())
        }

    @JavascriptInterface
    fun fsGetRoots(callbackId: String) {
        scope.launch(Dispatchers.IO) {
            try {
                val granted = PluginStorage.hasFullAccess(context)
                resolve(
                    callbackId,
                    buildJsonObject {
                        put("allFilesAccess", granted)
                        put("storageDeclared", declaredPermissions.contains(PluginPermission.STORAGE))
                        put(
                            "roots",
                            buildJsonArray {
                                PluginStorage.roots(context).forEach { root ->
                                    val file = File(root.path)
                                    add(
                                        buildJsonObject {
                                            put("path", root.path)
                                            put("label", root.label)
                                            put("kind", root.kind)
                                            put("readable", file.canRead())
                                            put("writable", file.canWrite())
                                        },
                                    )
                                }
                            },
                        )
                    },
                )
            } catch (e: Exception) {
                reject(callbackId, e.message ?: e.toString())
            }
        }
    }

    @JavascriptInterface
    fun requestStorageAccess(callbackId: String) {
        scope.launch(Dispatchers.IO) {
            try {
                if (!requirePermission(PluginPermission.STORAGE, callbackId)) return@launch
                if (PluginStorage.hasFullAccess(context)) {
                    resolve(
                        callbackId,
                        buildJsonObject {
                            put("granted", true)
                            put("alreadyGranted", true)
                        },
                    )
                    return@launch
                }
                val opened = PluginStorage.requestAccess(context)
                resolve(
                    callbackId,
                    buildJsonObject {
                        put("granted", PluginStorage.hasFullAccess(context))
                        put("openedSettings", opened)
                    },
                )
            } catch (e: Exception) {
                reject(callbackId, e.message ?: e.toString())
            }
        }
    }

    @JavascriptInterface
    fun fsStat(path: String, callbackId: String) {
        scope.launch(Dispatchers.IO) {
            try {
                if (!requirePermission(PluginPermission.STORAGE, callbackId)) return@launch
                resolve(callbackId, dioxOps.stat(PluginStorage.resolve(context, path)))
            } catch (e: DioxException) {
                reject(callbackId, e.code, e.raw)
            } catch (e: Exception) {
                reject(callbackId, e.message ?: e.toString())
            }
        }
    }

    @JavascriptInterface
    fun fsList(path: String, callbackId: String) {
        scope.launch(Dispatchers.IO) {
            try {
                if (!requirePermission(PluginPermission.STORAGE, callbackId)) return@launch
                val dir = PluginStorage.resolve(context, path)
                if (!dir.exists()) {
                    reject(callbackId, "Path does not exist: ${dir.absolutePath}")
                    return@launch
                }
                if (!dir.isDirectory) {
                    reject(callbackId, "Not a directory: ${dir.absolutePath}")
                    return@launch
                }
                val children =
                    dir.listFiles() ?: run {
                        reject(callbackId, "Cannot list directory: ${dir.absolutePath}")
                        return@launch
                    }
                children.sortWith(compareByDescending<File> { it.isDirectory }.thenBy { it.name.lowercase() })
                resolve(
                    callbackId,
                    buildJsonObject {
                        put("path", dir.absolutePath)
                        put("count", children.size)
                        put(
                            "entries",
                            buildJsonArray {
                                children.take(5000).forEach { child ->
                                    add(fileEntryJson(child))
                                }
                            },
                        )
                    },
                )
            } catch (e: Exception) {
                reject(callbackId, e.message ?: e.toString())
            }
        }
    }

    @JavascriptInterface
    fun fsReadFile(
        path: String,
        offset: Long,
        length: Int,
        callbackId: String,
    ) {
        scope.launch(Dispatchers.IO) {
            try {
                if (!requirePermission(PluginPermission.STORAGE, callbackId)) return@launch
                val file = PluginStorage.resolve(context, path)
                if (!file.isFile) {
                    reject(callbackId, "Not a file: ${file.absolutePath}")
                    return@launch
                }
                val size = file.length()
                if (offset < 0 || offset > size) {
                    reject(callbackId, "Invalid offset $offset for file of $size bytes")
                    return@launch
                }
                val maxChunk = 16 * 1024 * 1024
                val wanted = length.coerceIn(1, maxChunk).toLong()
                val toRead = minOf(wanted, size - offset).toInt()
                val buffer = ByteArray(toRead)
                java.io.RandomAccessFile(file, "r").use { raf ->
                    raf.seek(offset)
                    var total = 0
                    while (total < toRead) {
                        val read = raf.read(buffer, total, toRead - total)
                        if (read < 0) break
                        total += read
                    }
                }
                val encoded = Base64.encodeToString(buffer, Base64.NO_WRAP)
                resolve(
                    callbackId,
                    buildJsonObject {
                        put("size", size)
                        put("offset", offset)
                        put("bytesRead", toRead)
                        put("eof", offset + toRead >= size)
                        put("base64", encoded)
                    },
                )
            } catch (e: Exception) {
                reject(callbackId, e.message ?: e.toString())
            }
        }
    }

    @JavascriptInterface
    fun fsReadText(
        path: String,
        maxBytes: Int,
        callbackId: String,
    ) {
        scope.launch(Dispatchers.IO) {
            try {
                if (!requirePermission(PluginPermission.STORAGE, callbackId)) return@launch
                resolve(callbackId, dioxOps.readText(PluginStorage.resolve(context, path), maxBytes))
            } catch (e: DioxException) {
                reject(callbackId, e.code, e.raw)
            } catch (e: Exception) {
                reject(callbackId, e.message ?: e.toString())
            }
        }
    }

    @JavascriptInterface
    fun fsWriteFile(
        path: String,
        base64Data: String,
        append: Boolean,
        callbackId: String,
    ) {
        scope.launch(Dispatchers.IO) {
            try {
                if (!requirePermission(PluginPermission.STORAGE, callbackId)) return@launch
                val file = PluginStorage.resolve(context, path)
                if (file.isDirectory) {
                    reject(callbackId, "Path is a directory: ${file.absolutePath}")
                    return@launch
                }
                val bytes =
                    try {
                        Base64.decode(base64Data, Base64.NO_WRAP)
                    } catch (e: IllegalArgumentException) {
                        reject(callbackId, "Invalid base64 payload")
                        return@launch
                    }
                if (bytes.size > 32 * 1024 * 1024) {
                    reject(callbackId, "Payload too large; write files in chunks of 16 MB or less")
                    return@launch
                }
                file.parentFile?.mkdirs()
                FileOutputStream(file, append).use { it.write(bytes) }
                resolve(
                    callbackId,
                    buildJsonObject {
                        put("path", file.absolutePath)
                        put("bytesWritten", bytes.size)
                        put("size", file.length())
                    },
                )
            } catch (e: Exception) {
                reject(callbackId, e.message ?: e.toString())
            }
        }
    }

    @JavascriptInterface
    fun fsWriteText(
        path: String,
        text: String,
        append: Boolean,
        callbackId: String,
    ) {
        scope.launch(Dispatchers.IO) {
            try {
                if (!requirePermission(PluginPermission.STORAGE, callbackId)) return@launch
                val file = PluginStorage.resolve(context, path)
                if (file.isDirectory) {
                    reject(callbackId, "Path is a directory: ${file.absolutePath}")
                    return@launch
                }
                file.parentFile?.mkdirs()
                if (append) file.appendText(text, Charsets.UTF_8) else file.writeText(text, Charsets.UTF_8)
                resolve(callbackId, buildJsonObject { put("path", file.absolutePath); put("size", file.length()) })
            } catch (e: Exception) {
                reject(callbackId, e.message ?: e.toString())
            }
        }
    }

    @JavascriptInterface
    fun fsMkdirs(path: String, callbackId: String) {
        scope.launch(Dispatchers.IO) {
            try {
                if (!requirePermission(PluginPermission.STORAGE, callbackId)) return@launch
                val dir = PluginStorage.resolve(context, path)
                val created = dir.mkdirs()
                resolve(
                    callbackId,
                    buildJsonObject {
                        put("path", dir.absolutePath)
                        put("created", created)
                        put("isDirectory", dir.isDirectory)
                    },
                )
            } catch (e: Exception) {
                reject(callbackId, e.message ?: e.toString())
            }
        }
    }

    @JavascriptInterface
    fun fsDelete(
        path: String,
        recursive: Boolean,
        callbackId: String,
    ) {
        scope.launch(Dispatchers.IO) {
            try {
                if (!requirePermission(PluginPermission.STORAGE, callbackId)) return@launch
                val file = PluginStorage.resolve(context, path)
                if (!file.exists()) {
                    resolve(callbackId, buildJsonObject { put("deleted", false); put("reason", "not found") })
                    return@launch
                }
                val deleted =
                    if (file.isDirectory && recursive) {
                        file.deleteRecursively()
                    } else {
                        file.delete()
                    }
                resolve(
                    callbackId,
                    buildJsonObject {
                        put("deleted", deleted)
                        put("path", file.absolutePath)
                    },
                )
            } catch (e: Exception) {
                reject(callbackId, e.message ?: e.toString())
            }
        }
    }

    @JavascriptInterface
    fun fsRename(
        sourcePath: String,
        destPath: String,
        callbackId: String,
    ) {
        scope.launch(Dispatchers.IO) {
            try {
                if (!requirePermission(PluginPermission.STORAGE, callbackId)) return@launch
                val source = PluginStorage.resolve(context, sourcePath)
                val dest = PluginStorage.resolve(context, destPath)
                if (!source.exists()) {
                    reject(callbackId, "Source does not exist: ${source.absolutePath}")
                    return@launch
                }
                dest.parentFile?.mkdirs()
                val renamed = source.renameTo(dest)
                resolve(
                    callbackId,
                    buildJsonObject {
                        put("renamed", renamed)
                        put("path", dest.absolutePath)
                    },
                )
            } catch (e: Exception) {
                reject(callbackId, e.message ?: e.toString())
            }
        }
    }

    @JavascriptInterface
    fun fsCopy(
        sourcePath: String,
        destPath: String,
        overwrite: Boolean,
        callbackId: String,
    ) {
        scope.launch(Dispatchers.IO) {
            try {
                if (!requirePermission(PluginPermission.STORAGE, callbackId)) return@launch
                val source = PluginStorage.resolve(context, sourcePath)
                val dest = PluginStorage.resolve(context, destPath)
                if (!source.isFile) {
                    reject(callbackId, "Source is not a file: ${source.absolutePath}")
                    return@launch
                }
                if (dest.exists() && !overwrite) {
                    reject(callbackId, "Destination already exists: ${dest.absolutePath}")
                    return@launch
                }
                dest.parentFile?.mkdirs()
                var bytes = 0L
                BufferedInputStream(FileInputStream(source)).use { input ->
                    BufferedOutputStream(FileOutputStream(dest)).use { output ->
                        val buffer = ByteArray(256 * 1024)
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            output.write(buffer, 0, read)
                            bytes += read
                        }
                    }
                }
                resolve(
                    callbackId,
                    buildJsonObject {
                        put("path", dest.absolutePath)
                        put("bytes", bytes)
                    },
                )
            } catch (e: Exception) {
                reject(callbackId, e.message ?: e.toString())
            }
        }
    }

    @JavascriptInterface
    fun fsImportUri(
        safRequestId: String,
        destPath: String,
        callbackId: String,
    ) {
        scope.launch(Dispatchers.IO) {
            try {
                if (!requirePermission(PluginPermission.STORAGE, callbackId)) return@launch
                val dest = PluginStorage.resolve(context, destPath)
                val input =
                    safBridge.resolveInputStream(safRequestId)
                        ?: run {
                            reject(callbackId, "Invalid or expired safRequestId")
                            return@launch
                        }
                var bytes = 0L
                try {
                    dest.parentFile?.mkdirs()
                    BufferedOutputStream(FileOutputStream(dest)).use { output ->
                        val buffer = ByteArray(256 * 1024)
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            output.write(buffer, 0, read)
                            bytes += read
                        }
                    }
                } finally {
                    runCatching { input.close() }
                }
                resolve(
                    callbackId,
                    buildJsonObject {
                        put("path", dest.absolutePath)
                        put("bytes", bytes)
                    },
                )
            } catch (e: Exception) {
                reject(callbackId, e.message ?: e.toString())
            }
        }
    }

    @JavascriptInterface
    fun fsExportUri(
        sourcePath: String,
        safRequestId: String,
        callbackId: String,
    ) {
        scope.launch(Dispatchers.IO) {
            try {
                if (!requirePermission(PluginPermission.STORAGE, callbackId)) return@launch
                val source = PluginStorage.resolve(context, sourcePath)
                if (!source.isFile) {
                    reject(callbackId, "Not a file: ${source.absolutePath}")
                    return@launch
                }
                val output =
                    safBridge.resolveOutputStream(safRequestId)
                        ?: run {
                            reject(callbackId, "Invalid or expired safRequestId")
                            return@launch
                        }
                var bytes = 0L
                try {
                    BufferedInputStream(FileInputStream(source)).use { input ->
                        val buffer = ByteArray(256 * 1024)
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            output.write(buffer, 0, read)
                            bytes += read
                        }
                    }
                } finally {
                    runCatching { output.close() }
                }
                resolve(
                    callbackId,
                    buildJsonObject {
                        put("bytes", bytes)
                        put("name", source.name)
                    },
                )
            } catch (e: Exception) {
                reject(callbackId, e.message ?: e.toString())
            }
        }
    }

    // -----------------------------------------------------------------
    // Archive APIs
    // -----------------------------------------------------------------

    private fun newArchiveTaskId(): String = "archive-${UUID.randomUUID()}"

    private fun registerArchiveTask(
        taskId: String,
        callbackId: String,
    ): ArchiveTaskReporter? {
        val reporter =
            ArchiveTaskReporter(
                taskId = taskId,
                onProgress = { progress ->
                    emitArchiveTaskProgress(callbackId, progress)
                },
            )
        return if (archiveTasks.putIfAbsent(taskId, reporter) == null) reporter else null
    }

    private fun emitArchiveTaskProgress(
        callbackId: String,
        progress: ArchiveTaskProgress,
    ) {
        val payload =
            buildJsonObject {
                put("taskId", progress.taskId)
                put("phase", progress.phase)
                put("partition", progress.partition)
                put("current", progress.current)
                put("total", progress.total)
                put("percent", progress.percent)
                put("message", progress.message)
                put("entry", progress.entry)
                put("entriesDone", progress.entriesDone)
                put("entriesTotal", progress.entriesTotal)
            }.toString()
        val encodedId = Json.encodeToString(String.serializer(), callbackId)
        val encodedPayload = Json.encodeToString(String.serializer(), payload)
        evaluateJs("window.__dioxamine_archive_task_progress($encodedId, $encodedPayload)")
    }

    private fun rejectArchiveError(
        callbackId: String,
        error: Exception,
    ) {
        when (error) {
            is ArchiveOperationException -> reject(callbackId, error.code, error.message ?: error.code)
            is SecurityException -> reject(callbackId, "PERMISSION_DENIED", error.message ?: "Permission denied")
            is FileNotFoundException -> reject(callbackId, "FILE_NOT_FOUND", error.message ?: "File not found")
            is JSONException -> reject(callbackId, "INVALID_ARGUMENT", error.message ?: "Invalid options")
            is CancellationException -> reject(callbackId, "CANCELLED", error.message ?: "Cancelled")
            is IllegalArgumentException -> reject(callbackId, "INVALID_ARGUMENT", error.message ?: "Invalid argument")
            is IOException -> reject(callbackId, "IO_ERROR", error.message ?: "IO error")
            else -> reject(callbackId, "IO_ERROR", error.message ?: error.toString())
        }
    }

    private fun payloadPartitionJson(
        partition: PayloadPartition,
        blockSize: Int,
    ): JsonObject =
        buildJsonObject {
            put("name", partition.name)
            put("size", partition.effectiveSize(blockSize))
            partition.sha256?.let { put("sha256", it) }
            put("operations", partition.operations.size)
            put(
                "compression",
                buildJsonArray {
                    partition.compression.forEach { add(it) }
                },
            )
        }

    @JavascriptInterface
    fun archiveDetect(path: String, callbackId: String) {
        scope.launch(Dispatchers.IO) {
            try {
                if (!requirePermission(PluginPermission.ARCHIVE, callbackId)) return@launch
                val file = PluginStorage.resolve(context, path)
                if (!file.isFile) {
                    reject(callbackId, "Not a file: ${file.absolutePath}")
                    return@launch
                }
                val format = ArchiveSupport.detect(file)
                resolve(
                    callbackId,
                    buildJsonObject {
                        put("format", format.id)
                        put("label", format.label)
                        put("supported", format != ArchiveFormat.UNKNOWN)
                    },
                )
            } catch (e: Exception) {
                reject(callbackId, e.message ?: e.toString())
            }
        }
    }

    @JavascriptInterface
    fun archiveList(path: String, callbackId: String) {
        scope.launch(Dispatchers.IO) {
            try {
                if (!requirePermission(PluginPermission.ARCHIVE, callbackId)) return@launch
                val file = PluginStorage.resolve(context, path)
                if (!file.isFile) {
                    reject(callbackId, "Not a file: ${file.absolutePath}")
                    return@launch
                }
                val format = ArchiveSupport.detect(file)
                val entries = ArchiveSupport.list(file)
                resolve(
                    callbackId,
                    buildJsonObject {
                        put("format", format.id)
                        put("path", file.absolutePath)
                        put("count", entries.size)
                        put(
                            "entries",
                            buildJsonArray {
                                entries.forEach { entry ->
                                    add(
                                        buildJsonObject {
                                            put("name", entry.name)
                                            put("size", entry.size)
                                            put("isDirectory", entry.isDirectory)
                                        },
                                    )
                                }
                            },
                        )
                    },
                )
            } catch (e: Exception) {
                reject(callbackId, e.message ?: e.toString())
            }
        }
    }

    @JavascriptInterface
    fun archiveExtract(
        path: String,
        destPath: String,
        optionsJson: String,
        callbackId: String,
    ) {
        scope.launch(Dispatchers.IO) {
            try {
                if (!requirePermission(PluginPermission.ARCHIVE, callbackId)) return@launch
                val file = PluginStorage.resolve(context, path)
                val dest = PluginStorage.resolve(context, destPath)
                if (!file.isFile) {
                    reject(callbackId, "Not a file: ${file.absolutePath}")
                    return@launch
                }
                val options = JSONObject(optionsJson.ifBlank { "{}" })
                val selected = mutableSetOf<String>()
                options.optJSONArray("entries")?.let { array ->
                    for (i in 0 until array.length()) {
                        array.optString(i)?.takeIf { it.isNotBlank() }?.let { selected += it }
                    }
                }
                val overwrite = options.optBoolean("overwrite", true)
                val encodedId = Json.encodeToString(String.serializer(), callbackId)
                var lastEmit = 0L
                val result = dioxOps.extract(
                    file = file,
                    destDir = dest,
                    entries = selected.takeIf { it.isNotEmpty() },
                    overwrite = overwrite,
                    onProgress = { progress ->
                        val now = System.currentTimeMillis()
                        if (now - lastEmit >= 200) {
                            lastEmit = now
                            val encodedName = Json.encodeToString(String.serializer(), progress.currentEntry)
                            evaluateJs(
                                "window.__dioxamine_archive_progress($encodedId, " +
                                    "${progress.filesDone}, ${progress.bytesOut}, $encodedName)",
                            )
                        }
                    },
                )
                resolve(callbackId, result)
            } catch (e: DioxException) {
                reject(callbackId, e.code, e.raw)
            } catch (e: Exception) {
                reject(callbackId, e.message ?: e.toString())
            }
        }
    }

    @JavascriptInterface
    fun archiveInspectFlashPackage(path: String, callbackId: String) {
        scope.launch(Dispatchers.IO) {
            try {
                if (!requirePermission(PluginPermission.ARCHIVE, callbackId)) return@launch
                val file = PluginStorage.resolve(context, path)
                if (!file.isFile) {
                    reject(callbackId, "Not a file: ${file.absolutePath}")
                    return@launch
                }
                resolve(callbackId, dioxOps.inspect(file))
            } catch (e: DioxException) {
                reject(callbackId, e.code, e.raw)
            } catch (e: Exception) {
                reject(callbackId, e.message ?: e.toString())
            }
        }
    }

    @JavascriptInterface
    fun archivePayloadInspect(path: String, optionsJson: String, callbackId: String) {
        scope.launch(Dispatchers.IO) {
            try {
                if (!requirePermission(PluginPermission.ARCHIVE, callbackId)) return@launch
                val file = PluginStorage.resolve(context, path)
                if (!file.isFile) {
                    throw FileNotFoundException("Payload file does not exist: ${file.absolutePath}")
                }
                if (!isAppSandboxPath(file) && !requirePermission(PluginPermission.STORAGE, callbackId)) return@launch
                val inspection = PayloadArchive.inspect(file)
                resolve(
                    callbackId,
                    buildJsonObject {
                        put("source", inspection.source)
                        put("payloadPath", inspection.payloadPath)
                        put("version", inspection.version)
                        put("payloadCompression", inspection.payloadCompression)
                        put("payloadStored", inspection.payloadStored)
                        put("isFull", inspection.manifest.isFull)
                        put("blockSize", inspection.manifest.blockSize)
                        put(
                            "partitions",
                            buildJsonArray {
                                inspection.manifest.partitions.forEach { partition ->
                                    add(payloadPartitionJson(partition, inspection.manifest.blockSize))
                                }
                            },
                        )
                        put(
                            "warnings",
                            buildJsonArray { inspection.warnings.forEach { add(it) } },
                        )
                    },
                )
            } catch (e: Exception) {
                rejectArchiveError(callbackId, e)
            }
        }
    }

    @JavascriptInterface
    fun archivePayloadExtract(path: String, destPath: String, optionsJson: String, callbackId: String) {
        val options =
            try {
                JSONObject(optionsJson.ifBlank { "{}" })
            } catch (e: JSONException) {
                reject(callbackId, "INVALID_ARGUMENT", "Invalid options JSON: ${e.message ?: "parse error"}")
                return
            }
        val taskId = options.optString("taskId").trim().ifBlank { newArchiveTaskId() }
        val reporter = registerArchiveTask(taskId, callbackId)
        if (reporter == null) {
            reject(callbackId, "INVALID_ARGUMENT", "Archive task already running: $taskId")
            return
        }
        scope.launch(Dispatchers.IO) {
            try {
                if (!requirePermission(PluginPermission.ARCHIVE, callbackId)) return@launch
                val source = PluginStorage.resolve(context, path)
                if (!source.isFile) {
                    throw FileNotFoundException("Payload file does not exist: ${source.absolutePath}")
                }
                val dest = PluginStorage.resolve(context, destPath)
                if ((!isAppSandboxPath(source) || !isAppSandboxPath(dest)) && !requirePermission(PluginPermission.STORAGE, callbackId)) {
                    return@launch
                }
                val selected = mutableListOf<String>()
                options.optJSONArray("partitions")?.let { array ->
                    for (i in 0 until array.length()) {
                        array.optString(i).trim().takeIf { it.isNotEmpty() }?.let { selected += it }
                    }
                }
                val result =
                    PayloadArchive.extract(
                        file = source,
                        destDir = dest,
                        options =
                            PayloadExtractOptions(
                                partitions = selected.takeIf { it.isNotEmpty() },
                                overwrite = options.optBoolean("overwrite", true),
                                verify = options.optBoolean("verify", true),
                                threads = options.optInt("threads", 0),
                            ),
                        reporter = reporter,
                        tempDir = archiveTempDir(),
                    )
                resolve(
                    callbackId,
                    buildJsonObject {
                        put("taskId", taskId)
                        put("destDir", result.destDir)
                        put("files", result.files)
                        put("bytes", result.bytes)
                        put(
                            "partitions",
                            buildJsonArray {
                                result.partitions.forEach { partition ->
                                    add(
                                        buildJsonObject {
                                            put("name", partition.name)
                                            put("path", partition.path)
                                            put("size", partition.size)
                                            put("sha256", partition.sha256)
                                        },
                                    )
                                }
                            },
                        )
                        put("skipped", buildJsonArray { result.skipped.forEach { add(it) } })
                        put("threads", result.threads)
                        put("warnings", buildJsonArray { result.warnings.forEach { add(it) } })
                    },
                )
            } catch (e: Exception) {
                rejectArchiveError(callbackId, e)
            } finally {
                archiveTasks.remove(taskId, reporter)
            }
        }
    }

    @JavascriptInterface
    fun archiveSuperPack(optionsJson: String, callbackId: String) {
        val options =
            try {
                JSONObject(optionsJson.ifBlank { "{}" })
            } catch (e: JSONException) {
                reject(callbackId, "INVALID_ARGUMENT", "Invalid options JSON: ${e.message ?: "parse error"}")
                return
            }
        val taskId = options.optString("taskId").trim().ifBlank { newArchiveTaskId() }
        val reporter = registerArchiveTask(taskId, callbackId)
        if (reporter == null) {
            reject(callbackId, "INVALID_ARGUMENT", "Archive task already running: $taskId")
            return
        }
        scope.launch(Dispatchers.IO) {
            try {
                if (!requirePermission(PluginPermission.ARCHIVE, callbackId)) return@launch
                if (!options.has("outputPath") || !options.has("superSize") ||
                    !options.has("groupMaxA") || !options.has("groupMaxB") || !options.has("images")
                ) {
                    throw IllegalArgumentException("outputPath, superSize, groupMaxA, groupMaxB and images are required")
                }
                val output = PluginStorage.resolve(context, options.getString("outputPath"))
                val imagesArray = options.optJSONArray("images") ?: throw IllegalArgumentException("images must be an array")
                if (imagesArray.length() == 0) throw IllegalArgumentException("images cannot be empty")
                val images = mutableListOf<SuperPackImage>()
                for (i in 0 until imagesArray.length()) {
                    val item = imagesArray.optJSONObject(i) ?: throw IllegalArgumentException("images[$i] must be an object")
                    val partition = item.optString("partition").trim()
                    val imagePath = item.optString("path").trim()
                    if (partition.isEmpty() || imagePath.isEmpty()) {
                        throw IllegalArgumentException("images[$i] needs partition and path")
                    }
                    images += SuperPackImage(partition, PluginStorage.resolve(context, imagePath))
                }
                if ((!isAppSandboxPath(output) || images.any { !isAppSandboxPath(it.file) }) &&
                    !requirePermission(PluginPermission.STORAGE, callbackId)
                ) {
                    return@launch
                }
                val result =
                    SuperImagePacker.pack(
                        SuperPackOptions(
                            outputPath = output,
                            superSize = options.getLong("superSize"),
                            slot = options.optString("slot", "a"),
                            groupMaxA = options.getLong("groupMaxA"),
                            groupMaxB = options.getLong("groupMaxB"),
                            metadataMaxSize = options.optInt("metadataMaxSize", 65536),
                            metadataSlotCount = options.optInt("metadataSlotCount", 3),
                            logicalBlockSize = options.optInt("logicalBlockSize", 4096),
                            headerVersion = options.optString("headerVersion", "10.2"),
                            virtualAb = options.optBoolean("virtualAb", true),
                            sparse = options.optBoolean("sparse", true),
                            verify = options.optBoolean("verify", true),
                            overwrite = options.optBoolean("overwrite", true),
                            images = images,
                        ),
                        reporter,
                    )
                resolve(
                    callbackId,
                    buildJsonObject {
                        put("taskId", taskId)
                        put("path", result.path)
                        put("size", result.size)
                        put("rawSize", result.rawSize)
                        put("sparse", result.sparse)
                        put("chunks", result.chunks)
                        put("totalBlocks", result.totalBlocks)
                        put("sha256", result.sha256)
                        put(
                            "partitions",
                            buildJsonArray {
                                result.partitions.forEach { partition ->
                                    add(
                                        buildJsonObject {
                                            put("name", partition.name)
                                            put("slot", partition.slot)
                                            put("startSector", partition.startSector)
                                            put("sectors", partition.sectors)
                                            put("bytes", partition.bytes)
                                            put("source", partition.source)
                                        },
                                    )
                                }
                            },
                        )
                        put("warnings", buildJsonArray { result.warnings.forEach { add(it) } })
                    },
                )
            } catch (e: Exception) {
                rejectArchiveError(callbackId, e)
            } finally {
                archiveTasks.remove(taskId, reporter)
            }
        }
    }

    private fun archiveTempDir(): File =
        File(context.cacheDir, "archive_tmp").apply { mkdirs() }

    @JavascriptInterface
    fun archivePayloadToSuper(optionsJson: String, callbackId: String) {
        val options =
            try {
                JSONObject(optionsJson.ifBlank { "{}" })
            } catch (e: JSONException) {
                reject(callbackId, "INVALID_ARGUMENT", "Invalid options JSON: ${e.message ?: "parse error"}")
                return
            }
        val taskId = options.optString("taskId").trim().ifBlank { newArchiveTaskId() }
        val reporter = registerArchiveTask(taskId, callbackId)
        if (reporter == null) {
            reject(callbackId, "INVALID_ARGUMENT", "Archive task already running: $taskId")
            return
        }
        scope.launch(Dispatchers.IO) {
            try {
                if (!requirePermission(PluginPermission.ARCHIVE, callbackId)) return@launch
                val otaPath =
                    options.optString("otaPath").trim().ifBlank { options.optString("path").trim() }
                if (otaPath.isEmpty()) {
                    throw IllegalArgumentException("otaPath is required")
                }
                listOf("outputPath", "superSize", "groupMaxA", "groupMaxB", "logicalPartitions").forEach { key ->
                    if (!options.has(key)) {
                        throw IllegalArgumentException("$key is required")
                    }
                }
                val source = PluginStorage.resolve(context, otaPath)
                if (!source.isFile) {
                    throw FileNotFoundException("Payload file does not exist: ${source.absolutePath}")
                }
                val output = PluginStorage.resolve(context, options.getString("outputPath"))
                val destDir =
                    options.optString("destDir").trim().takeIf { it.isNotEmpty() }?.let {
                        PluginStorage.resolve(context, it)
                    }
                val logicalArray =
                    options.optJSONArray("logicalPartitions")
                        ?: throw IllegalArgumentException("logicalPartitions must be an array")
                val logical = mutableListOf<String>()
                for (i in 0 until logicalArray.length()) {
                    logicalArray.optString(i).trim().takeIf { it.isNotEmpty() }?.let { logical += it }
                }
                if (logical.isEmpty()) {
                    throw IllegalArgumentException("logicalPartitions cannot be empty")
                }
                val physical =
                    if (options.has("physicalPartitions")) {
                        val array =
                            options.optJSONArray("physicalPartitions")
                                ?: throw IllegalArgumentException("physicalPartitions must be an array")
                        val list = mutableListOf<String>()
                        for (i in 0 until array.length()) {
                            array.optString(i).trim().takeIf { it.isNotEmpty() }?.let { list += it }
                        }
                        list
                    } else {
                        null
                    }
                val paths = mutableListOf(source, output)
                destDir?.let { paths += it }
                if (paths.any { !isAppSandboxPath(it) } && !requirePermission(PluginPermission.STORAGE, callbackId)) {
                    return@launch
                }
                val result =
                    PayloadArchive.payloadToSuper(
                        file = source,
                        options =
                            PayloadToSuperOptions(
                                outputPath = output,
                                superSize = options.getLong("superSize"),
                                slot = options.optString("slot", "a"),
                                groupMaxA = options.getLong("groupMaxA"),
                                groupMaxB = options.getLong("groupMaxB"),
                                metadataMaxSize = options.optInt("metadataMaxSize", 65536),
                                metadataSlotCount = options.optInt("metadataSlotCount", 3),
                                logicalBlockSize = options.optInt("logicalBlockSize", 4096),
                                headerVersion = options.optString("headerVersion", "10.2"),
                                virtualAb = options.optBoolean("virtualAb", true),
                                sparse = options.optBoolean("sparse", true),
                                verify = options.optBoolean("verify", true),
                                overwrite = options.optBoolean("overwrite", true),
                                destDir = destDir,
                                logicalPartitions = logical,
                                physicalPartitions = physical,
                                threads = options.optInt("threads", 0),
                            ),
                        reporter = reporter,
                        tempDir = archiveTempDir(),
                    )
                resolve(
                    callbackId,
                    buildJsonObject {
                        put("taskId", taskId)
                        put("path", result.path)
                        put("size", result.size)
                        put("rawSize", result.rawSize)
                        put("sparse", result.sparse)
                        put("chunks", result.chunks)
                        put("totalBlocks", result.totalBlocks)
                        put("sha256", result.sha256)
                        put("threads", result.threads)
                        put(
                            "physical",
                            buildJsonArray {
                                result.physical.forEach { partition ->
                                    add(
                                        buildJsonObject {
                                            put("name", partition.name)
                                            put("path", partition.path)
                                            put("size", partition.size)
                                            put("sha256", partition.sha256)
                                        },
                                    )
                                }
                            },
                        )
                        put(
                            "partitions",
                            buildJsonArray {
                                result.partitions.forEach { partition ->
                                    add(
                                        buildJsonObject {
                                            put("name", partition.name)
                                            put("superName", partition.superName)
                                            put("slot", partition.slot)
                                            put("startSector", partition.startSector)
                                            put("sectors", partition.sectors)
                                            put("bytes", partition.bytes)
                                            put("sha256", partition.sha256)
                                        },
                                    )
                                }
                            },
                        )
                        put("skipped", buildJsonArray { result.skipped.forEach { add(it) } })
                        put("warnings", buildJsonArray { result.warnings.forEach { add(it) } })
                    },
                )
            } catch (e: Exception) {
                rejectArchiveError(callbackId, e)
            } finally {
                archiveTasks.remove(taskId, reporter)
            }
        }
    }

    @JavascriptInterface
    fun archiveCancel(taskId: String, callbackId: String) {
        scope.launch(Dispatchers.IO) {
            try {
                if (!requirePermission(PluginPermission.ARCHIVE, callbackId)) return@launch
                val trimmed = taskId.trim()
                var cancelled = false
                if (trimmed.isEmpty()) {
                    archiveTasks.values.forEach { reporter ->
                        reporter.cancel()
                        cancelled = true
                    }
                } else {
                    archiveTasks[trimmed]?.let { reporter ->
                        reporter.cancel()
                        cancelled = true
                    }
                }
                resolve(callbackId, buildJsonObject { put("cancelled", cancelled) })
            } catch (e: Exception) {
                rejectArchiveError(callbackId, e)
            }
        }
    }

    @JavascriptInterface
    fun archiveZipPack(sourceDir: String, destPath: String, optionsJson: String, callbackId: String) {
        val options =
            try {
                JSONObject(optionsJson.ifBlank { "{}" })
            } catch (e: JSONException) {
                reject(callbackId, "INVALID_ARGUMENT", "Invalid options JSON: ${e.message ?: "parse error"}")
                return
            }
        val taskId = options.optString("taskId").trim().ifBlank { newArchiveTaskId() }
        val reporter = registerArchiveTask(taskId, callbackId)
        if (reporter == null) {
            reject(callbackId, "INVALID_ARGUMENT", "Archive task already running: $taskId")
            return
        }
        scope.launch(Dispatchers.IO) {
            try {
                if (!requirePermission(PluginPermission.ARCHIVE, callbackId)) return@launch
                val source = PluginStorage.resolve(context, sourceDir)
                if (!source.isDirectory) {
                    throw FileNotFoundException("Source directory does not exist: ${source.absolutePath}")
                }
                val dest = PluginStorage.resolve(context, destPath)
                if ((!isAppSandboxPath(source) || !isAppSandboxPath(dest)) &&
                    !requirePermission(PluginPermission.STORAGE, callbackId)
                ) {
                    return@launch
                }
                val entries = mutableListOf<String>()
                options.optJSONArray("entries")?.let { array ->
                    for (i in 0 until array.length()) {
                        array.optString(i).trim().takeIf { it.isNotEmpty() }?.let { entries += it }
                    }
                }
                val result =
                    ZipPacker.pack(
                        ZipPackOptions(
                            sourceDir = source,
                            destFile = dest,
                            entries = entries,
                            compression = options.optString("compression", "deflate"),
                            level = options.optInt("level", 1),
                            overwrite = options.optBoolean("overwrite", true),
                            threads = options.optInt("threads", 0),
                        ),
                        reporter,
                    )
                resolve(
                    callbackId,
                    buildJsonObject {
                        put("taskId", taskId)
                        put("path", result.path)
                        put("size", result.size)
                        put("entries", result.entries)
                        put("bytes", result.bytes)
                        put("threads", result.threads)
                        put("compression", result.compression)
                        put("level", result.level)
                        put("storedEntries", result.storedEntries)
                        put("deflatedEntries", result.deflatedEntries)
                        put("warnings", buildJsonArray { result.warnings.forEach { add(it) } })
                    },
                )
            } catch (e: Exception) {
                rejectArchiveError(callbackId, e)
            } finally {
                archiveTasks.remove(taskId, reporter)
            }
        }
    }

    // -----------------------------------------------------------------
    // Streaming download
    // -----------------------------------------------------------------

    @JavascriptInterface
    fun httpDownload(requestJson: String, callbackId: String) {
        scope.launch(Dispatchers.IO) {
            try {
                if (!requirePermission(PluginPermission.NETWORK, callbackId)) return@launch
                val req = JSONObject(requestJson)
                val urlString = req.getString("url").trim()
                val parsedUrl =
                    runCatching { URL(urlString) }.getOrElse {
                        reject(callbackId, "Malformed URL: $urlString")
                        return@launch
                    }
                val protocol = parsedUrl.protocol.lowercase()
                if (protocol != "http" && protocol != "https") {
                    reject(callbackId, "Unsupported URL scheme '$protocol'. Only http and https are allowed.")
                    return@launch
                }
                val rawHost = parsedUrl.host.lowercase()
                if (rawHost.isBlank()) {
                    reject(callbackId, "URL host cannot be empty")
                    return@launch
                }
                if (rawHost == "169.254.169.254" || rawHost == "metadata.google.internal" ||
                    rawHost.endsWith(".metadata.google.internal")
                ) {
                    reject(callbackId, "Access to cloud metadata endpoints is blocked")
                    return@launch
                }

                val dest = PluginStorage.resolve(context, req.getString("destPath"))
                if (!isAppSandboxPath(dest) && !requirePermission(PluginPermission.STORAGE, callbackId)) return@launch
                if (dest.isDirectory) {
                    reject(callbackId, "Destination is a directory: ${dest.absolutePath}")
                    return@launch
                }
                if (dest.exists() && !req.optBoolean("overwrite", true)) {
                    reject(callbackId, "Destination already exists: ${dest.absolutePath}")
                    return@launch
                }

                val timeoutMs = req.optInt("timeoutMs", 30000).coerceIn(1000, 300000)
                val connection =
                    (parsedUrl.openConnection() as HttpURLConnection).apply {
                        requestMethod = req.optString("method", "GET").uppercase().trim()
                        connectTimeout = timeoutMs
                        readTimeout = timeoutMs
                        instanceFollowRedirects = true
                        req.optJSONObject("headers")?.let { headers ->
                            val keys = headers.keys()
                            while (keys.hasNext()) {
                                val key = keys.next()
                                setRequestProperty(key, headers.getString(key))
                            }
                        }
                    }

                val status = connection.responseCode
                if (status >= 400) {
                    val message = runCatching { connection.errorStream?.bufferedReader()?.use { it.readText() } }.getOrNull()
                    connection.disconnect()
                    reject(callbackId, "HTTP $status ${connection.responseMessage}: ${message?.take(500) ?: ""}")
                    return@launch
                }

                val total = connection.contentLengthLong
                dest.parentFile?.mkdirs()
                val temp = File(dest.parentFile, dest.name + ".part")
                val digest = MessageDigest.getInstance("SHA-256")
                var downloaded = 0L
                val encodedId = Json.encodeToString(String.serializer(), callbackId)
                var lastEmit = 0L

                try {
                    BufferedInputStream(connection.inputStream).use { input ->
                        BufferedOutputStream(FileOutputStream(temp)).use { output ->
                            val buffer = ByteArray(256 * 1024)
                            while (true) {
                                val read = input.read(buffer)
                                if (read < 0) break
                                output.write(buffer, 0, read)
                                digest.update(buffer, 0, read)
                                downloaded += read
                                val now = System.currentTimeMillis()
                                if (now - lastEmit >= 250) {
                                    lastEmit = now
                                    evaluateJs("window.__dioxamine_download_progress($encodedId, $downloaded, $total)")
                                }
                            }
                        }
                    }
                    if (!temp.renameTo(dest)) {
                        temp.copyTo(dest, overwrite = true)
                        temp.delete()
                    }
                } finally {
                    connection.disconnect()
                    runCatching { if (temp.exists() && !dest.exists()) temp.delete() }
                }

                val sha256 = digest.digest().joinToString("") { "%02x".format(it) }
                resolve(
                    callbackId,
                    buildJsonObject {
                        put("status", status)
                        put("path", dest.absolutePath)
                        put("bytes", downloaded)
                        put("total", total)
                        put("sha256", sha256)
                        put("contentType", connection.contentType ?: "")
                    },
                )
            } catch (e: Exception) {
                AppLogger.e("PluginBridge", "httpDownload failed for $pluginId", e)
                reject(callbackId, e.message ?: e.toString())
            }
        }
    }

    // -----------------------------------------------------------------
    // Parameterized Fastboot exec
    // -----------------------------------------------------------------

    private fun parseArgvJson(argvJson: String): List<String> {
        val trimmed = argvJson.trim()
        if (trimmed.isEmpty()) return emptyList()
        if (trimmed.startsWith("[")) {
            val array = org.json.JSONArray(trimmed)
            return (0 until array.length()).map { array.optString(it) }
        }
        // JSON string input (either JSON-encoded or already plain text).
        val text =
            runCatching { org.json.JSONTokener(trimmed).nextValue() as? String }.getOrNull()
                ?: trimmed
        return FastbootArgvParser.tokenize(text)
    }

    private fun describeStep(step: FastbootStep): String =
        when (step) {
            is FastbootStep.Flash ->
                buildString {
                    append(if (step.disableVerity || step.disableVerification) "[verity] " else "")
                    append("flash ${step.partition} ${step.file ?: "(staged)"}")
                }
            is FastbootStep.Erase -> "erase ${step.partition}"
            is FastbootStep.Reboot -> "reboot ${step.target}"
            is FastbootStep.SetActive -> "set_active ${step.slot}"
            is FastbootStep.GetVar -> "getvar ${step.name}"
            is FastbootStep.Oem -> "oem ${step.args}"
            is FastbootStep.Flashing -> "flashing ${step.arg}"
            is FastbootStep.Gsi -> "gsi ${step.args}"
            is FastbootStep.DeleteLogicalPartition -> "delete-logical-partition ${step.name}"
            is FastbootStep.CreateLogicalPartition -> "create-logical-partition ${step.name} ${step.size}"
            is FastbootStep.ResizeLogicalPartition -> "resize-logical-partition ${step.name} ${step.size}"
            is FastbootStep.UpdateSuper -> "update-super ${step.name}${if (step.wipe) ":wipe" else ""}"
            is FastbootStep.SnapshotUpdate -> "snapshot-update ${step.arg}"
            is FastbootStep.Fetch -> "fetch ${step.partition}${step.file?.let { " $it" } ?: ""}"
            is FastbootStep.Stage -> "stage ${step.file}"
            is FastbootStep.Boot ->
                "boot ${step.file ?: "(staged)"}${step.ramdisk?.let { " $it" } ?: ""}"
            is FastbootStep.FlashRaw ->
                "flash:raw ${step.partition} ${step.kernel}${step.ramdisk?.let { " $it" } ?: ""}"
            is FastbootStep.FlashAll -> "flashall ${step.directory ?: "(ANDROID_PRODUCT_OUT)"}"
            is FastbootStep.Update -> "update ${step.file ?: "update.zip"}"
            is FastbootStep.Format ->
                "format:${step.fsType ?: ""}${step.sizeOverride?.let { ":$it" } ?: ""} ${step.partition}"
            FastbootStep.Continue -> "continue"
            FastbootStep.Shutdown -> "shutdown"
        }

    private suspend fun resolveExecDevice(
        plan: FastbootPlan,
        requireConnected: Boolean,
    ): String? {
        val serial = plan.serial ?: return null
        val devices = deviceControls.listFastbootDevices()
        val match =
            devices.firstOrNull { it.id == serial || it.deviceName == serial || it.label == serial }
                ?: throw FastbootExecException(
                    FastbootExecCodes.NO_DEVICE,
                    "No fastboot device matched -s '$serial'",
                )
        if (deviceControls.getActiveFastbootDeviceId() != match.id) {
            deviceControls.selectFastbootDevice(match.id)
            if (requireConnected) {
                val deadline = System.currentTimeMillis() + 20_000
                while (System.currentTimeMillis() < deadline) {
                    val current = deviceControls.getActiveFastbootDeviceId()
                    if (current == match.id) {
                        val active = deviceControls.listFastbootDevices().firstOrNull { it.id == current }
                        if (active?.connected == true) break
                    }
                    delay(200)
                }
                if (deviceControls.getActiveFastbootDeviceId() != match.id) {
                    throw FastbootExecException(
                        FastbootExecCodes.NO_DEVICE,
                        "Failed to switch to fastboot device '${match.id}'",
                    )
                }
            }
        }
        return match.id
    }

    /** Offline expansion used by dry-run; `other` needs a connected device. */
    private fun expandSteps(plan: FastbootPlan): List<FastbootStep> =
        plan.steps.flatMap { FastbootSlotResolver.expandStepFallback(it, plan.slot) }

    /** Device-aware expansion: queries has-slot / current-slot like AOSP fastboot. */
    private suspend fun expandSteps(
        plan: FastbootPlan,
        client: FastbootClient,
    ): List<FastbootStep> {
        val cache = FastbootSlotResolver.SlotCache()
        return plan.steps.flatMap { FastbootSlotResolver.expandStep(client, it, plan.slot, cache) }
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

    private suspend fun applyVerityPatch(
        step: FastbootStep.Flash,
        client: FastbootClient,
        file: File,
        opId: String,
        chunkSize: Long?,
        stdout: StringBuilder,
        stderr: StringBuilder,
    ) {
        val partition = step.partition
        var patchPlan: VbmetaPatcher.PatchPlan.Apply? = null
        if (step.disableVerity || step.disableVerification) {
            val appliesToPartition =
                when {
                    VbmetaPatcher.isVbmetaPartition(partition) -> true
                    VbmetaPatcher.isBootPartition(partition) -> !hasVbmetaPartition(client)
                    else -> false
                }
            if (!appliesToPartition) {
                stderr.appendLine(
                    "WARNING: --disable-verity/--disable-verification only apply to vbmeta partitions; flashing $partition unchanged",
                )
            } else {
                val plan =
                    try {
                        VbmetaPatcher.planPatch(
                            source = file,
                            disableVerity = step.disableVerity,
                            disableVerification = step.disableVerification,
                        )
                    } catch (e: Exception) {
                        throw FastbootExecException(
                            FastbootExecCodes.IO_ERROR,
                            "Failed to patch vbmeta flags: ${e.message}",
                        )
                    }
                when (plan) {
                    is VbmetaPatcher.PatchPlan.Apply -> {
                        patchPlan = plan
                        val target = if (plan.embedded) "embedded vbmeta" else "vbmeta"
                        stdout.appendLine(
                            "WARNING: patched $target flags on $partition (verity=${!step.disableVerity}, verification=${!step.disableVerification})",
                        )
                    }
                    is VbmetaPatcher.PatchPlan.Unchanged ->
                        stderr.appendLine(
                            "WARNING: --disable-verity/--disable-verification requested but ${plan.reason}; flashing original image",
                        )
                }
            }
        }

        val infoList = mutableListOf<String>()
        var lastInfo = ""
        val onInfo: (String) -> Unit = { info ->
            infoList.add(info)
            lastInfo = info
            val encodedInfo = Json.encodeToString(String.serializer(), info)
            val encodedOpId = Json.encodeToString(String.serializer(), opId)
            evaluateJs("window.__dioxamine_on_fastboot_info($encodedOpId, $encodedInfo)")
        }
        val onProgress: (Progress) -> Unit = { progress ->
            emitFastbootProgress(opId, progress.current, progress.total, lastInfo)
        }
        val activePatch = patchPlan
        FastbootTargetChecks.validateFlash(
            client = client,
            partition = partition,
            imageSize = FastbootTargetChecks.expandedSize(file),
            force = step.force,
            onInfo = onInfo,
        )
        try {
            if (activePatch != null) {
                java.io.RandomAccessFile(file, "r").use { raf ->
                    val source = FileChannelSource(raf.channel, raf.length())
                    client.flash(
                        partition = partition,
                        source = VbmetaPatchedSource(source, activePatch.patches),
                        onInfo = onInfo,
                        onProgress = onProgress,
                        maxChunkSize = chunkSize,
                    )
                }
            } else {
                client.flash(
                    partition = partition,
                    file = file,
                    onInfo = onInfo,
                    onProgress = onProgress,
                    maxChunkSize = chunkSize,
                )
            }
            stdout.appendLine("OKAY flash $partition (${file.length()} bytes)")
        } finally {
            // Emit accumulated fastboot INFO even when the flash fails, so the
            // plugin log keeps transport diagnostics for post-mortem analysis.
            infoList.forEach { emitFastbootOutput(opId, "INFO $it\n") }
        }
    }

    /** Builds a boot image from a kernel (or returns the kernel when it is already a boot image). */
    private suspend fun buildBootImageBytes(
        kernelPath: String,
        ramdiskPath: String?,
        secondPath: String?,
        options: BootImageOptions,
    ): ByteArray {
        val kernelFile = resolveFlashFile(kernelPath)
        val kernel = kernelFile.readBytes()
        if (BootImagePacker.isBootImage(kernel)) {
            if (!ramdiskPath.isNullOrBlank() || !options.ramdiskPath.isNullOrBlank()) {
                throw FastbootExecException(
                    FastbootExecCodes.BOOT_IMAGE_INVALID,
                    "cannot boot a boot.img *and* ramdisk",
                )
            }
            return if (options.cmdline.isNotEmpty()) {
                BootImagePacker.patchCmdline(kernel, options.cmdline)
            } else {
                kernel
            }
        }
        val effectiveRamdisk = ramdiskPath ?: options.ramdiskPath
        val ramdisk = effectiveRamdisk?.let { resolveFlashFile(it).readBytes() } ?: ByteArray(0)
        val second = secondPath?.let { resolveFlashFile(it).readBytes() } ?: ByteArray(0)
        val dtb = options.dtbPath?.let { resolveFlashFile(it).readBytes() } ?: ByteArray(0)
        if (dtb.isNotEmpty() && options.headerVersion != 2) {
            throw FastbootExecException(
                FastbootExecCodes.BOOT_IMAGE_INVALID,
                "Argument dtb not supported for boot image header version ${options.headerVersion}",
            )
        }
        return BootImagePacker.build(options, kernel, ramdisk, second, dtb)
    }

    private fun writeTempImage(
        bytes: ByteArray,
        prefix: String,
    ): File {
        val file = File(context.cacheDir, "plugin-fb-$prefix-${UUID.randomUUID()}.img")
        file.writeBytes(bytes)
        rememberTempFile(file)
        return file
    }

    private fun deleteTempImage(file: File) {
        runCatching { file.delete() }
        synchronized(tempFilesCreated) { tempFilesCreated.remove(file) }
    }

    private suspend fun executeFlashRaw(
        step: FastbootStep.FlashRaw,
        client: FastbootClient,
        opId: String,
        stdout: StringBuilder,
        stderr: StringBuilder,
        chunkSize: Long?,
    ): String {
        val bytes = buildBootImageBytes(step.kernel, step.ramdisk, step.second, step.options)
        if (step.disableVerity || step.disableVerification) {
            stderr.appendLine(
                "WARNING: --disable-verity/--disable-verification are ignored by flash:raw (AOSP flashes the image unchanged)",
            )
        }
        val temp = writeTempImage(bytes, "flashraw")
        try {
            applyVerityPatch(
                FastbootStep.Flash(
                    partition = step.partition,
                    file = temp.absolutePath,
                    force = step.force,
                ),
                client,
                temp,
                opId,
                chunkSize,
                stdout,
                stderr,
            )
        } finally {
            deleteTempImage(temp)
        }
        return ""
    }

    private suspend fun executeBoot(
        step: FastbootStep.Boot,
        client: FastbootClient,
        opId: String,
    ): Pair<String, Long> {
        val path = step.file
        if (path == null) {
            if (step.options != BootImageOptions()) {
                throw FastbootExecException(
                    FastbootExecCodes.INVALID_ARGUMENT,
                    "Boot image options require a kernel file (boot KERNEL [RAMDISK [SECOND]])",
                )
            }
            client.boot(onInfo = { emitFastbootOutput(opId, "INFO $it\n") })
            return "OKAY boot (staged image)" to 0L
        }
        val kernelFile = resolveFlashFile(path)
        val kernel = kernelFile.readBytes()
        var lastInfo = ""
        val info: (String) -> Unit = {
            lastInfo = it
            emitFastbootOutput(opId, "INFO $it\n")
        }
        if (BootImagePacker.isBootImage(kernel)) {
            if (!step.ramdisk.isNullOrBlank() || !step.options.ramdiskPath.isNullOrBlank()) {
                throw FastbootExecException(
                    FastbootExecCodes.BOOT_IMAGE_INVALID,
                    "cannot boot a boot.img *and* ramdisk",
                )
            }
            if (step.options.cmdline.isEmpty()) {
                client.boot(
                    file = kernelFile,
                    onInfo = info,
                    onProgress = { progress ->
                        emitFastbootProgress(opId, progress.current, progress.total, lastInfo)
                    },
                )
                return "OKAY boot ${kernelFile.absolutePath}" to kernelFile.length()
            }
            val patched = BootImagePacker.patchCmdline(kernel, step.options.cmdline)
            val temp = writeTempImage(patched, "boot")
            try {
                client.boot(
                    file = temp,
                    onInfo = info,
                    onProgress = { progress ->
                        emitFastbootProgress(opId, progress.current, progress.total, lastInfo)
                    },
                )
            } finally {
                deleteTempImage(temp)
            }
            return "OKAY boot ${kernelFile.absolutePath} (cmdline patched)" to patched.size.toLong()
        }
        val bytes = buildBootImageBytes(path, step.ramdisk, step.second, step.options)
        val temp = writeTempImage(bytes, "boot")
        try {
            client.boot(
                file = temp,
                onInfo = info,
                onProgress = { progress ->
                    emitFastbootProgress(opId, progress.current, progress.total, lastInfo)
                },
            )
        } finally {
            deleteTempImage(temp)
        }
        return "OKAY boot ${kernelFile.absolutePath} (repacked ${bytes.size} bytes)" to bytes.size.toLong()
    }

    private suspend fun isUserspaceFastboot(client: FastbootClient): Boolean =
        try {
            client.getIsUserspace() == true
        } catch (_: FastbootException) {
            false
        }

    /**
     * AOSP `reboot_to_userspace_fastboot()`: reboot to fastbootd and wait for
     * the device to come back. The Android UI reconnects when USB re-enumerates,
     * so poll for a different, live client.
     */
    private suspend fun ensureUserspaceFastboot(
        client: FastbootClient,
        opId: String,
    ): FastbootClient {
        if (isUserspaceFastboot(client)) return client
        emitFastbootOutput(opId, "INFO Rebooting to userspace fastboot (fastbootd)...\n")
        val old = client
        runCatching { old.reboot(FastbootClient.RebootTarget.FASTBOOT) }
        val deadline = System.currentTimeMillis() + 120_000
        while (System.currentTimeMillis() < deadline) {
            delay(500)
            val current = getActiveFastbootClient()
            if (current != null && current !== old && !current.isClosed && isUserspaceFastboot(current)) {
                emitFastbootOutput(opId, "INFO Device is now in userspace fastboot\n")
                return current
            }
        }
        throw FastbootExecException(
            FastbootExecCodes.FASTBOOTD_REQUIRED,
            "Failed to reboot into userspace fastboot (fastbootd). Run 'fastboot reboot fastboot' manually and retry.",
        )
    }

    private suspend fun executeUpdatePackage(
        step: FastbootStep,
        client: FastbootClient,
        opId: String,
        stdout: StringBuilder,
        stderr: StringBuilder,
        chunkSize: Long?,
    ): String {
        val options =
            when (step) {
                is FastbootStep.Update -> step.options
                is FastbootStep.FlashAll -> step.options
                else -> throw FastbootExecException(FastbootExecCodes.INVALID_ARGUMENT, "Not an update package step")
            }
        val tempDir = File(context.cacheDir, "plugin-fb-update-${UUID.randomUUID()}")
        tempDir.mkdirs()
        var source: UpdateImageSource? = null
        try {
            source =
                when (step) {
                    is FastbootStep.Update -> {
                        val raw =
                            step.file
                                ?: throw FastbootExecException(
                                    FastbootExecCodes.INVALID_ARGUMENT,
                                    "update requires an explicit zip path on Android (there is no working directory for update.zip)",
                                )
                        val zip =
                            runCatching { PluginStorage.resolve(context, raw) }.getOrElse {
                                throw FastbootExecException(
                                    FastbootExecCodes.FILE_NOT_FOUND,
                                    it.message ?: "Invalid update zip path: $raw",
                                )
                            }
                        if (!storageAllowed(raw)) {
                            throw FastbootExecException(FastbootExecCodes.PERMISSION_DENIED, "Permission denied: storage")
                        }
                        if (!zip.isFile || zip.length() <= 0L) {
                            throw FastbootExecException(
                                FastbootExecCodes.FILE_NOT_FOUND,
                                "Cannot use an empty or missing update zip: ${zip.absolutePath}",
                            )
                        }
                        try {
                            ZipUpdateSource(ZipFile(zip))
                        } catch (e: IOException) {
                            throw FastbootExecException(
                                FastbootExecCodes.ZIP_INVALID,
                                "Failed to open update zip '${zip.absolutePath}': ${e.message}",
                            )
                        }
                    }
                    is FastbootStep.FlashAll -> {
                        val raw =
                            step.directory
                                ?: throw FastbootExecException(
                                    FastbootExecCodes.INVALID_ARGUMENT,
                                    "flashall requires a directory of images; ANDROID_PRODUCT_OUT is not available on Android",
                                )
                        val dir =
                            runCatching { PluginStorage.resolve(context, raw) }.getOrElse {
                                throw FastbootExecException(
                                    FastbootExecCodes.FILE_NOT_FOUND,
                                    it.message ?: "Invalid flashall directory: $raw",
                                )
                            }
                        if (!storageAllowed(raw)) {
                            throw FastbootExecException(FastbootExecCodes.PERMISSION_DENIED, "Permission denied: storage")
                        }
                        if (!dir.isDirectory) {
                            throw FastbootExecException(
                                FastbootExecCodes.INVALID_ARGUMENT,
                                "flashall source is not a directory: ${dir.absolutePath}",
                            )
                        }
                        DirectoryUpdateSource(dir)
                    }
                    else -> throw FastbootExecException(FastbootExecCodes.INVALID_ARGUMENT, "Not an update package step")
                }

            var currentClient = client
            val device =
                object : UpdateDevice {
                    override suspend fun getVar(name: String): String? =
                        try {
                            currentClient.getVar(name)
                        } catch (_: FastbootException.DeviceFail) {
                            null
                        }
                }
            val onInfo: (String) -> Unit = { message ->
                stdout.appendLine(message)
                emitFastbootOutput(opId, "$message\n")
            }
            val src = source ?: throw FastbootExecException(FastbootExecCodes.ZIP_INVALID, "No update source")
            val plan = FastbootUpdatePlanner.plan(src, options, device, onInfo)
            plan.warnings.forEach { warning ->
                stderr.appendLine("WARNING: $warning")
                emitFastbootOutput(opId, "WARNING: $warning\n")
            }
            if (plan.setActiveSlot != null) {
                currentClient.setActive(plan.setActiveSlot, onInfo = { emitFastbootOutput(opId, "INFO $it\n") })
                stdout.appendLine("OKAY set_active ${plan.setActiveSlot}")
            }
            var slotCache = FastbootSlotResolver.SlotCache()
            var userspace = isUserspaceFastboot(currentClient)
            for (task in plan.tasks) {
                when (task) {
                    UpdateTask.CancelSnapshot -> {
                        currentClient.snapshotUpdate(
                            FastbootClient.SnapshotCommand.Cancel,
                            onInfo = { emitFastbootOutput(opId, "INFO $it\n") },
                        )
                        stdout.appendLine("OKAY snapshot-update cancel")
                    }
                    is UpdateTask.UpdateSuper -> {
                        val file =
                            src.materialize(task.imageName, tempDir)
                                ?: throw FastbootExecException(
                                    FastbootExecCodes.ZIP_INVALID,
                                    "could not extract '${task.imageName}' from ${src.description}",
                                )
                        if (!userspace) {
                            currentClient = ensureUserspaceFastboot(currentClient, opId)
                            userspace = true
                            slotCache = FastbootSlotResolver.SlotCache()
                        }
                        currentClient.stage(file = file)
                        currentClient.updateSuper(
                            task.superName,
                            wipe = task.wipe,
                            onInfo = { emitFastbootOutput(opId, "INFO $it\n") },
                        )
                        stdout.appendLine("OKAY update-super ${task.superName}${if (task.wipe) ":wipe" else ""}")
                    }
                    is UpdateTask.Resize -> {
                        val targets =
                            FastbootSlotResolver.partitionsFor(currentClient, task.partition, task.slot, slotCache)
                        for (target in targets) {
                            val logical =
                                try {
                                    currentClient.getVar("is-logical:$target").trim().equals("yes", ignoreCase = true)
                                } catch (_: FastbootException.DeviceFail) {
                                    false
                                }
                            if (logical) {
                                currentClient.resizeLogicalPartition(target, 0)
                                stdout.appendLine("OKAY resize-logical-partition $target 0")
                            }
                        }
                    }
                    is UpdateTask.Flash -> {
                        val file =
                            src.materialize(task.imageName, tempDir)
                                ?: throw FastbootExecException(
                                    FastbootExecCodes.FILE_NOT_FOUND,
                                    "could not load '${task.imageName}' from ${src.description}",
                                )
                        val targets =
                            FastbootSlotResolver.partitionsFor(currentClient, task.partition, task.slot, slotCache)
                        for (target in targets) {
                            if (task.dynamic && !userspace && !options.force) {
                                throw FastbootExecException(
                                    FastbootExecCodes.FASTBOOTD_REQUIRED,
                                    "The partition '$target' is dynamic and should be flashed via fastbootd. " +
                                        "Run 'fastboot reboot fastboot' and retry, or use --force.",
                                )
                            }
                            applyVerityPatch(
                                FastbootStep.Flash(
                                    partition = target,
                                    file = file.absolutePath,
                                    disableVerity = options.disableVerity,
                                    disableVerification = options.disableVerification,
                                    force = options.force,
                                ),
                                currentClient,
                                file,
                                opId,
                                chunkSize,
                                stdout,
                                stderr,
                            )
                        }
                    }
                }
            }
            return "OKAY ${if (step is FastbootStep.Update) "update" else "flashall"} (${plan.tasks.size} tasks)"
        } finally {
            runCatching { source?.close() }
            runCatching { tempDir.deleteRecursively() }
        }
    }

    private suspend fun getFlashBlockSize(
        client: FastbootClient,
        name: String,
    ): Int {
        val raw =
            try {
                client.getVar(name).trim()
            } catch (_: FastbootException.DeviceFail) {
                return 0
            }
        if (raw.isEmpty()) return 0
        val value = raw.removePrefix("0x").removePrefix("0X").toLongOrNull(16) ?: return 0
        if (value <= 0 || value > Int.MAX_VALUE || (value and (value - 1)) != 0L) return 0
        return value.toInt()
    }

    /**
     * Generates an ext4/f2fs image with the host generators AOSP fastboot uses
     * (`mke2fs` / `make_f2fs`). The binaries are not bundled with the app; when
     * they are missing we fail with FORMAT_UNSUPPORTED rather than pretending
     * the partition was formatted.
     */
    private fun generateFilesystemImage(
        fsType: String,
        size: Long,
        eraseBlockSize: Int,
        logicalBlockSize: Int,
        output: File,
        onInfo: (String) -> Unit,
    ) {
        val executable =
            System.getenv("PATH")
                .orEmpty()
                .split(File.pathSeparator)
                .map { File(it, if (fsType == "ext4") "mke2fs" else "make_f2fs") }
                .firstOrNull { it.isFile && it.canExecute() }
                ?: throw FastbootExecException(
                    FastbootExecCodes.FORMAT_UNSUPPORTED,
                    "Formatting is not supported for file system type '$fsType': no ${
                        if (fsType == "ext4") "mke2fs" else "make_f2fs"
                    } generator is bundled. Use 'fastboot erase' instead.",
                )
        val command = mutableListOf<String>()
        command += executable.absolutePath
        if (fsType == "ext4") {
            val blockSize = 4096
            var extAttr = "android_sparse"
            if (eraseBlockSize != 0 && logicalBlockSize != 0) {
                var raidStride = logicalBlockSize / blockSize
                if (logicalBlockSize < 8192) raidStride = 8192 / blockSize
                var raidStripeWidth = eraseBlockSize / blockSize
                if (raidStripeWidth < raidStride) raidStripeWidth = raidStride
                extAttr += ",stride=$raidStride,stripe-width=$raidStripeWidth"
            }
            command += listOf("-t", "ext4", "-b", blockSize.toString(), "-E", extAttr, "-O", "uninit_bg")
            command += output.absolutePath
            command += (size / blockSize).toString()
        } else {
            command += listOf("-S", size.toString(), "-g", "android", output.absolutePath)
        }
        onInfo("Generating $fsType filesystem image (${size} bytes) with ${executable.absolutePath}")
        val builder = ProcessBuilder(command).redirectErrorStream(true)
        val config = File(executable.parentFile, "mke2fs.conf")
        if (fsType == "ext4" && config.isFile) {
            builder.environment()["MKE2FS_CONFIG"] = config.absolutePath
        }
        val process =
            try {
                builder.start()
            } catch (e: IOException) {
                throw FastbootExecException(
                    FastbootExecCodes.FORMAT_UNSUPPORTED,
                    "Failed to start ${executable.absolutePath}: ${e.message}",
                )
            }
        val outputText = process.inputStream.bufferedReader().use { it.readText() }
        val code = process.waitFor()
        if (code != 0) {
            throw FastbootExecException(
                FastbootExecCodes.FORMAT_UNSUPPORTED,
                "Cannot generate $fsType image: ${outputText.trim().ifEmpty { "exit code $code" }}",
            )
        }
        if (!output.isFile || output.length() <= 0) {
            throw FastbootExecException(
                FastbootExecCodes.FORMAT_UNSUPPORTED,
                "Cannot generate $fsType image: generator produced no output",
            )
        }
    }

    private suspend fun executeFormat(
        step: FastbootStep.Format,
        client: FastbootClient,
        opId: String,
        stdout: StringBuilder,
        stderr: StringBuilder,
        chunkSize: Long?,
    ): String {
        val partition = step.partition
        val partitionType =
            try {
                client.getVar("partition-type:$partition").trim().takeIf { it.isNotEmpty() }
            } catch (_: FastbootException.DeviceFail) {
                null
            } ?: throw FastbootExecException(
                FastbootExecCodes.FORMAT_UNSUPPORTED,
                "Can't determine partition type for '$partition'.",
            )
        var type = partitionType
        if (!step.fsType.isNullOrEmpty()) {
            if (!partitionType.equals(step.fsType, ignoreCase = true)) {
                stderr.appendLine(
                    "Warning: $partition type is $partitionType, but ${step.fsType} was requested for formatting.",
                )
            }
            type = step.fsType
        }
        if (!type.equals("ext4", ignoreCase = true) && !type.equals("f2fs", ignoreCase = true)) {
            throw FastbootExecException(
                FastbootExecCodes.FORMAT_UNSUPPORTED,
                "Formatting is not supported for file system with type '$type'.",
            )
        }
        val partitionSize =
            try {
                client.getVar("partition-size:$partition").trim().takeIf { it.isNotEmpty() }
            } catch (_: FastbootException.DeviceFail) {
                null
            } ?: throw FastbootExecException(
                FastbootExecCodes.FORMAT_UNSUPPORTED,
                "Unable to get partition size for '$partition'.",
            )
        var sizeText = partitionSize
        if (!step.sizeOverride.isNullOrEmpty()) {
            if (partitionSize != step.sizeOverride) {
                stderr.appendLine(
                    "Warning: $partition size is $partitionSize, but ${step.sizeOverride} was requested for formatting.",
                )
            }
            sizeText = step.sizeOverride
        }
        val size =
            sizeText.removePrefix("0x").removePrefix("0X").toLongOrNull(16)
                ?: throw FastbootExecException(
                    FastbootExecCodes.FORMAT_UNSUPPORTED,
                    "Couldn't parse partition size '$sizeText'.",
                )
        val eraseBlockSize = getFlashBlockSize(client, "erase-block-size")
        val logicalBlockSize = getFlashBlockSize(client, "logical-block-size")
        val temp = File(context.cacheDir, "plugin-fb-format-${UUID.randomUUID()}.img")
        try {
            generateFilesystemImage(type.lowercase(), size, eraseBlockSize, logicalBlockSize, temp) { info ->
                stderr.appendLine("INFO: $info")
                emitFastbootOutput(opId, "INFO $info\n")
            }
            rememberTempFile(temp)
            applyVerityPatch(
                FastbootStep.Flash(
                    partition = partition,
                    file = temp.absolutePath,
                ),
                client,
                temp,
                opId,
                chunkSize,
                stdout,
                stderr,
            )
        } finally {
            deleteTempImage(temp)
        }
        return ""
    }

    private suspend fun executeStep(
        step: FastbootStep,
        opId: String,
        stdout: StringBuilder,
        stderr: StringBuilder,
        options: JSONObject,
        planChunkSize: Long? = null,
    ): String {
        val client =
            getActiveFastbootClient()
                ?: throw FastbootExecException(FastbootExecCodes.NO_DEVICE, "No active fastboot device")
        val chunkSize = planChunkSize ?: options.optLong("chunkSize", 0L).takeIf { it > 0L }

        return when (step) {
            is FastbootStep.Flash -> {
                val path = step.file
                if (path == null) {
                    // AOSP: `flash PARTITION` with no filename flashes the image that
                    // was already downloaded to the device (for example by `stage`).
                    if (step.disableVerity || step.disableVerification) {
                        stderr.appendLine(
                            "WARNING: --disable-verity/--disable-verification ignored when flashing a staged image",
                        )
                    }
                    client.flashStaged(step.partition, onInfo = { emitFastbootOutput(opId, "INFO $it\n") })
                    "OKAY flash ${step.partition} (staged)"
                } else {
                    val file = resolveFlashFile(path)
                    applyVerityPatch(step, client, file, opId, chunkSize, stdout, stderr)
                    ""
                }
            }
            is FastbootStep.Erase -> {
                client.erase(step.partition, onInfo = { emitFastbootOutput(opId, "INFO $it\n") })
                "OKAY erase ${step.partition}"
            }
            is FastbootStep.Reboot -> {
                val target = step.target.lowercase()
                val rebootTarget =
                    when (target) {
                        "", "system" -> FastbootClient.RebootTarget.SYSTEM
                        "bootloader" -> FastbootClient.RebootTarget.BOOTLOADER
                        "recovery" -> FastbootClient.RebootTarget.RECOVERY
                        "fastboot" -> FastbootClient.RebootTarget.FASTBOOT
                        else -> null
                    }
                if (rebootTarget != null) {
                    client.reboot(rebootTarget, onInfo = { emitFastbootOutput(opId, "INFO $it\n") })
                } else {
                    client.reboot(target, onInfo = { emitFastbootOutput(opId, "INFO $it\n") })
                }
                "OKAY reboot $target"
            }
            is FastbootStep.SetActive -> {
                val targetSlot =
                    if (step.slot == "other") {
                        FastbootSlotResolver.resolveOther(client)
                    } else {
                        step.slot
                    }
                client.setActive(targetSlot, onInfo = { emitFastbootOutput(opId, "INFO $it\n") })
                "OKAY set_active $targetSlot"
            }
            is FastbootStep.GetVar -> {
                val value = if (step.name.equals("all", ignoreCase = true)) {
                    client.getAllVars().entries.joinToString("\n") { "${it.key}: ${it.value}" }
                } else {
                    client.getVar(step.name)
                }
                value
            }
            is FastbootStep.Oem -> {
                client.oemCommand(step.args, onInfo = { emitFastbootOutput(opId, "INFO $it\n") })
                "OKAY oem ${step.args}"
            }
            is FastbootStep.Flashing -> {
                if (step.arg == "get_unlock_ability") {
                    val allowed = client.flashingGetUnlockAbility()
                    "unlock_ability: ${if (allowed) "1" else "0"}"
                } else {
                    val mode =
                        when (step.arg) {
                            "lock" -> FastbootClient.LockMode.LOCK
                            "unlock" -> FastbootClient.LockMode.UNLOCK
                            "lock_critical" -> FastbootClient.LockMode.LOCK_CRITICAL
                            "unlock_critical" -> FastbootClient.LockMode.UNLOCK_CRITICAL
                            else -> throw FastbootExecException(
                                FastbootExecCodes.UNSUPPORTED_ARG,
                                "Unsupported 'flashing' argument '${step.arg}'",
                            )
                        }
                    client.setLockMode(mode)
                    "OKAY flashing ${step.arg}"
                }
            }
            is FastbootStep.Gsi -> {
                client.gsiCommand(step.args, onInfo = { emitFastbootOutput(opId, "INFO $it\n") })
                "OKAY gsi ${step.args}"
            }
            is FastbootStep.DeleteLogicalPartition -> {
                client.deleteLogicalPartition(step.name)
                "OKAY delete-logical-partition ${step.name}"
            }
            is FastbootStep.CreateLogicalPartition -> {
                client.createLogicalPartition(step.name, step.size)
                "OKAY create-logical-partition ${step.name} ${step.size}"
            }
            is FastbootStep.ResizeLogicalPartition -> {
                client.resizeLogicalPartition(step.name, step.size)
                "OKAY resize-logical-partition ${step.name} ${step.size}"
            }
            is FastbootStep.UpdateSuper -> {
                client.updateSuper(step.name, wipe = step.wipe, onInfo = { emitFastbootOutput(opId, "INFO $it\n") })
                "OKAY update-super ${step.name}${if (step.wipe) ":wipe" else ""}"
            }
            is FastbootStep.SnapshotUpdate -> {
                val command =
                    when (step.arg) {
                        "cancel" -> FastbootClient.SnapshotCommand.Cancel
                        "merge" -> FastbootClient.SnapshotCommand.Merge
                        else -> throw FastbootExecException(
                            FastbootExecCodes.INVALID_ARGUMENT,
                            "Invalid snapshot-update argument '${step.arg}'",
                        )
                    }
                client.snapshotUpdate(command, onInfo = { emitFastbootOutput(opId, "INFO $it\n") })
                "OKAY snapshot-update ${step.arg}"
            }
            is FastbootStep.Fetch -> {
                val destPath =
                    step.file
                        ?: throw FastbootExecException(
                            FastbootExecCodes.INVALID_ARGUMENT,
                            "fastboot exec fetch requires a destination path: fetch <partition> <destPath>",
                        )
                val dest = PluginStorage.resolve(context, destPath)
                if (!storageAllowed(destPath)) {
                    throw FastbootExecException(FastbootExecCodes.PERMISSION_DENIED, "Permission denied: storage")
                }
                if (dest.isDirectory) {
                    throw FastbootExecException(
                        FastbootExecCodes.INVALID_ARGUMENT,
                        "Fetch destination is a directory: ${dest.absolutePath}",
                    )
                }
                dest.parentFile?.mkdirs()
                var written = 0L
                dest.outputStream().use { out ->
                    client.fetchPartition(
                        partition = step.partition,
                        sink = { data, length ->
                            out.write(data, 0, length)
                            written += length
                        },
                        onProgress = { progress ->
                            emitFastbootProgress(opId, progress.current, progress.total, "fetch ${step.partition}")
                        },
                    )
                }
                "OKAY fetch ${step.partition} -> ${dest.absolutePath} ($written bytes)"
            }
            is FastbootStep.Stage -> {
                val file = resolveFlashFile(step.file)
                var lastInfo = ""
                client.stage(
                    file = file,
                    onProgress = { progress ->
                        emitFastbootProgress(opId, progress.current, progress.total, lastInfo)
                    },
                )
                "OKAY stage ${file.absolutePath}"
            }
            is FastbootStep.Boot -> executeBoot(step, client, opId).first
            is FastbootStep.FlashRaw ->
                executeFlashRaw(step, client, opId, stdout, stderr, chunkSize)
            is FastbootStep.Update -> executeUpdatePackage(step, client, opId, stdout, stderr, chunkSize)
            is FastbootStep.FlashAll -> executeUpdatePackage(step, client, opId, stdout, stderr, chunkSize)
            is FastbootStep.Format -> executeFormat(step, client, opId, stdout, stderr, chunkSize)
            FastbootStep.Continue -> {
                client.continueBoot(onInfo = { emitFastbootOutput(opId, "INFO $it\n") })
                "OKAY continue"
            }
            FastbootStep.Shutdown -> {
                client.shutdown(onInfo = { emitFastbootOutput(opId, "INFO $it\n") })
                "OKAY shutdown"
            }
        }
    }

    @JavascriptInterface
    fun fastbootExec(
        argvJson: String,
        optionsJson: String,
        opId: String,
        callbackId: String,
    ) {
        scope.launch(Dispatchers.IO) {
            val options =
                runCatching { JSONObject(optionsJson.ifBlank { "{}" }) }
                    .getOrElse { JSONObject() }
            try {
                if (!requirePermission(PluginPermission.FASTBOOT, callbackId)) return@launch
                val plan = FastbootArgvParser.parse(parseArgvJson(argvJson))
                val dryRun = options.optBoolean("dryRun", false)
                val expanded = expandSteps(plan)

                if (dryRun) {
                    resolve(
                        callbackId,
                        buildJsonObject {
                            put("exitCode", 0)
                            put("dryRun", true)
                            put("stdout", plan.warnings.joinToString("\n") { "WARNING: $it" })
                            put("stderr", "")
                            put(
                                "steps",
                                buildJsonArray { expanded.forEach { add(describeStep(it)) } },
                            )
                            put(
                                "warnings",
                                buildJsonArray { plan.warnings.forEach { add(it) } },
                            )
                        },
                    )
                    return@launch
                }

                val stdout = StringBuilder()
                val stderr = StringBuilder()
                var exitCode = 0
                var cancelled = false
                var deviceFail = false
                val stepResults = mutableListOf<String>()

                fastbootOperationMutex.withLock {
                    try {
                        if (plan.serial != null) {
                            resolveExecDevice(plan, requireConnected = true)
                        }
                        val execClient =
                            getActiveFastbootClient()
                                ?: throw FastbootExecException(FastbootExecCodes.NO_DEVICE, "No active fastboot device")
                        fastbootCancelRequested = false
                        val executionSteps = expandSteps(plan, execClient)
                        var index = 0
                        for (step in executionSteps) {
                            index++
                            if (fastbootCancelRequested) {
                                cancelled = true
                                break
                            }
                            emitFastbootOutput(opId, "INFO Step $index/${executionSteps.size}: ${describeStep(step)}\n")
                            try {
                                val out = executeStep(step, opId, stdout, stderr, options, plan.chunkSize)
                                if (out.isNotBlank()) {
                                    stdout.appendLine(out)
                                    emitFastbootOutput(opId, "$out\n")
                                }
                                stepResults += "OK ${describeStep(step)}"
                            } catch (e: FastbootException.DeviceFail) {
                                exitCode = 1
                                deviceFail = true
                                val message = e.message ?: "Device reported FAIL"
                                stderr.appendLine("FAIL ${describeStep(step)}: $message")
                                emitFastbootOutput(opId, "FAILED ${describeStep(step)}: $message\n")
                                stepResults += "FAIL ${describeStep(step)}"
                                break
                            } catch (e: FastbootException.Cancelled) {
                                cancelled = true
                                break
                            } catch (e: FastbootException.Timeout) {
                                throw FastbootExecException(FastbootExecCodes.TIMEOUT, e.message ?: "Operation timed out")
                            } catch (e: FastbootException) {
                                throw FastbootExecException(errorCodeOf(e), e.message ?: e.toString())
                            }
                        }
                    } finally {
                        if (stderr.isNotBlank()) emitFastbootOutput(opId, stderr.toString())
                    }
                }

                if (cancelled) {
                    throw FastbootExecException(FastbootExecCodes.CANCELLED, "Operation cancelled")
                }
                if (deviceFail) {
                    exitCode = 1
                }
                resolve(
                    callbackId,
                    buildJsonObject {
                        put("exitCode", exitCode)
                        put("stdout", stdout.toString())
                        put("stderr", stderr.toString())
                        put(
                            "steps",
                            buildJsonArray { stepResults.forEach { add(it) } },
                        )
                        put(
                            "warnings",
                            buildJsonArray { plan.warnings.forEach { add(it) } },
                        )
                    },
                )
            } catch (e: FastbootExecException) {
                reject(callbackId, e.code, e.message ?: e.code)
            } catch (e: FastbootException) {
                reject(callbackId, errorCodeOf(e), e.message ?: e.toString())
            } catch (e: Exception) {
                AppLogger.e("PluginBridge", "fastbootExec failed", e)
                reject(callbackId, errorCodeOf(e), e.message ?: e.toString())
            }
        }
    }

    @JavascriptInterface
    fun fastbootCancel(callbackId: String) {
        scope.launch(Dispatchers.IO) {
            try {
                if (!requirePermission(PluginPermission.FASTBOOT, callbackId)) return@launch
                fastbootCancelRequested = true
                getActiveFastbootClient()?.cancelCurrentOperation()
                resolve(callbackId, buildJsonObject { put("cancelling", true) })
            } catch (e: Exception) {
                reject(callbackId, errorCodeOf(e), e.message ?: e.toString())
            }
        }
    }

    @JavascriptInterface
    fun fastbootStageFile(
        path: String,
        opId: String,
        callbackId: String,
    ) {
        scope.launch(Dispatchers.IO) {
            try {
                if (!requirePermission(PluginPermission.FASTBOOT, callbackId)) return@launch
                val client =
                    getActiveFastbootClient() ?: throw FastbootExecException(
                        FastbootExecCodes.NO_DEVICE,
                        "No active fastboot device",
                    )
                val file = resolveFlashFile(path)
                var lastInfo = ""
                fastbootOperationMutex.withLock {
                    client.stage(
                        file = file,
                        onProgress = { progress ->
                            emitFastbootProgress(opId, progress.current, progress.total, lastInfo)
                        },
                    )
                }
                resolve(
                    callbackId,
                    buildJsonObject {
                        put("success", true)
                        put("bytesTransferred", file.length())
                    },
                )
            } catch (e: FastbootExecException) {
                reject(callbackId, e.code, e.message ?: e.code)
            } catch (e: Exception) {
                reject(callbackId, errorCodeOf(e), e.message ?: e.toString())
            }
        }
    }

    @JavascriptInterface
    fun fastbootFetch(
        partition: String,
        destPath: String,
        opId: String,
        callbackId: String,
    ) {
        scope.launch(Dispatchers.IO) {
            try {
                if (!requirePermission(PluginPermission.FASTBOOT, callbackId)) return@launch
                val client =
                    getActiveFastbootClient() ?: throw FastbootExecException(
                        FastbootExecCodes.NO_DEVICE,
                        "No active fastboot device",
                    )
                val dest =
                    if (destPath.isBlank()) {
                        File(context.cacheDir, "plugin-fb-tmp").apply { mkdirs() }
                            .let { File.createTempFile("fetch-${partition}-", ".img", it) }
                            .also { rememberTempFile(it) }
                    } else {
                        val resolved = PluginStorage.resolve(context, destPath)
                        if (!storageAllowed(destPath)) {
                            throw FastbootExecException(FastbootExecCodes.PERMISSION_DENIED, "Permission denied: storage")
                        }
                        if (resolved.isDirectory) {
                            throw FastbootExecException(
                                FastbootExecCodes.INVALID_ARGUMENT,
                                "Fetch destination is a directory: ${resolved.absolutePath}",
                            )
                        }
                        resolved
                    }
                dest.parentFile?.mkdirs()
                var written = 0L
                fastbootOperationMutex.withLock {
                    dest.outputStream().use { out ->
                        client.fetchPartition(
                            partition = partition,
                            sink = { data, length ->
                                out.write(data, 0, length)
                                written += length
                            },
                            onProgress = { progress ->
                                emitFastbootProgress(opId, progress.current, progress.total, "fetch $partition")
                            },
                        )
                    }
                }
                resolve(
                    callbackId,
                    buildJsonObject {
                        put("success", true)
                        put("path", dest.absolutePath)
                        put("bytes", written)
                    },
                )
            } catch (e: FastbootExecException) {
                reject(callbackId, e.code, e.message ?: e.code)
            } catch (e: FastbootException.Cancelled) {
                reject(callbackId, FastbootExecCodes.CANCELLED, "Operation cancelled")
            } catch (e: Exception) {
                reject(callbackId, errorCodeOf(e), e.message ?: e.toString())
            }
        }
    }

    // -----------------------------------------------------------------
    // Device connection management
    // -----------------------------------------------------------------

    @JavascriptInterface
    fun getHostCapabilities(callbackId: String) {
        scope.launch(Dispatchers.IO) {
            try {
                resolve(
                    callbackId,
                    buildJsonObject {
                        put("appVersionCode", BuildConfig.VERSION_CODE)
                        put("appVersionName", BuildConfig.VERSION_NAME)
                        put("applicationId", BuildConfig.APPLICATION_ID)
                        put(
                            "fastboot",
                            buildJsonObject {
                                put("exec", true)
                                put("flashOptions", true)
                                put("bootOptions", true)
                                put("flashRaw", true)
                                put("updatePackages", true)
                                put("format", true)
                                put("listDevices", deviceControls.hasFastbootControls)
                                put("selectDevice", deviceControls.hasFastbootControls)
                                put("connectTcp", deviceControls.hasFastbootControls)
                                put("disconnect", deviceControls.hasFastbootControls)
                                put("waitForDevice", deviceControls.hasFastbootControls)
                                put("cancel", true)
                                put("stageFile", true)
                                put("fetch", true)
                                put("verityRewrite", true)
                                put(
                                    "supportedCommands",
                                    buildJsonArray { FastbootArgvParser.SUPPORTED_COMMANDS.forEach { add(it) } },
                                )
                                put(
                                    "supportedFlags",
                                    buildJsonArray { FastbootArgvParser.SUPPORTED_FLAGS.forEach { add(it) } },
                                )
                            },
                        )
                        put(
                            "adb",
                            buildJsonObject {
                                put("listDevices", deviceControls.hasAdbControls)
                                put("selectDevice", deviceControls.hasAdbControls)
                                put("connectTcp", deviceControls.hasAdbControls)
                                put("disconnect", deviceControls.hasAdbControls)
                                put("waitForDevice", deviceControls.hasAdbControls)
                            },
                        )
                        put(
                            "archive",
                            buildJsonObject {
                                put("payloadInspect", true)
                                put("payloadExtract", true)
                                put("payloadToSuper", true)
                                put("payloadCompressedZip", true)
                                put("superPack", true)
                                put("cancel", true)
                                put("zipPack", true)
                                put(
                                    "zipCompression",
                                    buildJsonArray {
                                        add("store")
                                        add("deflate")
                                        add("auto")
                                    },
                                )
                                put(
                                    "zipLevels",
                                    buildJsonArray {
                                        for (level in 1..9) add(level)
                                    },
                                )
                                put("zipDefaultLevel", 1)
                                put("zipThreads", ArchiveConcurrency.MAX_THREADS)
                                put("payloadThreads", ArchiveConcurrency.MAX_THREADS)
                                put(
                                    "payloadCompression",
                                    buildJsonArray {
                                        add("none")
                                        add("bzip2")
                                        add("xz")
                                        add("zstd")
                                    },
                                )
                                put("superSparse", true)
                            },
                        )
                        put(
                            "wireless",
                            buildJsonObject {
                                put("pairing", deviceControls.hasWirelessControls)
                                put("pairingSession", deviceControls.hasWirelessControls)
                                put("notificationInput", deviceControls.hasWirelessControls)
                                put("discoverPairing", deviceControls.hasWirelessControls)
                                put("selfConnect", deviceControls.hasWirelessControls)
                                put("openSettings", deviceControls.hasWirelessControls)
                                put("requestPermissions", deviceControls.hasWirelessControls)
                            },
                        )
                        put(
                            "plugin",
                            buildJsonObject {
                                put("getInfo", true)
                                put("selfUpdate", true)
                                put("updateProgress", true)
                                put("cancelUpdate", true)
                                put(
                                    "updateSources",
                                    buildJsonArray {
                                        add("http")
                                        add("https")
                                        add("file")
                                        add("content")
                                        add("path")
                                    },
                                )
                            },
                        )
                    },
                )
            } catch (e: Exception) {
                reject(callbackId, e.message ?: e.toString())
            }
        }
    }

    // -----------------------------------------------------------------
    // Plugin self-update APIs
    // -----------------------------------------------------------------

    @JavascriptInterface
    fun pluginGetInfo(callbackId: String) {
        scope.launch(Dispatchers.IO) {
            try {
                val manifest = pluginRepository.getInstalledManifest(pluginId)
                if (manifest == null) {
                    reject(callbackId, "PLUGIN_NOT_INSTALLED", "Plugin manifest not found")
                    return@launch
                }
                resolve(
                    callbackId,
                    buildJsonObject {
                        put("id", manifest.id)
                        put("name", manifest.name)
                        put("version", manifest.version)
                        put("versionCode", manifest.versionCode)
                        put("hasUpdateJson", !manifest.updateJson.isNullOrBlank())
                        manifest.updateJson?.let { put("updateJson", it) }
                    },
                )
            } catch (e: Exception) {
                reject(callbackId, errorCodeOf(e), e.message ?: e.toString())
            }
        }
    }

    @JavascriptInterface
    fun pluginCheckUpdate(optionsJson: String, callbackId: String) {
        val sourceResult = parseSelfUpdateSource(optionsJson)
        if (sourceResult.isFailure) {
            reject(callbackId, "INVALID_ARGUMENT", "Invalid update options JSON")
            return
        }
        val source = sourceResult.getOrNull()
        scope.launch(Dispatchers.IO) {
            try {
                if (!requirePermission(PluginPermission.NETWORK, callbackId)) return@launch
                when (val result = pluginRepository.checkSelfUpdate(pluginId, source)) {
                    is PluginSelfUpdateCheckResult.Available ->
                        resolve(
                            callbackId,
                            buildJsonObject {
                                put("available", true)
                                put("currentVersion", result.current.version)
                                put("currentVersionCode", result.current.versionCode)
                                put(
                                    "latest",
                                    buildJsonObject {
                                        put("id", result.info.id)
                                        put("version", result.info.version)
                                        put("versionCode", result.info.versionCode)
                                        result.info.changelog?.let { put("changelog", it) }
                                        put("download", result.info.download)
                                        result.info.sha256?.let { put("sha256", it) }
                                    },
                                )
                            },
                        )
                    is PluginSelfUpdateCheckResult.UpToDate ->
                        resolve(
                            callbackId,
                            buildJsonObject {
                                put("available", false)
                                put("currentVersion", result.current.version)
                                put("currentVersionCode", result.current.versionCode)
                            },
                        )
                    is PluginSelfUpdateCheckResult.Error ->
                        reject(callbackId, result.code, result.message)
                }
            } catch (e: Exception) {
                reject(callbackId, errorCodeOf(e), e.message ?: e.toString())
            }
        }
    }

    @JavascriptInterface
    fun pluginInstallUpdate(optionsJson: String, callbackId: String) {
        val sourceResult = parseSelfUpdateSource(optionsJson)
        if (sourceResult.isFailure) {
            reject(callbackId, "INVALID_ARGUMENT", "Invalid update options JSON")
            return
        }
        val source = sourceResult.getOrNull()
        synchronized(selfUpdateLock) {
            if (selfUpdateJob?.isActive == true) {
                reject(callbackId, "UPDATE_IN_PROGRESS", "Another plugin update is already in progress")
                return
            }
            val job =
                scope.launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
                    val thisJob = coroutineContext[Job]
                    var prepared: PluginSelfUpdatePrepared? = null
                    try {
                        if (!requirePermission(PluginPermission.NETWORK, callbackId)) return@launch
                        emitSelfUpdateProgress(callbackId, PluginSelfUpdateProgress("checking"))
                        val ready =
                            when (val result = pluginRepository.prepareSelfUpdate(pluginId, source) { progress ->
                                emitSelfUpdateProgress(callbackId, progress)
                            }) {
                                is PluginSelfUpdatePrepareResult.Ready -> result.prepared
                                is PluginSelfUpdatePrepareResult.UpToDate -> {
                                    reject(callbackId, "NO_UPDATE", "Plugin is already up to date")
                                    return@launch
                                }
                                is PluginSelfUpdatePrepareResult.Error -> {
                                    reject(callbackId, result.code, result.message)
                                    return@launch
                                }
                            }
                        prepared = ready
                        emitSelfUpdateProgress(callbackId, PluginSelfUpdateProgress("confirming"))
                        val message = buildSelfUpdateConfirmMessage(ready)
                        val choice =
                            dialogGate.showDialog(
                                pluginId = pluginId,
                                pluginName = pluginName,
                                title = context.getString(R.string.plugin_self_update_dialog_title),
                                message = message,
                                buttons =
                                    listOf(
                                        context.getString(R.string.plugin_self_update_dialog_cancel),
                                        context.getString(R.string.plugin_self_update_dialog_confirm),
                                    ),
                            )
                        if (choice != 1) {
                            reject(callbackId, "CANCELLED", "User cancelled plugin update")
                            return@launch
                        }
                        emitSelfUpdateProgress(callbackId, PluginSelfUpdateProgress("installing"))
                        when (val installed = pluginRepository.installSelfUpdate(pluginId, ready)) {
                            is PluginSelfUpdateInstallResult.Success -> {
                                val newVersion = installed.newManifest.version
                                resolve(
                                    callbackId,
                                    buildJsonObject {
                                        put("updated", true)
                                        put("version", newVersion)
                                        put("versionCode", installed.newManifest.versionCode)
                                        put("restartRequired", true)
                                    },
                                )
                                Handler(Looper.getMainLooper()).post {
                                    Toast.makeText(
                                        context,
                                        context.getString(R.string.plugin_self_update_done_toast, newVersion),
                                        Toast.LENGTH_LONG,
                                    ).show()
                                }
                                scope.launch {
                                    delay(350)
                                    onClosePlugin()
                                }
                            }
                            is PluginSelfUpdateInstallResult.Error ->
                                reject(callbackId, installed.code, installed.message)
                        }
                    } catch (e: CancellationException) {
                        reject(callbackId, "CANCELLED", "Update cancelled")
                        throw e
                    } catch (e: Exception) {
                        reject(callbackId, errorCodeOf(e), e.message ?: e.toString())
                    } finally {
                        prepared?.cleanup()
                        synchronized(selfUpdateLock) {
                            if (selfUpdateJob === thisJob) selfUpdateJob = null
                        }
                    }
                }
            selfUpdateJob = job
            job.start()
        }
    }

    @JavascriptInterface
    fun pluginCancelUpdate(callbackId: String) {
        scope.launch(Dispatchers.IO) {
            try {
                if (!requirePermission(PluginPermission.NETWORK, callbackId)) return@launch
                val job = synchronized(selfUpdateLock) { selfUpdateJob }
                val active = job?.isActive == true
                if (active) job?.cancel()
                resolve(callbackId, buildJsonObject { put("cancelled", active) })
            } catch (e: Exception) {
                reject(callbackId, errorCodeOf(e), e.message ?: e.toString())
            }
        }
    }

    private fun parseSelfUpdateSource(optionsJson: String): Result<String?> =
        runCatching {
            if (optionsJson.isBlank()) return@runCatching null
            val obj = JSONObject(optionsJson)
            obj.optString("source", "").trim().takeIf { it.isNotEmpty() }
                ?: obj.optString("url", "").trim().takeIf { it.isNotEmpty() }
        }

    private fun emitSelfUpdateProgress(callbackId: String, progress: PluginSelfUpdateProgress) {
        val encodedId = Json.encodeToString(String.serializer(), callbackId)
        val encodedPhase = Json.encodeToString(String.serializer(), progress.phase)
        evaluateJs(
            "window.__dioxamine_plugin_update_progress && " +
                "window.__dioxamine_plugin_update_progress($encodedId, $encodedPhase, ${progress.current}, ${progress.total})",
        )
    }

    private fun buildSelfUpdateConfirmMessage(prepared: PluginSelfUpdatePrepared): String {
        val message = StringBuilder()
        message.append(
            context.getString(
                R.string.plugin_self_update_dialog_current,
                prepared.current.version,
                prepared.current.versionCode,
            ),
        ).append('\n')
        message.append(
            context.getString(
                R.string.plugin_self_update_dialog_new,
                prepared.newManifest.version,
                prepared.newManifest.versionCode,
            ),
        ).append('\n')
        message.append(
            context.getString(
                R.string.plugin_self_update_dialog_download,
                prepared.info.download.take(160),
            ),
        ).append('\n')
        if (prepared.newPermissions.isEmpty()) {
            message.append(context.getString(R.string.plugin_self_update_dialog_no_new_permissions))
        } else {
            message.append(
                context.getString(
                    R.string.plugin_self_update_dialog_new_permissions,
                    prepared.newPermissions.joinToString(", ") { it.name.lowercase() },
                ),
            )
        }
        return message.toString()
    }

    @JavascriptInterface
    fun fastbootListDevices(callbackId: String) {
        scope.launch(Dispatchers.IO) {
            try {
                if (!requirePermission(PluginPermission.FASTBOOT, callbackId)) return@launch
                if (!deviceControls.hasFastbootControls) {
                    resolve(
                        callbackId,
                        buildJsonObject {
                            put("supported", false)
                            put("reason", "Fastboot device listing is unavailable in this host")
                        },
                    )
                    return@launch
                }
                val activeId = deviceControls.getActiveFastbootDeviceId()
                resolve(
                    callbackId,
                    buildJsonObject {
                        put("supported", true)
                        put("activeDeviceId", activeId)
                        put(
                            "devices",
                            buildJsonArray {
                                deviceControls.listFastbootDevices().forEach { device ->
                                    add(
                                        buildJsonObject {
                                            put("id", device.id)
                                            put("serial", device.id.removePrefix("fastboot:").removePrefix("tcp:"))
                                            put("label", device.label)
                                            put("deviceName", device.deviceName)
                                            put("transport", device.transport)
                                            put("mode", "fastboot")
                                            put("state", if (device.connected) "connected" else "detected")
                                            put("connected", device.connected)
                                            device.maxDownloadSize?.let { put("maxDownloadSize", it) }
                                        },
                                    )
                                }
                            },
                        )
                    },
                )
            } catch (e: Exception) {
                reject(callbackId, errorCodeOf(e), e.message ?: e.toString())
            }
        }
    }

    @JavascriptInterface
    fun fastbootSelectDevice(id: String, callbackId: String) {
        scope.launch(Dispatchers.IO) {
            try {
                if (!requirePermission(PluginPermission.FASTBOOT, callbackId)) return@launch
                if (!deviceControls.hasFastbootControls) {
                    resolve(
                        callbackId,
                        buildJsonObject {
                            put("supported", false)
                            put("reason", "Fastboot device selection is unavailable in this host")
                        },
                    )
                    return@launch
                }
                val device =
                    deviceControls.listFastbootDevices().firstOrNull {
                        it.id == id || it.deviceName == id || it.label == id
                    } ?: throw FastbootExecException(
                        FastbootExecCodes.NO_DEVICE,
                        "No fastboot device matched '$id'",
                    )
                deviceControls.selectFastbootDevice(device.id)
                resolve(callbackId, buildJsonObject { put("supported", true); put("id", device.id) })
            } catch (e: FastbootExecException) {
                reject(callbackId, e.code, e.message ?: e.code)
            } catch (e: Exception) {
                reject(callbackId, errorCodeOf(e), e.message ?: e.toString())
            }
        }
    }

    @JavascriptInterface
    fun fastbootConnectTcp(host: String, port: Int, callbackId: String) {
        scope.launch(Dispatchers.IO) {
            try {
                if (!requirePermission(PluginPermission.FASTBOOT, callbackId)) return@launch
                if (!deviceControls.hasFastbootControls) {
                    resolve(callbackId, buildJsonObject { put("supported", false); put("reason", "Fastboot connection control is unavailable") })
                    return@launch
                }
                if (host.isBlank()) {
                    throw FastbootExecException(FastbootExecCodes.INVALID_ARGUMENT, "Host cannot be empty")
                }
                val safePort = if (port == 0) 5554 else port
                deviceControls.connectFastbootTcp(host, safePort)
                resolve(callbackId, buildJsonObject { put("supported", true); put("host", host); put("port", safePort) })
            } catch (e: FastbootExecException) {
                reject(callbackId, e.code, e.message ?: e.code)
            } catch (e: Exception) {
                reject(callbackId, errorCodeOf(e), e.message ?: e.toString())
            }
        }
    }

    @JavascriptInterface
    fun fastbootDisconnect(id: String, callbackId: String) {
        scope.launch(Dispatchers.IO) {
            try {
                if (!requirePermission(PluginPermission.FASTBOOT, callbackId)) return@launch
                if (!deviceControls.hasFastbootControls) {
                    resolve(callbackId, buildJsonObject { put("supported", false); put("reason", "Fastboot disconnect is unavailable") })
                    return@launch
                }
                getActiveFastbootClient()?.cancelCurrentOperation()
                val target = id.ifBlank { deviceControls.getActiveFastbootDeviceId() ?: "" }
                deviceControls.disconnectFastbootDevice(target.ifBlank { null })
                resolve(callbackId, buildJsonObject { put("supported", true); put("disconnected", target) })
            } catch (e: Exception) {
                reject(callbackId, errorCodeOf(e), e.message ?: e.toString())
            }
        }
    }

    @JavascriptInterface
    fun fastbootWaitForDevice(timeoutMs: Int, target: String, callbackId: String) {
        scope.launch(Dispatchers.IO) {
            try {
                if (!requirePermission(PluginPermission.FASTBOOT, callbackId)) return@launch
                if (!deviceControls.hasFastbootControls) {
                    resolve(callbackId, buildJsonObject { put("supported", false); put("reason", "Fastboot waitForDevice is unavailable") })
                    return@launch
                }
                val deadline = System.currentTimeMillis() + timeoutMs.coerceIn(1, 600_000)
                var last: FastbootDeviceSnapshot? = null
                var attemptedSelect = false
                while (System.currentTimeMillis() < deadline) {
                    val devices = deviceControls.listFastbootDevices()
                    val match =
                        if (target.isBlank()) {
                            devices.firstOrNull { it.id == deviceControls.getActiveFastbootDeviceId() }
                                ?: devices.firstOrNull { it.connected }
                                ?: devices.firstOrNull()
                        } else {
                            devices.firstOrNull { it.id == target || it.deviceName == target || it.label == target }
                        }
                    if (match != null) {
                        last = match
                        if (match.connected) {
                            if (deviceControls.getActiveFastbootDeviceId() != match.id) {
                                deviceControls.selectFastbootDevice(match.id)
                            }
                            resolve(
                                callbackId,
                                buildJsonObject {
                                    put("supported", true)
                                    put("id", match.id)
                                    put("label", match.label)
                                    put("connected", true)
                                    put("transport", match.transport)
                                },
                            )
                            return@launch
                        }
                        if (!attemptedSelect && match.id != deviceControls.getActiveFastbootDeviceId()) {
                            attemptedSelect = true
                            deviceControls.selectFastbootDevice(match.id)
                        }
                    }
                    delay(200)
                }
                throw FastbootExecException(
                    FastbootExecCodes.TIMEOUT,
                    "Timed out waiting for fastboot device" +
                        (if (target.isNotBlank()) " '$target'" else "") +
                        (last?.let { " (last seen: ${it.id}, connected=${it.connected})" } ?: ""),
                )
            } catch (e: FastbootExecException) {
                reject(callbackId, e.code, e.message ?: e.code)
            } catch (e: Exception) {
                reject(callbackId, errorCodeOf(e), e.message ?: e.toString())
            }
        }
    }

    @JavascriptInterface
    fun adbListDevices(callbackId: String) {
        scope.launch(Dispatchers.IO) {
            try {
                if (!requirePermission(PluginPermission.SHELL, callbackId)) return@launch
                if (!deviceControls.hasAdbControls) {
                    resolve(
                        callbackId,
                        buildJsonObject {
                            put("supported", false)
                            put("reason", "ADB device listing is unavailable in this host")
                        },
                    )
                    return@launch
                }
                val activeId = deviceControls.getActiveAdbDeviceId()
                resolve(
                    callbackId,
                    buildJsonObject {
                        put("supported", true)
                        put("activeDeviceId", activeId)
                        put(
                            "devices",
                            buildJsonArray {
                                deviceControls.listAdbDevices().forEach { device ->
                                    add(
                                        buildJsonObject {
                                            put("id", device.id)
                                            put("serial", device.serial ?: device.id)
                                            put("label", device.label)
                                            put("deviceName", device.id)
                                            put("mode", device.mode)
                                            put("state", device.state)
                                            put("transport", device.transport)
                                            device.model?.let { put("model", it) }
                                            device.androidVersion?.let { put("androidVersion", it) }
                                            device.apiLevel?.let { put("apiLevel", it) }
                                        },
                                    )
                                }
                            },
                        )
                    },
                )
            } catch (e: Exception) {
                reject(callbackId, errorCodeOf(e), e.message ?: e.toString())
            }
        }
    }

    @JavascriptInterface
    fun adbSelectDevice(id: String, callbackId: String) {
        scope.launch(Dispatchers.IO) {
            try {
                if (!requirePermission(PluginPermission.SHELL, callbackId)) return@launch
                if (!deviceControls.hasAdbControls) {
                    resolve(callbackId, buildJsonObject { put("supported", false); put("reason", "ADB device selection is unavailable") })
                    return@launch
                }
                val device =
                    deviceControls.listAdbDevices().firstOrNull {
                        it.id == id || it.id.removePrefix("usb:") == id || it.label == id
                    } ?: throw FastbootExecException(FastbootExecCodes.NO_DEVICE, "No ADB device matched '$id'")
                deviceControls.selectAdbDevice(device.id)
                resolve(callbackId, buildJsonObject { put("supported", true); put("id", device.id) })
            } catch (e: FastbootExecException) {
                reject(callbackId, e.code, e.message ?: e.code)
            } catch (e: Exception) {
                reject(callbackId, errorCodeOf(e), e.message ?: e.toString())
            }
        }
    }

    @JavascriptInterface
    fun adbConnectTcp(host: String, port: Int, callbackId: String) {
        scope.launch(Dispatchers.IO) {
            try {
                if (!requirePermission(PluginPermission.SHELL, callbackId)) return@launch
                if (!deviceControls.hasAdbControls) {
                    resolve(callbackId, buildJsonObject { put("supported", false); put("reason", "ADB connection control is unavailable") })
                    return@launch
                }
                if (host.isBlank()) {
                    throw FastbootExecException(FastbootExecCodes.INVALID_ARGUMENT, "Host cannot be empty")
                }
                deviceControls.connectAdbTcp(host, if (port == 0) 5555 else port)
                resolve(callbackId, buildJsonObject { put("supported", true); put("host", host); put("port", if (port == 0) 5555 else port) })
            } catch (e: FastbootExecException) {
                reject(callbackId, e.code, e.message ?: e.code)
            } catch (e: Exception) {
                reject(callbackId, errorCodeOf(e), e.message ?: e.toString())
            }
        }
    }

    @JavascriptInterface
    fun adbDisconnect(id: String, callbackId: String) {
        scope.launch(Dispatchers.IO) {
            try {
                if (!requirePermission(PluginPermission.SHELL, callbackId)) return@launch
                if (!deviceControls.hasAdbControls) {
                    resolve(callbackId, buildJsonObject { put("supported", false); put("reason", "ADB disconnect is unavailable") })
                    return@launch
                }
                val target = id.ifBlank { deviceControls.getActiveAdbDeviceId() ?: "" }
                deviceControls.disconnectAdbDevice(target.ifBlank { null })
                resolve(callbackId, buildJsonObject { put("supported", true); put("disconnected", target) })
            } catch (e: Exception) {
                reject(callbackId, errorCodeOf(e), e.message ?: e.toString())
            }
        }
    }

    // -----------------------------------------------------------------
    // Local wireless debugging / pairing APIs (permission: wireless)
    // -----------------------------------------------------------------

    private fun pairingCandidateJson(candidate: PairingPortCandidate): JsonObject =
        buildJsonObject {
            put("host", candidate.host)
            put("port", candidate.port)
            put("serviceName", candidate.serviceName)
            put("serviceType", candidate.serviceType)
            put("deviceId", candidate.deviceId)
            put("isSelf", candidate.isSelf)
        }

    private fun pairingSessionJson(state: AdbPairingSessionState): JsonObject =
        buildJsonObject {
            put("sessionId", state.sessionId)
            put("inputMethod", state.inputMethod)
            put("status", state.status)
            state.host?.let { put("host", it) }
            state.requestedHost?.let { put("requestedHost", it) }
            put("codeReceived", state.codeReceived)
            state.pairingPort?.let { put("pairingPort", it) }
            state.connectPort?.let { put("connectPort", it) }
            state.connectHost?.let { put("connectHost", it) }
            state.message?.let { put("message", it) }
            state.errorCode?.let { put("errorCode", it) }
            state.deviceId?.let { put("deviceId", it) }
            put("isSelf", state.isSelf)
            put("autoConnect", state.autoConnect)
            put("active", !state.isTerminal)
            put("createdAt", state.createdAt)
            state.finishedAt?.let { put("finishedAt", it) }
            put(
                "pairingCandidates",
                buildJsonArray { state.pairingCandidates.forEach { add(pairingCandidateJson(it)) } },
            )
            put(
                "connectCandidates",
                buildJsonArray { state.connectCandidates.forEach { add(pairingCandidateJson(it)) } },
            )
        }

    private suspend fun requireWirelessPermission(callbackId: String): Boolean {
        val granted = permissionGate.checkPermission(
            pluginId = pluginId,
            pluginName = pluginName,
            declaredPermissions = declaredPermissions,
            required = PluginPermission.WIRELESS,
        )
        if (!granted) {
            reject(callbackId, "PERMISSION_DENIED", "Permission denied: wireless")
        }
        return granted
    }

    private fun wirelessStatusJson(status: WirelessStatusSnapshot): JsonObject =
        buildJsonObject {
            put("supported", status.supported)
            put("notificationPermission", status.notificationPermission)
            status.wifiIp?.let { put("wifiIp", it) }
            put("localhostConnected", status.localhostConnected)
            status.connectPort?.let { put("connectPort", it) }
            status.pairingPort?.let { put("pairingPort", it) }
            put("sessionActive", status.sessionActive)
            status.sessionId?.let { put("sessionId", it) }
        }

    private fun rejectWireless(callbackId: String, code: String, message: String) {
        reject(callbackId, code, message)
    }

    @JavascriptInterface
    fun wirelessStatus(callbackId: String) {
        scope.launch(Dispatchers.IO) {
            try {
                if (!requireWirelessPermission(callbackId)) return@launch
                if (!deviceControls.hasWirelessControls) {
                    resolve(
                        callbackId,
                        buildJsonObject { put("supported", false); put("reason", "Wireless control is unavailable in this host") },
                    )
                    return@launch
                }
                resolve(callbackId, wirelessStatusJson(deviceControls.wirelessStatus()))
            } catch (e: Exception) {
                reject(callbackId, errorCodeOf(e), e.message ?: e.toString())
            }
        }
    }

    @JavascriptInterface
    fun wirelessDiscoverPorts(timeoutMs: Int, includeConnect: Boolean, callbackId: String) {
        scope.launch(Dispatchers.IO) {
            try {
                if (!requireWirelessPermission(callbackId)) return@launch
                if (!deviceControls.hasWirelessControls) {
                    resolve(
                        callbackId,
                        buildJsonObject { put("supported", false); put("reason", "Wireless discovery is unavailable in this host") },
                    )
                    return@launch
                }
                val result = deviceControls.discoverWirelessPorts(timeoutMs.toLong().coerceIn(500L, 15_000L), includeConnect)
                resolve(
                    callbackId,
                    buildJsonObject {
                        put(
                            "candidates",
                            buildJsonArray {
                                result.pairingCandidates.forEach { add(pairingCandidateJson(it)) }
                            },
                        )
                        put(
                            "connectCandidates",
                            buildJsonArray {
                                result.connectCandidates.forEach { add(pairingCandidateJson(it)) }
                            },
                        )
                        result.pairingPort?.let { put("pairingPort", it) }
                        result.connectPort?.let { put("connectPort", it) }
                    },
                )
            } catch (e: Exception) {
                reject(callbackId, errorCodeOf(e), e.message ?: e.toString())
            }
        }
    }

    @JavascriptInterface
    fun wirelessStartSession(
        host: String,
        port: Int,
        autoConnect: Boolean,
        timeoutMs: Int,
        callbackId: String,
    ) {
        scope.launch(Dispatchers.IO) {
            try {
                if (!requireWirelessPermission(callbackId)) return@launch
                if (!deviceControls.hasWirelessControls) {
                    resolve(
                        callbackId,
                        buildJsonObject { put("supported", false); put("reason", "Wireless pairing session is unavailable in this host") },
                    )
                    return@launch
                }
                if (!deviceControls.hasNotificationPermission()) {
                    rejectWireless(
                        callbackId,
                        "PERMISSION_DENIED",
                        "Notification permission is required for notification pairing input",
                    )
                    return@launch
                }
                val validPort = port.takeIf { it in 1..65535 }
                val cleanHost = host.trim().takeIf { it.isNotEmpty() }
                val sessionId = AdbPairingController.startSession(
                    host = cleanHost,
                    port = validPort,
                    autoConnect = autoConnect,
                    timeoutMs = timeoutMs.toLong().coerceIn(10_000L, 600_000L),
                )
                resolve(
                    callbackId,
                    buildJsonObject {
                        put("sessionId", sessionId)
                        put("inputMethod", "notification")
                        put("status", "waiting")
                    },
                )
            } catch (e: Exception) {
                reject(callbackId, errorCodeOf(e), e.message ?: e.toString())
            }
        }
    }

    @JavascriptInterface
    fun wirelessSubmitCode(sessionId: String, code: String, port: Int, callbackId: String) {
        scope.launch(Dispatchers.IO) {
            try {
                if (!requireWirelessPermission(callbackId)) return@launch
                if (!deviceControls.hasWirelessControls) {
                    rejectWireless(callbackId, "UNSUPPORTED_ARG", "Wireless pairing session is unavailable")
                    return@launch
                }
                val trimmed = code.trim()
                if (trimmed.length != 6 || !trimmed.all { it.isDigit() }) {
                    rejectWireless(callbackId, "INVALID_ARGUMENT", "Pairing code must be 6 digits")
                    return@launch
                }
                val validPort = port.takeIf { it in 1..65535 }
                val submitted = AdbPairingController.submitCode(sessionId.ifBlank { null }, trimmed, validPort)
                if (!submitted) {
                    rejectWireless(callbackId, "INVALID_ARGUMENT", "No waiting session or pairing port not detected")
                    return@launch
                }
                resolve(callbackId, buildJsonObject { put("accepted", true); put("sessionId", sessionId) })
            } catch (e: Exception) {
                reject(callbackId, errorCodeOf(e), e.message ?: e.toString())
            }
        }
    }

    @JavascriptInterface
    fun wirelessSubmitPort(port: Int, callbackId: String) {
        scope.launch(Dispatchers.IO) {
            try {
                if (!requireWirelessPermission(callbackId)) return@launch
                if (!deviceControls.hasWirelessControls) {
                    rejectWireless(callbackId, "UNSUPPORTED_ARG", "Wireless pairing session is unavailable")
                    return@launch
                }
                if (port !in 1..65535) {
                    rejectWireless(callbackId, "INVALID_ARGUMENT", "Invalid pairing port: $port")
                    return@launch
                }
                val state = AdbPairingController.getSession(null)
                if (state == null) {
                    rejectWireless(callbackId, "INVALID_ARGUMENT", "No active pairing session")
                    return@launch
                }
                if (state.status != "waiting") {
                    rejectWireless(callbackId, "INVALID_ARGUMENT", "Pairing session is not waiting for input")
                    return@launch
                }
                val accepted = AdbPairingController.submitPort(state.sessionId, port)
                if (!accepted) {
                    rejectWireless(callbackId, "INVALID_ARGUMENT", "Port was not accepted")
                    return@launch
                }
                resolve(
                    callbackId,
                    buildJsonObject {
                        put("accepted", true)
                        put("sessionId", state.sessionId)
                        put("port", port)
                    },
                )
            } catch (e: Exception) {
                reject(callbackId, errorCodeOf(e), e.message ?: e.toString())
            }
        }
    }

    @JavascriptInterface
    fun wirelessGetSession(sessionId: String, callbackId: String) {
        scope.launch(Dispatchers.IO) {
            try {
                if (!requireWirelessPermission(callbackId)) return@launch
                val state = AdbPairingController.getSession(sessionId.ifBlank { null })
                if (state == null) {
                    resolve(callbackId, JsonNull)
                } else {
                    resolve(callbackId, pairingSessionJson(state))
                }
            } catch (e: Exception) {
                reject(callbackId, errorCodeOf(e), e.message ?: e.toString())
            }
        }
    }

    @JavascriptInterface
    fun wirelessCancelSession(sessionId: String, callbackId: String) {
        scope.launch(Dispatchers.IO) {
            try {
                if (!requireWirelessPermission(callbackId)) return@launch
                AdbPairingController.cancelSession(sessionId.ifBlank { null })
                resolve(callbackId, buildJsonObject { put("cancelled", true) })
            } catch (e: Exception) {
                reject(callbackId, errorCodeOf(e), e.message ?: e.toString())
            }
        }
    }

    @JavascriptInterface
    fun wirelessWaitSession(sessionId: String, timeoutMs: Int, callbackId: String) {
        scope.launch(Dispatchers.IO) {
            try {
                if (!requireWirelessPermission(callbackId)) return@launch
                val state = AdbPairingController.waitForSession(
                    sessionId.ifBlank { null },
                    timeoutMs.toLong().coerceIn(1_000L, 600_000L),
                )
                if (state == null) {
                    rejectWireless(callbackId, "TIMEOUT", "Timed out waiting for pairing session")
                    return@launch
                }
                if (state.status == "success") {
                    val host = state.connectHost ?: "127.0.0.1"
                    val port = state.connectPort
                    fun isConnected(): Boolean = port != null && deviceControls.listAdbDevices().any { device ->
                        device.state == "connected" && (
                            device.id == "tls:$host:$port" || device.id == "$host:$port" ||
                                (host == "127.0.0.1" && (
                                    device.id == "127.0.0.1:$port" || device.id == "tls:127.0.0.1:$port"
                                    ))
                            )
                    }
                    var connected = isConnected()
                    if (!connected && state.autoConnect && port != null) {
                        repeat(25) {
                            if (connected) return@repeat
                            delay(200)
                            connected = isConnected()
                        }
                    }
                    resolve(
                        callbackId,
                        buildJsonObject {
                            put("success", true)
                            put("sessionId", state.sessionId)
                            state.host?.let { put("host", it) }
                            state.requestedHost?.let { put("requestedHost", it) }
                            state.pairingPort?.let { put("port", it) }
                            port?.let { put("connectPort", it) }
                            state.connectHost?.let { put("connectHost", it) }
                            state.deviceId?.let { put("deviceId", it) }
                            put("codeReceived", state.codeReceived)
                            put("connected", connected)
                            put("autoConnectRequested", state.autoConnect)
                        },
                    )
                } else if (state.status == "cancelled") {
                    rejectWireless(callbackId, "CANCELLED", state.message ?: "Pairing cancelled")
                } else {
                    rejectWireless(callbackId, state.errorCode ?: "PAIR_FAILED", state.message ?: "Pairing failed")
                }
            } catch (e: Exception) {
                reject(callbackId, errorCodeOf(e), e.message ?: e.toString())
            }
        }
    }

    @JavascriptInterface
    fun wirelessPair(host: String, port: Int, code: String, timeoutMs: Int, callbackId: String) {
        scope.launch(Dispatchers.IO) {
            try {
                if (!requireWirelessPermission(callbackId)) return@launch
                if (!deviceControls.hasWirelessControls) {
                    rejectWireless(callbackId, "UNSUPPORTED_ARG", "Wireless pairing is unavailable")
                    return@launch
                }
                if (host.isBlank()) {
                    rejectWireless(callbackId, "INVALID_ARGUMENT", "Host cannot be empty")
                    return@launch
                }
                if (port !in 1..65535) {
                    rejectWireless(callbackId, "INVALID_ARGUMENT", "Invalid pairing port: $port")
                    return@launch
                }
                val trimmed = code.trim()
                if (trimmed.length != 6 || !trimmed.all { it.isDigit() }) {
                    rejectWireless(callbackId, "INVALID_ARGUMENT", "Pairing code must be 6 digits")
                    return@launch
                }
                val result = AdbPairingController.pairDirect(
                    host = host.trim(),
                    port = port,
                    code = trimmed,
                    timeoutMs = timeoutMs.toLong().coerceIn(1_000L, 60_000L),
                )
                if (result.success) {
                    resolve(
                        callbackId,
                        buildJsonObject {
                            put("success", true)
                            put("host", result.host ?: host)
                            put("port", result.port ?: port)
                            result.deviceId?.let { put("deviceId", it) }
                        },
                    )
                } else {
                    rejectWireless(callbackId, result.errorCode ?: "PAIR_FAILED", result.message ?: "Pairing failed")
                }
            } catch (e: Exception) {
                reject(callbackId, errorCodeOf(e), e.message ?: e.toString())
            }
        }
    }

    @JavascriptInterface
    fun wirelessConnect(host: String, port: Int, timeoutMs: Int, callbackId: String) {
        scope.launch(Dispatchers.IO) {
            try {
                if (!requireWirelessPermission(callbackId)) return@launch
                if (!deviceControls.hasWirelessControls) {
                    rejectWireless(callbackId, "UNSUPPORTED_ARG", "Wireless connect is unavailable")
                    return@launch
                }
                val cleanHost = host.trim().ifEmpty { "127.0.0.1" }
                var targetPort = port
                if (targetPort == 0) {
                    targetPort = deviceControls.wirelessStatus().connectPort ?: 0
                }
                if (targetPort !in 1..65535) {
                    rejectWireless(callbackId, "INVALID_ARGUMENT", "Invalid or undetected connect port")
                    return@launch
                }
                deviceControls.connectWireless(cleanHost, targetPort)
                val deadline = System.currentTimeMillis() + timeoutMs.toLong().coerceIn(500L, 60_000L)
                while (System.currentTimeMillis() < deadline) {
                    val devices = deviceControls.listAdbDevices()
                    val connectedId = "tls:$cleanHost:$targetPort"
                    val match = devices.firstOrNull {
                        it.state == "connected" &&
                            (it.id == connectedId || it.id == "$cleanHost:$targetPort" ||
                                (cleanHost == "127.0.0.1" && (
                                    it.id == "127.0.0.1:$targetPort" ||
                                        it.id == "tls:127.0.0.1:$targetPort"
                                    ))
                                )
                    }
                    if (match != null) {
                        resolve(
                            callbackId,
                            buildJsonObject {
                                put("success", true)
                                put("host", cleanHost)
                                put("port", targetPort)
                                put("deviceId", match.id)
                            },
                        )
                        return@launch
                    }
                    delay(200)
                }
                rejectWireless(callbackId, "TIMEOUT", "Timed out waiting for the wireless ADB connection")
            } catch (e: Exception) {
                reject(callbackId, errorCodeOf(e), e.message ?: e.toString())
            }
        }
    }

    @JavascriptInterface
    fun wirelessDisconnect(id: String, callbackId: String) {
        scope.launch(Dispatchers.IO) {
            try {
                if (!requireWirelessPermission(callbackId)) return@launch
                if (!deviceControls.hasWirelessControls) {
                    rejectWireless(callbackId, "UNSUPPORTED_ARG", "Wireless disconnect is unavailable")
                    return@launch
                }
                val target = id.ifBlank {
                    deviceControls.listAdbDevices().firstOrNull {
                        it.state == "connected" &&
                            (it.id.startsWith("127.0.0.1:") || it.id.startsWith("localhost:") ||
                                it.id.startsWith("tls:127.0.0.1:") || it.id.startsWith("tls:localhost:"))
                    }?.id ?: ""
                }
                deviceControls.disconnectWireless(target.ifBlank { null })
                resolve(callbackId, buildJsonObject { put("disconnected", target) })
            } catch (e: Exception) {
                reject(callbackId, errorCodeOf(e), e.message ?: e.toString())
            }
        }
    }

    @JavascriptInterface
    fun wirelessOpenSettings(callbackId: String) {
        scope.launch(Dispatchers.IO) {
            try {
                if (!requireWirelessPermission(callbackId)) return@launch
                if (!deviceControls.hasWirelessControls) {
                    rejectWireless(callbackId, "UNSUPPORTED_ARG", "Opening Developer options is unavailable")
                    return@launch
                }
                deviceControls.openWirelessSettings()
                resolve(callbackId, buildJsonObject { put("opened", true) })
            } catch (e: Exception) {
                reject(callbackId, errorCodeOf(e), e.message ?: e.toString())
            }
        }
    }

    @JavascriptInterface
    fun wirelessRequestPermissions(notification: Boolean, timeoutMs: Int, callbackId: String) {
        scope.launch(Dispatchers.IO) {
            try {
                if (!requireWirelessPermission(callbackId)) return@launch
                if (!deviceControls.hasWirelessControls) {
                    rejectWireless(callbackId, "UNSUPPORTED_ARG", "Permission requests are unavailable")
                    return@launch
                }
                val deadline = System.currentTimeMillis() + timeoutMs.toLong().coerceIn(1_000L, 60_000L)
                var openedNotification = false
                while (System.currentTimeMillis() < deadline) {
                    val n = deviceControls.hasNotificationPermission()
                    if (!notification || n) {
                        resolve(callbackId, buildJsonObject { put("notificationPermission", n) })
                        return@launch
                    }
                    if (!openedNotification && deviceControls.requestNotificationPermission()) {
                        openedNotification = true
                    }
                    delay(300)
                }
                resolve(
                    callbackId,
                    buildJsonObject {
                        put("notificationPermission", deviceControls.hasNotificationPermission())
                        put("timedOut", true)
                    },
                )
            } catch (e: Exception) {
                reject(callbackId, errorCodeOf(e), e.message ?: e.toString())
            }
        }
    }

    @JavascriptInterface
    fun adbWaitForDevice(timeoutMs: Int, target: String, callbackId: String) {
        scope.launch(Dispatchers.IO) {
            try {
                if (!requirePermission(PluginPermission.SHELL, callbackId)) return@launch
                if (!deviceControls.hasAdbControls) {
                    resolve(callbackId, buildJsonObject { put("supported", false); put("reason", "ADB waitForDevice is unavailable") })
                    return@launch
                }
                val deadline = System.currentTimeMillis() + timeoutMs.coerceIn(1, 600_000)
                while (System.currentTimeMillis() < deadline) {
                    val devices = deviceControls.listAdbDevices()
                    val match =
                        if (target.isBlank()) {
                            devices.firstOrNull { it.id == deviceControls.getActiveAdbDeviceId() }
                                ?: devices.firstOrNull { it.state == "connected" }
                        } else {
                            devices.firstOrNull {
                                it.id == target || it.id.removePrefix("usb:") == target ||
                                    it.label == target || it.serial == target
                            }
                        }
                    if (match != null && match.state == "connected") {
                        if (deviceControls.getActiveAdbDeviceId() != match.id) {
                            deviceControls.selectAdbDevice(match.id)
                        }
                        resolve(
                            callbackId,
                            buildJsonObject {
                                put("supported", true)
                                put("id", match.id)
                                put("label", match.label)
                                put("state", match.state)
                                put("transport", match.transport)
                            },
                        )
                        return@launch
                    }
                    delay(200)
                }
                throw FastbootExecException(
                    FastbootExecCodes.TIMEOUT,
                    "Timed out waiting for ADB device" + (if (target.isNotBlank()) " '$target'" else ""),
                )
            } catch (e: FastbootExecException) {
                reject(callbackId, e.code, e.message ?: e.code)
            } catch (e: Exception) {
                reject(callbackId, errorCodeOf(e), e.message ?: e.toString())
            }
        }
    }


    // -----------------------------------------------------------------
    // Fastboot APIs
    // -----------------------------------------------------------------

    @JavascriptInterface
    fun fastbootGetActiveDevice(callbackId: String) {
        scope.launch(Dispatchers.IO) {
            try {
                val granted =
                    permissionGate.checkPermission(
                        pluginId = pluginId,
                        pluginName = pluginName,
                        declaredPermissions = declaredPermissions,
                        required = PluginPermission.FASTBOOT,
                    )
                if (!granted) {
                    reject(callbackId, "Permission denied: fastboot")
                    return@launch
                }

                val client = getActiveFastbootClient()
                val device = getActiveFastbootDevice()
                if (client == null || device == null) {
                    resolve(callbackId, buildJsonObject {
                        put("connected", false)
                    })
                } else {
                    resolve(
                        callbackId,
                        buildJsonObject {
                            put("connected", true)
                            put("id", device.id)
                            put("label", device.label)
                            put("deviceName", device.deviceName)
                        },
                    )
                }
            } catch (e: Exception) {
                AppLogger.e("PluginBridge", "fastbootGetActiveDevice failed", e)
                reject(callbackId, e.message ?: e.toString())
            }
        }
    }

    @JavascriptInterface
    fun fastbootRawCommand(
        command: String,
        callbackId: String,
    ) {
        scope.launch(Dispatchers.IO) {
            try {
                val granted =
                    permissionGate.checkPermission(
                        pluginId = pluginId,
                        pluginName = pluginName,
                        declaredPermissions = declaredPermissions,
                        required = PluginPermission.FASTBOOT,
                    )
                if (!granted) {
                    reject(callbackId, "Permission denied: fastboot")
                    return@launch
                }

                resolve(callbackId, dioxOps.rawCommand(command))
            } catch (e: DioxException) {
                reject(callbackId, e.code, e.raw)
            } catch (e: Exception) {
                AppLogger.e("PluginBridge", "fastbootRawCommand failed", e)
                reject(callbackId, e.message ?: e.toString())
            }
        }
    }

    @JavascriptInterface
    fun fastbootGetVariable(
        name: String,
        callbackId: String,
    ) {
        scope.launch(Dispatchers.IO) {
            try {
                val granted =
                    permissionGate.checkPermission(
                        pluginId = pluginId,
                        pluginName = pluginName,
                        declaredPermissions = declaredPermissions,
                        required = PluginPermission.FASTBOOT,
                    )
                if (!granted) {
                    reject(callbackId, "Permission denied: fastboot")
                    return@launch
                }

                resolve(callbackId, buildJsonObject { put("value", dioxOps.getVar(name)) })
            } catch (e: DioxException) {
                reject(callbackId, e.code, e.raw)
            } catch (e: Exception) {
                AppLogger.e("PluginBridge", "fastbootGetVariable failed", e)
                reject(callbackId, e.message ?: e.toString())
            }
        }
    }

    @JavascriptInterface
    fun fastbootGetAllVariables(callbackId: String) {
        scope.launch(Dispatchers.IO) {
            try {
                val granted =
                    permissionGate.checkPermission(
                        pluginId = pluginId,
                        pluginName = pluginName,
                        declaredPermissions = declaredPermissions,
                        required = PluginPermission.FASTBOOT,
                    )
                if (!granted) {
                    reject(callbackId, "Permission denied: fastboot")
                    return@launch
                }

                val client = getActiveFastbootClient()
                if (client == null) {
                    reject(callbackId, "No active fastboot device")
                    return@launch
                }

                val vars = client.getAllVars()
                resolve(
                    callbackId,
                    buildJsonObject {
                        vars.forEach { (k, v) ->
                            put(k, v)
                        }
                    },
                )
            } catch (e: Exception) {
                AppLogger.e("PluginBridge", "fastbootGetAllVariables failed", e)
                reject(callbackId, e.message ?: e.toString())
            }
        }
    }

    @JavascriptInterface
    fun fastbootFlash(
        partition: String,
        safRequestId: String,
        opId: String,
        callbackId: String,
    ) {
        scope.launch(Dispatchers.IO) {
            try {
                val granted =
                    permissionGate.checkPermission(
                        pluginId = pluginId,
                        pluginName = pluginName,
                        declaredPermissions = declaredPermissions,
                        required = PluginPermission.FASTBOOT,
                    )
                if (!granted) {
                    reject(callbackId, "Permission denied: fastboot")
                    return@launch
                }

                val client = getActiveFastbootClient()
                if (client == null) {
                    reject(callbackId, "No active fastboot device")
                    return@launch
                }

                val (pfd, size) = safBridge.resolveFileDescriptorAndSize(safRequestId)
                    ?: run {
                        reject(callbackId, "Invalid or expired safRequestId")
                        return@launch
                    }

                try {
                    if (size <= 0L) {
                        reject(callbackId, "Cannot flash empty file (0 bytes)")
                        return@launch
                    }
                    FastbootTargetChecks.validateFlash(
                        client = client,
                        partition = partition,
                        imageSize = FastbootTargetChecks.expandedSize(pfd.fileDescriptor, size),
                        force = false,
                    )
                    val infoList = mutableListOf<String>()
                    var lastInfo = ""
                    val encodedOpId = Json.encodeToString(String.serializer(), opId)
                    client.flash(
                        partition = partition,
                        fd = pfd.fileDescriptor,
                        size = size,
                        onInfo = { info ->
                            infoList.add(info)
                            lastInfo = info
                            AppLogger.d("PluginBridge", "fastboot flash [$partition]: $info")
                            val encodedInfo = Json.encodeToString(String.serializer(), info)
                            evaluateJs("window.__dioxamine_on_fastboot_info($encodedOpId, $encodedInfo)")
                        },
                        onProgress = { progress ->
                            emitFastbootProgress(opId, progress.current, progress.total, lastInfo)
                        },
                        maxChunkSize = getActiveFastbootDevice()?.maxDownloadSize,
                    )
                    resolve(
                        callbackId,
                        buildJsonObject {
                            put("success", true)
                            put("bytesTransferred", size)
                            put(
                                "info",
                                buildJsonArray {
                                    infoList.forEach { add(it) }
                                },
                            )
                        },
                    )
                } finally {
                    runCatching { pfd.close() }
                }
            } catch (e: FastbootExecException) {
                reject(callbackId, e.code, e.message ?: e.code)
            } catch (e: Exception) {
                AppLogger.e("PluginBridge", "fastbootFlash failed", e)
                reject(callbackId, e.message ?: e.toString())
            }
        }
    }

    @JavascriptInterface
    fun fastbootFlashFile(
        partition: String,
        path: String,
        opId: String,
        callbackId: String,
    ) {
        scope.launch(Dispatchers.IO) {
            try {
                if (!requirePermission(PluginPermission.FASTBOOT, callbackId)) return@launch
                val file = PluginStorage.resolve(context, path)
                if (!isAppSandboxPath(file) && !requirePermission(PluginPermission.STORAGE, callbackId)) return@launch
                if (!file.isFile || file.length() <= 0L) {
                    reject(callbackId, "Cannot flash an empty or missing file: ${file.absolutePath}")
                    return@launch
                }
                var lastInfo = ""
                val result =
                    dioxOps.flashFile(
                        file = file,
                        partition = partition,
                        options = DioxFlashOptions(maxChunkSize = getActiveFastbootDevice()?.maxDownloadSize),
                        onInfo = { info ->
                            lastInfo = info
                            val encodedInfo = Json.encodeToString(String.serializer(), info)
                            val encodedOpId = Json.encodeToString(String.serializer(), opId)
                            evaluateJs("window.__dioxamine_on_fastboot_info($encodedOpId, $encodedInfo)")
                        },
                        onProgress = { progress ->
                            emitFastbootProgress(opId, progress.current, progress.total, lastInfo)
                        },
                    )
                resolve(callbackId, result)
            } catch (e: DioxException) {
                reject(callbackId, e.code, e.raw)
            } catch (e: Exception) {
                AppLogger.e("PluginBridge", "fastbootFlashFile failed", e)
                reject(callbackId, e.message ?: e.toString())
            }
        }
    }

    @JavascriptInterface
    fun fastbootFlashFileOptions(
        partition: String,
        path: String,
        optionsJson: String,
        opId: String,
        callbackId: String,
    ) {
        scope.launch(Dispatchers.IO) {
            try {
                if (!requirePermission(PluginPermission.FASTBOOT, callbackId)) return@launch
                val client =
                    getActiveFastbootClient() ?: throw FastbootExecException(
                        FastbootExecCodes.NO_DEVICE,
                        "No active fastboot device",
                    )
                val options = runCatching { JSONObject(optionsJson.ifBlank { "{}" }) }.getOrDefault(JSONObject())
                val allowedKeys = setOf(
                    "maxChunkSize", "prefixParams", "disableVerity", "disableVerification",
                    "slot", "force", "serial",
                )
                val unknown = options.keys().asSequence().filter { it !in allowedKeys }.toList()
                if (unknown.isNotEmpty()) {
                    throw FastbootExecException(
                        FastbootExecCodes.UNSUPPORTED_ARG,
                        "Unsupported flashFile option(s): ${unknown.joinToString(", ")}",
                    )
                }
                if (options.has("serial") && options.optString("serial").isNotBlank()) {
                    // Delegate to the shared device selection path for consistency.
                    val serialValue = options.optString("serial")
                    val device = deviceControls.listFastbootDevices().firstOrNull {
                        it.id == serialValue || it.deviceName == serialValue || it.label == serialValue
                    } ?: throw FastbootExecException(FastbootExecCodes.NO_DEVICE, "No fastboot device matched '$serialValue'")
                    deviceControls.selectFastbootDevice(device.id)
                }
                val argv = buildList {
                    when (val rawPrefix = options.opt("prefixParams")) {
                        null -> Unit
                        is org.json.JSONArray -> {
                            for (i in 0 until rawPrefix.length()) add(rawPrefix.optString(i))
                        }
                        else -> {
                            val singlePrefix = rawPrefix.toString()
                            if (singlePrefix.isNotBlank()) addAll(FastbootArgvParser.tokenize(singlePrefix))
                        }
                    }
                    if (options.optBoolean("disableVerity", false)) add("--disable-verity")
                    if (options.optBoolean("disableVerification", false)) add("--disable-verification")
                    if (options.optBoolean("force", false)) add("--force")
                    val rawChunk: Any? = options.opt("maxChunkSize")
                    if (rawChunk != null && rawChunk.toString().isNotBlank()) {
                        val chunkValue =
                            when (rawChunk) {
                                is Number -> rawChunk.toLong()
                                is String -> FastbootArgvParser.parseSize(rawChunk)
                                else -> FastbootArgvParser.parseSize(rawChunk.toString())
                            }
                        if (chunkValue > 0) add("-S${chunkValue}")
                    }
                    options.optString("slot", "").takeIf { it.isNotBlank() }?.let { add("--slot=$it") }
                }
                val flags = FastbootArgvParser.parseLeadingFlags(argv).first
                val file = resolveFlashFile(path)
                val plan = FastbootPlan(
                    steps = listOf(
                        FastbootStep.Flash(
                            partition = partition,
                            file = file.absolutePath,
                            disableVerity = flags.disableVerity,
                            disableVerification = flags.disableVerification,
                            force = flags.force,
                        ),
                    ),
                    slot = flags.slot,
                    chunkSize = flags.chunkSize ?: parseRawChunkSize(options),
                    serial = flags.serial,
                    warnings = flags.warnings,
                )
                val expanded =
                    try {
                        FastbootSlotResolver.partitionsFor(client, partition, flags.slot).map { targetPartition ->
                            FastbootStep.Flash(
                                partition = targetPartition,
                                file = file.absolutePath,
                                disableVerity = flags.disableVerity,
                                disableVerification = flags.disableVerification,
                                force = flags.force,
                            )
                        }
                    } catch (e: FastbootExecException) {
                        reject(callbackId, e.code, e.message ?: e.code)
                        return@launch
                    }
                val stdout = StringBuilder()
                val stderr = StringBuilder()
                fastbootOperationMutex.withLock {
                    if (flags.serial != null) resolveExecDevice(plan, requireConnected = true)
                    if (plan.serial != null && flags.serial == null) {
                        resolveExecDevice(plan, requireConnected = true)
                    }
                    fastbootCancelRequested = false
                    for (step in expanded) {
                        if (fastbootCancelRequested) {
                            throw FastbootExecException(FastbootExecCodes.CANCELLED, "Operation cancelled")
                        }
                        applyVerityPatch(step, client, file, opId, plan.chunkSize, stdout, stderr)
                    }
                }
                resolve(
                    callbackId,
                    buildJsonObject {
                        put("success", true)
                        put("bytesTransferred", file.length())
                        put("warnings", buildString { append(plan.warnings.joinToString("\n") { "WARNING: $it" }); append(stdout); append(stderr) })
                    },
                )
            } catch (e: FastbootExecException) {
                reject(callbackId, e.code, e.message ?: e.code)
            } catch (e: Exception) {
                AppLogger.e("PluginBridge", "fastbootFlashFileOptions failed", e)
                reject(callbackId, errorCodeOf(e), e.message ?: e.toString())
            }
        }
    }

    private fun parseRawChunkSize(options: JSONObject): Long? {
        if (!options.has("maxChunkSize") || options.isNull("maxChunkSize")) return null
        val raw: Any? = options.opt("maxChunkSize")
        val value: Long? =
            when (raw) {
                is Number -> raw.toLong()
                is String -> runCatching { FastbootArgvParser.parseSize(raw) }.getOrNull()
                else -> runCatching { FastbootArgvParser.parseSize(raw.toString()) }.getOrNull()
            }
        return value?.takeIf { it > 0L }
    }

    @JavascriptInterface
    fun fastbootBootFileOptions(
        path: String,
        optionsJson: String,
        opId: String,
        callbackId: String,
    ) {
        scope.launch(Dispatchers.IO) {
            try {
                if (!requirePermission(PluginPermission.FASTBOOT, callbackId)) return@launch
                val options = runCatching { JSONObject(optionsJson.ifBlank { "{}" }) }.getOrDefault(JSONObject())
                val allowedBootKeys = setOf("base", "cmdline", "dtb", "ramdisk", "serial")
                val unknownBootKeys = options.keys().asSequence().filter { it !in allowedBootKeys }.toList()
                if (unknownBootKeys.isNotEmpty()) {
                    throw FastbootExecException(
                        FastbootExecCodes.UNSUPPORTED_ARG,
                        "Unsupported bootFile option(s): ${unknownBootKeys.joinToString(", ")}",
                    )
                }
                var bootOptions = BootImageOptions()
                if (options.has("base") && options.optString("base").isNotBlank()) {
                    val raw = options.optString("base").trim().removePrefix("0x").removePrefix("0X")
                    val value = raw.toLongOrNull(16)
                        ?: throw FastbootExecException(
                            FastbootExecCodes.INVALID_ARGUMENT,
                            "Invalid bootFile base value '${options.optString("base")}'",
                        )
                    bootOptions = bootOptions.copy(base = value)
                }
                if (options.has("cmdline") && options.optString("cmdline").isNotBlank()) {
                    bootOptions = bootOptions.copy(cmdline = options.optString("cmdline"))
                }
                if (options.has("dtb") && options.optString("dtb").isNotBlank()) {
                    bootOptions = bootOptions.copy(dtbPath = options.optString("dtb"))
                }
                if (options.has("ramdisk") && options.optString("ramdisk").isNotBlank()) {
                    bootOptions = bootOptions.copy(ramdiskPath = options.optString("ramdisk"))
                }
                val serial = options.optString("serial", "").trim()
                if (serial.isNotEmpty()) {
                    val device = deviceControls.listFastbootDevices().firstOrNull {
                        it.id == serial || it.deviceName == serial || it.label == serial
                    } ?: throw FastbootExecException(FastbootExecCodes.NO_DEVICE, "No fastboot device matched '$serial'")
                    deviceControls.selectFastbootDevice(device.id)
                    val deadline = System.currentTimeMillis() + 20_000
                    while (System.currentTimeMillis() < deadline) {
                        val current = deviceControls.getActiveFastbootDeviceId()
                        val active = deviceControls.listFastbootDevices().firstOrNull { it.id == current }
                        if (current == device.id && active?.connected == true) break
                        delay(200)
                    }
                    if (deviceControls.getActiveFastbootDeviceId() != device.id) {
                        throw FastbootExecException(FastbootExecCodes.NO_DEVICE, "Failed to switch to fastboot device '${device.id}'")
                    }
                }
                val client =
                    getActiveFastbootClient() ?: throw FastbootExecException(
                        FastbootExecCodes.NO_DEVICE,
                        "No active fastboot device",
                    )
                val file = resolveFlashFile(path)
                val bytesTransferred =
                    fastbootOperationMutex.withLock {
                        fastbootCancelRequested = false
                        executeBoot(FastbootStep.Boot(file.absolutePath, options = bootOptions), client, opId).second
                    }
                resolve(
                    callbackId,
                    buildJsonObject {
                        put("success", true)
                        put("bytesTransferred", bytesTransferred)
                    },
                )
            } catch (e: FastbootExecException) {
                reject(callbackId, e.code, e.message ?: e.code)
            } catch (e: Exception) {
                reject(callbackId, errorCodeOf(e), e.message ?: e.toString())
            }
        }
    }

    @JavascriptInterface
    fun fastbootBootFile(
        path: String,
        opId: String,
        callbackId: String,
    ) {
        scope.launch(Dispatchers.IO) {
            try {
                if (!requirePermission(PluginPermission.FASTBOOT, callbackId)) return@launch
                val file = PluginStorage.resolve(context, path)
                if (!isAppSandboxPath(file) && !requirePermission(PluginPermission.STORAGE, callbackId)) return@launch
                if (!file.isFile || file.length() <= 0L) {
                    reject(callbackId, "Cannot boot an empty or missing file: ${file.absolutePath}")
                    return@launch
                }
                var lastInfo = ""
                val result =
                    dioxOps.bootFile(
                        file = file,
                        onInfo = { info ->
                            lastInfo = info
                            val encodedInfo = Json.encodeToString(String.serializer(), info)
                            val encodedOpId = Json.encodeToString(String.serializer(), opId)
                            evaluateJs("window.__dioxamine_on_fastboot_info($encodedOpId, $encodedInfo)")
                        },
                        onProgress = { progress ->
                            emitFastbootProgress(opId, progress.current, progress.total, lastInfo)
                        },
                    )
                resolve(callbackId, result)
            } catch (e: DioxException) {
                reject(callbackId, e.code, e.raw)
            } catch (e: Exception) {
                AppLogger.e("PluginBridge", "fastbootBootFile failed", e)
                reject(callbackId, e.message ?: e.toString())
            }
        }
    }

    @JavascriptInterface
    fun fastbootBoot(
        safRequestId: String,
        opId: String,
        callbackId: String,
    ) {
        scope.launch(Dispatchers.IO) {
            try {
                val granted =
                    permissionGate.checkPermission(
                        pluginId = pluginId,
                        pluginName = pluginName,
                        declaredPermissions = declaredPermissions,
                        required = PluginPermission.FASTBOOT,
                    )
                if (!granted) {
                    reject(callbackId, "Permission denied: fastboot")
                    return@launch
                }

                val client = getActiveFastbootClient()
                if (client == null) {
                    reject(callbackId, "No active fastboot device")
                    return@launch
                }

                val (pfd, size) = safBridge.resolveFileDescriptorAndSize(safRequestId)
                    ?: run {
                        reject(callbackId, "Invalid or expired safRequestId")
                        return@launch
                    }

                try {
                    if (size <= 0L) {
                        reject(callbackId, "Cannot boot empty file (0 bytes)")
                        return@launch
                    }
                    val infoList = mutableListOf<String>()
                    var lastInfo = ""
                    val encodedOpId = Json.encodeToString(String.serializer(), opId)
                    client.boot(
                        fd = pfd.fileDescriptor,
                        size = size,
                        onInfo = { info ->
                            infoList.add(info)
                            lastInfo = info
                            AppLogger.d("PluginBridge", "fastboot boot: $info")
                            val encodedInfo = Json.encodeToString(String.serializer(), info)
                            evaluateJs("window.__dioxamine_on_fastboot_info($encodedOpId, $encodedInfo)")
                        },
                        onProgress = { progress ->
                            emitFastbootProgress(opId, progress.current, progress.total, lastInfo)
                        },
                    )
                    resolve(
                        callbackId,
                        buildJsonObject {
                            put("success", true)
                            put("bytesTransferred", size)
                            put(
                                "info",
                                buildJsonArray {
                                    infoList.forEach { add(it) }
                                },
                            )
                        },
                    )
                } finally {
                    runCatching { pfd.close() }
                }
            } catch (e: Exception) {
                AppLogger.e("PluginBridge", "fastbootBoot failed", e)
                reject(callbackId, e.message ?: e.toString())
            }
        }
    }

    @JavascriptInterface
    fun fastbootStage(
        safRequestId: String,
        opId: String,
        callbackId: String,
    ) {
        scope.launch(Dispatchers.IO) {
            try {
                val granted =
                    permissionGate.checkPermission(
                        pluginId = pluginId,
                        pluginName = pluginName,
                        declaredPermissions = declaredPermissions,
                        required = PluginPermission.FASTBOOT,
                    )
                if (!granted) {
                    reject(callbackId, "Permission denied: fastboot")
                    return@launch
                }

                val client = getActiveFastbootClient()
                if (client == null) {
                    reject(callbackId, "No active fastboot device")
                    return@launch
                }

                val (pfd, size) = safBridge.resolveFileDescriptorAndSize(safRequestId)
                    ?: run {
                        reject(callbackId, "Invalid or expired safRequestId")
                        return@launch
                    }

                try {
                    if (size <= 0L) {
                        reject(callbackId, "Cannot stage empty file (0 bytes)")
                        return@launch
                    }
                    val encodedOpId = Json.encodeToString(String.serializer(), opId)
                    val result = client.stage(
                        fd = pfd.fileDescriptor,
                        size = size,
                        onProgress = { progress ->
                            emitFastbootProgress(opId, progress.current, progress.total, "")
                        },
                    )
                    resolve(
                        callbackId,
                        buildJsonObject {
                            put("success", true)
                            put("bytesTransferred", size)
                            put("response", result.response)
                            put(
                                "info",
                                buildJsonArray {
                                    result.info.forEach { add(it) }
                                },
                            )
                        },
                    )
                } finally {
                    runCatching { pfd.close() }
                }
            } catch (e: Exception) {
                AppLogger.e("PluginBridge", "fastbootStage failed", e)
                reject(callbackId, e.message ?: e.toString())
            }
        }
    }

    @JavascriptInterface
    fun fastbootStageData(
        dataBase64: String,
        opId: String,
        callbackId: String,
    ) {
        scope.launch(Dispatchers.IO) {
            try {
                val granted =
                    permissionGate.checkPermission(
                        pluginId = pluginId,
                        pluginName = pluginName,
                        declaredPermissions = declaredPermissions,
                        required = PluginPermission.FASTBOOT,
                    )
                if (!granted) {
                    reject(callbackId, "Permission denied: fastboot")
                    return@launch
                }

                val client = getActiveFastbootClient()
                if (client == null) {
                    reject(callbackId, "No active fastboot device")
                    return@launch
                }

                if (dataBase64.length > MAX_STAGE_DATA_BASE64_LENGTH) {
                    reject(
                        callbackId,
                        "Base64 payload exceeds maximum in-memory stage limit (16MB). Use fastboot.stage() with SAF for large images.",
                    )
                    return@launch
                }

                val bytes = try {
                    Base64.decode(dataBase64, Base64.DEFAULT)
                } catch (e: Exception) {
                    reject(callbackId, "Invalid base64 payload: ${e.message}")
                    return@launch
                }

                if (bytes.isEmpty()) {
                    reject(callbackId, "Cannot stage empty data (0 bytes)")
                    return@launch
                }

                val encodedOpId = Json.encodeToString(String.serializer(), opId)
                val result = client.stage(
                    image = bytes,
                    onProgress = { progress ->
                        emitFastbootProgress(opId, progress.current, progress.total, "")
                    },
                )
                resolve(
                    callbackId,
                    buildJsonObject {
                        put("success", true)
                        put("bytesTransferred", bytes.size.toLong())
                        put("response", result.response)
                        put(
                            "info",
                            buildJsonArray {
                                result.info.forEach { add(it) }
                            },
                        )
                    },
                )
            } catch (e: Exception) {
                AppLogger.e("PluginBridge", "fastbootStageData failed", e)
                reject(callbackId, e.message ?: e.toString())
            }
        }
    }

    @JavascriptInterface
    fun fastbootReboot(
        target: String,
        callbackId: String,
    ) {
        scope.launch(Dispatchers.IO) {
            try {
                if (!requirePermission(PluginPermission.FASTBOOT, callbackId)) return@launch
                resolve(callbackId, dioxOps.reboot(target))
            } catch (e: DioxException) {
                reject(callbackId, e.code, e.raw)
            } catch (e: Exception) {
                AppLogger.e("PluginBridge", "fastbootReboot failed", e)
                reject(callbackId, e.message ?: e.toString())
            }
        }
    }

    @JavascriptInterface
    fun requestTempFile(callbackId: String) {
        tempFileBridge.requestTempFile(callbackId)
    }

    @JavascriptInterface
    fun writeTempFileChunk(token: String, base64Chunk: String, callbackId: String) {
        tempFileBridge.writeTempFileChunk(token, base64Chunk, callbackId)
    }

    @JavascriptInterface
    fun readTempFileChunk(token: String, offset: Long, length: Int, callbackId: String) {
        tempFileBridge.readTempFileChunk(token, offset, length, callbackId)
    }

    @JavascriptInterface
    fun getTempFileSize(token: String, callbackId: String) {
        tempFileBridge.getTempFileSize(token, callbackId)
    }

    @JavascriptInterface
    fun deleteTempFile(token: String, callbackId: String) {
        tempFileBridge.deleteTempFile(token, callbackId)
    }
}
