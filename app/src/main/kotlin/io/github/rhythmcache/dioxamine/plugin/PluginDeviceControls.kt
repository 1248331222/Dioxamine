package io.github.rhythmcache.dioxamine.plugin

/** Snapshot of an ADB device exposed to plugins. */
data class AdbDeviceSnapshot(
    val id: String,
    val label: String,
    val serial: String?,
    val transport: String,
    val mode: String,
    val state: String,
    val model: String?,
    val androidVersion: String?,
    val apiLevel: Int?,
)

/** Snapshot of a Fastboot device exposed to plugins. */
data class FastbootDeviceSnapshot(
    val id: String,
    val label: String,
    val deviceName: String,
    val transport: String,
    val connected: Boolean,
    val maxDownloadSize: Long?,
)

/**
 * Host-side device operations the plugin bridge can trigger. The runner
 * screen wires these to the shared [AdbViewModel] / [FastbootViewModel].
 * Defaults are no-ops so the bridge stays constructible without a UI.
 */
data class PluginDeviceControls(
    val adbControlAvailable: Boolean = false,
    val fastbootControlAvailable: Boolean = false,
    val wirelessControlAvailable: Boolean = false,
    val listAdbDevices: () -> List<AdbDeviceSnapshot> = { emptyList() },
    val getActiveAdbDeviceId: () -> String? = { null },
    val selectAdbDevice: (String) -> Unit = {},
    val disconnectAdbDevice: (String?) -> Unit = {},
    val connectAdbTcp: (host: String, port: Int) -> Unit = { _, _ -> },
    val listFastbootDevices: () -> List<FastbootDeviceSnapshot> = { emptyList() },
    val getActiveFastbootDeviceId: () -> String? = { null },
    val selectFastbootDevice: (String) -> Unit = {},
    val disconnectFastbootDevice: (String?) -> Unit = {},
    val connectFastbootTcp: (host: String, port: Int) -> Unit = { _, _ -> },
    val wirelessStatus: () -> io.github.rhythmcache.dioxamine.adb.pairing.WirelessStatusSnapshot = {
        io.github.rhythmcache.dioxamine.adb.pairing.WirelessStatusSnapshot()
    },
    val hasNotificationPermission: () -> Boolean = { false },
    val openWirelessSettings: () -> Unit = {},
    val requestNotificationPermission: () -> Boolean = { false },
    val connectWireless: (String, Int) -> Unit = { _, _ -> },
    val disconnectWireless: (String?) -> Unit = {},
    val discoverWirelessPorts: suspend (Long, Boolean) -> io.github.rhythmcache.dioxamine.adb.pairing.WirelessDiscoveryResult = { _, _ ->
        io.github.rhythmcache.dioxamine.adb.pairing.WirelessDiscoveryResult()
    },
) {
    val hasAdbControls: Boolean get() = adbControlAvailable
    val hasFastbootControls: Boolean get() = fastbootControlAvailable
    val hasWirelessControls: Boolean get() = wirelessControlAvailable
}
