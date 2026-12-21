package io.github.rhythmcache.dioxamine.plugin

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.rhythmcache.dioxamine.R
import io.github.rhythmcache.dioxamine.adb.AdbViewModel
import io.github.rhythmcache.dioxamine.fastboot.FastbootViewModel

/**
 * State shared by the Creative Workshop tab and the plugin host.
 *
 * v0.0.27: any number of plugins can stay alive in the background (one WebView each);
 * only one is in the foreground at a time. The host lives at the app root, outside the
 * tab switch, so switching tabs never disposes a parked plugin.
 */
@Stable
class PluginHostState {
    val livePlugins = mutableStateListOf<String>()
    var foregroundPluginId by mutableStateOf<String?>(null)
        private set
    var leavePromptVisible by mutableStateOf(false)
        private set
    var cancelBackRequest by mutableIntStateOf(0)
        private set

    val isForeground: Boolean get() = foregroundPluginId != null
    val backgroundPluginIds: List<String> get() = livePlugins.filter { it != foregroundPluginId }

    fun openPlugin(pluginId: String) {
        if (!livePlugins.contains(pluginId)) livePlugins.add(pluginId)
        foregroundPluginId = pluginId
        leavePromptVisible = false
    }

    fun resume(pluginId: String) {
        if (livePlugins.contains(pluginId)) {
            foregroundPluginId = pluginId
            leavePromptVisible = false
        }
    }

    /** Park the current foreground plugin; it keeps running in the background. */
    fun park() {
        if (foregroundPluginId != null) {
            foregroundPluginId = null
            leavePromptVisible = false
        }
    }

    fun close(pluginId: String) {
        livePlugins.remove(pluginId)
        if (foregroundPluginId == pluginId) foregroundPluginId = null
        if (leavePromptVisible && foregroundPluginId == null) leavePromptVisible = false
    }

    fun requestLeavePrompt() {
        if (foregroundPluginId != null) leavePromptVisible = true
    }

    fun dismissLeavePromptAsCancel() {
        if (leavePromptVisible) {
            leavePromptVisible = false
            cancelBackRequest++
        }
    }

    fun clearUninstalled(installedIds: Set<String>) {
        val vanished = livePlugins.filter { it !in installedIds }
        vanished.forEach { close(it) }
    }
}

/**
 * The Creative Workshop tab: only the list plus the background-plugin entries.
 * The plugin WebViews are owned by [PluginHost] at the app root.
 */
@Composable
fun PluginsScreen(
    repo: PluginRepository,
    permissionGate: PluginPermissionGate? = null,
    permissionStore: PluginPermissionStore? = null,
    host: PluginHostState,
) {
    val installedPlugins by repo.installedPlugins.collectAsState()
    val backgroundManifests =
        host.backgroundPluginIds.mapNotNull { id -> installedPlugins.firstOrNull { it.id == id } }
    PluginsTab(
        repo = repo,
        permissionGate = permissionGate,
        permissionStore = permissionStore,
        onOpenPlugin = { pluginId -> host.openPlugin(pluginId) },
        backgroundPlugins = backgroundManifests,
        onContinueBackground = { pluginId -> host.resume(pluginId) },
        onExitBackground = { pluginId -> host.close(pluginId) },
    )
}

/**
 * Hosts every live plugin WebView at the app root. The foreground one covers the whole
 * window with an opaque surface; parked ones collapse to zero size and are INVISIBLE,
 * but their WebView instance and JavaScript heap stay alive for "continue".
 */
@Composable
fun PluginHost(
    host: PluginHostState,
    vm: AdbViewModel,
    fastbootVm: FastbootViewModel? = null,
    repo: PluginRepository,
    permissionGate: PluginPermissionGate,
    dialogGate: PluginDialogGate,
    safBridge: PluginSafBridge,
) {
    val installedPlugins by repo.installedPlugins.collectAsState()
    LaunchedEffect(installedPlugins) {
        host.clearUninstalled(installedPlugins.map { it.id }.toSet())
    }

    val foregroundId = host.foregroundPluginId
    if (foregroundId != null || host.leavePromptVisible) {
        BackHandler {
            if (host.leavePromptVisible) {
                // Back closes the dialog (= cancel); the press is forwarded to the plugin.
                host.dismissLeavePromptAsCancel()
            } else {
                host.requestLeavePrompt()
            }
        }
    }

    // Keep every live runner composed in a stable order so parked WebViews survive.
    host.livePlugins.forEach { pluginId ->
        val active = pluginId == foregroundId
        Box(modifier = if (active) Modifier.fillMaxSize() else Modifier.size(0.dp)) {
            PluginRunnerScreen(
                pluginId = pluginId,
                vm = vm,
                fastbootVm = fastbootVm,
                repo = repo,
                permissionGate = permissionGate,
                dialogGate = dialogGate,
                safBridge = safBridge,
                onBack = { host.close(pluginId) },
                onBackground = { host.requestLeavePrompt() },
                exitRequest = 0,
                leavePromptOpen = host.leavePromptVisible && active,
                cancelBackRequest = if (active) host.cancelBackRequest else 0,
                isActive = active,
            )
        }
    }

    if (host.leavePromptVisible) {
        AlertDialog(
            onDismissRequest = { host.dismissLeavePromptAsCancel() },
            title = { Text(stringResource(R.string.plugin_leave_title)) },
            text = { Text(stringResource(R.string.plugin_leave_message)) },
            confirmButton = {
                Row {
                    TextButton(onClick = { host.dismissLeavePromptAsCancel() }) {
                        Text(stringResource(R.string.plugin_leave_cancel))
                    }
                    TextButton(onClick = { host.park() }) {
                        Text(stringResource(R.string.plugin_leave_background))
                    }
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        val id = host.foregroundPluginId
                        if (id != null) host.close(id)
                    },
                ) {
                    Text(stringResource(R.string.plugin_leave_exit))
                }
            },
        )
    }
}
