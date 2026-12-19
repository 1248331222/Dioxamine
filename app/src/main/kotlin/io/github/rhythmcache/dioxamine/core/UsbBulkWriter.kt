package io.github.rhythmcache.dioxamine.core

import io.github.rhythmcache.fastboot.FastbootException
import java.util.Locale

/**
 * One asynchronous USB bulk OUT backend. [submit] must return false if the
 * transfer could not be queued at all (for example ENOMEM for a large URB);
 * bytes are then not on the wire and the caller may retry with a smaller chunk.
 */
internal interface BulkOutQueue {
    fun submit(
        buffer: ByteArray,
        offset: Int,
        length: Int,
    ): Boolean

    fun waitForCompletion(): BulkCompletion
}

internal data class BulkCompletion(
    val requested: Int,
    val transferred: Int,
)

internal class BulkWriteDiagnostics(
    private val onFallbackEvent: ((Int, Int) -> Unit)? = null,
) {
    private var startChunk = 0
    private var fallbackCount = 0
    private var submissions = 0
    private var completedBytes = 0L
    private var writeNanos = 0L
    private var lastFrom = 0
    private var lastTo = 0

    fun reset(startChunkSize: Int) {
        startChunk = startChunkSize
        fallbackCount = 0
        submissions = 0
        completedBytes = 0L
        writeNanos = 0L
        lastFrom = 0
        lastTo = 0
    }

    fun onSubmit() {
        submissions++
    }

    fun onCompleted(bytes: Int) {
        completedBytes += bytes
    }

    fun onFallback(
        from: Int,
        to: Int,
    ) {
        fallbackCount++
        lastFrom = from
        lastTo = to
        onFallbackEvent?.invoke(from, to)
    }

    fun onWriteElapsed(nanos: Long) {
        writeNanos += nanos
    }

    fun summary(currentChunkSize: Int): String? {
        if (submissions == 0) return null
        val mib = completedBytes / (1024.0 * 1024.0)
        val millis = writeNanos / 1_000_000.0
        val speed = if (writeNanos > 0) mib / (writeNanos / 1_000_000_000.0) else 0.0
        val fallback =
            if (fallbackCount == 0) {
                "no fallback"
            } else {
                "$fallbackCount fallback(s), last ${lastFrom / 1024}->${lastTo / 1024} KiB"
            }
        return String.format(
            Locale.US,
            "USB write: %d -> %d KiB, %s, %d submissions, %.1f MiB in %.1f ms (%.1f MiB/s)",
            startChunk / 1024,
            currentChunkSize / 1024,
            fallback,
            submissions,
            mib,
            millis,
            speed,
        )
    }
}

/**
 * AOSP-style bulk write scheduling:
 *
 * - starts at [MAX_CHUNK_SIZE] (256 KiB), not from a small size;
 * - keeps up to [maxInFlight] transfers in flight (AOSP uses two URBs);
 * - only lowers the chunk size when a submission is rejected before any bytes
 *   are sent, then retries the same data; runtime completion errors abort;
 * - state is reset per top-level transfer by [resetForOperation], so a fallback
 *   during one step cannot slow down later files.
 */
internal class AdaptiveUsbBulkWriter(
    private val queue: BulkOutQueue,
    private val maxInFlight: Int = 2,
    private val minChunkSize: Int = MIN_CHUNK_SIZE,
    private val maxChunkSize: Int = MAX_CHUNK_SIZE,
    private val diagnostics: BulkWriteDiagnostics = BulkWriteDiagnostics(),
) {
    init {
        require(maxInFlight in 1..2) { "maxInFlight must be 1 or 2" }
    }

    private var chunkSize = maxChunkSize

    fun resetForOperation() {
        chunkSize = maxChunkSize
        diagnostics.reset(maxChunkSize)
    }

    fun write(
        buffer: ByteArray,
        offset: Int,
        length: Int,
    ) {
        if (length <= 0) return
        require(offset >= 0 && length <= buffer.size - offset) { "Invalid buffer range" }
        val startedAt = System.nanoTime()
        var position = 0
        var inFlight = 0
        var retriedThisChunk = false
        try {
            while (position < length || inFlight > 0) {
                if (position < length && inFlight < maxInFlight) {
                    val want = minOf(chunkSize, length - position)
                    if (queue.submit(buffer, offset + position, want)) {
                        position += want
                        inFlight++
                        retriedThisChunk = false
                        diagnostics.onSubmit()
                        continue
                    }
                    // Nothing was queued. Small protocol writes must not be retried with
                    // another chunk size; for data, halve like AOSP does on ENOMEM.
                    if (length <= minChunkSize || chunkSize <= minChunkSize) {
                        throw FastbootException.Io("USB bulk submit failed at $want bytes")
                    }
                    // Android does not expose errno, so a failed submit is not guaranteed to
                    // be ENOMEM. Retry the same size once to filter out a transient failure
                    // before permanently lowering this transfer's chunk size.
                    if (!retriedThisChunk) {
                        retriedThisChunk = true
                        continue
                    }
                    val next = maxOf(minChunkSize, chunkSize / 2)
                    diagnostics.onFallback(chunkSize, next)
                    chunkSize = next
                    retriedThisChunk = false
                    continue
                }
                if (inFlight > 0) {
                    val completion = queue.waitForCompletion()
                    inFlight--
                    if (completion.transferred != completion.requested) {
                        // A transfer that already started cannot be safely replayed at a
                        // different size; fail the command like AOSP instead.
                        throw FastbootException.Io(
                            "USB bulk write failed (${completion.transferred}/${completion.requested} bytes)",
                        )
                    }
                    diagnostics.onCompleted(completion.transferred)
                }
            }
        } finally {
            diagnostics.onWriteElapsed(System.nanoTime() - startedAt)
        }
    }

    fun takeDiagnostics(): String? = diagnostics.summary(chunkSize)

    internal val currentChunkSize: Int get() = chunkSize

    companion object {
        const val MIN_CHUNK_SIZE = 16 * 1024
        const val MAX_CHUNK_SIZE = 256 * 1024
    }
}
