package io.github.rhythmcache.dioxamine.plugin

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.rhythmcache.dioxamine.R
import io.github.rhythmcache.dioxamine.adb.AdbViewModel
import io.github.rhythmcache.dioxamine.fastboot.FastbootViewModel

/**
 * Hosts either the Creative Workshop list or one plugin runner.
 *
 * Keeping the runner composed while the user browses the app is what makes
 * "background running" real: the WebView, its JavaScript heap and every bridge
 * session survive, and returning to the plugin does not reload the page.
 *
 * @param onPluginActiveChange true when a plugin should be shown on screen (the host
 *   switches to the workshop tab and hides its bottom navigation).
 * @param onPluginForegroundChange true only while plugin content is actually visible.
 * @param onPluginBackgroundChange true while any plugin is alive, visible or not.
 */
@Composable
fun PluginsScreen(
    vm: AdbViewModel,
    fastbootVm: FastbootViewModel? = null,
    pluginRepo: PluginRepository,
    permissionGate: PluginPermissionGate,
    dialogGate: PluginDialogGate,
    safBridge: PluginSafBridge,
    onPluginActiveChange: (Boolean) -> Unit = {},
    onPluginForegroundChange: (Boolean) -> Unit = {},
    onPluginBackgroundChange: (Boolean) -> Unit = {},
) {
    var activePluginId by rememberSaveable { mutableStateOf<String?>(null) }
    // Whether the runner is on screen. When false the plugin is parked in the background.
    var pluginForeground by remember { mutableStateOf(false) }
    var exitRequestId by remember { mutableIntStateOf(0) }
    var exitPromptVisible by remember { mutableStateOf(false) }
    // Incremented every time the user dismisses the leave prompt (cancel / tap outside
    // / back) so the runner can forward that same back press to the plugin (1转).
    var cancelBackForward by remember { mutableIntStateOf(0) }

    val installedPlugins by pluginRepo.installedPlugins.collectAsState()

    val livePluginId =
        remember(activePluginId, installedPlugins) {
            activePluginId?.takeIf { id -> installedPlugins.any { it.id == id } }
        }
    val liveManifest = livePluginId?.let { id -> installedPlugins.first { it.id == id } }
    val pluginVisible = pluginForeground && livePluginId != null

    // The plugin was uninstalled while running: tear it down.
    LaunchedEffect(activePluginId, installedPlugins) {
        val id = activePluginId ?: return@LaunchedEffect
        if (installedPlugins.none { it.id == id }) {
            activePluginId = null
            pluginForeground = false
        }
    }

    LaunchedEffect(pluginVisible) { onPluginActiveChange(pluginVisible) }
    // The visible plugin is "active" (and may take over the window) only when it is
    // actually on screen; being alive in the background must not hide the navigation bar.
    LaunchedEffect(pluginVisible) { onPluginForegroundChange(pluginVisible) }
    LaunchedEffect(livePluginId) { onPluginBackgroundChange(livePluginId != null) }

    DisposableEffect(Unit) {
        onDispose {
            onPluginActiveChange(false)
            onPluginForegroundChange(false)
            onPluginBackgroundChange(false)
        }
    }

    fun bringPluginToFront() {
        pluginForeground = true
        onPluginActiveChange(true)
    }

    fun destroyPlugin() {
        activePluginId = null
        pluginForeground = false
        exitPromptVisible = false
    }

    fun dismissLeavePromptAsCancel() {
        if (exitPromptVisible) {
            exitPromptVisible = false
            cancelBackForward++
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        // The workshop list is always composed underneath. A live plugin is drawn on top
        // of it; when the plugin runs in the background it is collapsed into a zero-size
        // container so the list is what the user sees and touches, while the WebView,
        // its JS heap and every open bridge session keep running.
        if (livePluginId == null || !pluginVisible) {
            PluginsTab(
                repo = pluginRepo,
                permissionGate = permissionGate,
                onOpenPlugin = { pluginId ->
                    activePluginId = pluginId
                    bringPluginToFront()
                },
                backgroundPlugin = liveManifest.takeIf { !pluginVisible },
                onContinueBackground = { bringPluginToFront() },
                onExitBackground = {
                    exitRequestId++
                    destroyPlugin()
                },
            )
        }
        if (livePluginId != null) {
            Box(modifier = if (pluginVisible) Modifier.fillMaxSize() else Modifier.size(0.dp)) {
                PluginRunnerScreen(
                    pluginId = livePluginId,
                    vm = vm,
                    fastbootVm = fastbootVm,
                    repo = pluginRepo,
                    permissionGate = permissionGate,
                    dialogGate = dialogGate,
                    safBridge = safBridge,
                    onBack = { destroyPlugin() },
                    onBackground = { exitPromptVisible = true },
                    exitRequest = exitRequestId,
                    cancelBackRequest = cancelBackForward,
                    leavePromptOpen = exitPromptVisible,
                )
            }
        }
    }

    if (exitPromptVisible) {
        AlertDialog(
            onDismissRequest = { dismissLeavePromptAsCancel() },
            title = { Text(stringResource(R.string.plugin_leave_title)) },
            text = { Text(stringResource(R.string.plugin_leave_message)) },
            confirmButton = {
                Row {
                    TextButton(onClick = { dismissLeavePromptAsCancel() }) {
                        Text(stringResource(R.string.plugin_leave_cancel))
                    }
                    TextButton(
                        onClick = {
                            // Park the plugin: it keeps running off-screen while the app stays usable.
                            exitPromptVisible = false
                            pluginForeground = false
                            onPluginActiveChange(false)
                        },
                    ) {
                        Text(stringResource(R.string.plugin_leave_background))
                    }
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        exitPromptVisible = false
                        destroyPlugin()
                    },
                ) {
                    Text(stringResource(R.string.plugin_leave_exit))
                }
            },
        )
    }
}
