package io.github.rhythmcache.fastboot

/**
 * Parses a size variable such as `max-download-size` the way AOSP fastboot does: whitespace is trimmed,
 * a `0x`/`0X` prefix means hexadecimal, anything else is decimal. Returns null for empty, unparsable or
 * non-positive values (the caller then falls back, as AOSP's get_uint_var returns 0).
 *
 * Note an unprefixed value is decimal on purpose: "268435456" must not be read as hex.
 */
internal fun parseDeviceSize(raw: String): Long? {
    val s = raw.trim()
    if (s.isEmpty()) return null
    val v = if (s.startsWith("0x") || s.startsWith("0X")) s.substring(2).toLongOrNull(16) else s.toLongOrNull(10)
    return v?.takeIf { it > 0 }
}

/**
 * Parses variables that AOSP fastboot passes through `fb_fix_numeric_var()`
 * (notably `partition-size`): after trimming, a value without a `0x` prefix is
 * treated as hex, because some bootloaders (hammerhead/angler and several
 * vendored loaders) report implicit hex. For example `"4000000"` means
 * `0x4000000` (64 MiB), not 4,000,000 bytes.
 */
internal fun parsePartitionSize(raw: String): Long? {
    val s = raw.trim()
    if (s.isEmpty()) return null
    val hex = if (s.startsWith("0x") || s.startsWith("0X")) s.substring(2) else s
    val v = hex.toLongOrNull(16) ?: return null
    return v.takeIf { it > 0 }
}
