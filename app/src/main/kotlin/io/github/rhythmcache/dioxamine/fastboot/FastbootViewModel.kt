package io.github.rhythmcache.dioxamine.fastboot

import android.content.Context
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbManager
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.rhythmcache.dioxamine.core.AndroidUsbFastbootTransport
import io.github.rhythmcache.dioxamine.core.DeviceTransport
import io.github.rhythmcache.dioxamine.core.UsbFastbootTransport
import io.github.rhythmcache.dioxamine.core.UsbHelper
import io.github.rhythmcache.dioxamine.dsh.DioxOps
import io.github.rhythmcache.fastboot.FastbootClient
import io.github.rhythmcache.fastboot.FastbootConnection
import io.github.rhythmcache.fastboot.FastbootException
import io.github.rhythmcache.fastboot.Progress
import io.github.rhythmcache.fastboot.TcpFastbootTransport
import io.github.rhythmcache.fastboot.sparse.FileChannelSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.FileDescriptor
import java.io.FileOutputStream
import java.io.RandomAccessFile

private data class FastbootSession(
    val deviceId: String,
    val client: FastbootClient,
)

class FastbootViewModel : ViewModel() {

    var devices = mutableStateMapOf<String, FastbootDevice>()
        private set

    private var session: FastbootSession? by mutableStateOf<FastbootSession?>(null)
    val connectedDeviceId: String? get() = session?.deviceId
    val isConnected: Boolean get() = session != null

    var maxDownloadSize by mutableStateOf<Long?>(null)
        private set

    fun activeClient(): FastbootClient? = session?.client

    val logs = mutableStateListOf<LogEntry>()

    var isBusy by mutableStateOf(false)
        private set
    var currentOperation by mutableStateOf<String?>(null)
        private set
    var currentProgress by mutableStateOf<Progress?>(null)
        private set
    var lastOperationStatus by mutableStateOf<OperationStatus>(OperationStatus.Idle)
        private set

    fun clearOperationStatus() {
        lastOperationStatus = OperationStatus.Idle
    }

    /** Interrupts the current blocking fastboot operation by aborting its transport. */
    fun cancelOperation() {
        session?.client?.cancelCurrentOperation()
        log(LogLevel.SYSTEM, "Cancel requested; the fastboot connection will be reset")
    }

    private var connections = mutableMapOf<String, Pair<UsbManager, UsbDevice>>()
    private var connectJob: Job? = null
    private var pendingConnectDeviceId: String? = null

    // Share the process-wide fastboot lock with the plugin and DSH bridges. A
    // flash is a multi-step download → flash sequence; two entry points must
    // never interleave their steps on the same device.
    private val commandMutex = DioxOps.fastbootMutex

    init {
        viewModelScope.launch {
            while (isActive) {
                delay(5000)
                val currentSession = session
                if (currentSession != null && currentSession.deviceId.startsWith("tcp:") && !isBusy) {
                    if (!commandMutex.tryLock()) {
                        continue
                    }
                    try {
                        val isAlive = withTimeoutOrNull(10_000) {
                            withContext(Dispatchers.IO) {
                                try {
                                    currentSession.client.getVar("version")
                                    true
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: FastbootException.Io) {
                                    false
                                } catch (_: Exception) {
                                    // Device replied (even with FAIL): socket is alive
                                    true
                                }
                            }
                        }
                        if (session === currentSession) {
                            if (isAlive == null) {
                                log(LogLevel.SYSTEM, "TCP connection lost (timeout): ${currentSession.deviceId}")
                                closeSession()
                            } else if (!isAlive) {
                                log(LogLevel.SYSTEM, "TCP connection lost: ${currentSession.deviceId}")
                                closeSession()
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } finally {
                        commandMutex.unlock()
                    }
                }
            }
        }
    }

    // -----------------------------------------------------------------
    // USB device presence
    // -----------------------------------------------------------------

    fun onDeviceDetected(usbManager: UsbManager, device: UsbDevice) {
        val serial = runCatching { device.serialNumber }.getOrNull() ?: device.deviceName
        val defaultLabel = (runCatching { device.productName }.getOrNull() ?: device.deviceName).ifBlank { serial }
        val id = "fastboot:$serial"

        UsbHelper.registerFastbootDeviceMapping(device.deviceName, id)
        connections[id] = usbManager to device
        devices[id] = FastbootDevice(id = id, label = defaultLabel, deviceName = device.deviceName)
        log(LogLevel.SYSTEM, "Device detected: $defaultLabel ($id)")

        if (session == null) connect(id)
    }

    fun onDeviceDisconnected(id: String) {
        devices.remove(id)
        connections.remove(id)
        if (session?.deviceId == id || pendingConnectDeviceId == id) {
            log(LogLevel.SYSTEM, "Device disconnected: $id")
            closeSession()
        }
    }

    // -----------------------------------------------------------------
    // Session lifecycle
    // -----------------------------------------------------------------

    private suspend fun onConnected(deviceId: String, client: FastbootClient, connectionLabel: String) {
        val reported = withContext(Dispatchers.IO) {
            runCatching { client.getMaxDownloadSize() }.getOrNull()
        }
        currentCoroutineContext().ensureActive()
        val newSession = FastbootSession(deviceId, client)
        session = newSession
        if (pendingConnectDeviceId == deviceId) {
            pendingConnectDeviceId = null
        }
        maxDownloadSize = reported
        devices[deviceId]?.let { dev ->
            devices[deviceId] = dev.copy(maxDownloadSize = reported)
        }
        log(LogLevel.SYSTEM, "Connected to $connectionLabel")
        if (reported != null) {
            log(LogLevel.INFO, "Max download size: ${reported / (1024 * 1024)} MB ($reported bytes)")
        } else {
            log(LogLevel.INFO, "Device did not report max download size; sending raw images as-is (AOSP behavior)")
        }
    }

    fun connect(deviceId: String) {
        if (session?.deviceId == deviceId) return
        closeSession()
        pendingConnectDeviceId = deviceId

        if (deviceId.startsWith("tcp:")) {
            val endpoint = deviceId.removePrefix("tcp:")
            val host = endpoint.substringBeforeLast(":")
            val port = endpoint.substringAfterLast(":").toIntOrNull() ?: TcpFastbootTransport.DEFAULT_PORT
            log(LogLevel.SYSTEM, "Connecting to Fastboot over TCP $host:$port...")
            connectJob = viewModelScope.launch {
                var clientToClose: FastbootClient? = null
                try {
                    val client = withContext(Dispatchers.IO) {
                        val c = FastbootClient.connectTcp(host, port)
                        clientToClose = c
                        c
                    }
                    onConnected(deviceId, client, "$host:$port")
                    clientToClose = null
                } catch (e: CancellationException) {
                    withContext(NonCancellable + Dispatchers.IO) {
                        runCatching { clientToClose?.close() }
                    }
                    throw e
                } catch (e: Exception) {
                    withContext(NonCancellable + Dispatchers.IO) {
                        runCatching { clientToClose?.close() }
                    }
                    if (pendingConnectDeviceId == deviceId) {
                        pendingConnectDeviceId = null
                        log(LogLevel.ERROR, "Connect to $host:$port failed: ${e.message}")
                    }
                }
            }
            return
        }

        val (usbManager, usbDevice) = connections[deviceId] ?: run {
            log(LogLevel.ERROR, "Cannot connect: device $deviceId no longer present")
            pendingConnectDeviceId = null
            return
        }
        connectJob = viewModelScope.launch {
            var clientToClose: FastbootClient? = null
            try {
                val client = withContext(Dispatchers.IO) {
                    val iface = UsbFastbootTransport.findFastbootInterface(usbDevice)
                        ?: throw FastbootException.Io("No fastboot interface found on device")
                    val (inEp, outEp) = UsbFastbootTransport.findFastbootEndpoints(iface)
                        ?: throw FastbootException.Io("No fastboot endpoints found on interface")

                    val usbConnection: UsbDeviceConnection = usbManager.openDevice(usbDevice)
                        ?: throw FastbootException.Io("Failed to open USB device")
                    if (!usbConnection.claimInterface(iface, true)) {
                        usbConnection.close()
                        throw FastbootException.Io("Failed to claim USB interface")
                    }

                    val transport = AndroidUsbFastbootTransport(usbConnection, iface, inEp, outEp)
                    val c = FastbootClient(FastbootConnection(transport))
                    clientToClose = c
                    c
                }
                onConnected(deviceId, client, deviceId)
                clientToClose = null
            } catch (e: CancellationException) {
                withContext(NonCancellable + Dispatchers.IO) {
                    runCatching { clientToClose?.close() }
                }
                throw e
            } catch (e: Exception) {
                withContext(NonCancellable + Dispatchers.IO) {
                    runCatching { clientToClose?.close() }
                }
                if (pendingConnectDeviceId == deviceId) {
                    pendingConnectDeviceId = null
                    log(LogLevel.ERROR, "Connect failed: ${e.message}")
                }
            }
        }
    }

    fun connectTcp(host: String, port: Int = TcpFastbootTransport.DEFAULT_PORT) {
        val id = "tcp:$host:$port"
        val label = "$host:$port"
        devices.getOrPut(id) {
            FastbootDevice(
                id = id,
                label = label,
                deviceName = label,
                transport = DeviceTransport.TCP,
            )
        }
        connect(id)
    }

    fun forgetTcpDevice(id: String) {
        if (session?.deviceId == id || pendingConnectDeviceId == id) {
            closeSession()
        }
        devices.remove(id)
    }

    fun closeSession() {
        connectJob?.cancel()
        connectJob = null
        pendingConnectDeviceId = null
        val currentClient = session?.client
        session = null
        maxDownloadSize = null
        if (currentClient != null) {
            CoroutineScope(Dispatchers.IO).launch {
                runCatching { currentClient.close() }
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        closeSession()
    }

    // -----------------------------------------------------------------
    // Logging
    // -----------------------------------------------------------------

    private fun log(level: LogLevel, text: String) {
        logs.add(LogEntry(level = level, text = text))
    }

    fun clearLogs() = logs.clear()

    fun showShellHelp() {
        log(LogLevel.SYSTEM, FastbootCommandParser.HELP_TEXT)
    }

    // -----------------------------------------------------------------
    // Core action runner — every command funnels through this
    // -----------------------------------------------------------------

    private fun run(
        commandLabel: String,
        opLabel: String,
        block: suspend (FastbootClient, onInfo: (String) -> Unit, onProgress: (Progress) -> Unit) -> String?,
    ): Job {
        val client = activeClient()
        if (client == null) {
            log(LogLevel.ERROR, "No device connected")
            lastOperationStatus = OperationStatus.Failed(opLabel, "No device connected")
            return viewModelScope.launch { }
        }
        log(LogLevel.COMMAND, commandLabel)
        isBusy = true
        currentOperation = opLabel
        currentProgress = null
        lastOperationStatus = OperationStatus.Running(opLabel)
        return viewModelScope.launch {
            try {
                commandMutex.withLock {
                    if (session?.client !== client) {
                        throw FastbootException.Io("Connection closed")
                    }
                    val result = block(
                        client,
                        { info -> log(LogLevel.INFO, info) },
                        { progress -> currentProgress = progress },
                    )
                    if (result != null) log(LogLevel.RESULT, result)
                    log(LogLevel.RESULT, "OKAY")
                    lastOperationStatus = OperationStatus.Success(opLabel, result)
                }
            } catch (e: FastbootExecException) {
                val msg = e.message ?: e.code
                log(LogLevel.ERROR, msg)
                lastOperationStatus = OperationStatus.Failed(opLabel, msg)
            } catch (e: FastbootException) {
                val msg = e.message ?: e.toString()
                log(LogLevel.ERROR, msg)
                lastOperationStatus = OperationStatus.Failed(opLabel, msg)
                if (e is FastbootException.Io && session?.deviceId?.startsWith("tcp:") == true) {
                    closeSession()
                }
            } catch (e: Exception) {
                val msg = e.message ?: "Unexpected error"
                log(LogLevel.ERROR, "Unexpected error: $msg")
                lastOperationStatus = OperationStatus.Failed(opLabel, msg)
            } finally {
                isBusy = false
                currentOperation = null
                currentProgress = null
            }
        }
    }

    // -----------------------------------------------------------------
    // Actions — Reboot
    // -----------------------------------------------------------------

    fun reboot(target: FastbootClient.RebootTarget) = run(
        commandLabel = "reboot (${target.name.lowercase()})",
        opLabel = "Rebooting",
    ) { client, onInfo, _ -> client.reboot(target, onInfo = onInfo); null }

    fun rebootTo(customTarget: String) = run(
        commandLabel = "reboot-$customTarget",
        opLabel = "Rebooting",
    ) { client, onInfo, _ -> client.reboot(customTarget, onInfo = onInfo); null }

    fun continueBoot() = run("continue", "Continuing boot") { client, onInfo, _ ->
        client.continueBoot(onInfo = onInfo); null
    }

    fun shutdown() = run("shutdown", "Shutting down") { client, onInfo, _ ->
        client.shutdown(onInfo = onInfo); null
    }

    // -----------------------------------------------------------------
    // Actions — Flash / Boot (shared by dedicated screens AND the shell)
    // -----------------------------------------------------------------

    fun flashImage(
        partition: String,
        fd: FileDescriptor,
        size: Long,
        displayName: String,
        slot: String? = null,
        force: Boolean = false,
    ) = run(
        commandLabel = "flash $partition ($displayName, $size bytes)",
        opLabel = "Flashing $partition",
    ) { client, onInfo, onProgress ->
        val targets = FastbootSlotResolver.partitionsFor(client, partition, slot)
        val imageSize = FastbootTargetChecks.expandedSize(fd, size)
        targets.forEach { target ->
            FastbootTargetChecks.validateFlash(
                client = client,
                partition = target,
                imageSize = imageSize,
                force = force,
                onInfo = onInfo,
            )
            client.flash(
                partition = target,
                fd = fd,
                size = size,
                onInfo = onInfo,
                onProgress = onProgress,
                // Let the client query the current max-download-size for each
                // operation; bootloader and fastbootd can report different values.
                maxChunkSize = null,
            )
        }
        null
    }

    /**
     * File-backed flash with optional vbmeta flag patching. Used by the UI when
     * --disable-verity / --disable-verification needs a seekable temp copy;
     * the DioxOps path uses the same VbmetaPatcher semantics.
     */
    fun flashImageFile(
        partition: String,
        file: File,
        displayName: String,
        slot: String? = null,
        force: Boolean = false,
        disableVerity: Boolean = false,
        disableVerification: Boolean = false,
    ) = run(
        commandLabel = "flash $partition ($displayName, ${file.length()} bytes)",
        opLabel = "Flashing $partition",
    ) { client, onInfo, onProgress ->
        val targets = FastbootSlotResolver.partitionsFor(client, partition, slot)
        val imageSize = FastbootTargetChecks.expandedSize(file)
        var patchPlan: VbmetaPatcher.PatchPlan.Apply? = null
        if (disableVerity || disableVerification) {
            val applies =
                VbmetaPatcher.isVbmetaPartition(partition) ||
                    (VbmetaPatcher.isBootPartition(partition) && !hasVbmetaPartition(client))
            if (applies) {
                when (val plan = VbmetaPatcher.planPatch(file, disableVerity, disableVerification)) {
                    is VbmetaPatcher.PatchPlan.Apply -> {
                        patchPlan = plan
                        onInfo("WARNING: patched vbmeta flags on $partition")
                    }
                    is VbmetaPatcher.PatchPlan.Unchanged ->
                        onInfo("WARNING: --disable-verity/--disable-verification requested but ${plan.reason}")
                }
            } else {
                onInfo("WARNING: --disable-verity/--disable-verification only apply to vbmeta partitions; flashing $partition unchanged")
            }
        }
        targets.forEach { target ->
            FastbootTargetChecks.validateFlash(
                client = client,
                partition = target,
                imageSize = imageSize,
                force = force,
                onInfo = onInfo,
            )
            val activePlan = patchPlan
            if (activePlan != null) {
                RandomAccessFile(file, "r").use { raf ->
                    client.flash(
                        partition = target,
                        source = VbmetaPatchedSource(FileChannelSource(raf.channel, raf.length()), activePlan.patches),
                        onInfo = onInfo,
                        onProgress = onProgress,
                        maxChunkSize = null,
                    )
                }
            } else {
                client.flash(
                    partition = target,
                    file = file,
                    onInfo = onInfo,
                    onProgress = onProgress,
                    maxChunkSize = null,
                )
            }
        }
        null
    }

    private suspend fun hasVbmetaPartition(client: FastbootClient): Boolean {
        for (name in listOf("vbmeta", "vbmeta_a", "vbmeta_b")) {
            if (client.getPartitionType(name) != null) return true
        }
        return false
    }

    fun bootImage(fd: FileDescriptor, size: Long, displayName: String) = run(
        commandLabel = "boot ($displayName, $size bytes)",
        opLabel = "Booting image",
    ) { client, onInfo, onProgress ->
        client.boot(fd, size, onInfo = onInfo, onProgress = onProgress); null
    }

    fun stageImage(fd: FileDescriptor, size: Long, displayName: String) = run(
        commandLabel = "stage ($displayName, $size bytes)",
        opLabel = "Staging image",
    ) { client, _, onProgress ->
        val result = client.stage(fd, size, onProgress = onProgress)
        result.response.ifBlank { null }
    }

    // -----------------------------------------------------------------
    // Actions — Fetch (device -> local file, via SAF "create document")
    // -----------------------------------------------------------------

    /**
     * [context] is only used to open the SAF-picked destination Uri for writing; it's passed
     * in per-call from the Composable rather than held by the ViewModel.
     */
    fun fetchPartition(context: Context, partition: String, destUri: Uri) = run(
    commandLabel = "fetch $partition",
    opLabel = "Fetching $partition",
) { client, _, onProgress ->
    context.contentResolver.openFileDescriptor(destUri, "w")?.use { pfd ->
        FileOutputStream(pfd.fileDescriptor).use { out ->
            client.fetchPartition(
                partition = partition,
                sink = { data, length -> out.write(data, 0, length) },
                onProgress = onProgress,
            )
        }
    } ?: throw FastbootException.Io("Could not open destination file for writing")
    null
}

    // -----------------------------------------------------------------
    // Actions — Lock state
    // -----------------------------------------------------------------

    fun setLockMode(mode: FastbootClient.LockMode) = run(mode.wire, "Updating lock state") { client, _, _ ->
        client.setLockMode(mode); null
    }

    fun getUnlockAbility() = run("flashing get_unlock_ability", "Checking unlock ability") { client, _, _ ->
        val allowed = client.flashingGetUnlockAbility()
        "unlock_ability: ${if (allowed) "1 (allowed)" else "0 (not allowed)"}"
    }

    // -----------------------------------------------------------------
    // Actions — Variables
    // -----------------------------------------------------------------

    fun getVar(key: String) = run("getvar:$key", "Reading $key") { client, _, _ ->
        "$key: ${client.getVar(key)}"
    }

    fun getAllVars() = run("getvar:all", "Reading all variables") { client, _, _ ->
        client.getAllVars().entries.joinToString("\n") { (k, v) -> "$k: $v" }
    }

    // -----------------------------------------------------------------
    // Actions — Raw / shell passthrough
    // -----------------------------------------------------------------

    /** Entry point for anything typed in the shell tab that isn't a file/save command. */
    fun runShellCommand(wireCommand: String, displayLabel: String) = run(
        commandLabel = displayLabel,
        opLabel = "Running command",
    ) { client, onInfo, _ ->
        client.rawCommand(wireCommand, onInfo = onInfo).response.ifBlank { null }
    }
}
