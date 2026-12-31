package io.github.rhythmcache.dioxamine.adb.shell

import android.content.Context
import io.github.rhythmcache.adb.AdbClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.UUID

/**
 * Process-wide owner of shell windows. Activity/Compose only renders it.
 * Starting a shell window starts [ShellSessionService] so the session survives
 * the app being moved to the background.
 */
object ShellSessionManager {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private lateinit var appContext: Context
    private var initialized = false

    private val _windows = MutableStateFlow<List<ShellWindow>>(emptyList())
    val windows: StateFlow<List<ShellWindow>> = _windows

    private val _activeWindowId = MutableStateFlow<String?>(null)
    val activeWindowId: StateFlow<String?> = _activeWindowId

    private var localCounter = 0
    private var adbCounter = 0

    @Synchronized
    fun initialize(context: Context) {
        if (initialized) return
        appContext = context.applicationContext
        initialized = true
        ShellSessionService.sync(appContext, 0)
    }

    fun activeWindow(): ShellWindow? =
        _activeWindowId.value?.let { id -> _windows.value.firstOrNull { it.id == id } }

    fun findWindow(id: String?): ShellWindow? =
        id?.let { windowId -> _windows.value.firstOrNull { it.id == windowId } }

    @Synchronized
    fun createLocalWindow(name: String? = null): ShellWindow {
        check(initialized) { "ShellSessionManager not initialized" }
        val prepared = LocalShellEnvironment.prepare(appContext)
        val session = LocalTerminalSession(
            scope = scope,
            environment = prepared.env,
            cwd = prepared.home.absolutePath,
        )
        localCounter += 1
        val window = ShellWindow(
            id = UUID.randomUUID().toString(),
            name = name?.takeIf { it.isNotBlank() } ?: "本地 Shell $localCounter",
            type = ShellWindowType.LOCAL,
            deviceId = null,
            createdAt = System.currentTimeMillis(),
            backend = LocalWindowBackend(session),
        )
        _windows.value = _windows.value + window
        ShellSessionService.sync(appContext, _windows.value.size)
        if (_windows.value.size == 1) _activeWindowId.value = window.id
        return window
    }

    @Synchronized
    fun createAdbWindow(
        deviceId: String,
        client: AdbClient,
        supportsShellV2: Boolean,
        name: String? = null,
    ): ShellWindow {
        check(initialized) { "ShellSessionManager not initialized" }
        val session = AdbTerminalSession(
            client = client,
            scope = scope,
            supportsShellV2 = supportsShellV2,
        )
        adbCounter += 1
        val window = ShellWindow(
            id = UUID.randomUUID().toString(),
            name = name?.takeIf { it.isNotBlank() } ?: "ADB Shell $adbCounter",
            type = ShellWindowType.ADB,
            deviceId = deviceId,
            createdAt = System.currentTimeMillis(),
            backend = AdbWindowBackend(session),
        )
        _windows.value = _windows.value + window
        ShellSessionService.sync(appContext, _windows.value.size)
        if (_windows.value.size == 1) _activeWindowId.value = window.id
        return window
    }

    fun openWindow(id: String) {
        if (_windows.value.none { it.id == id }) return
        _activeWindowId.value = id
    }

    fun minimizeWindow(id: String? = _activeWindowId.value) {
        if (id != null && _activeWindowId.value == id) _activeWindowId.value = null
    }

    @Synchronized
    fun closeWindow(id: String) {
        val window = _windows.value.firstOrNull { it.id == id } ?: return
        runCatching { window.backend.destroy() }
        _windows.value = _windows.value.filterNot { it.id == id }
        if (_activeWindowId.value == id) _activeWindowId.value = null
        ShellSessionService.sync(appContext, _windows.value.size)
        if (_windows.value.size == 1) _activeWindowId.value = _windows.value.first().id
    }

    fun renameWindow(id: String, name: String) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return
        _windows.value = _windows.value.map {
            if (it.id == id) it.renamed(trimmed) else it
        }
    }

    fun restartWindow(id: String) {
        // Restarting a local window is intentionally explicit: close and create
        // a fresh window of the same kind rather than mutating a dead PTY.
        val window = _windows.value.firstOrNull { it.id == id } ?: return
        if (window.type != ShellWindowType.LOCAL) return
        val name = window.name
        val wasActive = _activeWindowId.value == id
        closeWindow(id)
        val fresh = createLocalWindow(name)
        if (wasActive) openWindow(fresh.id)
    }

    fun clearAll() {
        _windows.value.toList().forEach { closeWindow(it.id) }
        _activeWindowId.value = null
    }
}
