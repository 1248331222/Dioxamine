package io.github.rhythmcache.dioxamine.plugin

/**
 * Progress event for the long-running payload/super archive tasks.
 *
 * The shape is part of the plugin contract:
 * taskId, phase, partition, current, total, percent, message.
 */
internal data class ArchiveTaskProgress(
    val taskId: String,
    val phase: String,
    val partition: String = "",
    val current: Long = 0L,
    val total: Long = 0L,
    val percent: Int = 0,
    val message: String = "",
    val entry: String = "",
    val entriesDone: Int = 0,
    val entriesTotal: Int = 0,
)

internal object ArchiveErrorCodes {
    const val INVALID_PAYLOAD = "INVALID_PAYLOAD"
    const val UNSUPPORTED_PAYLOAD = "UNSUPPORTED_PAYLOAD"
    const val HASH_MISMATCH = "HASH_MISMATCH"
    const val INVALID_SUPER = "INVALID_SUPER"
    const val OUTPUT_EXISTS = "OUTPUT_EXISTS"
    const val INVALID_ARGUMENT = "INVALID_ARGUMENT"
    const val CANCELLED = "CANCELLED"
    const val FILE_NOT_FOUND = "FILE_NOT_FOUND"
    const val IO_ERROR = "IO_ERROR"
}

internal object ArchiveConcurrency {
    const val MAX_THREADS = 4

    /**
     * Resolves the requested archive worker count. 0 means automatic
     * (up to [MAX_THREADS], capped by the number of jobs). Explicit values
     * must be between 1 and [MAX_THREADS].
     */
    fun resolve(
        requested: Int,
        jobs: Int,
    ): Int {
        if (requested < 0 || requested > MAX_THREADS) {
            throw ArchiveOperationException(
                ArchiveErrorCodes.INVALID_ARGUMENT,
                "threads must be 0 (auto) or between 1 and $MAX_THREADS",
            )
        }
        if (jobs <= 1) return 1
        val desired =
            if (requested == 0) {
                minOf(MAX_THREADS, Runtime.getRuntime().availableProcessors().coerceAtLeast(1))
            } else {
                requested
            }
        return desired.coerceIn(1, minOf(MAX_THREADS, jobs))
    }
}

internal open class ArchiveOperationException(
    val code: String,
    message: String,
) : Exception(message)

internal class ArchiveCancelledException :
    ArchiveOperationException(ArchiveErrorCodes.CANCELLED, "Operation cancelled")

/**
 * Per-task coordinator. It owns the cancellation flag and the 200ms progress
 * throttle. All heavy archive work runs on an IO dispatcher and calls
 * [checkCancelled] between small chunks, so cancellation does not require
 * interrupting a native decompressor.
 */
internal class ArchiveTaskReporter(
    val taskId: String,
    private val onProgress: (ArchiveTaskProgress) -> Unit,
    private val throttleMs: Long = 200L,
) {
    @Volatile
    var cancelled: Boolean = false
        private set

    private val lock = Any()
    private var lastProgress: ArchiveTaskProgress? = null
    private var lastEmitNanos = 0L
    private var cancelledEmitted = false

    fun cancel() {
        cancelled = true
    }

    fun report(
        phase: String,
        partition: String = "",
        current: Long = 0L,
        total: Long = 0L,
        message: String = "",
        force: Boolean = false,
        entry: String = "",
        entriesDone: Int = 0,
        entriesTotal: Int = 0,
    ) {
        val percent =
            if (total > 0L) {
                ((current.coerceAtLeast(0L) * 100.0) / total.toDouble()).coerceIn(0.0, 100.0).toInt()
            } else {
                0
            }
        val progress =
            ArchiveTaskProgress(
                taskId = taskId,
                phase = phase,
                partition = partition,
                current = current.coerceAtLeast(0L),
                total = total.coerceAtLeast(0L),
                percent = percent,
                message = message,
                entry = entry,
                entriesDone = entriesDone,
                entriesTotal = entriesTotal,
            )
        val now = System.nanoTime()
        synchronized(lock) {
            lastProgress = progress
            if (force || phase == "done" || phase == "cancelled" || now - lastEmitNanos >= throttleMs * 1_000_000L) {
                lastEmitNanos = now
                onProgress(progress)
            }
        }
    }

    fun checkCancelled() {
        if (!cancelled) return
        synchronized(lock) {
            if (!cancelledEmitted) {
                val last = lastProgress
                val progress =
                    ArchiveTaskProgress(
                        taskId = taskId,
                        phase = "cancelled",
                        partition = last?.partition.orEmpty(),
                        current = last?.current ?: 0L,
                        total = last?.total ?: 0L,
                        percent = last?.percent ?: 0,
                        message = "Cancelled",
                    )
                lastProgress = progress
                cancelledEmitted = true
                onProgress(progress)
            }
        }
        throw ArchiveCancelledException()
    }
}
