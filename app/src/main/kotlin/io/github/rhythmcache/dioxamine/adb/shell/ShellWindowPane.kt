package io.github.rhythmcache.dioxamine.adb.shell

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Typeface
import android.util.TypedValue
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.inputmethod.InputMethodManager
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Minimize
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.termux.terminal.KeyHandler
import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient
import com.termux.view.TerminalView
import com.termux.view.TerminalViewClient
import io.github.rhythmcache.dioxamine.R

private val TerminalBackground = Color(0xFF0D1117)

/**
 * One full-screen in-app terminal window. The terminal session itself belongs
 * to [ShellSessionManager]; hiding this composable only detaches the view.
 */
@Composable
fun ShellWindowPane(
    window: ShellWindow,
    onMinimize: () -> Unit,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val session = window.backend.session
    val state by window.backend.state.collectAsState()
    val errorMessage by window.backend.errorMessage.collectAsState()

    var ctrlState by remember { mutableStateOf(ModifierState.OFF) }
    var altState by remember { mutableStateOf(ModifierState.OFF) }
    var terminalViewRef by remember { mutableStateOf<BoundedTerminalView?>(null) }
    var showOverflowMenu by remember { mutableStateOf(false) }

    val typeface = remember {
        try {
            Typeface.createFromAsset(context.assets, "fonts/JetBrainsMono-Regular.ttf")
        } catch (_: Exception) {
            Typeface.MONOSPACE
        }
    }

    val viewClient = remember {
        object : TerminalViewClient {
            override fun onScale(scale: Float): Float = 1.0f

            override fun onSingleTapUp(e: MotionEvent) {
                terminalViewRef?.let { tv ->
                    tv.requestFocus()
                    val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                    imm?.showSoftInput(tv, 0)
                }
            }

            override fun shouldBackButtonBeMappedToEscape(): Boolean = false
            override fun shouldEnforceCharBasedInput(): Boolean = true
            override fun shouldUseCtrlSpaceWorkaround(): Boolean = false
            override fun isTerminalViewSelected(): Boolean = true
            override fun copyModeChanged(copyMode: Boolean) {}

            override fun onKeyDown(keyCode: Int, e: KeyEvent, session: TerminalSession): Boolean = false

            override fun onKeyUp(keyCode: Int, e: KeyEvent): Boolean {
                if (ctrlState == ModifierState.ON) ctrlState = ModifierState.OFF
                if (altState == ModifierState.ON) altState = ModifierState.OFF
                return false
            }

            override fun onLongPress(event: MotionEvent): Boolean = false
            override fun readControlKey(): Boolean = ctrlState != ModifierState.OFF
            override fun readAltKey(): Boolean = altState != ModifierState.OFF
            override fun readShiftKey(): Boolean = false
            override fun readFnKey(): Boolean = false

            override fun onCodePoint(codePoint: Int, ctrlDown: Boolean, session: TerminalSession): Boolean {
                if (ctrlState == ModifierState.ON) ctrlState = ModifierState.OFF
                if (altState == ModifierState.ON) altState = ModifierState.OFF
                return false
            }

            override fun onEmulatorSet() {}
        }
    }

    val sessionClient = remember {
        object : TerminalSessionClient {
            override fun onTextChanged(changedSession: TerminalSession) {
                terminalViewRef?.onScreenUpdated()
            }

            override fun onTitleChanged(changedSession: TerminalSession) {}
            override fun onSessionFinished(finishedSession: TerminalSession) {
                terminalViewRef?.onScreenUpdated()
            }

            override fun onCopyTextToClipboard(session: TerminalSession, text: String) {
                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                clipboard?.setPrimaryClip(ClipData.newPlainText("Terminal", text))
            }

            override fun onPasteTextFromClipboard(session: TerminalSession?) {
                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                val text = clipboard?.primaryClip?.getItemAt(0)?.text?.toString()
                if (text != null && session != null) session.write(text)
            }

            override fun onBell(session: TerminalSession) {}
            override fun onColorsChanged(session: TerminalSession) {
                terminalViewRef?.onScreenUpdated()
            }

            override fun onTerminalCursorStateChange(state: Boolean) {}
            override fun setTerminalShellPid(session: TerminalSession, pid: Int) {}
            override fun getTerminalCursorStyle(): Int = 0
        }
    }

    val onKeyAction: (Int) -> Unit = { keyCode ->
        var keyMod = 0
        if (ctrlState != ModifierState.OFF) keyMod = keyMod or KeyHandler.KEYMOD_CTRL
        if (altState != ModifierState.OFF) keyMod = keyMod or KeyHandler.KEYMOD_ALT
        terminalViewRef?.handleKeyCode(keyCode, keyMod)
        if (ctrlState == ModifierState.ON) ctrlState = ModifierState.OFF
        if (altState == ModifierState.ON) altState = ModifierState.OFF
    }

    val onCharAction: (String) -> Unit = { char ->
        val ctrl = ctrlState != ModifierState.OFF
        val alt = altState != ModifierState.OFF
        when (char) {
            "ESC" -> {
                var keyMod = 0
                if (ctrl) keyMod = keyMod or KeyHandler.KEYMOD_CTRL
                if (alt) keyMod = keyMod or KeyHandler.KEYMOD_ALT
                terminalViewRef?.handleKeyCode(KeyEvent.KEYCODE_ESCAPE, keyMod)
                    ?: session.write("\u001B")
            }
            "TAB" -> {
                var keyMod = 0
                if (ctrl) keyMod = keyMod or KeyHandler.KEYMOD_CTRL
                if (alt) keyMod = keyMod or KeyHandler.KEYMOD_ALT
                terminalViewRef?.handleKeyCode(KeyEvent.KEYCODE_TAB, keyMod)
                    ?: session.write("\t")
            }
            else -> {
                terminalViewRef?.let { view ->
                    char.codePoints().forEach { cp ->
                        view.inputCodePoint(TerminalView.KEY_EVENT_SOURCE_VIRTUAL_KEYBOARD, cp, ctrl, alt)
                    }
                } ?: run { session.write(char) }
            }
        }
        if (ctrlState == ModifierState.ON) ctrlState = ModifierState.OFF
        if (altState == ModifierState.ON) altState = ModifierState.OFF
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .background(Color(0xFF161B22))
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = window.name,
                color = Color.White,
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = { showOverflowMenu = true }) {
                Icon(Icons.Default.MoreVert, contentDescription = null, tint = Color.White)
            }
            IconButton(onClick = onMinimize) {
                Icon(Icons.Default.Minimize, contentDescription = stringResource(R.string.shell_minimize), tint = Color.White)
            }
            IconButton(onClick = onClose) {
                Icon(Icons.Default.Close, contentDescription = stringResource(R.string.shell_close), tint = Color.White)
            }
        }

        DropdownMenu(expanded = showOverflowMenu, onDismissRequest = { showOverflowMenu = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.btn_clear)) },
                onClick = {
                    showOverflowMenu = false
                    window.backend.clearBuffer()
                },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.cd_restart_shell)) },
                leadingIcon = { Icon(Icons.Filled.RestartAlt, contentDescription = null) },
                onClick = {
                    showOverflowMenu = false
                    ShellSessionManager.restartWindow(window.id)
                },
            )
        }

        if (state == ShellSessionState.ERROR && errorMessage != null) {
            Surface(color = MaterialTheme.colorScheme.errorContainer, modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = stringResource(R.string.shell_error_message, errorMessage ?: ""),
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                )
            }
        }

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .clipToBounds()
                .background(TerminalBackground),
        ) {
            AndroidView(
                modifier = Modifier
                    .fillMaxSize()
                    .clipToBounds(),
                factory = { ctx ->
                    BoundedTerminalView(ctx).apply {
                        terminalViewRef = this
                        val fontPx = TypedValue.applyDimension(
                            TypedValue.COMPLEX_UNIT_SP,
                            13f,
                            ctx.resources.displayMetrics,
                        ).toInt()
                        setTextSize(fontPx)
                        setTypeface(typeface)
                        setTerminalViewClient(viewClient)
                        session.updateTerminalSessionClient(sessionClient)
                        attachSession(session)
                        isFocusable = true
                        isFocusableInTouchMode = true
                    }
                },
                update = { view ->
                    terminalViewRef = view
                    view.setTerminalViewClient(viewClient)
                    if (view.currentSession != session) {
                        session.updateTerminalSessionClient(sessionClient)
                        view.attachSession(session)
                    }
                },
            )
        }

        ExtraKeysPanel(
            ctrlState = ctrlState,
            altState = altState,
            onToggleCtrl = {
                ctrlState = when (ctrlState) {
                    ModifierState.OFF -> ModifierState.ON
                    ModifierState.ON -> ModifierState.OFF
                    ModifierState.LOCKED -> ModifierState.OFF
                }
            },
            onLockCtrl = {
                ctrlState = if (ctrlState == ModifierState.LOCKED) ModifierState.OFF else ModifierState.LOCKED
            },
            onToggleAlt = {
                altState = when (altState) {
                    ModifierState.OFF -> ModifierState.ON
                    ModifierState.ON -> ModifierState.OFF
                    ModifierState.LOCKED -> ModifierState.OFF
                }
            },
            onLockAlt = {
                altState = if (altState == ModifierState.LOCKED) ModifierState.OFF else ModifierState.LOCKED
            },
            onKeyAction = onKeyAction,
            onCharAction = onCharAction,
        )
    }
}
