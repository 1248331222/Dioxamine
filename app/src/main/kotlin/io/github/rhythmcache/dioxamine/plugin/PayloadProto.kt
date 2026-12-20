package io.github.rhythmcache.dioxamine.plugin

import java.io.IOException

/**
 * Minimal protobuf reader for the subset of AOSP update_metadata.proto that
 * the host needs. It intentionally skips unknown fields, so newer payload
 * manifests remain readable as long as the used fields stay compatible.
 */
internal class ProtoReader(
    private val data: ByteArray,
) {
    private var position = 0

    val hasMore: Boolean
        get() = position < data.size

    fun readTag(): Int {
        val tag = readVarint()
        if (tag == 0L || tag > Int.MAX_VALUE) invalid("bad protobuf tag")
        return tag.toInt()
    }

    fun readVarint(): Long {
        var value = 0L
        var shift = 0
        while (true) {
            if (position >= data.size) invalid("truncated varint")
            val b = data[position++].toInt() and 0xFF
            value = value or ((b and 0x7F).toLong() shl shift)
            if ((b and 0x80) == 0) return value
            shift += 7
            if (shift >= 70) invalid("protobuf varint too long")
        }
    }

    fun readBytes(): ByteArray {
        val length = readVarint()
        if (length < 0L || length > Int.MAX_VALUE) invalid("protobuf field too large")
        val size = length.toInt()
        if (position + size > data.size) invalid("truncated protobuf field")
        val result = data.copyOfRange(position, position + size)
        position += size
        return result
    }

    fun skipField(wireType: Int) {
        when (wireType) {
            0 -> readVarint()
            1 -> {
                if (position + 8 > data.size) invalid("truncated fixed64")
                position += 8
            }
            2 -> {
                val length = readVarint()
                if (length < 0L || length > Int.MAX_VALUE) invalid("protobuf field too large")
                val size = length.toInt()
                if (position + size > data.size) invalid("truncated protobuf field")
                position += size
            }
            5 -> {
                if (position + 4 > data.size) invalid("truncated fixed32")
                position += 4
            }
            else -> invalid("unsupported protobuf wire type $wireType")
        }
    }

    private fun invalid(message: String): Nothing = throw IOException(message)
}

internal object PayloadManifestParser {
    fun parse(manifestBytes: ByteArray): ParsedPayloadManifest {
        var blockSize = 4096
        var minorVersion = 0
        var partialUpdate = false
        val partitionMessages = mutableListOf<ByteArray>()
        val reader = ProtoReader(manifestBytes)
        while (reader.hasMore) {
            val tag = reader.readTag()
            val field = tag ushr 3
            val wire = tag and 0x7
            when {
                field == 3 && wire == 0 -> blockSize = reader.readVarint().toInt()
                field == 12 && wire == 0 -> minorVersion = reader.readVarint().toInt()
                field == 13 && wire == 2 -> partitionMessages += reader.readBytes()
                field == 16 && wire == 0 -> partialUpdate = reader.readVarint() != 0L
                else -> reader.skipField(wire)
            }
        }
        if (blockSize <= 0 || blockSize > 1 shl 20) {
            throw IOException("Invalid payload block size: $blockSize")
        }
        val partitions = partitionMessages.map { parsePartition(it, blockSize) }
        val names = mutableSetOf<String>()
        partitions.forEach { partition ->
            if (partition.name.isBlank()) throw IOException("Payload partition has an empty name")
            if (!names.add(partition.name)) throw IOException("Duplicate payload partition: ${partition.name}")
        }
        val warnings = mutableListOf<String>()
        if (minorVersion != 0) warnings += "增量 payload（minor_version=$minorVersion），暂不支持转换"
        if (partialUpdate) warnings += "partial_update=true，不是完整 OTA"
        if (partitions.isEmpty()) warnings += "payload manifest 中没有分区"
        val unsupported = partitions.flatMap { it.operations }.map { it.type }.filter { !it.supportsFullOta }.distinct()
        if (unsupported.isNotEmpty()) {
            warnings += "包含不支持的增量操作：${unsupported.joinToString { it.label }}"
        }
        val isFull =
            minorVersion == 0 &&
                !partialUpdate &&
                partitions.isNotEmpty() &&
                partitions.all { partition -> partition.operations.all { it.type.supportsFullOta } }
        return ParsedPayloadManifest(
            blockSize = blockSize,
            minorVersion = minorVersion,
            partialUpdate = partialUpdate,
            partitions = partitions,
            warnings = warnings,
            isFull = isFull,
        )
    }

    private fun parsePartition(
        bytes: ByteArray,
        blockSize: Int,
    ): PayloadPartition {
        var name = ""
        var size: Long? = null
        var sha256: String? = null
        val operations = mutableListOf<PayloadOperation>()
        val reader = ProtoReader(bytes)
        while (reader.hasMore) {
            val tag = reader.readTag()
            val field = tag ushr 3
            val wire = tag and 0x7
            when {
                field == 1 && wire == 2 -> name = reader.readBytes().toString(Charsets.UTF_8)
                field == 7 && wire == 2 -> {
                    val info = parsePartitionInfo(reader.readBytes())
                    size = info.first
                    sha256 = info.second
                }
                field == 8 && wire == 2 -> operations += parseOperation(reader.readBytes())
                else -> reader.skipField(wire)
            }
        }
        val maxEnd =
            operations
                .flatMap { it.dstExtents }
                .maxOfOrNull { it.startBlock + it.numBlocks }
                ?.times(blockSize.toLong())
        val compression =
            operations
                .mapNotNull { it.type.compression }
                .distinct()
        return PayloadPartition(
            name = name,
            size = size ?: maxEnd ?: 0L,
            sha256 = sha256,
            operations = operations,
            compression = compression,
        )
    }

    private fun parsePartitionInfo(bytes: ByteArray): Pair<Long?, String?> {
        var size: Long? = null
        var hash: String? = null
        val reader = ProtoReader(bytes)
        while (reader.hasMore) {
            val tag = reader.readTag()
            val field = tag ushr 3
            val wire = tag and 0x7
            when {
                field == 1 && wire == 0 -> size = reader.readVarint()
                field == 2 && wire == 2 -> hash = reader.readBytes().toHex().takeIf { it.isNotEmpty() }
                else -> reader.skipField(wire)
            }
        }
        return size to hash
    }

    private fun parseOperation(bytes: ByteArray): PayloadOperation {
        var rawType: Int? = null
        var dataOffset: Long? = null
        var dataLength: Long? = null
        var dataSha256: String? = null
        var dstLength: Long? = null
        val dstExtents = mutableListOf<PayloadExtent>()
        val reader = ProtoReader(bytes)
        while (reader.hasMore) {
            val tag = reader.readTag()
            val field = tag ushr 3
            val wire = tag and 0x7
            when {
                field == 1 && wire == 0 -> rawType = reader.readVarint().toInt()
                field == 2 && wire == 0 -> dataOffset = reader.readVarint()
                field == 3 && wire == 0 -> dataLength = reader.readVarint()
                field == 6 && wire == 2 -> dstExtents += parseExtent(reader.readBytes())
                field == 7 && wire == 0 -> dstLength = reader.readVarint()
                field == 8 && wire == 2 -> dataSha256 = reader.readBytes().toHex().takeIf { it.isNotEmpty() }
                else -> reader.skipField(wire)
            }
        }
        return PayloadOperation(
            type = rawType?.let { PayloadOperationType.fromWire(it) } ?: PayloadOperationType.UNKNOWN,
            rawType = rawType ?: -1,
            dataOffset = dataOffset,
            dataLength = dataLength,
            dataSha256 = dataSha256,
            dstExtents = dstExtents,
            dstLength = dstLength,
        )
    }

    private fun parseExtent(bytes: ByteArray): PayloadExtent {
        var startBlock = 0L
        var numBlocks = 0L
        val reader = ProtoReader(bytes)
        while (reader.hasMore) {
            val tag = reader.readTag()
            val field = tag ushr 3
            val wire = tag and 0x7
            when {
                field == 1 && wire == 0 -> startBlock = reader.readVarint()
                field == 2 && wire == 0 -> numBlocks = reader.readVarint()
                else -> reader.skipField(wire)
            }
        }
        return PayloadExtent(startBlock, numBlocks)
    }
}

internal fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it.toInt() and 0xFF) }
