package io.github.rhythmcache.dioxamine.fastboot

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Minimal reader for the logical-partition metadata inside `super_empty.img`
 * (liblp format). Only the partition table is needed: AOSP's
 * `should_flash_in_userspace()` uses it to decide whether an image is dynamic.
 */
object LpMetadataReader {
    data class Partition(val name: String, val attributes: Int)

    private const val GEOMETRY_MAGIC = 0x616c4467
    private const val HEADER_MAGIC = 0x414c5030
    private const val GEOMETRY_OFFSET = 4096
    private const val METADATA_START = 12288
    private const val PARTITION_ENTRY_MIN_SIZE = 52
    private const val NAME_SIZE = 36
    private const val MAX_PARTITIONS = 4096

    /** Returns null when [bytes] does not contain valid LP metadata. */
    fun parsePartitions(bytes: ByteArray): List<Partition>? {
        if (bytes.size < METADATA_START + 256) return null
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        if (bb.getInt(GEOMETRY_OFFSET) != GEOMETRY_MAGIC) return null
        val metadataMaxSize = bb.getInt(GEOMETRY_OFFSET + 40)
        if (metadataMaxSize <= 0) return null
        val headerOffset = METADATA_START
        if (bb.getInt(headerOffset) != HEADER_MAGIC) return null
        val headerSize = bb.getInt(headerOffset + 8)
        if (headerSize < 128 || headerSize > metadataMaxSize) return null
        val tablesOffset = headerOffset + headerSize
        val partitionsOffset = bb.getInt(headerOffset + 80)
        val numEntries = bb.getInt(headerOffset + 84)
        val entrySize = bb.getInt(headerOffset + 88)
        if (entrySize < PARTITION_ENTRY_MIN_SIZE || numEntries < 0 || numEntries > MAX_PARTITIONS) {
            return null
        }
        val base = tablesOffset.toLong() + partitionsOffset
        val end = base + numEntries.toLong() * entrySize
        if (base < 0 || end > bytes.size) return null
        val out = ArrayList<Partition>(numEntries)
        for (i in 0 until numEntries) {
            val start = (base + i.toLong() * entrySize).toInt()
            val nameBytes = bytes.copyOfRange(start, start + NAME_SIZE)
            val length = nameBytes.indexOf(0.toByte()).let { if (it < 0) NAME_SIZE else it }
            val name = String(nameBytes, 0, length, Charsets.US_ASCII)
            val attributes = bb.getInt(start + NAME_SIZE)
            if (name.isNotEmpty()) out += Partition(name, attributes)
        }
        return out
    }
}
