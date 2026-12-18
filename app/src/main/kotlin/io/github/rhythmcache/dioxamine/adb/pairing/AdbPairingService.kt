package io.github.rhythmcache.dioxamine.adb.pairing

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput
import androidx.core.content.ContextCompat
import io.github.rhythmcache.dioxamine.MainActivity
import io.github.rhythmcache.dioxamine.R
import io.github.rhythmcache.dioxamine.core.AppLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Short-lived foreground service that owns the pairing notification.
 * It keeps the process alive while the user is in Developer options and relays
 * the RemoteInput pairing code to [AdbPairingController].
 */
class AdbPairingService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var observeJob: Job? = null
    private var sessionId: String? = null
    private var terminalHandled = false

    override fun onCreate() {
        super.onCreate()
        AdbPairingController.init(applicationContext)
        createChannel()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_SUBMIT_CODE -> {
                handleRemoteInput(intent)
                return START_NOT_STICKY
            }
            ACTION_CANCEL -> {
                AdbPairingController.cancelSession(sessionId)
                finishAndStop(removeNotification = true)
                return START_NOT_STICKY
            }
            else -> {
                terminalHandled = false
                sessionId = intent?.getStringExtra(EXTRA_SESSION_ID) ?: AdbPairingController.state.value?.sessionId
                startInForeground()
                observe()
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        observeJob?.cancel()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun observe() {
        observeJob?.cancel()
        observeJob = serviceScope.launch {
            AdbPairingController.state.collect { state ->
                val id = sessionId
                if (state == null || (id != null && state.sessionId != id)) return@collect
                if (state.isTerminal) {
                    handleTerminal(state)
                } else {
                    val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                    nm.notify(NOTIFICATION_ID, buildNotification(state))
                }
            }
        }
    }

    private fun handleTerminal(state: AdbPairingSessionState) {
        if (terminalHandled) return
        terminalHandled = true
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (state.status == "cancelled") {
            nm.cancel(NOTIFICATION_ID)
            finishAndStop(removeNotification = true)
            return
        }
        // Give the user a short, visible result without switching away from Developer options.
        val finalNotification = buildTerminalNotification(state)
        runCatching {
            stopForeground(STOP_FOREGROUND_DETACH)
        }
        nm.notify(NOTIFICATION_ID, finalNotification)
        stopSelf()
    }

    private fun finishAndStop(removeNotification: Boolean) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (removeNotification) nm.cancel(NOTIFICATION_ID)
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    private fun startInForeground() {
        val notification = buildNotification(AdbPairingController.state.value)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            runCatching {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
                )
            }.onFailure { e ->
                AppLogger.e(TAG, "startForeground specialUse failed: ${e.message}", e)
                runCatching { startForeground(NOTIFICATION_ID, notification) }
            }
        } else {
            runCatching { startForeground(NOTIFICATION_ID, notification) }
                .onFailure { e -> AppLogger.e(TAG, "startForeground failed: ${e.message}", e) }
        }
    }

    private fun handleRemoteInput(intent: Intent) {
        val results = RemoteInput.getResultsFromIntent(intent) ?: return
        val code = results.getCharSequence(KEY_PAIRING_CODE)?.toString()?.trim().orEmpty()
        val port = results.getCharSequence(KEY_PAIRING_PORT)?.toString()?.trim()?.toIntOrNull()
            ?: intent.getIntExtra(EXTRA_PAIRING_PORT, -1).takeIf { it in 1..65535 }
        val sid = intent.getStringExtra(EXTRA_SESSION_ID) ?: AdbPairingController.state.value?.sessionId
        val submitted = when {
            code.isNotEmpty() -> AdbPairingController.submitCode(sid, code, port)
            port != null -> AdbPairingController.submitPort(sid, port)
            else -> false
        }
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val state = AdbPairingController.state.value
        if (state == null || state.isTerminal) return
        if (state.status == "waiting") {
            val textOverride = if (submitted) null else getString(R.string.wireless_pairing_code_invalid)
            nm.notify(NOTIFICATION_ID, buildNotification(state, contextTextOverride = textOverride))
        } else {
            nm.notify(NOTIFICATION_ID, buildNotification(state))
        }
    }

    private fun buildNotification(
        state: AdbPairingSessionState?,
        contextTextOverride: String? = null,
    ): Notification {
        val contentText = contextTextOverride ?: when {
            state == null -> getString(R.string.wireless_pairing_waiting)
            state.status == "pairing" -> getString(R.string.wireless_pairing_pairing)
            state.pairingPort == null ->
                getString(R.string.wireless_pairing_port_not_detected_notification)
            else -> getString(R.string.wireless_pairing_notification_input_hint)
        }
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(io.github.rhythmcache.dioxamine.R.drawable.ic_launcher_foreground)
            .setContentTitle(getString(R.string.wireless_pairing_title))
            .setContentText(contentText)
            .setStyle(NotificationCompat.BigTextStyle().bigText(contentText))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(openAppIntent())

        val sid = state?.sessionId ?: sessionId
        val waitingForInput = state == null || state.status == "waiting"
        if (waitingForInput) {
            val codeNeeded = state?.codeReceived != true
            if (codeNeeded) {
                val codeIntent = Intent(this, AdbPairingService::class.java).apply {
                    action = ACTION_SUBMIT_CODE
                    putExtra(EXTRA_SESSION_ID, sid)
                }
                val codeAction = NotificationCompat.Action.Builder(
                    android.R.drawable.ic_menu_edit,
                    getString(R.string.wireless_pairing_enter_code),
                    PendingIntent.getService(
                        this,
                        REQUEST_CODE_CODE,
                        codeIntent,
                        PendingIntent.FLAG_UPDATE_CURRENT or mutableBitFlag(),
                    ),
                ).addRemoteInput(
                    RemoteInput.Builder(KEY_PAIRING_CODE)
                        .setLabel(getString(R.string.wireless_pairing_code_hint))
                        .setAllowFreeFormInput(true)
                        .build(),
                ).setAllowGeneratedReplies(false).build()
                builder.addAction(codeAction)
            }

            if (state?.pairingPort == null) {
                val portIntent = Intent(this, AdbPairingService::class.java).apply {
                    action = ACTION_SUBMIT_CODE
                    putExtra(EXTRA_SESSION_ID, sid)
                }
                val portAction = NotificationCompat.Action.Builder(
                    android.R.drawable.ic_menu_edit,
                    getString(R.string.wireless_pairing_enter_port),
                    PendingIntent.getService(
                        this,
                        REQUEST_CODE_PORT,
                        portIntent,
                        PendingIntent.FLAG_UPDATE_CURRENT or mutableBitFlag(),
                    ),
                ).addRemoteInput(
                    RemoteInput.Builder(KEY_PAIRING_PORT)
                        .setLabel(getString(R.string.wireless_pairing_port_hint))
                        .setAllowFreeFormInput(true)
                        .build(),
                ).setAllowGeneratedReplies(false).build()
                builder.addAction(portAction)
            }
        }

        val settingsIntent = Intent(android.provider.Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val settingsPending = PendingIntent.getActivity(
            this,
            REQUEST_CODE_SETTINGS,
            settingsIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        builder.addAction(android.R.drawable.ic_menu_manage, getString(R.string.wireless_pairing_open_settings), settingsPending)

        val cancelIntent = Intent(this, AdbPairingService::class.java).apply {
            action = ACTION_CANCEL
        }
        val cancelPending = PendingIntent.getService(
            this,
            REQUEST_CODE_CANCEL,
            cancelIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        builder.addAction(android.R.drawable.ic_menu_close_clear_cancel, getString(R.string.wireless_pairing_cancel), cancelPending)
        return builder.build()
    }

    private fun mutableBitFlag(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0

    private fun buildTerminalNotification(state: AdbPairingSessionState): Notification {
        val text = terminalMessage(state)
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(getString(R.string.wireless_pairing_title))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setTimeoutAfter(if (state.status == "success") 4500L else 3500L)
            .setContentIntent(openAppIntent())
        return builder.build()
    }

    private fun openAppIntent(): PendingIntent {
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        return PendingIntent.getActivity(
            this,
            REQUEST_CODE_APP,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.wireless_pairing_channel_name),
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                description = getString(R.string.wireless_pairing_channel_desc)
                setShowBadge(false)
                lockscreenVisibility = Notification.VISIBILITY_PRIVATE
            }
            val nm = getSystemService(NotificationManager::class.java)
            nm?.createNotificationChannel(channel)
        }
    }

    private fun terminalMessage(state: AdbPairingSessionState): String =
        when {
            state.status == "success" -> if (state.connectPort != null) {
                getString(R.string.wireless_pairing_success_connecting, state.connectPort)
            } else {
                getString(R.string.wireless_pairing_success_no_port)
            }
            state.status == "cancelled" -> getString(R.string.wireless_pairing_cancelled)
            state.errorCode == "PAIR_CODE_REJECTED" -> getString(R.string.wireless_pairing_code_rejected)
            state.errorCode == "PORT_CLOSED" -> getString(R.string.wireless_pairing_port_closed)
            state.errorCode == "TIMEOUT" -> getString(R.string.wireless_pairing_timeout)
            state.errorCode == "INVALID_ARGUMENT" -> getString(R.string.wireless_pairing_port_not_found)
            else -> getString(R.string.wireless_pairing_failed, state.message ?: state.errorCode ?: "unknown")
        }

    companion object {
        private const val TAG = "AdbPairingService"
        const val CHANNEL_ID = "dioxamine_adb_pairing_channel"
        const val NOTIFICATION_ID = 1002
        const val ACTION_START = "io.github.rhythmcache.dioxamine.action.PAIRING_START"
        const val ACTION_SUBMIT_CODE = "io.github.rhythmcache.dioxamine.action.PAIRING_SUBMIT_CODE"
        const val ACTION_CANCEL = "io.github.rhythmcache.dioxamine.action.PAIRING_CANCEL"
        const val EXTRA_SESSION_ID = "session_id"
        const val EXTRA_PAIRING_PORT = "pairing_port"
        const val KEY_PAIRING_CODE = "pairing_code"
        const val KEY_PAIRING_PORT = "pairing_port_input"
        private const val REQUEST_CODE_CODE = 3101
        private const val REQUEST_CODE_PORT = 3106
        private const val REQUEST_CODE_SETTINGS = 3103
        private const val REQUEST_CODE_CANCEL = 3104
        private const val REQUEST_CODE_APP = 3105

        fun start(context: Context, sessionId: String) {
            val intent = Intent(context, AdbPairingService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_SESSION_ID, sessionId)
            }
            ContextCompat.startForegroundService(context, intent)
        }
    }
}
