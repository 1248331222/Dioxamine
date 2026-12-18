package io.github.rhythmcache.dioxamine.plugin

import android.content.Context
import android.provider.OpenableColumns
import io.github.rhythmcache.dioxamine.core.AppLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

@Serializable
data class PluginUpdateInfo(
    val id: String,
    val version: String,
    val versionCode: Int,
    val download: String,
    val changelog: String? = null,
    val sha256: String? = null,
)

object PluginUpdateChecker {
    private const val TAG = "PluginUpdateChecker"
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 10_000
    private const val MAX_REDIRECTS = 5
    private const val MAX_FILE_SIZE_BYTES = 500L * 1024L * 1024L // 500MB safety limit
    private const val MAX_UPDATE_JSON_BYTES = 1024L * 1024L // 1MB safety limit
    private val sha256Regex = Regex("^[0-9a-f]{64}$")

    internal fun openConnectionWithRedirects(initialUrl: String, maxRedirects: Int = MAX_REDIRECTS): HttpURLConnection {
        var currentUrl = initialUrl
        var redirects = 0
        while (redirects < maxRedirects) {
            val url = URL(currentUrl)
            val conn = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("User-Agent", "Dioxamine-Android-App")
                setRequestProperty("Accept", "*/*")
                instanceFollowRedirects = false
            }
            try {
                val responseCode = conn.responseCode
                if (responseCode in 300..399) {
                    val location = conn.getHeaderField("Location")
                    conn.disconnect()
                    if (!location.isNullOrBlank()) {
                        currentUrl = URL(url, location).toString()
                        redirects++
                        continue
                    }
                }
                return conn
            } catch (e: Throwable) {
                conn.disconnect()
                throw e
            }
        }
        throw IOException("Too many redirects")
    }

    /**
     * Fetches and deserializes [PluginUpdateInfo] from the provided update source.
     *
     * Supported sources are http(s) URLs, file:// URIs, absolute local paths and
     * content:// URIs. A relative [PluginUpdateInfo.download] is resolved against the
     * update source. [PluginUpdateInfo.sha256], when present, must be 64 lowercase hex
     * characters.
     *
     * This method does NOT check whether the update belongs to the installed plugin or
     * whether its version is newer; callers perform those comparisons.
     */
    suspend fun fetchUpdate(
        updateJsonUrl: String,
        context: Context? = null,
    ): PluginUpdateInfo? =
        withContext(Dispatchers.IO) {
            runCatching {
                val trimmedUrl = updateJsonUrl.trim()
                if (!PluginUpdateSources.isSupported(trimmedUrl)) {
                    return@runCatching null
                }
                val body =
                    if (PluginUpdateSources.isHttp(trimmedUrl)) {
                        fetchHttpText(trimmedUrl)
                    } else {
                        readLocalText(trimmedUrl, context)
                    } ?: return@runCatching null
                val parsed = json.decodeFromString<PluginUpdateInfo>(body)
                if (parsed.id.isBlank() || parsed.version.isBlank() || parsed.versionCode <= 0) {
                    return@runCatching null
                }
                val rawDownload = parsed.download.trim()
                if (rawDownload.isBlank()) {
                    return@runCatching null
                }
                val resolvedDownload =
                    when {
                        PluginUpdateSources.isSupported(rawDownload) -> rawDownload
                        rawDownload.contains("://") -> return@runCatching null
                        else -> PluginUpdateSources.resolveRelative(trimmedUrl, rawDownload)
                            ?: return@runCatching null
                    }
                if (!PluginUpdateSources.isSupported(resolvedDownload)) {
                    return@runCatching null
                }
                val changelogUrl = parsed.changelog?.trim()
                val validChangelog =
                    if (!changelogUrl.isNullOrBlank() &&
                        (changelogUrl.startsWith("http://", ignoreCase = true) ||
                            changelogUrl.startsWith("https://", ignoreCase = true))
                    ) {
                        changelogUrl
                    } else {
                        null
                    }
                val rawSha = parsed.sha256?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
                if (rawSha != null && !sha256Regex.matches(rawSha)) {
                    return@runCatching null
                }
                parsed.copy(
                    download = resolvedDownload,
                    changelog = validChangelog,
                    sha256 = rawSha,
                )
            }.onFailure { e ->
                if (e is CancellationException) throw e
                AppLogger.w(TAG, "Failed to fetch plugin update from $updateJsonUrl: ${e.message}")
            }.getOrNull()
        }

    private fun fetchHttpText(url: String): String? {
        val conn = openConnectionWithRedirects(url)
        try {
            if (conn.responseCode !in 200..299) return null
            if (conn.contentLengthLong > MAX_UPDATE_JSON_BYTES) return null
            return conn.inputStream.use { readLimitedText(it) }
        } finally {
            conn.disconnect()
        }
    }

    private fun readLocalText(source: String, context: Context?): String? {
        PluginUpdateSources.localFile(source)?.let { file ->
            if (!file.isFile || file.length() > MAX_UPDATE_JSON_BYTES) return null
            return file.inputStream().use { readLimitedText(it) }
        }
        if (!PluginUpdateSources.isContent(source)) return null
        val resolver = context?.contentResolver ?: return null
        return resolver.openInputStream(android.net.Uri.parse(source))?.use { readLimitedText(it) }
    }

    private fun readLimitedText(stream: InputStream): String? {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var total = 0L
        while (true) {
            val read = stream.read(buffer)
            if (read < 0) break
            total += read
            if (total > MAX_UPDATE_JSON_BYTES) return null
            out.write(buffer, 0, read)
        }
        return out.toString(Charsets.UTF_8.name())
    }

    /** Reads plugin.json from the root of an update zip for verification/confirmation. */
    fun readManifestFromZip(zipFile: File): Result<PluginManifest> {
        return runCatching {
            java.util.zip.ZipFile(zipFile).use { zip ->
                val entry = zip.getEntry("plugin.json")
                    ?: throw IllegalArgumentException("plugin.json not found at zip root")
                val text =
                    zip.getInputStream(entry).use { stream ->
                        readLimitedText(stream)
                            ?: throw IllegalArgumentException("plugin.json is too large")
                    }
                parseManifest(text).getOrThrow()
            }
        }
    }

    fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(8192)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    suspend fun downloadFile(
        downloadUrl: String,
        destinationFile: File,
        context: Context? = null,
        onProgress: ((Long, Long) -> Unit)? = null,
    ): Boolean =
        withContext(Dispatchers.IO) {
            var httpConnection: HttpURLConnection? = null
            var input: InputStream? = null
            try {
                val trimmedUrl = downloadUrl.trim()
                if (!PluginUpdateSources.isSupported(trimmedUrl)) return@withContext false
                destinationFile.parentFile?.mkdirs()
                var total = -1L

                if (PluginUpdateSources.isHttp(trimmedUrl)) {
                    val conn = openConnectionWithRedirects(trimmedUrl)
                    httpConnection = conn
                    if (conn.responseCode !in 200..299) return@withContext false
                    total = conn.contentLengthLong
                    if (total > MAX_FILE_SIZE_BYTES) return@withContext false
                    input = conn.inputStream
                } else {
                    val file = PluginUpdateSources.localFile(trimmedUrl)
                    if (file != null) {
                        if (!file.isFile) return@withContext false
                        total = file.length()
                        if (total <= 0 || total > MAX_FILE_SIZE_BYTES) return@withContext false
                        input = file.inputStream()
                    } else if (PluginUpdateSources.isContent(trimmedUrl)) {
                        val resolver = context?.contentResolver ?: return@withContext false
                        val uri = android.net.Uri.parse(trimmedUrl)
                        total = queryContentSize(resolver, uri)
                        if (total > MAX_FILE_SIZE_BYTES) return@withContext false
                        input = resolver.openInputStream(uri) ?: return@withContext false
                    } else {
                        return@withContext false
                    }
                }

                val stream = input ?: return@withContext false
                var totalRead = 0L
                destinationFile.outputStream().use { output ->
                    stream.use { source ->
                        val buffer = ByteArray(8192)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val bytes = source.read(buffer)
                            if (bytes < 0) break
                            totalRead += bytes
                            if (totalRead > MAX_FILE_SIZE_BYTES) return@withContext false
                            output.write(buffer, 0, bytes)
                            onProgress?.invoke(totalRead, total)
                        }
                    }
                }
                totalRead > 0
            } catch (e: CancellationException) {
                destinationFile.delete()
                throw e
            } catch (e: Exception) {
                AppLogger.w(TAG, "Failed to download update from $downloadUrl: ${e.message}")
                destinationFile.delete()
                false
            } finally {
                runCatching { input?.close() }
                runCatching { httpConnection?.disconnect() }
            }
        }

    private fun queryContentSize(
        resolver: android.content.ContentResolver,
        uri: android.net.Uri,
    ): Long {
        return runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val index = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (index >= 0 && !cursor.isNull(index)) cursor.getLong(index) else -1L
                } else {
                    -1L
                }
            } ?: -1L
        }.getOrDefault(-1L)
    }
}
