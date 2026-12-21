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
 * Hosts the Creative Workshop list and every live plugin runner.
 *
 * v0.0.24: the host is kept outside the app's tab switch, so a plugin parked in the
 * background survives switching to ADB/Fastboot/Settings. Each plugin gets one
 * WebView, and any number of plugins can stay alive while only one is on screen.
 *
 * @param onPluginActiveChange true when a plugin should be shown on screen (the app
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
    val installedPlugins by pluginRepo.installedPlugins.collectAsState()

    // One runner per plugin id. A plugin only leaves this list when it is explicitly
    // exited, uninstalled, or the activity/process is destroyed.
    val livePlugins = remember { mutableStateListOf<String>() }
    val backgroundPlugins = remember { mutableStateListOf<String>() }
    var foregroundPluginId by rememberSaveable { mutableStateOf<String?>(null) }
    // Exit requests are consumed directly by removing the runner; the map only keeps
    // a one-shot counter for a runner that is currently visible. Keeping it as a list
    // of ids to destroy is simpler and avoids stale counters after re-opening.
    var pendingExitIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var exitPromptVisible by remember { mutableStateOf(false) }
    var exitPromptPluginId by remember { mutableStateOf<String?>(null) }
    // Bumped whenever the prompt is dismissed (cancel / outside / back) for the active
    // plugin, so the runner can forward that back press to the plugin.
    var cancelBackForward by remember { mutableIntStateOf(0) }

    val visiblePluginId = foregroundPluginId?.takeIf { id -> livePlugins.contains(id) }
    val visibleManifest = visiblePluginId?.let { id -> installedPlugins.firstOrNull { it.id == id } }

    // Uninstalling a live plugin must tear its runner down, not leave an orphan WebView.
    LaunchedEffect(installedPlugins) {
        val installedIds = installedPlugins.map { it.id }.toSet()
        val vanished = livePlugins.filter { it !in installedIds }
        vanished.forEach { id ->
            livePlugins.remove(id)
            backgroundPlugins.remove(id)
            pendingExitIds = pendingExitIds - id
            if (foregroundPluginId == id) foregroundPluginId = null
        }
    }

    val anyButNotVisible = livePlugins.isNotEmpty() && visiblePluginId == null
    LaunchedEffect(visiblePluginId != null) { onPluginForegroundChange(visiblePluginId != null) }
    LaunchedEffect(visiblePluginId != null) {
        onPluginActiveChange(visiblePluginId != null)
    }
    LaunchedEffect(livePlugins.size, anyButNotVisible) {
        onPluginBackgroundChange(livePlugins.isNotEmpty())
    }

    DisposableEffect(Unit) {
        onDispose {
            onPluginActiveChange(false)
            onPluginForegroundChange(false)
            onPluginBackgroundChange(false)
        }
    }

    fun openPlugin(pluginId: String) {
        if (!livePlugins.contains(pluginId)) {
            livePlugins += pluginId
        }
        pendingExitIds = pendingExitIds - pluginId
        backgroundPlugins.remove(pluginId)
        foregroundPluginId = pluginId
        // The host tells MainActivity to show the plugin over everything else.
        onPluginActiveChange(true)
    }

    fun parkPlugin(pluginId: String) {
        if (foregroundPluginId == pluginId) {
            foregroundPluginId = null
        }
        if (livePlugins.contains(pluginId) && !backgroundPlugins.contains(pluginId)) {
            backgroundPlugins += pluginId
        }
        exitPromptVisible = false
        exitPromptPluginId = null
        onPluginActiveChange(false)
        onPluginForegroundChange(false)
    }

    fun exitPlugin(pluginId: String) {
        pendingExitIds = pendingExitIds + pluginId
        livePlugins.remove(pluginId)
        backgroundPlugins.remove(pluginId)
        pendingExitIds = pendingExitIds - pluginId
        if (foregroundPluginId == pluginId) foregroundPluginId = null
        if (exitPromptPluginId == pluginId) {
            exitPromptVisible = false
            exitPromptPluginId = null
        }
        onPluginActiveChange(false)
        onPluginForegroundChange(false)
    }

    fun dismissPromptAsCancel() {
        if (!exitPromptVisible) return
        exitPromptVisible = false
        exitPromptPluginId = null
        cancelBackForward++
    }

    // The workshop list is always available underneath. A live, foreground plugin is
    // drawn on top; background plugins are kept at zero size so their WebViews stay alive.
    Box(modifier = Modifier.fillMaxSize()) {
        if (visiblePluginId == null) {
            PluginsTab(
                repo = pluginRepo,
                permissionGate = permissionGate,
                onOpenPlugin = { pluginId -> openPlugin(pluginId) },
                backgroundPlugins =
                    backgroundPlugins
                        .mapNotNull { id -> installedPlugins.firstOrNull { it.id == id } }
                        .toList(),
                onContinueBackground = { pluginId -> openPlugin(pluginId) },
                onExitBackground = { pluginId -> exitPlugin(pluginId) },
            )
        }

        // Keep every live runner composed in a stable position. The foreground one gets
        // the full window; the rest stay at zero size (alive, not visible, not focusable).
        livePlugins.forEach { pluginId ->
            val active = pluginId == visiblePluginId
            Box(modifier = if (active) Modifier.fillMaxSize() else Modifier.size(0.dp)) {
                PluginRunnerScreen(
                    pluginId = pluginId,
                    vm = vm,
                    fastbootVm = fastbootVm,
                    repo = pluginRepo,
                    permissionGate = permissionGate,
                    dialogGate = dialogGate,
                    safBridge = safBridge,
                    onBack = { exitPlugin(pluginId) },
                    onBackground = {
                        exitPromptPluginId = pluginId
                        exitPromptVisible = true
                    },
                    exitRequest = 0,
                    cancelBackRequest = if (pluginId == visiblePluginId) cancelBackForward else 0,
                    leavePromptOpen = exitPromptVisible && exitPromptPluginId == pluginId,
                    isActive = active,
                )
            }
        }
    }

    if (exitPromptVisible) {
        AlertDialog(
            onDismissRequest = { dismissPromptAsCancel() },
            title = { Text(stringResource(R.string.plugin_leave_title)) },
            text = { Text(stringResource(R.string.plugin_leave_message)) },
            confirmButton = {
                Row {
                    TextButton(onClick = { dismissPromptAsCancel() }) {
                        Text(stringResource(R.string.plugin_leave_cancel))
                    }
                    TextButton(
                        onClick = {
                            val id = exitPromptPluginId ?: foregroundPluginId
                            if (id != null) parkPlugin(id)
                        },
                    ) {
                        Text(stringResource(R.string.plugin_leave_background))
                    }
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        val id = exitPromptPluginId ?: foregroundPluginId
                        if (id != null) exitPlugin(id)
                    },
                ) {
                    Text(stringResource(R.string.plugin_leave_exit))
                }
            },
        )
    }
}
