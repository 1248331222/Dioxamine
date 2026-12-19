package io.github.rhythmcache.fastboot

import java.io.Closeable

interface FastbootTransport : Closeable {
    /** Writes exactly [length] bytes from [buffer] starting at [offset]. */
    fun write(
        buffer: ByteArray,
        offset: Int,
        length: Int,
    )

    /** Reads up to [length] bytes into [buffer] starting at [offset]. Returns actual bytes read. */
    fun read(
        buffer: ByteArray,
        offset: Int,
        length: Int,
    ): Int

    /**
     * Configures the timeout used by subsequent [read] calls, in milliseconds.
     * A value of 0 means no timeout. Transports that do not support configurable
     * timeouts may ignore this (the default implementation does nothing).
     */
    fun setReadTimeout(timeoutMs: Int) {}

    /**
     * Called before a new top-level transfer (flash/boot/stage). Transports may use
     * this to reset per-operation write state without carrying a bad choice from
     * a previous command.
     */
    fun prepareTransfer() {}

    /**
     * Returns a short human-readable summary of the write transport state for the
     * last transfer (chunk size, fallbacks, bytes, timing), or null when unavailable.
     */
    fun takeDiagnostics(): String? = null

    /**
     * Interrupts any blocking read/write so that a pending cancel request takes
     * effect immediately. The default implementation closes the transport.
     */
    fun abortPendingIo() {
        close()
    }

    /** Resets the transport connection. Default is a no-op. */
    fun reset() {}

    /**
     * Blocks until the transport disconnects.
     * Transports that don't support this return immediately.
     * Default is a no-op.
     */
    fun waitForDisconnect() {}

    override fun close()
}
