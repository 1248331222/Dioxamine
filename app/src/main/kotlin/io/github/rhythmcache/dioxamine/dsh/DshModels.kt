package io.github.rhythmcache.dioxamine.dsh

import kotlinx.serialization.json.JsonElement

/**
 * Error carried from the shared execution layer to either the plugin JS bridge
 * or the DSH HTTP bridge. [raw] keeps the device/transport text untouched so
 * DSH Go can display exactly what the device returned.
 */
class DioxException(
    val code: String,
    message: String,
    val raw: String = message,
) : Exception(message)

data class DioxProgress(
    val current: Long,
    val total: Long,
) {
    val percentage: Int
        get() = if (total > 0L) ((current.coerceAtLeast(0L) * 100.0) / total.toDouble()).toInt().coerceIn(0, 100) else 0
}

data class DioxFlashOptions(
    val slot: String? = null,
    val disableVerity: Boolean = false,
    val disableVerification: Boolean = false,
    val maxChunkSize: Long? = null,
    val serial: String? = null,
    val force: Boolean = false,
)

data class DioxExtractProgress(
    val filesDone: Int,
    val bytesOut: Long,
    val currentEntry: String,
    val entriesTotal: Int,
)

data class DshProgress(
    val percentage: Int = 0,
    val current: Long = 0L,
    val total: Long = 0L,
)

/**
 * Mutable in-memory job state. DSH is deliberately not persistent: a reboot or
 * process death invalidates every job, and the discovery timestamp tells the
 * external caller to rediscover.
 */
class DshJob(
    val id: String,
    val op: String,
) {
    @Volatile
    var status: String = "running"

    @Volatile
    var progress: DshProgress = DshProgress()

    @Volatile
    var data: JsonElement? = null

    @Volatile
    var errorRaw: String = ""

    @Volatile
    var errorCode: String = ""
}
