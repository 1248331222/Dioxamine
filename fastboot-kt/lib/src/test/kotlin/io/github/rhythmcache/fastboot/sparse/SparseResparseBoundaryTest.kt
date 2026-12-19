package io.github.rhythmcache.fastboot.sparse

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Regression coverage for AOSP sparse_file_resparse's ">= 7/8 full" rule. */
class SparseResparseBoundaryTest {
    private val bs = 4096
    private val empty = ByteArraySource(ByteArray(0))

    private fun u16(
        b: ByteArray,
        o: Int,
    ): Int = (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)

    private fun u32(
        b: ByteArray,
        o: Int,
    ): Long = u16(b, o).toLong() or (u16(b, o + 2).toLong() shl 16)

    @Test
    fun `a nearly full sparse piece moves the next whole raw chunk to a new piece`() {
        val layout =
            ImageLayout(
                blockSize = bs,
                totalBlocks = 370,
                extents =
                    listOf(
                        RawExtent(0, 220, 0, 220L * bs),
                        RawExtent(220, 150, 220L * bs, 150L * bs),
                    ),
                inputWasSparse = true,
            )

        val pieces = SparsePlanner.plan(layout, 1_000_000)

        assertEquals(2, pieces.size)
        assertTrue(pieces[0].size <= 1_000_000)
        assertTrue(pieces[1].size <= 1_000_000)

        // Piece 1 stops at the first source chunk (220 blocks); it must not take
        // the 24 blocks of the next chunk that would still fit under the limit.
        val first = chunkHeaders(pieces[0])
        assertEquals(listOf(0xCAC1 to 220L, 0xCAC3 to 150L), first)
        // Piece 2 receives the whole second raw chunk after a leading skip chunk.
        val second = chunkHeaders(pieces[1])
        assertEquals(listOf(0xCAC3 to 220L, 0xCAC1 to 150L), second)
    }

    private fun chunkHeaders(piece: SparsePiece): List<Pair<Int, Long>> {
        val header = ByteArray(28)
        val n = piece.read(empty, 0, header, 0, header.size)
        assertEquals(header.size, n)
        assertEquals(370L, u32(header, 16))
        val chunks = mutableListOf<Pair<Int, Long>>()
        var pos = 28L
        val chunk = ByteArray(12)
        while (pos < piece.size) {
            val read = piece.read(empty, pos, chunk, 0, chunk.size)
            assertEquals(chunk.size, read)
            val type = u16(chunk, 0)
            val blocks = u32(chunk, 4)
            val total = u32(chunk, 8)
            chunks += type to blocks
            pos += total
        }
        assertEquals(piece.size, pos)
        return chunks
    }
}
