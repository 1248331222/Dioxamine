package io.github.rhythmcache.dioxamine.adb.shell

import io.github.rhythmcache.adb.AdbClient

data class ShellAdbDevice(
    val id: String,
    val label: String,
    val client: AdbClient?,
    val connected: Boolean,
    val supportsShellV2: Boolean,
)

/**
 * Bridge from the local shell's `adb` helper to the app's live ADB connections.
 * AdbViewModel registers the providers; the shell process itself never talks
 * ADB directly.
 */
object ShellAdbAccess {
    @Volatile
    var devicesProvider: (() -> List<ShellAdbDevice>)? = null

    @Volatile
    var activeDeviceIdProvider: (() -> String?)? = null

    fun devices(): List<ShellAdbDevice> = devicesProvider?.invoke().orEmpty()

    fun activeDeviceId(): String? = activeDeviceIdProvider?.invoke()

    fun resolve(serial: String?, requireDeviceFlag: Boolean = false): ShellAdbDevice? {
        val all = devices()
        val chosen = when {
            serial != null -> all.firstOrNull { it.id == serial || it.label == serial }
            requireDeviceFlag -> all.firstOrNull { it.connected }
            else -> {
                val active = activeDeviceId()
                all.firstOrNull { it.id == active && it.connected }
                    ?: all.firstOrNull { it.connected }
            }
        }
        return chosen
    }
}
