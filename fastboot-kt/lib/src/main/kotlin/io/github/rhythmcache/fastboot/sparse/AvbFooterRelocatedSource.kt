package io.github.rhythmcache.fastboot.sparse

/**
 * Presents a raw image as the full partition-sized stream AOSP fastboot sends when relocating
 * an AVB footer. The original image is kept as-is, the gap is zero-filled, and the footer is
 * repeated at the end of the partition.
 */
class AvbFooterRelocatedSource private constructor(
    private val base: RandomAccessSource,
    private val footer: ByteArray,
    override val size: Long,
) : RandomAccessSource {
    override fun read(
        position: Long,
        dest: ByteArray,
        offset: Int,
        length: Int,
    ): Int {
        if (position >= size) return -1
        if (length <= 0) return 0

        val want = minOf(length.toLong(), size - position).toInt()
        var done = 0
        while (done < want) {
            val absolute = position + done
            val remaining = want - done
            when {
                absolute < base.size -> {
                    val n = base.read(absolute, dest, offset + done, minOf(remaining.toLong(), base.size - absolute).toInt())
                    if (n <= 0) break
                    done += n
                }

                absolute >= size - footer.size -> {
                    val footerStart = (absolute - (size - footer.size)).toInt()
                    val n = minOf(remaining, footer.size - footerStart)
                    System.arraycopy(footer, footerStart, dest, offset + done, n)
                    done += n
                }

                else -> {
                    val n = minOf(remaining.toLong(), (size - footer.size) - absolute).toInt()
                    java.util.Arrays.fill(dest, offset + done, offset + done + n, 0)
                    done += n
                }
            }
        }
        return done
    }

    companion object {
        const val FOOTER_SIZE = 64
        private val FOOTER_MAGIC = "AVBf".toByteArray(Charsets.US_ASCII)

        /**
         * Returns null when the source has no AVB footer, is already at least as large as the
         * partition, or is too small to contain a footer.
         */
        fun create(
            base: RandomAccessSource,
            partitionSize: Long,
        ): AvbFooterRelocatedSource? {
            if (partitionSize <= base.size || base.size < FOOTER_SIZE) return null

            val footer = ByteArray(FOOTER_SIZE)
            var read = 0
            val footerOffset = base.size - FOOTER_SIZE
            while (read < footer.size) {
                val n = base.read(footerOffset + read, footer, read, footer.size - read)
                if (n <= 0) return null
                read += n
            }
            if (!footer.copyOfRange(0, FOOTER_MAGIC.size).contentEquals(FOOTER_MAGIC)) return null
            return AvbFooterRelocatedSource(base, footer, partitionSize)
        }
    }
}
