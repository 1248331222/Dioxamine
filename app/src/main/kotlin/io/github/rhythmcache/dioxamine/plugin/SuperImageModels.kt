package io.github.rhythmcache.dioxamine.plugin

import java.io.File

internal data class SuperPackImage(
    val partition: String,
    val file: File,
)

internal data class SuperPackOptions(
    val outputPath: File,
    val superSize: Long,
    val slot: String,
    val groupMaxA: Long,
    val groupMaxB: Long,
    val metadataMaxSize: Int,
    val metadataSlotCount: Int,
    val logicalBlockSize: Int,
    val headerVersion: String,
    val virtualAb: Boolean,
    val sparse: Boolean,
    val verify: Boolean,
    val overwrite: Boolean,
    val images: List<SuperPackImage>,
)

internal data class SuperStreamImageSpec(
    val partition: String,
    val size: Long,
)

internal data class SuperStreamOptions(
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
)

internal data class SuperPackPartitionResult(
    val name: String,
    val slot: String,
    val startSector: Long,
    val sectors: Long,
    val bytes: Long,
    val source: String,
)

internal data class SuperPackResult(
    val path: String,
    val size: Long,
    val rawSize: Long,
    val sparse: Boolean,
    val chunks: Long,
    val totalBlocks: Long,
    val sha256: String,
    val partitions: List<SuperPackPartitionResult>,
    val warnings: List<String>,
)
