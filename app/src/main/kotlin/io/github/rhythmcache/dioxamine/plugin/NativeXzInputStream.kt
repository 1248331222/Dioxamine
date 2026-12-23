package io.github.rhythmcache.dioxamine.plugin

import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer

/**
 * Streaming XZ decoder backed by liblzma through [NativeXz].
 *
 * Memory use is bounded: a fixed compressed-input buffer and a fixed decoded-output
 * buffer, independent of the payload/partition size. The reader never buffers a whole
 * operation in memory.
 */
internal class NativeXzInputStream(
    private val source: InputStream,
) : InputStream() {
    private val handle: Long = NativeXz.create()
    private val inputBuffer = ByteBuffer.allocateDirect(INPUT_BUFFER_SIZE)
    private val readBuffer = ByteArray(INPUT_BUFFER_SIZE)
    private var inputLength = 0
    private var inputPosition = 0
    private var sourceEof = false
    private val outputBuffer = ByteBuffer.allocateDirect(OUTPUT_BUFFER_SIZE)
    private var outputView: ByteBuffer? = null
    private var outputRemaining = 0
    private var finished = false
    private var closed = false
    private val status = IntArray(3)

    init {
        if (handle == 0L) throw IOException("Failed to create native XZ decoder")
    }

    override fun read(): Int {
        val single = ByteArray(1)
        val n = read(single, 0, 1)
        return if (n <= 0) -1 else single[0].toInt() and 0xFF
    }

    override fun read(
        b: ByteArray,
        off: Int,
        len: Int,
    ): Int {
        if (len == 0) return 0
        if (closed) throw IOException("Stream closed")
        if (outputRemaining > 0) {
            val n = minOf(len, outputRemaining)
            outputView!!.get(b, off, n)
            outputRemaining -= n
            if (outputRemaining == 0) outputView = null
            return n
        }
        while (true) {
            if (finished) return -1
            if (inputPosition >= inputLength && !sourceEof) {
                val read = source.read(readBuffer)
                if (read < 0) {
                    sourceEof = true
                    inputLength = 0
                    inputPosition = 0
                } else {
                    inputBuffer.clear()
                    inputBuffer.put(readBuffer, 0, read)
                    inputLength = read
                    inputPosition = 0
                }
            }
            val available = inputLength - inputPosition
            val result =
                NativeXz.decode(
                    handle = handle,
                    input = inputBuffer,
                    inputOffset = inputPosition,
                    inputLength = available,
                    output = outputBuffer,
                    outputOffset = 0,
                    outputCapacity = outputBuffer.capacity(),
                    status = status,
                )
            if (result != 0) throw IOException("Native XZ decode failed with code ${status[2]}")
            inputPosition += status[0]
            val produced = status[1]
            val decoderState = status[2]
            if (produced > 0) {
                if (decoderState == STATE_END) finished = true
                outputBuffer.clear()
                outputBuffer.limit(produced)
                outputView = outputBuffer.slice()
                outputRemaining = produced
                val n = minOf(len, produced)
                outputView!!.get(b, off, n)
                outputRemaining -= n
                if (outputRemaining == 0) outputView = null
                return n
            }
            when (decoderState) {
                STATE_END -> {
                    finished = true
                    return -1
                }
                STATE_NEED_INPUT -> {
                    if (sourceEof) throw IOException("Truncated XZ stream")
                }
                STATE_MORE_OUTPUT -> Unit
                else -> throw IOException("Unexpected native XZ decoder state $decoderState")
            }
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        NativeXz.close(handle)
    }

    private companion object {
        private const val INPUT_BUFFER_SIZE = 512 * 1024
        private const val OUTPUT_BUFFER_SIZE = 1024 * 1024
        private const val STATE_MORE_OUTPUT = 0
        private const val STATE_END = 1
        private const val STATE_NEED_INPUT = 2
    }
}
