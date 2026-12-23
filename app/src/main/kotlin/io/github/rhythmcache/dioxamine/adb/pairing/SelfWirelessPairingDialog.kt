package io.github.rhythmcache.dioxamine.adb.pairing

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.github.rhythmcache.dioxamine.R
import io.github.rhythmcache.dioxamine.adb.AdbViewModel
import io.github.rhythmcache.dioxamine.core.ConnectionState

/**
 * Entry point for pairing this device with itself. Pairing code input is done
 * entirely from the notification, which keeps the user inside Developer options
 * while the system pairing dialog is open.
 */
@Composable
fun SelfWirelessPairingDialog(
    vm: AdbViewModel,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    AdbPairingController.init(context.applicationContext)
    val session by AdbPairingController.state.collectAsState()
    val lifecycleOwner = LocalLifecycleOwner.current

    var notificationGranted by remember { mutableStateOf(AdbPairingController.hasNotificationPermission()) }
    var startError by remember { mutableStateOf<String?>(null) }
    var startRequested by remember { mutableStateOf(false) }
    var manualConnectPort by remember { mutableStateOf("") }

    val notificationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        notificationGranted = granted || AdbPairingController.hasNotificationPermission()
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                notificationGranted = AdbPairingController.hasNotificationPermission()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Dialog(
        onDismissRequest = { if (session?.isTerminal != false) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            shape = MaterialTheme.shapes.extraLarge,
            tonalElevation = 6.dp,
            modifier = Modifier.fillMaxWidth(0.92f).heightIn(max = 600.dp).padding(vertical = 16.dp),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    stringResource(R.string.wireless_pairing_entry),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Medium,
                )
                Text(
                    stringResource(R.string.wireless_pairing_description),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                // "Open Developer options" stays available in every state: the system
                // pairing dialog that carries the code lives there, so returning to it
                // must never require cancelling or restarting the session.
                PermissionRow(
                    label = stringResource(R.string.wireless_pairing_permission_notification),
                    granted = notificationGranted,
                    grantedText = stringResource(R.string.wireless_pairing_permission_granted),
                    deniedText = stringResource(R.string.wireless_pairing_permission_denied),
                ) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    } else {
                        notificationGranted = true
                    }
                }

                if (!notificationGranted) {
                    Text(
                        stringResource(R.string.wireless_pairing_need_permission),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }

                startError?.let { error ->
                    Text(error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            if (!notificationGranted) {
                                startError = context.getString(R.string.wireless_pairing_need_permission)
                                return@Button
                            }
                            startRequested = true
                            startError = null
                            runCatching {
                                AdbPairingController.startSession(
                                    host = null,
                                    port = null,
                                    autoConnect = true,
                                    // The pairing code is entered from the notification so the
                                    // user can keep the system "pair with code" dialog open in
                                    // Developer options; the service posts that notification.
                                    attachService = true,
                                )
                            }.onFailure { e ->
                                startRequested = false
                                startError = e.message ?: e.toString()
                            }
                        },
                        enabled = startRequested.not(),
                    ) {
                        Text(stringResource(R.string.wireless_pairing_start))
                    }
                    OutlinedButton(
                        onClick = {
                            SelfPairingPermissionRequests.openDeveloperSettings(context)
                        },
                    ) {
                        Text(stringResource(R.string.wireless_pairing_open_developer))
                    }
                }

                session?.let { state ->
                    HorizontalDivider()
                    Text(
                        when {
                            state.status == "waiting" -> stringResource(R.string.wireless_pairing_status_waiting)
                            state.status == "pairing" -> stringResource(R.string.wireless_pairing_pairing)
                            state.status == "success" -> stringResource(R.string.wireless_pairing_connect_now)
                            state.status == "cancelled" -> stringResource(R.string.wireless_pairing_cancelled)
                            else -> stringResource(R.string.wireless_pairing_failed, state.message ?: state.errorCode ?: "")
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                    )
                    state.pairingPort?.let {
                        Text(
                            stringResource(R.string.wireless_pairing_port_detected, it),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    } ?: Text(
                        stringResource(R.string.wireless_pairing_port_unknown),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    state.message?.let { message ->
                        if (!state.isTerminal) {
                            Text(message, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    if (state.isTerminal) {
                        if (state.status == "failed" || state.status == "cancelled") {
                            Text(
                                stringResource(R.string.wireless_pairing_manual_fallback),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (state.status == "success" && state.connectPort != null) {
                                Button(
                                    onClick = {
                                        AdbPairingController.requestConnect(
                                            state.connectHost ?: "127.0.0.1",
                                            state.connectPort,
                                        )
                                    },
                                ) {
                                    Text(stringResource(R.string.wireless_pairing_connect_now))
                                }
                            }
                            if (state.status == "success" && state.connectPort == null) {
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedTextField(
                                        value = manualConnectPort,
                                        onValueChange = { manualConnectPort = it.filter(Char::isDigit).take(5) },
                                        label = { Text(stringResource(R.string.wireless_pairing_connect_port_hint)) },
                                        singleLine = true,
                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                    Button(
                                        onClick = {
                                            val port = manualConnectPort.toIntOrNull()
                                            if (port != null && port in 1..65535) {
                                                AdbPairingController.requestConnect(
                                                    state.connectHost ?: "127.0.0.1",
                                                    port,
                                                )
                                            }
                                        },
                                        enabled = manualConnectPort.toIntOrNull()?.let { it in 1..65535 } == true,
                                    ) {
                                        Text(stringResource(R.string.wireless_pairing_connect_now))
                                    }
                                }
                            }
                            OutlinedButton(
                                onClick = {
                                    startRequested = false
                                    AdbPairingController.clearTerminalState()
                                },
                            ) {
                                Text(stringResource(R.string.btn_ok))
                            }
                        }
                    } else {
                        TextButton(
                            onClick = {
                                AdbPairingController.cancelSession(state.sessionId)
                                startRequested = false
                            },
                        ) {
                            Text(stringResource(R.string.wireless_pairing_cancel))
                        }
                    }
                }

                if (session?.isTerminal != false) {
                    TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.End)) {
                        Text(stringResource(R.string.btn_cancel))
                    }
                }

                // Reflect an already-connected self endpoint.
                val localConnected = vm.devices.values.any { conn ->
                    conn.state is ConnectionState.Connected &&
                        (conn.id.startsWith("127.0.0.1:") || conn.id.startsWith("localhost:") ||
                            conn.id.startsWith("tls:127.0.0.1:") || conn.id.startsWith("tls:localhost:"))
                }
                if (localConnected) {
                    Text(
                        vm.devices.values.first { conn ->
                            conn.state is ConnectionState.Connected &&
                                (conn.id.startsWith("127.0.0.1:") || conn.id.startsWith("localhost:") ||
                                    conn.id.startsWith("tls:127.0.0.1:") || conn.id.startsWith("tls:localhost:"))
                        }.let { it.model ?: it.label },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }
    }
}

@Composable
private fun PermissionRow(
    label: String,
    granted: Boolean,
    grantedText: String,
    deniedText: String,
    onRequest: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyMedium)
            Text(
                if (granted) grantedText else deniedText,
                style = MaterialTheme.typography.bodySmall,
                color = if (granted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
            )
        }
        if (!granted) {
            TextButton(onClick = onRequest) {
                Text(stringResource(R.string.btn_allow))
            }
        }
    }
}
