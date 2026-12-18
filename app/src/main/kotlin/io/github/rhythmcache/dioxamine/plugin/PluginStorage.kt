package io.github.rhythmcache.dioxamine.plugin

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import java.io.File

/**
 * Host-side storage helper shared by the plugin filesystem and archive bridges.
 *
 * Plugins holding the `storage` permission operate on a real filesystem path.
 * Everything inside the app sandbox is always allowed. The rest of the shared
 * storage is only reachable after the user grants "All files access"
 * (Android 11+) or the legacy WRITE_EXTERNAL_STORAGE runtime permission
 * (Android 7-10).
 */
object PluginStorage {
    private val SHARED_ROOTS = listOf("/sdcard", "/storage", "/mnt/media_rw")

    fun hasFullAccess(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
                PackageManager.PERMISSION_GRANTED
        }

    /**
     * Opens the system screen that lets the user grant full storage access.
     * Returns true when a settings screen was launched.
     */
    fun requestAccess(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val appIntent =
                Intent(
                    Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    Uri.parse("package:${context.packageName}"),
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (runCatching { context.startActivity(appIntent) }.isSuccess) return true

            val allIntent =
                Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (runCatching { context.startActivity(allIntent) }.isSuccess) return true
        }

        val details =
            Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:${context.packageName}"),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching { context.startActivity(details) }.isSuccess
    }

    fun roots(context: Context): List<StorageRoot> {
        val result = mutableListOf<StorageRoot>()

        val primary = Environment.getExternalStorageDirectory()
        result += StorageRoot(primary.absolutePath, "Internal storage", "shared")

        runCatching {
            context.getExternalFilesDirs(null)
        }.getOrDefault(emptyArray()).filterNotNull().forEachIndexed { index, dir ->
            if (index == 0) return@forEachIndexed
            val root = removableRootOf(dir) ?: return@forEachIndexed
            result += StorageRoot(root.absolutePath, root.name, "removable")
        }

        context.getExternalFilesDir(null)?.let {
            result += StorageRoot(it.absolutePath, "App external files", "app")
        }
        result += StorageRoot(context.filesDir.absolutePath, "App private files", "app")

        return result.distinctBy { it.path }
    }

    private fun removableRootOf(dir: File): File? {
        // /storage/XXXX-XXXX/Android/data/<pkg>/files -> /storage/XXXX-XXXX
        var current: File? = dir
        repeat(4) { current = current?.parentFile }
        return current?.takeIf { it.parentFile?.absolutePath == "/storage" }
    }

    /**
     * Resolves a plugin-supplied absolute path and enforces the allowed roots.
     *
     * @throws IllegalArgumentException for malformed paths
     * @throws SecurityException when the path escapes the allowed storage roots
     */
    fun resolve(context: Context, rawPath: String): File {
        val trimmed = rawPath.trim()
        if (trimmed.isEmpty()) throw IllegalArgumentException("Storage path cannot be empty")
        if (trimmed.contains('\u0000')) throw IllegalArgumentException("Invalid storage path")
        if (!File(trimmed).isAbsolute) {
            throw IllegalArgumentException("Storage path must be absolute: $trimmed")
        }

        val canonical =
            runCatching { File(trimmed).canonicalFile }.getOrElse {
                throw IllegalArgumentException("Invalid storage path: $trimmed")
            }
        if (!isAllowed(context, canonical)) {
            throw SecurityException(
                "Storage access denied for '$canonical'. " +
                    "Declare the 'storage' permission and grant All files access first.",
            )
        }
        return canonical
    }

    private fun isAllowed(context: Context, file: File): Boolean {
        val appDirs =
            listOfNotNull(
                context.filesDir,
                context.cacheDir,
                context.noBackupFilesDir,
                context.getExternalFilesDir(null),
                context.getExternalCacheDir(),
            )
        if (appDirs.any { file.isInside(it) }) return true

        if (!hasFullAccess(context)) return false
        return SHARED_ROOTS.any { root ->
            val rootFile = File(root)
            file.isInside(rootFile) || runCatching { file.canonicalPath == rootFile.canonicalPath }.getOrDefault(false)
        }
    }

    private fun File.isInside(parent: File): Boolean {
        val parentPath = runCatching { parent.canonicalPath }.getOrNull() ?: return false
        val path = runCatching { canonicalPath }.getOrNull() ?: return false
        return path == parentPath || path.startsWith(parentPath.trimEnd(File.separatorChar) + File.separator)
    }
}

data class StorageRoot(
    val path: String,
    val label: String,
    val kind: String,
)