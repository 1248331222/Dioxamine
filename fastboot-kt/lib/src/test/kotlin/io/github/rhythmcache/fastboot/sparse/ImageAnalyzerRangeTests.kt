package io.github.rhythmcache.fastboot.sparse

import java.util.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ImageAnalyzerRangeTests {
    private val bs = SparseFormat.DEFAULT_BLOCK_SIZE

    private fun mixedRaw(blocks: Int, seed: Long): ByteArray {
        val r = Random(seed)
        val out = ByteArray(blocks * bs)
        var b = 0
        while (b < blocks) {
            val end = minOf(blocks, b + 1 + r.nextInt(20))
            when (r.nextInt(3)) {
                0 -> {} // zeros -> FILL
                1 -> {
                    val w = ByteArray(4)
                    r.nextBytes(w)
                    w[0] = 0x11
                    for (i in b * bs until end * bs) out[i] = w[i % 4]
                }
                else -> {
                    val chunk = ByteArray((end - b) * bs)
                    r.nextBytes(chunk)
                    System.arraycopy(chunk, 0, out, b * bs, chunk.size)
                }
            }
            b = end
        }
        return out
    }

    @Test
    fun `full range scan matches full scan`() {
        val raw = mixedRaw(400, seed = 3)
        val src = ByteArraySource(raw)
        val full = ImageAnalyzer.scanRaw(src)
        val totalBlocks = full.totalBlocks
        val range = ImageAnalyzer.scanRawRange(src, bs, totalBlocks, 0, totalBlocks)
        assertEquals(full.extents.size, range.size)
        for (i in full.extents.indices) {
            val a = full.extents[i]
            val b = range[i]
            assertEquals(a::class, b::class)
            assertEquals(a.startBlock, b.startBlock)
            assertEquals(a.blockCount, b.blockCount)
            if (a is RawExtent && b is RawExtent) {
                assertEquals(a.fileOffset, b.fileOffset)
                assertEquals(a.dataLength, b.dataLength)
            }
            if (a is FillExtent && b is FillExtent) {
                assertEquals(a.value, b.value)
            }
        }
    }

    @Test
    fun `range scan covers exactly the requested blocks`() {
        val raw = mixedRaw(300, seed = 4)
        val src = ByteArraySource(raw)
        val totalBlocks = ((raw.size + bs - 1) / bs).toLong()
        val start = 37L
        val end = 181L
        val extents = ImageAnalyzer.scanRawRange(src, bs, totalBlocks, start, end)
        var covered = 0L
        for (e in extents) {
            assertTrue(e.startBlock >= start && e.startBlock + e.blockCount <= end)
            covered += e.blockCount
        }
        assertEquals(end - start, covered)
    }

    @Test
    fun `sample fill ratio detects fill heavy and random images`() {
        val zeros = ByteArraySource(ByteArray(bs * 100))
        assertEquals(1.0, ImageAnalyzer.sampleFillRatio(zeros, bs, 100L), 1e-9)

        val random = Random(5).let { r -> ByteArray(bs * 100).also { r.nextBytes(it) } }
        val ratio = ImageAnalyzer.sampleFillRatio(ByteArraySource(random), bs, 100L)
        assertTrue(ratio < 0.125, "random image fill ratio was $ratio")
    }
}
