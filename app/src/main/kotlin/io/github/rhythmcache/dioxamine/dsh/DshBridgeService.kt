package io.github.rhythmcache.dioxamine.dsh

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Environment
import android.os.IBinder
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import io.github.rhythmcache.dioxamine.MainActivity
import io.github.rhythmcache.dioxamine.R
import io.github.rhythmcache.dioxamine.core.AppLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.security.SecureRandom

/**
 * Foreground service that exposes the shared [DioxOps] over a loopback HTTP
 * RPC. It is intentionally a background companion, not a second device stack:
 * USB/ADB sessions continue to live in the app's ViewModels via [DshRuntime].
 */
class DshBridgeService : Service() {
    private var server: DshHttpServer? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var idleJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        if (intent?.action == ACTION_STOP) {
            stopBridge()
            return START_NOT_STICKY
        }
        startBridge()
        return START_STICKY
    }

    override fun onDestroy() {
        idleJob?.cancel()
        server?.stop()
        server = null
        writeDiscovery(false)
        scope.cancel()
        isRunning = false
        getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(KEY_PORT, 0).apply()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startBridge() {
        if (server != null) return
        if (!DshRuntime.isRegistered()) {
            AppLogger.w(TAG, "DshRuntime has no device providers; bridge starts but ops will report NO_DEVICE")
        }
        val token = randomToken()
        val queue = DshJobQueue(DshRuntime.createOps(applicationContext), scope)
        val httpServer = DshHttpServer(token, queue)
        val port =
            try {
                httpServer.start()
            } catch (e: Exception) {
                AppLogger.e(TAG, "Failed to start loopback server", e)
                stopSelf()
                return
            }
        server = httpServer
        try {
            startForegroundCompat(port)
        } catch (e: Exception) {
            AppLogger.e(TAG, "Failed to enter foreground", e)
            httpServer.stop()
            server = null
            stopSelf()
            return
        }
        isRunning = true
        getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(KEY_PORT, port).apply()
        writeDiscovery(true, port, token)
        scheduleIdleCheck()
        AppLogger.i(TAG, "DSH bridge listening on 127.0.0.1:$port")
    }

    private fun stopBridge() {
        idleJob?.cancel()
        server?.stop()
        server = null
        isRunning = false
        writeDiscovery(false)
        getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_ENABLED, false)
            .putInt(KEY_PORT, 0)
            .apply()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
        stopSelf()
    }

    private fun scheduleIdleCheck() {
        idleJob?.cancel()
        idleJob =
            scope.launch {
                while (isActive) {
                    delay(30_000)
                    val minutes =
                        getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                            .getInt(KEY_IDLE_MINUTES, 0)
                    if (minutes <= 0) continue
                    val current = server ?: continue
                    if (current.isIdle(System.currentTimeMillis(), minutes * 60_000L)) {
                        AppLogger.i(TAG, "DSH bridge idle for $minutes minutes; stopping")
                        withContextMain { stopBridge() }
                        break
                    }
                }
            }
    }

    private suspend fun withContextMain(block: () -> Unit) {
        kotlinx.coroutines.withContext(Dispatchers.Main) { block() }
    }

    private fun randomToken(): String {
        val bytes = ByteArray(32)
        SecureRandom().nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it.toInt() and 0xFF) }
    }

    private fun writeDiscovery(
        enabled: Boolean,
        port: Int = 0,
        token: String? = null,
    ) {
        val dir = File(Environment.getExternalStorageDirectory(), "Download/DSH-Go")
        val file = File(dir, DISCOVERY_NAME)
        try {
            if (!enabled) {
                if (file.exists()) {
                    file.writeText(buildJsonObject { put("enabled", false) }.toString())
                }
                return
            }
            if (!dir.exists() && !dir.mkdirs() && !dir.isDirectory) {
                AppLogger.w(TAG, "Cannot create discovery directory: ${dir.absolutePath}")
                return
            }
            val payload =
                buildJsonObject {
                    put("enabled", true)
                    put("port", port)
                    put("token", token ?: "")
                    put("pid", android.os.Process.myPid())
                    put("ts", System.currentTimeMillis())
                }.toString()
            val temp = File(dir, "$DISCOVERY_NAME.tmp")
            temp.writeText(payload)
            if (!temp.renameTo(file)) {
                temp.copyTo(file, overwrite = true)
                temp.delete()
            }
        } catch (e: Exception) {
            AppLogger.w(TAG, "Failed to write DSH discovery file: ${e.message}")
        }
    }

    private fun startForegroundCompat(port: Int) {
        val notification = buildNotification(port)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun buildNotification(port: Int): Notification {
        val stopIntent = Intent(this, DshBridgeService::class.java).setAction(ACTION_STOP)
        val stopPending =
            PendingIntent.getService(
                this,
                2,
                stopIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        val openIntent = Intent(this, MainActivity::class.java)
        val openPending =
            PendingIntent.getActivity(
                this,
                1,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        return NotificationCompat
            .Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(getString(R.string.dsh_notification_title))
            .setContentText(getString(R.string.dsh_notification_text, port))
            .setOngoing(true)
            .setContentIntent(openPending)
            .addAction(0, getString(R.string.dsh_notification_stop), stopPending)
            .build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel =
                NotificationChannel(
                    CHANNEL_ID,
                    getString(R.string.dsh_notification_channel_name),
                    NotificationManager.IMPORTANCE_LOW,
                ).apply {
                    description = getString(R.string.dsh_notification_channel_desc)
                    setShowBadge(false)
                }
            getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)
        }
    }

    companion object {
        private const val TAG = "DshBridgeService"
        const val CHANNEL_ID = "dioxamine_dsh_bridge"
        const val NOTIFICATION_ID = 1002
        const val ACTION_STOP = "io.github.rhythmcache.dioxamine.action.STOP_DSH_BRIDGE"
        const val PREFS = "settings"
        const val KEY_ENABLED = "dsh_bridge_enabled"
        const val KEY_IDLE_MINUTES = "dsh_bridge_idle_minutes"
        const val KEY_PORT = "dsh_bridge_port"
        const val DISCOVERY_NAME = "dioxamine-bridge.json"

        @Volatile
        var isRunning: Boolean = false
            private set

        fun start(context: Context) {
            val intent = Intent(context, DshBridgeService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, DshBridgeService::class.java))
        }
    }
}
