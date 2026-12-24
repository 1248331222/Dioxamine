package io.github.rhythmcache.dioxamine.plugin

import android.content.Context
import android.content.SharedPreferences
import io.github.rhythmcache.dioxamine.core.AppLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

/**
 * Installs plugins bundled in the app asset plugins directory on first run (and again when the
 * bundled zip changes in an app update).
 *
 * The installed copy stays a normal, user-manageable plugin: permissions still use the
 * normal ask/allow flow, and the user may uninstall it. A seed marker keyed by the asset
 * name stores the SHA-256 of the last processed zip so an uninstalled bundled plugin is not
 * silently reinstalled on every launch; it only returns when the app ships a different zip.
 */
class BundledPluginSeeder(
    private val context: Context,
    private val installer: PluginInstaller,
) {
    companion object {
        private const val TAG = "BundledPluginSeeder"
        private const val ASSET_DIR = "plugins"
        private const val PREFS_NAME = "bundled_plugins"
        private val seedMutex = Mutex()
    }

    suspend fun seedInstalledPlugins() =
        withContext(Dispatchers.IO) {
            seedMutex.withLock {
                val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                val names =
                    runCatching { context.assets.list(ASSET_DIR) }
                        .getOrElse { e ->
                            AppLogger.w(TAG, "Failed to list bundled plugins: ${e.message}")
                            return@withLock
                        }
                        ?.filter { it.endsWith(".zip", ignoreCase = true) }
                        ?.sorted()
                        .orEmpty()
                for (name in names) {
                    val assetPath = "$ASSET_DIR/$name"
                    val bytes =
                        runCatching { context.assets.open(assetPath).use { it.readBytes() } }
                            .getOrElse { e ->
                                AppLogger.w(TAG, "Failed to read bundled plugin $assetPath: ${e.message}")
                                continue
                            }
                    val digest = sha256(bytes)
                    val markerKey = "seeded:$name"
                    if (prefs.getString(markerKey, null) == digest) continue
                    installOne(name, bytes, prefs, markerKey, digest)
                }
            }
        }

    private suspend fun installOne(
        name: String,
        bytes: ByteArray,
        prefs: SharedPreferences,
        markerKey: String,
        digest: String,
    ) {
        val temp = File(context.cacheDir, "bundled_plugin_$name")
        try {
            temp.writeBytes(bytes)
            when (val result = installer.installFromZipFile(temp)) {
                is PluginInstallResult.Installed -> {
                    prefs.edit().putString(markerKey, digest).apply()
                    AppLogger.d(TAG, "Installed bundled plugin $name (${result.manifest.id} ${result.manifest.versionNameOrCode()})")
                }
                is PluginInstallResult.Updated -> {
                    prefs.edit().putString(markerKey, digest).apply()
                    AppLogger.d(TAG, "Updated bundled plugin $name (${result.old.id} -> ${result.new.versionCode})")
                }
                is PluginInstallResult.UpdateRejected -> {
                    // A newer or same-version install exists (for example installed from a file).
                    // Remember this exact bundled zip so the check is not repeated every launch.
                    prefs.edit().putString(markerKey, digest).apply()
                    AppLogger.d(TAG, "Skipped bundled plugin $name: installed ${result.installed.versionCode} >= bundled ${result.attempted.versionCode}")
                }
                is PluginInstallResult.Error -> {
                    AppLogger.w(TAG, "Bundled plugin $name was not installed: ${result.message}")
                }
                is PluginInstallResult.PermissionDenied -> {
                    AppLogger.w(TAG, "Bundled plugin $name was not installed: new permissions were not confirmed")
                }
            }
        } catch (e: Exception) {
            AppLogger.w(TAG, "Failed to install bundled plugin $name: ${e.message}")
        } finally {
            if (temp.exists()) temp.delete()
        }
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun PluginManifest.versionNameOrCode(): String = "$version ($versionCode)"
}
