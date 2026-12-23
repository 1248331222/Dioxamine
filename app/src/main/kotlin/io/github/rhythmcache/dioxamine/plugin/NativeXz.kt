package io.github.rhythmcache.dioxamine.plugin

import java.nio.ByteBuffer

/**
 * JNI bridge to liblzma (xz).
 *
 * The native library is only shipped for arm64-v8a. On every other ABI, in JVM
 * unit tests, or when the library fails to load for any reason, [isAvailable]
 * stays false and the pure-Java [org.tukaani.xz.XZInputStream] is used instead,
 * so behaviour is identical everywhere.
 */
internal object NativeXz {
    private const val STATE_UNKNOWN = 0
    private const val STATE_LOADED = 1
    private const val STATE_UNAVAILABLE = 2

    @Volatile
    private var state = STATE_UNKNOWN

    /** liblzma version string, when the native library is loaded. */
    @Volatile
    var version: String? = null
        private set

    val isAvailable: Boolean
        get() {
            ensureLoaded()
            return state == STATE_LOADED
        }

    private fun ensureLoaded() {
        if (state != STATE_UNKNOWN) return
        synchronized(this) {
            if (state != STATE_UNKNOWN) return
            try {
                System.loadLibrary("dioxamine_xz")
                version = runCatching { nativeVersion() }.getOrNull()
                state = STATE_LOADED
            } catch (_: Throwable) {
                state = STATE_UNAVAILABLE
            }
        }
    }

    /** Loads a specific shared object by absolute path. Used by local JVM tests only. */
    internal fun loadForTest(path: String) {
        synchronized(this) {
            System.load(path)
            version = runCatching { nativeVersion() }.getOrNull()
            state = STATE_LOADED
        }
    }

    fun create(): Long {
        ensureLoaded()
        check(state == STATE_LOADED) { "NativeXz is not loaded" }
        return nativeCreate()
    }

    /**
     * Runs one decode step.
     *
     * [status] receives three values: consumed input bytes, produced output bytes
     * and a state code (0 = call again, 1 = stream end, 2 = needs more input).
     * Returns 0 on success, -1 on a liblzma error.
     */
    fun decode(
        handle: Long,
        input: ByteBuffer,
        inputOffset: Int,
        inputLength: Int,
        output: ByteBuffer,
        outputOffset: Int,
        outputCapacity: Int,
        status: IntArray,
    ): Int = nativeDecode(handle, input, inputOffset, inputLength, output, outputOffset, outputCapacity, status)

    fun close(handle: Long) {
        if (handle != 0L) nativeClose(handle)
    }

    private external fun nativeCreate(): Long

    private external fun nativeDecode(
        handle: Long,
        input: ByteBuffer,
        inputOffset: Int,
        inputLength: Int,
        output: ByteBuffer,
        outputOffset: Int,
        outputCapacity: Int,
        status: IntArray,
    ): Int

    private external fun nativeClose(handle: Long)

    private external fun nativeVersion(): String
}
