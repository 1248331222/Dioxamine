package io.github.rhythmcache.dioxamine.plugin

import java.io.File

/** Progress reported while checking, downloading and installing a plugin self-update. */
data class PluginSelfUpdateProgress(
    val phase: String,
    val current: Long = 0,
    val total: Long = -1,
)

sealed class PluginSelfUpdateCheckResult {
    data class Available(
        val current: PluginManifest,
        val info: PluginUpdateInfo,
    ) : PluginSelfUpdateCheckResult()

    data class UpToDate(
        val current: PluginManifest,
    ) : PluginSelfUpdateCheckResult()

    data class Error(
        val code: String,
        val message: String,
    ) : PluginSelfUpdateCheckResult()
}

/** A downloaded and package-verified update waiting for user confirmation. */
data class PluginSelfUpdatePrepared(
    val current: PluginManifest,
    val newManifest: PluginManifest,
    val info: PluginUpdateInfo,
    val zipFile: File,
    val newPermissions: List<PluginPermission>,
) {
    fun cleanup() {
        runCatching { zipFile.delete() }
    }
}

sealed class PluginSelfUpdatePrepareResult {
    data class Ready(
        val prepared: PluginSelfUpdatePrepared,
    ) : PluginSelfUpdatePrepareResult()

    data class UpToDate(
        val current: PluginManifest,
    ) : PluginSelfUpdatePrepareResult()

    data class Error(
        val code: String,
        val message: String,
    ) : PluginSelfUpdatePrepareResult()
}

sealed class PluginSelfUpdateInstallResult {
    data class Success(
        val previousVersionCode: Int,
        val newManifest: PluginManifest,
    ) : PluginSelfUpdateInstallResult()

    data class Error(
        val code: String,
        val message: String,
    ) : PluginSelfUpdateInstallResult()
}
