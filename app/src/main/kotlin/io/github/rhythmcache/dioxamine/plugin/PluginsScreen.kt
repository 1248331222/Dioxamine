package io.github.rhythmcache.dioxamine.plugin

import androidx.activity.compose.BackHandler
import android.widget.Toast
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.rhythmcache.dioxamine.R
import io.github.rhythmcache.dioxamine.adb.AdbViewModel
import io.github.rhythmcache.dioxamine.fastboot.FastbootViewModel

/**
 * State shared by the Creative Workshop tab and the plugin host.
 *
 * The host is rendered at the app root, outside the tab switch. Only one plugin is
 * alive at a time; it may be in the foreground (full screen) or parked in the
 * background (WebView kept alive, but hidden and not interactive).
 */
enum class BackAction { LEAVE_PROMPT, FORCE_EXIT_PROMPT, FORCE_EXIT }

@Stable
class PluginHostState {
    var activePluginId by mutableStateOf<String?>(null)
        private set
    var isForeground by mutableStateOf(false)
        private set
    var leavePromptVisible by mutableStateOf(false)
        private set
    var cancelBackRequest by mutableIntStateOf(0)
        private set
    var backPressCount by mutableIntStateOf(0)
        private set
    var lastBackPressTime by mutableLongStateOf(0L)
        private set

    fun openPlugin(pluginId: String) {
        activePluginId = pluginId
        isForeground = true
        leavePromptVisible = false
    }

    fun resume() {
        if (activePluginId != null) {
            isForeground = true
            leavePromptVisible = false
        }
    }

    fun park() {
        if (activePluginId != null) {
            isForeground = false
            leavePromptVisible = false
            resetBackCounter()
        }
    }

    fun close() {
        activePluginId = null
        isForeground = false
        leavePromptVisible = false
        resetBackCounter()
    }

    fun requestLeavePrompt() {
        if (activePluginId != null) leavePromptVisible = true
    }

    fun dismissLeavePromptAsCancel() {
        if (leavePromptVisible) {
            leavePromptVisible = false
            cancelBackRequest++
        }
    }

    /** Records one system back press while the plugin is in the foreground. */
    fun onBackPressed(): BackAction {
        // The count spans the whole foreground session so the leave dialog can be read
        // without the sequence expiring. It resets when the plugin is parked or closed.
        backPressCount++
        return when (backPressCount) {
            1 -> {
                leavePromptVisible = true
                BackAction.LEAVE_PROMPT
            }
            2 -> BackAction.FORCE_EXIT_PROMPT
            else -> {
                close()
                BackAction.FORCE_EXIT
            }
        }
    }

    fun resetBackCounter() {
        backPressCount = 0
        lastBackPressTime = 0L
    }

    fun clearIfUninstalled(installedIds: Set<String>) {
        val id = activePluginId ?: return
        if (id !in installedIds) close()
    }
}

/**
 * The Creative Workshop tab: only the list. The plugin WebView is owned by
 * [PluginHost] at the app root, so switching tabs never disposes it.
 */
@Composable
fun PluginsScreen(
    repo: PluginRepository,
    permissionGate: PluginPermissionGate? = null,
    permissionStore: PluginPermissionStore? = null,
    host: PluginHostState,
) {
    val installedPlugins by repo.installedPlugins.collectAsState()
    val backgroundManifest =
        host.activePluginId
            ?.takeIf { !host.isForeground }
            ?.let { id -> installedPlugins.firstOrNull { it.id == id } }
    PluginsTab(
        repo = repo,
        permissionGate = permissionGate,
        permissionStore = permissionStore,
        onOpenPlugin = { pluginId -> host.openPlugin(pluginId) },
        backgroundPlugin = backgroundManifest,
        onContinueBackground = { host.resume() },
        onExitBackground = { host.close() },
    )
}

/**
 * Hosts the live plugin WebView at the app root. When the plugin is parked, the
 * container collapses to zero size and the native view is set INVISIBLE; the
 * WebView instance and its JavaScript heap remain alive for "continue".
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
    val context = LocalContext.current
    val installedPlugins by repo.installedPlugins.collectAsState()
    LaunchedEffect(installedPlugins) {
        host.clearIfUninstalled(installedPlugins.map { it.id }.toSet())
    }

    val activePluginId = host.activePluginId
    if (activePluginId != null && (host.isForeground || host.leavePromptVisible)) {
        BackHandler {
            if (host.leavePromptVisible) {
                // Back closes the dialog (= cancel), it does not count as a new press.
                host.dismissLeavePromptAsCancel()
            } else {
                when (host.onBackPressed()) {
                    BackAction.LEAVE_PROMPT -> Unit
                    BackAction.FORCE_EXIT_PROMPT -> {
                        Toast.makeText(context, R.string.plugin_force_exit_prompt, Toast.LENGTH_SHORT).show()
                    }
                    BackAction.FORCE_EXIT -> {
                        Toast.makeText(context, R.string.plugin_force_exit_done, Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }
    if (activePluginId != null) {
        val active = host.isForeground
        Box(modifier = if (active) Modifier.fillMaxSize() else Modifier.size(0.dp)) {
            PluginRunnerScreen(
                pluginId = activePluginId,
                vm = vm,
                fastbootVm = fastbootVm,
                repo = repo,
                permissionGate = permissionGate,
                dialogGate = dialogGate,
                safBridge = safBridge,
                onBack = { host.close() },
                // defaultBack() inside the plugin is a back request too, so it goes through
                // the same 1st/2nd/3rd policy as the system back key.
                onBackground = { host.onBackPressed() },
                exitRequest = 0,
                leavePromptOpen = host.leavePromptVisible,
                cancelBackRequest = host.cancelBackRequest,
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
                TextButton(onClick = { host.close() }) {
                    Text(stringResource(R.string.plugin_leave_exit))
                }
            },
        )
    }
}
