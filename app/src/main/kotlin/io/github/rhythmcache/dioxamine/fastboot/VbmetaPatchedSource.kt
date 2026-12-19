package io.github.rhythmcache.dioxamine.fastboot

import io.github.rhythmcache.fastboot.sparse.RandomAccessSource

/**
 * Wraps a positional image source and substitutes a few bytes (the vbmeta flags)
 * while they are read. This avoids writing a full temporary copy of the image
 * before flashing it with --disable-verity / --disable-verification.
 */
class VbmetaPatchedSource(
    private val base: RandomAccessSource,
    private val patches: List<VbmetaPatcher.Patch>,
) : RandomAccessSource {
    override val size: Long get() = base.size

    override fun read(
        position: Long,
        dest: ByteArray,
        offset: Int,
        length: Int,
    ): Int {
        val n = base.read(position, dest, offset, length)
        if (n <= 0) return n
        val readStart = position
        val readEnd = position + n
        for (patch in patches) {
            val patchStart = patch.offset
            val patchEnd = patch.offset + patch.bytes.size
            val start = maxOf(readStart, patchStart)
            val end = minOf(readEnd, patchEnd)
            if (start < end) {
                val destStart = offset + (start - readStart).toInt()
                val srcStart = (start - patchStart).toInt()
                System.arraycopy(patch.bytes, srcStart, dest, destStart, (end - start).toInt())
            }
        }
        return n
    }
}
