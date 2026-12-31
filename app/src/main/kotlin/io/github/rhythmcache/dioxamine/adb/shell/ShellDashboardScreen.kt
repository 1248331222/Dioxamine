package io.github.rhythmcache.dioxamine.adb.shell

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.github.rhythmcache.dioxamine.R
import io.github.rhythmcache.dioxamine.adb.AdbViewModel
import io.github.rhythmcache.dioxamine.core.ConnectionState

/**
 * Replaces the old single ADB shell screen with a window dashboard. Each card
 * is an independent local or ADB shell session.
 */
@Composable
fun ShellDashboardScreen(vm: AdbViewModel) {
    val context = LocalContext.current
    LaunchedEffect(Unit) { ShellSessionManager.initialize(context) }

    val windows by ShellSessionManager.windows.collectAsState()
    val activeId by ShellSessionManager.activeWindowId.collectAsState()
    var showNewWindow by remember { mutableStateOf(false) }
    var renameTarget by remember { mutableStateOf<ShellWindow?>(null) }
    var renameText by remember { mutableStateOf("") }

    val activeWindow = windows.firstOrNull { it.id == activeId }

    Column(
        modifier = Modifier.fillMaxSize().background(Color.Transparent),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.shell_manager_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = stringResource(R.string.shell_manager_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            FilledTonalButton(onClick = { showNewWindow = true }) {
                Icon(Icons.Default.Add, contentDescription = null)
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.shell_new_window))
            }
        }

        if (windows.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Icons.Default.Terminal, contentDescription = null, modifier = Modifier.size(44.dp))
                    Spacer(Modifier.height(10.dp))
                    Text(stringResource(R.string.shell_empty_title), style = MaterialTheme.typography.titleSmall)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        stringResource(R.string.shell_empty_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(12.dp))
                    FilledTonalButton(onClick = { showNewWindow = true }) {
                        Text(stringResource(R.string.shell_new_window))
                    }
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(windows, key = { it.id }) { window ->
                    ShellWindowCard(
                        window = window,
                        active = window.id == activeId,
                        onOpen = { ShellSessionManager.openWindow(window.id) },
                        onMinimize = { ShellSessionManager.minimizeWindow(window.id) },
                        onClose = { ShellSessionManager.closeWindow(window.id) },
                        onRename = {
                            renameTarget = window
                            renameText = window.name
                        },
                    )
                }
            }
        }
    }

    if (showNewWindow) {
        NewShellWindowDialog(
            vm = vm,
            onDismiss = { showNewWindow = false },
            onCreateLocal = {
                showNewWindow = false
                ShellSessionManager.createLocalWindow()
            },
            onCreateAdb = { deviceId, client, v2 ->
                showNewWindow = false
                val label = vm.devices[deviceId]?.label ?: deviceId
                ShellSessionManager.createAdbWindow(deviceId, client, v2, "ADB: $label")
            },
        )
    }

    renameTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text(stringResource(R.string.shell_rename_title)) },
            text = {
                OutlinedTextField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    ShellSessionManager.renameWindow(target.id, renameText)
                    renameTarget = null
                }) { Text(stringResource(R.string.btn_ok)) }
            },
            dismissButton = {
                TextButton(onClick = { renameTarget = null }) { Text(stringResource(R.string.btn_cancel)) }
            },
        )
    }

    activeWindow?.let { window ->
        Dialog(
            onDismissRequest = { ShellSessionManager.minimizeWindow(window.id) },
            properties = DialogProperties(
                usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false,
            ),
        ) {
            Surface(modifier = Modifier.fillMaxSize(), color = Color.Black) {
                ShellWindowPane(
                    window = window,
                    onMinimize = { ShellSessionManager.minimizeWindow(window.id) },
                    onClose = { ShellSessionManager.closeWindow(window.id) },
                )
            }
        }
    }
}

@Composable
private fun ShellWindowCard(
    window: ShellWindow,
    active: Boolean,
    onOpen: () -> Unit,
    onMinimize: () -> Unit,
    onClose: () -> Unit,
    onRename: () -> Unit,
) {
    val state by window.backend.state.collectAsState()
    val (statusText, statusColor) = when {
        active -> stringResource(R.string.shell_status_foreground) to Color(0xFF4CAF50)
        state == ShellSessionState.STARTING -> stringResource(R.string.shell_status_starting) to Color(0xFFFFB300)
        state == ShellSessionState.ACTIVE -> stringResource(R.string.shell_status_background) to Color(0xFF64B5F6)
        state == ShellSessionState.ERROR -> stringResource(R.string.shell_status_error) to Color(0xFFEF5350)
        state == ShellSessionState.CLOSED -> stringResource(R.string.shell_status_stopped) to Color(0xFF9E9E9E)
        else -> stringResource(R.string.shell_status_idle) to Color(0xFF9E9E9E)
    }

    Card(
        modifier = Modifier.fillMaxWidth().clickable { onOpen() },
        shape = RoundedCornerShape(14.dp),
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    if (window.type == ShellWindowType.LOCAL) Icons.Default.Terminal else Icons.Default.Computer,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                    tint = MaterialTheme.colorScheme.primary,
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = window.name,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.weight(1f),
                )
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .background(statusColor, RoundedCornerShape(50)),
                )
                Spacer(Modifier.width(6.dp))
                Text(text = statusText, style = MaterialTheme.typography.labelSmall, color = statusColor)
            }
            if (window.type == ShellWindowType.ADB && !window.deviceId.isNullOrBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = window.deviceId,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (active) {
                    OutlinedButton(onClick = onMinimize) {
                        Text(stringResource(R.string.shell_minimize))
                    }
                } else {
                    FilledTonalButton(onClick = onOpen) {
                        Icon(Icons.Default.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.shell_open))
                    }
                }
                OutlinedButton(onClick = onClose) {
                    Icon(Icons.Default.Close, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.shell_close))
                }
                Spacer(Modifier.weight(1f))
                TextButton(onClick = onRename) { Text(stringResource(R.string.shell_rename)) }
            }
        }
    }
}

@Composable
private fun NewShellWindowDialog(
    vm: AdbViewModel,
    onDismiss: () -> Unit,
    onCreateLocal: () -> Unit,
    onCreateAdb: (String, io.github.rhythmcache.adb.AdbClient, Boolean) -> Unit,
) {
    val connected = vm.devices.values.filter {
        it.state is ConnectionState.Connected && it.client != null
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.shell_new_window)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.shell_new_local_hint), style = MaterialTheme.typography.bodySmall)
                FilledTonalButton(onClick = onCreateLocal, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Default.Terminal, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.shell_new_local))
                }
                if (connected.isNotEmpty()) {
                    Spacer(Modifier.height(4.dp))
                    Text(stringResource(R.string.shell_new_adb_hint), style = MaterialTheme.typography.labelMedium)
                    connected.forEach { conn ->
                        OutlinedButton(
                            onClick = { onCreateAdb(conn.id, conn.client!!, conn.supportsShellV2) },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Icon(Icons.Default.Computer, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(conn.label)
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.btn_cancel)) }
        },
    )
}
