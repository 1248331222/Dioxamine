package io.github.rhythmcache.adb

/**
 * Parses the feature list advertised in an ADB CNXN banner.
 *
 * The device banner looks like:
 * `device::ro.product.name=...;ro.product.model=...;features=shell_v2,cmd,stat_v2`
 *
 * Feature negotiation must be based on this list rather than on Android-only
 * properties: non-Android targets (for example a Linux host running adbd) do
 * not expose `ro.build.version.sdk`, but still advertise `shell_v2` here.
 */
object AdbFeatures {
    const val SHELL_V2: String = "shell_v2"

    fun parse(banner: String): Set<String> =
        banner
            .substringAfter("features=", "")
            .substringBefore(";")
            .split(',')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toSet()

    fun supportsShellV2(banner: String): Boolean = SHELL_V2 in parse(banner)
}
