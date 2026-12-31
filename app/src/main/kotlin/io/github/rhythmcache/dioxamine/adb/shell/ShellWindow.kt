package io.github.rhythmcache.dioxamine.adb.shell

import com.termux.terminal.TerminalSession
import io.github.rhythmcache.adb.AdbClient
import kotlinx.coroutines.flow.StateFlow

enum class ShellWindowType { LOCAL, ADB }

/** Common surface over the two terminal backends (local PTY / ADB shell). */
interface ShellWindowBackend {
    val session: TerminalSession
    val state: StateFlow<ShellSessionState>
    val errorMessage: StateFlow<String?>
    fun sendRaw(bytes: ByteArray)
    fun clearBuffer()
    fun destroy()
}

class LocalWindowBackend(
    val localSession: LocalTerminalSession,
) : ShellWindowBackend {
    override val session: TerminalSession get() = localSession
    override val state: StateFlow<ShellSessionState> get() = localSession.state
    override val errorMessage: StateFlow<String?> get() = localSession.errorMessage
    override fun sendRaw(bytes: ByteArray) { localSession.sendRaw(bytes) }
    override fun clearBuffer() = localSession.reset()
    override fun destroy() = localSession.destroy()
}

class AdbWindowBackend(
    val adbSession: AdbTerminalSession,
) : ShellWindowBackend {
    override val session: TerminalSession get() = adbSession
    override val state: StateFlow<ShellSessionState> get() = adbSession.state
    override val errorMessage: StateFlow<String?> get() = adbSession.errorMessage
    override fun sendRaw(bytes: ByteArray) { adbSession.sendRaw(bytes) }
    override fun clearBuffer() = adbSession.reset()
    override fun destroy() = adbSession.destroy()
}

class ShellWindow(
    val id: String,
    var name: String,
    val type: ShellWindowType,
    val deviceId: String?,
    val createdAt: Long,
    val backend: ShellWindowBackend,
) {
    fun renamed(newName: String): ShellWindow =
        ShellWindow(id, newName, type, deviceId, createdAt, backend)
}
