package io.github.rhythmcache.dioxamine

import android.app.Application
import io.github.rhythmcache.dioxamine.core.AppLogger

class DioxamineApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        AppLogger.init(this)
        io.github.rhythmcache.dioxamine.adb.pairing.AdbPairingController.init(this)
        if (getSharedPreferences("settings", MODE_PRIVATE).getBoolean(io.github.rhythmcache.dioxamine.dsh.DshBridgeService.KEY_ENABLED, false)) {
            runCatching { io.github.rhythmcache.dioxamine.dsh.DshBridgeService.start(this) }
        }
    }
}
