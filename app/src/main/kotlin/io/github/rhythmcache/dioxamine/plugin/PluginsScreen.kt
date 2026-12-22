package io.github.rhythmcache.dioxamine.plugin

import io.github.rhythmcache.dioxamine.ui.liquid.AppAlertDialog

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import kotlin.math.hypot
import kotlinx.coroutines.launch
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Animatable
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
    /** Where each plugin's card is on screen, for the circular open / close animation. */
    val cardOrigins = mutableStateMapOf<String, Rect>()

    var foregroundPluginId by mutableStateOf<String?>(null)
        private set
    private val leavePromptState = mutableStateOf(false)
    /** Closing the prompt counts as "cancelled", which the plugin is told about. */
    var leavePromptVisible: Boolean
        get() = leavePromptState.value
        set(value) {
            val was = leavePromptState.value
            leavePromptState.value = value
            if (was && !value) cancelBackRequest++
        }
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
        // Setting the flag to false already counts this as a cancel (see the setter).
        leavePromptVisible = false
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
        onCardPosition = { id, rect -> host.cardOrigins[id] = rect },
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

    // The plugin opens as a circle growing from its card and closes by shrinking back to it.
    val reveal = remember { Animatable(0f) }
    var closing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val foregroundId = host.foregroundPluginId
    LaunchedEffect(foregroundId) {
        if (foregroundId != null) {
            closing = false
            reveal.snapTo(0f)
            reveal.animateTo(1f, tween(420, easing = FastOutSlowInEasing))
        }
    }
    fun leave(action: () -> Unit) {
        // Shrink back to the card first, then actually park or close the plugin.
        if (closing) return
        foregroundId ?: return
        closing = true
        host.leavePromptVisible = false
        scope.launch {
            reveal.animateTo(0f, tween(340, easing = FastOutSlowInEasing))
            action()
            closing = false
        }
    }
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
        Box(
            modifier = if (active) {
                Modifier
                    .fillMaxSize()
                    .drawWithContent {
                        val origin = host.cardOrigins[foregroundId]
                        val centre = origin?.center ?: Offset(size.width / 2f, size.height / 2f)
                        // Radius that still covers the farthest corner when fully open.
                        val full = maxOf(
                            hypot(centre.x, centre.y),
                            hypot(size.width - centre.x, size.height - centre.y),
                        )
                        val circle = Path().apply { addOval(Rect(centre, reveal.value * full)) }
                        clipPath(circle) { this@drawWithContent.drawContent() }
                    }
            } else {
                Modifier.size(0.dp)
            },
        ) {
            PluginRunnerScreen(
                pluginId = pluginId,
                vm = vm,
                fastbootVm = fastbootVm,
                repo = repo,
                permissionGate = permissionGate,
                dialogGate = dialogGate,
                safBridge = safBridge,
                onBack = { leave { host.close(pluginId) } },
                onBackground = { host.requestLeavePrompt() },
                exitRequest = 0,
                leavePromptOpen = host.leavePromptVisible && active,
                cancelBackRequest = if (active) host.cancelBackRequest else 0,
                isActive = active,
            )
        }
    }

    if (host.leavePromptVisible) {
        AppAlertDialog(
            onDismissRequest = { host.dismissLeavePromptAsCancel() },
            title = { Text(stringResource(R.string.plugin_leave_title)) },
            text = { Text(stringResource(R.string.plugin_leave_message)) },
            confirmButton = {
                Row {
                    TextButton(onClick = { host.dismissLeavePromptAsCancel() }) {
                        Text(stringResource(R.string.plugin_leave_cancel))
                    }
                    TextButton(onClick = { leave { host.park() } }) {
                        Text(stringResource(R.string.plugin_leave_background))
                    }
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        leave {
                            val id = host.foregroundPluginId
                            if (id != null) host.close(id)
                        }
                    },
                ) {
                    Text(stringResource(R.string.plugin_leave_exit))
                }
            },
        )
    }
}
