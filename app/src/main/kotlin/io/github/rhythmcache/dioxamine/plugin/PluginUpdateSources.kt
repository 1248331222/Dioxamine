package io.github.rhythmcache.dioxamine.plugin

import android.content.Context
import android.net.Uri
import java.io.File
import java.io.InputStream
import java.net.URI
import java.net.URL
import java.net.URLDecoder

/**
 * Parsing helpers for plugin update sources.
 *
 * Supported sources:
 *  - http:// and https:// URLs
 *  - file:// URIs
 *  - absolute local filesystem paths (for example /sdcard/Download/update.json)
 *  - content:// URIs (resolved through the host ContentResolver)
 */
object PluginUpdateSources {
    fun isSupported(source: String): Boolean {
        val value = source.trim()
        if (value.isEmpty()) return false
        val lower = value.lowercase()
        return lower.startsWith("http://") ||
            lower.startsWith("https://") ||
            lower.startsWith("file:") ||
            lower.startsWith("content://") ||
            value.startsWith("/")
    }

    fun isHttp(source: String): Boolean {
        val lower = source.trim().lowercase()
        return lower.startsWith("http://") || lower.startsWith("https://")
    }

    fun isContent(source: String): Boolean =
        source.trim().lowercase().startsWith("content://")

    /** Resolves a file:// URI or an absolute local path; null for other source types. */
    fun localFile(source: String): File? {
        val value = source.trim()
        return when {
            value.startsWith("/") -> File(value)
            value.lowercase().startsWith("file:") -> fileUriToFile(value)
            else -> null
        }
    }

    private fun fileUriToFile(uri: String): File? {
        return try {
            val parsed = URI(uri)
            if (!parsed.scheme.equals("file", ignoreCase = true)) {
                null
            } else {
                val path = parsed.path ?: return null
                // URI path is still percent-encoded for non-ASCII/space file URIs.
                File(runCatching { URLDecoder.decode(path, "UTF-8") }.getOrDefault(path))
            }
        } catch (e: Exception) {
            // Tolerate unencoded spaces/Chinese characters in file:// URIs.
            val raw = uri.removePrefix("file://").let { if (it.startsWith("/")) it else "/$it" }
            File(runCatching { URLDecoder.decode(raw, "UTF-8") }.getOrDefault(raw))
        }
    }

    /**
     * Resolves a relative download reference against [base]. Returns null if it cannot be
     * resolved. An absolute supported source is returned unchanged.
     */
    fun resolveRelative(base: String, reference: String): String? {
        val ref = reference.trim()
        if (ref.isEmpty()) return null
        if (isSupported(ref)) return ref
        // A non-empty scheme we do not support (ftp://, intent:, etc.) must not be treated as a path.
        if (ref.contains("://")) return null
        return when {
            isHttp(base) ->
                runCatching { URL(URL(base), ref).toString() }.getOrNull()
            localFile(base) != null -> {
                val baseFile = localFile(base) ?: return null
                val parent = baseFile.parentFile ?: return null
                runCatching { File(parent, ref).canonicalPath }.getOrNull()
            }
            else -> null
        }
    }

    /** Opens a local file or content:// source. HTTP sources are handled by the HTTP path. */
    fun openInputStream(source: String, context: Context?): InputStream? {
        localFile(source)?.let { file ->
            if (!file.isFile) return null
            return file.inputStream()
        }
        if (isContent(source)) {
            val resolver = context?.contentResolver ?: return null
            return resolver.openInputStream(Uri.parse(source))
        }
        return null
    }
}
