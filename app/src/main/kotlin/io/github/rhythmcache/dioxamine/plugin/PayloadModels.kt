package io.github.rhythmcache.dioxamine.plugin

import java.io.File

internal enum class PayloadOperationType(
    val wireValue: Int,
    val label: String,
    val compression: String?,
) {
    REPLACE(0, "REPLACE", "none"),
    REPLACE_BZ(1, "REPLACE_BZ", "bzip2"),
    MOVE(2, "MOVE", null),
    BSDIFF(3, "BSDIFF", null),
    SOURCE_COPY(4, "SOURCE_COPY", null),
    SOURCE_BSDIFF(5, "SOURCE_BSDIFF", null),
    ZERO(6, "ZERO", null),
    DISCARD(7, "DISCARD", null),
    REPLACE_XZ(8, "REPLACE_XZ", "xz"),
    PUFFDIFF(9, "PUFFDIFF", null),
    BROTLI_BSDIFF(10, "BROTLI_BSDIFF", null),
    ZUCCHINI(11, "ZUCCHINI", null),
    LZ4DIFF_BSDIFF(12, "LZ4DIFF_BSDIFF", null),
    LZ4DIFF_PUFFDIFF(13, "LZ4DIFF_PUFFDIFF", null),
    ZSTD(14, "ZSTD", "zstd"),
    UNKNOWN(-1, "UNKNOWN", null),
    ;

    val supportsFullOta: Boolean
        get() =
            this == REPLACE ||
                this == REPLACE_BZ ||
                this == REPLACE_XZ ||
                this == ZSTD ||
                this == ZERO ||
                this == DISCARD

    val isDataOperation: Boolean
        get() = this == REPLACE || this == REPLACE_BZ || this == REPLACE_XZ || this == ZSTD

    companion object {
        fun fromWire(value: Int): PayloadOperationType =
            entries.firstOrNull { it.wireValue == value } ?: UNKNOWN
    }
}

internal data class PayloadExtent(
    val startBlock: Long,
    val numBlocks: Long,
) {
    fun byteSize(blockSize: Int): Long = numBlocks * blockSize.toLong()
}

internal data class PayloadOperation(
    val type: PayloadOperationType,
    val rawType: Int,
    val dataOffset: Long?,
    val dataLength: Long?,
    val dataSha256: String?,
    val dstExtents: List<PayloadExtent>,
    val dstLength: Long?,
) {
    fun outputBytes(blockSize: Int): Long = dstExtents.sumOf { it.byteSize(blockSize) }
}

internal data class PayloadPartition(
    val name: String,
    val size: Long?,
    val sha256: String?,
    val operations: List<PayloadOperation>,
    val compression: List<String>,
) {
    val hasUnsupportedOperations: Boolean
        get() = operations.any { !it.type.supportsFullOta }

    fun effectiveSize(blockSize: Int): Long =
        size ?: operations.flatMap { it.dstExtents }.maxOfOrNull { it.startBlock + it.numBlocks }?.times(blockSize.toLong())
            ?: 0L
}

internal data class ParsedPayloadManifest(
    val blockSize: Int,
    val minorVersion: Int,
    val partialUpdate: Boolean,
    val partitions: List<PayloadPartition>,
    val warnings: List<String>,
    val isFull: Boolean,
)

internal data class PayloadInspection(
    val source: String,
    val payloadPath: String,
    val version: Int,
    val manifest: ParsedPayloadManifest,
    val warnings: List<String>,
    val payloadCompression: String = "stored",
    val payloadStored: Boolean = true,
)

internal data class PayloadExtractOptions(
    val partitions: List<String>? = null,
    val overwrite: Boolean = true,
    val verify: Boolean = true,
    val threads: Int = 0,
)

internal data class PayloadExtractedPartition(
    val name: String,
    val path: String,
    val size: Long,
    val sha256: String,
)

internal data class PayloadExtractResult(
    val destDir: String,
    val partitions: List<PayloadExtractedPartition>,
    val skipped: List<String>,
    val warnings: List<String>,
    val threads: Int = 1,
) {
    val files: Int get() = partitions.size
    val bytes: Long get() = partitions.sumOf { it.size }
}

internal data class PayloadToSuperOptions(
    val outputPath: File,
    val superSize: Long,
    val slot: String = "a",
    val groupMaxA: Long,
    val groupMaxB: Long,
    val metadataMaxSize: Int = 65536,
    val metadataSlotCount: Int = 3,
    val logicalBlockSize: Int = 4096,
    val headerVersion: String = "10.2",
    val virtualAb: Boolean = true,
    val sparse: Boolean = true,
    val verify: Boolean = true,
    val overwrite: Boolean = true,
    val destDir: File? = null,
    val logicalPartitions: List<String>,
    val physicalPartitions: List<String>? = null,
    val threads: Int = 0,
)

internal data class PayloadToSuperLogicalPartition(
    val name: String,
    val superName: String,
    val slot: String,
    val startSector: Long,
    val sectors: Long,
    val bytes: Long,
    val sha256: String,
)

internal data class PayloadToSuperResult(
    val path: String,
    val size: Long,
    val rawSize: Long,
    val sparse: Boolean,
    val chunks: Long,
    val totalBlocks: Long,
    val sha256: String,
    val physical: List<PayloadExtractedPartition>,
    val partitions: List<PayloadToSuperLogicalPartition>,
    val skipped: List<String>,
    val warnings: List<String>,
    val threads: Int,
)
