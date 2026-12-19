package io.github.rhythmcache.dioxamine.plugin

import android.content.Context
import android.net.Uri
import io.github.rhythmcache.dioxamine.R
import io.github.rhythmcache.dioxamine.core.AppLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

class PluginRepository(
    private val context: Context,
    scope: CoroutineScope,
) {
    companion object {
        private const val TAG = "PluginRepository"
    }

    private val installer = PluginInstaller(context)
    private val bundledPluginSeeder = BundledPluginSeeder(context, installer)
    private val installMutex = Mutex()
    private val _installedPlugins = MutableStateFlow<List<PluginManifest>>(emptyList())
    val installedPlugins: StateFlow<List<PluginManifest>> = _installedPlugins.asStateFlow()

    private val _availableUpdates = MutableStateFlow<Map<String, PluginUpdateInfo>>(emptyMap())
    val availableUpdates: StateFlow<Map<String, PluginUpdateInfo>> = _availableUpdates.asStateFlow()
    private val checkUpdatesMutex = Mutex()

    init {
        scope.launch {
            bundledPluginSeeder.seedInstalledPlugins()
            refresh()
        }
    }

    suspend fun refresh() =
        withContext(Dispatchers.IO) {
            val pluginsDir = File(context.filesDir, "plugins")
            if (!pluginsDir.exists() || !pluginsDir.isDirectory) {
                _installedPlugins.value = emptyList()
                _availableUpdates.value = emptyMap()
                return@withContext
            }

            val dirs = pluginsDir.listFiles()?.filter { it.isDirectory } ?: emptyList()
            val validManifests = mutableListOf<PluginManifest>()

            for (dir in dirs) {
                val manifestFile = File(dir, "plugin.json")
                if (!manifestFile.exists() || !manifestFile.isFile) {
                    AppLogger.w(TAG, "Missing plugin.json in directory: ${dir.name}")
                    continue
                }

                runCatching {
                    manifestFile.readText()
                }.onSuccess { json ->
                    parseManifest(json).fold(
                        onSuccess = { manifest ->
                            if (dir.name == manifest.id) {
                                validManifests.add(manifest)
                            } else {
                                AppLogger.w(TAG, "Directory name '${dir.name}' does not match manifest ID '${manifest.id}'")
                            }
                        },
                        onFailure = { err ->
                            AppLogger.w(TAG, "Invalid plugin.json manifest in ${dir.name}: ${err.message}")
                        },
                    )
                }.onFailure { err ->
                    AppLogger.w(TAG, "Failed to read plugin.json in ${dir.name}: ${err.message}")
                }
            }

            val plugins = validManifests.distinctBy { it.id }.sortedBy { it.name }
            _installedPlugins.value = plugins

            _availableUpdates.update { currentUpdates ->
                val manifestMap = plugins.associateBy { it.id }
                currentUpdates.filter { (id, update) ->
                    val installed = manifestMap[id]
                    installed != null && update.versionCode > installed.versionCode
                }
            }
        }

    suspend fun checkForUpdates() =
        withContext(Dispatchers.IO) {
            checkUpdatesMutex.withLock {
                val plugins = _installedPlugins.value
                val checkable = plugins.filter { !it.updateJson.isNullOrBlank() }
                if (checkable.isEmpty()) {
                    _availableUpdates.value = emptyMap()
                    return@withLock
                }

                val updates =
                    coroutineScope {
                        checkable.map { manifest ->
                            async {
                                val updateJsonUrl = manifest.updateJson ?: return@async null
                                val updateInfo = PluginUpdateChecker.fetchUpdate(updateJsonUrl, context)
                                if (updateInfo != null && updateInfo.id == manifest.id && updateInfo.versionCode > manifest.versionCode) {
                                    manifest.id to updateInfo
                                } else {
                                    null
                                }
                            }
                        }.awaitAll().filterNotNull().toMap()
                    }

                _availableUpdates.update { currentUpdates ->
                    val latestInstalled = _installedPlugins.value.associateBy { it.id }
                    (currentUpdates + updates).filter { (id, update) ->
                        val installed = latestInstalled[id]
                        installed != null && update.versionCode > installed.versionCode
                    }
                }
            }
        }

    /** Reads the currently installed manifest from disk. */
    suspend fun getInstalledManifest(pluginId: String): PluginManifest? =
        withContext(Dispatchers.IO) {
            val manifestFile = File(File(context.filesDir, "plugins"), "$pluginId/plugin.json")
            if (!manifestFile.isFile) return@withContext null
            runCatching { parseManifest(manifestFile.readText()).getOrNull() }.getOrNull()
                ?.takeIf { it.id == pluginId }
        }

    private suspend fun resolveUpdateSource(
        manifest: PluginManifest,
        sourceOverride: String?,
    ): Result<String> {
        val override = sourceOverride?.trim().takeIf { !it.isNullOrEmpty() }
        val source = override ?: manifest.updateJson?.trim().takeIf { !it.isNullOrEmpty() }
            ?: return Result.failure(IllegalStateException("NO_UPDATE_SOURCE: Plugin has no updateJson and no source was provided"))
        if (!PluginUpdateSources.isSupported(source)) {
            return Result.failure(
                IllegalArgumentException(
                    "INVALID_SOURCE: Update source must be http://, https://, file:, content:// or an absolute local path",
                ),
            )
        }
        return Result.success(source)
    }

    /** Checks the current plugin's update metadata against its installed manifest. */
    suspend fun checkSelfUpdate(
        pluginId: String,
        sourceOverride: String? = null,
    ): PluginSelfUpdateCheckResult =
        withContext(Dispatchers.IO) {
            val current = getInstalledManifest(pluginId)
                ?: return@withContext PluginSelfUpdateCheckResult.Error("PLUGIN_NOT_INSTALLED", "Plugin manifest not found")
            val source = resolveUpdateSource(current, sourceOverride).getOrElse { e ->
                return@withContext PluginSelfUpdateCheckResult.Error(
                    if (e.message.orEmpty().startsWith("INVALID_SOURCE")) "INVALID_SOURCE" else "NO_UPDATE_SOURCE",
                    e.message ?: "No update source",
                )
            }
            val info = PluginUpdateChecker.fetchUpdate(source, context)
                ?: return@withContext PluginSelfUpdateCheckResult.Error("UPDATE_CHECK_FAILED", "Failed to fetch or parse update metadata")
            if (info.id != pluginId) {
                return@withContext PluginSelfUpdateCheckResult.Error(
                    "UPDATE_ID_MISMATCH",
                    "Update metadata is for '${info.id}', not '$pluginId'",
                )
            }
            if (info.versionCode <= current.versionCode) {
                return@withContext PluginSelfUpdateCheckResult.UpToDate(current)
            }
            PluginSelfUpdateCheckResult.Available(current, info)
        }

    /**
     * Downloads and verifies an update without installing it. The caller must show the
     * user a confirmation and then call [installSelfUpdate], or discard the prepared file.
     */
    suspend fun prepareSelfUpdate(
        pluginId: String,
        sourceOverride: String? = null,
        onProgress: (PluginSelfUpdateProgress) -> Unit = {},
    ): PluginSelfUpdatePrepareResult =
        withContext(Dispatchers.IO) {
            val current = getInstalledManifest(pluginId)
                ?: return@withContext PluginSelfUpdatePrepareResult.Error("PLUGIN_NOT_INSTALLED", "Plugin manifest not found")
            val source = resolveUpdateSource(current, sourceOverride).getOrElse { e ->
                return@withContext PluginSelfUpdatePrepareResult.Error(
                    if (e.message.orEmpty().startsWith("INVALID_SOURCE")) "INVALID_SOURCE" else "NO_UPDATE_SOURCE",
                    e.message ?: "No update source",
                )
            }
            onProgress(PluginSelfUpdateProgress("checking"))
            val info = PluginUpdateChecker.fetchUpdate(source, context)
                ?: return@withContext PluginSelfUpdatePrepareResult.Error("UPDATE_CHECK_FAILED", "Failed to fetch or parse update metadata")
            if (info.id != pluginId) {
                return@withContext PluginSelfUpdatePrepareResult.Error(
                    "UPDATE_ID_MISMATCH",
                    "Update metadata is for '${info.id}', not '$pluginId'",
                )
            }
            if (info.versionCode <= current.versionCode) {
                return@withContext PluginSelfUpdatePrepareResult.UpToDate(current)
            }

            val tempFile = File(context.cacheDir, "plugin_self_update_${pluginId}_${UUID.randomUUID()}.zip")
            val downloaded = PluginUpdateChecker.downloadFile(info.download, tempFile, context) { currentBytes, total ->
                onProgress(PluginSelfUpdateProgress("downloading", currentBytes, total))
            }
            if (!downloaded) {
                tempFile.delete()
                return@withContext PluginSelfUpdatePrepareResult.Error("DOWNLOAD_FAILED", "Failed to download the update package")
            }

            onProgress(PluginSelfUpdateProgress("verifying"))
            if (info.sha256 != null) {
                val actual = runCatching { PluginUpdateChecker.sha256Hex(tempFile) }.getOrNull()
                if (!actual.equals(info.sha256, ignoreCase = true)) {
                    tempFile.delete()
                    return@withContext PluginSelfUpdatePrepareResult.Error("CHECKSUM_MISMATCH", "Update package checksum does not match sha256")
                }
            }

            val newManifest = PluginUpdateChecker.readManifestFromZip(tempFile).getOrElse { e ->
                tempFile.delete()
                return@withContext PluginSelfUpdatePrepareResult.Error("INVALID_UPDATE_PACKAGE", e.message ?: "Invalid update package")
            }
            if (newManifest.id != pluginId) {
                tempFile.delete()
                return@withContext PluginSelfUpdatePrepareResult.Error(
                    "UPDATE_ID_MISMATCH",
                    "Update package is for '${newManifest.id}', not '$pluginId'",
                )
            }
            if (newManifest.versionCode <= current.versionCode) {
                tempFile.delete()
                return@withContext PluginSelfUpdatePrepareResult.Error("NO_UPDATE", "Update package version is not newer than the installed version")
            }

            val currentPermissions = current.permissions.allList().mapNotNull { PluginPermission.fromManifestString(it) }.toSet()
            val newPermissions = newManifest.permissions.allList().mapNotNull { PluginPermission.fromManifestString(it) }.toSet() - currentPermissions
            PluginSelfUpdatePrepareResult.Ready(
                PluginSelfUpdatePrepared(
                    current = current,
                    newManifest = newManifest,
                    info = info,
                    zipFile = tempFile,
                    newPermissions = newPermissions.toList(),
                ),
            )
        }

    /** Installs a previously prepared update after the user confirmed it. */
    suspend fun installSelfUpdate(
        pluginId: String,
        prepared: PluginSelfUpdatePrepared,
    ): PluginSelfUpdateInstallResult =
        withContext(Dispatchers.IO) {
            try {
                val current = getInstalledManifest(pluginId)
                    ?: return@withContext PluginSelfUpdateInstallResult.Error("PLUGIN_NOT_INSTALLED", "Plugin manifest not found")
                if (current.versionCode != prepared.current.versionCode) {
                    return@withContext PluginSelfUpdateInstallResult.Error(
                        "VERSION_CHANGED",
                        "Plugin version changed while the update was waiting for confirmation",
                    )
                }
                if (prepared.newManifest.id != pluginId || prepared.newManifest.versionCode <= current.versionCode) {
                    return@withContext PluginSelfUpdateInstallResult.Error("NO_UPDATE", "Update package is not newer for this plugin")
                }
                when (val result = installMutex.withLock { installer.installFromZipFile(prepared.zipFile) }) {
                    is PluginInstallResult.Updated -> {
                        refresh()
                        PluginSelfUpdateInstallResult.Success(result.old.versionCode, result.new)
                    }
                    is PluginInstallResult.Installed -> {
                        refresh()
                        PluginSelfUpdateInstallResult.Success(current.versionCode, result.manifest)
                    }
                    is PluginInstallResult.UpdateRejected ->
                        PluginSelfUpdateInstallResult.Error("NO_UPDATE", "Installed version is newer or the same")
                    is PluginInstallResult.Error ->
                        PluginSelfUpdateInstallResult.Error("INSTALL_FAILED", result.message)
                }
            } finally {
                prepared.cleanup()
            }
        }

    suspend fun downloadAndInstallUpdate(
        manifest: PluginManifest,
        updateInfo: PluginUpdateInfo,
    ): PluginInstallResult =
        withContext(Dispatchers.IO) {
            val tempZip = File(context.cacheDir, "plugin_update_${manifest.id}_${UUID.randomUUID()}.zip")
            try {
                val downloaded = PluginUpdateChecker.downloadFile(updateInfo.download, tempZip, context)
                if (!downloaded || !tempZip.exists() || tempZip.length() == 0L) {
                    return@withContext PluginInstallResult.Error(
                        context.getString(R.string.plugin_msg_download_failed),
                    )
                }
                val result = installMutex.withLock { installer.installFromZipFile(tempZip) }
                if (result is PluginInstallResult.Installed || result is PluginInstallResult.Updated) {
                    refresh()
                }
                result
            } finally {
                if (tempZip.exists()) {
                    tempZip.delete()
                }
            }
        }

    suspend fun install(zipUri: Uri): PluginInstallResult {
        val result = installMutex.withLock { installer.installFromZip(zipUri) }
        if (result is PluginInstallResult.Installed || result is PluginInstallResult.Updated) {
            refresh()
        }
        return result
    }

    suspend fun installFromZipFile(file: File): PluginInstallResult {
        val result = installMutex.withLock { installer.installFromZipFile(file) }
        if (result is PluginInstallResult.Installed || result is PluginInstallResult.Updated) {
            refresh()
        }
        return result
    }

    /** Downloads a plugin ZIP from an http(s) direct link and installs it like a local file. */
    suspend fun installFromUrl(url: String): PluginInstallResult =
        withContext(Dispatchers.IO) {
            val trimmedUrl = url.trim()
            if (!PluginUpdateSources.isHttp(trimmedUrl)) {
                return@withContext PluginInstallResult.Error(context.getString(R.string.plugin_msg_invalid_url))
            }
            val tempZip = File(context.cacheDir, "plugin_url_${UUID.randomUUID()}.zip")
            try {
                val downloaded = PluginUpdateChecker.downloadFile(trimmedUrl, tempZip, context)
                if (!downloaded || !tempZip.exists() || tempZip.length() == 0L) {
                    return@withContext PluginInstallResult.Error(
                        context.getString(R.string.plugin_msg_url_download_failed),
                    )
                }
                installFromZipFile(tempZip)
            } finally {
                if (tempZip.exists()) {
                    tempZip.delete()
                }
            }
        }

    suspend fun uninstall(pluginId: String): Boolean {
        val deleted = installer.uninstall(pluginId)
        if (deleted) {
            PluginPermissionStore(context).resetPlugin(pluginId)
            refresh()
        }
        return deleted
    }

    fun pluginDir(pluginId: String): File = File(File(context.filesDir, "plugins"), pluginId)
}
