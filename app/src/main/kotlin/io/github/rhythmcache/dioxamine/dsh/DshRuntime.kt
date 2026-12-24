package io.github.rhythmcache.dioxamine.dsh

import android.content.Context
import io.github.rhythmcache.adb.AdbClient
import io.github.rhythmcache.dioxamine.adb.AdbViewModel
import io.github.rhythmcache.dioxamine.core.ConnectionState
import io.github.rhythmcache.dioxamine.core.DeviceConnection
import io.github.rhythmcache.dioxamine.fastboot.FastbootDevice
import io.github.rhythmcache.dioxamine.fastboot.FastbootViewModel
import io.github.rhythmcache.dioxamine.plugin.AdbDeviceSnapshot
import io.github.rhythmcache.dioxamine.plugin.FastbootDeviceSnapshot
import io.github.rhythmcache.dioxamine.plugin.PluginDeviceControls
import io.github.rhythmcache.dioxamine.plugin.PluginStorage
import io.github.rhythmcache.fastboot.FastbootClient
import java.io.File

/**
 * Process-level provider registry. MainActivity wires the shared ViewModels in
 * when its composition is alive; the foreground service can then reuse the
 * exact same ADB/Fastboot sessions without owning a second USB stack.
 */
object DshRuntime {
    @Volatile
    private var adbClientProvider: (() -> AdbClient?)? = null

    @Volatile
    private var adbDeviceProvider: (() -> DeviceConnection?)? = null

    @Volatile
    private var fastbootClientProvider: (() -> FastbootClient?)? = null

    @Volatile
    private var fastbootDeviceProvider: (() -> FastbootDevice?)? = null

    @Volatile
    private var controls: PluginDeviceControls = PluginDeviceControls()

    fun register(
        adbClient: () -> AdbClient?,
        adbDevice: () -> DeviceConnection?,
        fastbootClient: () -> FastbootClient?,
        fastbootDevice: () -> FastbootDevice?,
        deviceControls: PluginDeviceControls,
    ) {
        adbClientProvider = adbClient
        adbDeviceProvider = adbDevice
        fastbootClientProvider = fastbootClient
        fastbootDeviceProvider = fastbootDevice
        controls = deviceControls
    }

    fun clear() {
        adbClientProvider = null
        adbDeviceProvider = null
        fastbootClientProvider = null
        fastbootDeviceProvider = null
        controls = PluginDeviceControls()
    }

    fun isRegistered(): Boolean =
        adbClientProvider != null || fastbootClientProvider != null

    fun createOps(context: Context): DioxOps =
        DioxOps(
            context = context.applicationContext,
            pathResolver = { path -> PluginStorage.resolve(context.applicationContext, path) },
            adbClientProvider = { adbClientProvider?.invoke() },
            adbDeviceProvider = { adbDeviceProvider?.invoke() },
            fastbootClientProvider = { fastbootClientProvider?.invoke() },
            fastbootDeviceProvider = { fastbootDeviceProvider?.invoke() },
            controls = controls,
        )
}

object DshDeviceControls {
    fun fromViewModels(
        vm: AdbViewModel,
        fastbootVm: FastbootViewModel?,
    ): PluginDeviceControls =
        PluginDeviceControls(
            adbControlAvailable = true,
            fastbootControlAvailable = fastbootVm != null,
            listAdbDevices = {
                vm.devices.values.map { conn ->
                    AdbDeviceSnapshot(
                        id = conn.id,
                        label = conn.label,
                        serial = conn.uniqueId ?: conn.id.removePrefix("usb:"),
                        transport = conn.transport.name.lowercase(),
                        mode = conn.mode.name.lowercase(),
                        state =
                            when (conn.state) {
                                is ConnectionState.Connected -> "connected"
                                is ConnectionState.Connecting -> "connecting"
                                is ConnectionState.Error -> "error"
                                ConnectionState.Disconnected -> "disconnected"
                            },
                        model = conn.model,
                        androidVersion = conn.androidVersion,
                        apiLevel = conn.apiLevel,
                    )
                }
            },
            getActiveAdbDeviceId = { vm.activeDeviceId },
            selectAdbDevice = { id -> vm.setActiveDevice(id) },
            disconnectAdbDevice = { id -> vm.disconnect(id ?: vm.activeDeviceId ?: "") },
            connectAdbTcp = { host, port -> vm.connectTcpDirect(host, port) },
            listFastbootDevices = {
                val activeId = fastbootVm?.connectedDeviceId
                val connected = fastbootVm?.isConnected == true
                (fastbootVm?.devices?.values ?: emptyList<FastbootDevice>()).map { device ->
                    FastbootDeviceSnapshot(
                        id = device.id,
                        label = device.label,
                        deviceName = device.deviceName,
                        transport = device.transport.name.lowercase(),
                        connected = connected && activeId == device.id,
                        maxDownloadSize = device.maxDownloadSize,
                    )
                }
            },
            getActiveFastbootDeviceId = { fastbootVm?.connectedDeviceId },
            selectFastbootDevice = { id -> fastbootVm?.connect(id) },
            disconnectFastbootDevice = { fastbootVm?.closeSession() },
            connectFastbootTcp = { host, port -> fastbootVm?.connectTcp(host, port) },
        )
}
