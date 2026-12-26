package io.github.rhythmcache.dioxamine.fastboot

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files

class FastbootUpdatePlannerTest {
    private fun tempDir(): File = Files.createTempDirectory("fb-update-test").toFile()

    private fun directory(
        images: Map<String, ByteArray>,
        androidInfo: String = "require product=test",
    ): File {
        val dir = tempDir()
        File(dir, "android-info.txt").writeText(androidInfo)
        images.forEach { (name, bytes) -> File(dir, name).writeBytes(bytes) }
        return dir
    }

    private fun device(
        product: String = "test",
        slotCount: Int = 2,
        currentSlot: String = "a",
    ): UpdateDevice =
        object : UpdateDevice {
            override suspend fun getVar(name: String): String? =
                when (name) {
                    "product" -> product
                    "slot-count" -> slotCount.toString()
                    "current-slot" -> currentSlot
                    "snapshot-update-status" -> "none"
                    "super-partition-name" -> "super"
                    "has-slot:vendor" -> "yes"
                    else -> null
                }
        }

    @Test
    fun `plans boot then super then os images`() = runBlocking {
        val dir = directory(mapOf("boot.img" to ByteArray(8) { 1 }, "system.img" to ByteArray(8) { 2 }))
        try {
            DirectoryUpdateSource(dir).use { source ->
                val plan =
                    FastbootUpdatePlanner.plan(
                        source,
                        FastbootStep.UpdateOptions(),
                        device(),
                    )
                assertEquals("a", plan.setActiveSlot)
                val tasks = plan.tasks
                assertEquals(2, tasks.size)
                val boot = tasks[0] as UpdateTask.Flash
                assertEquals("boot", boot.partition)
                assertEquals("boot.img", boot.imageName)
                val system = tasks[1] as UpdateTask.Flash
                assertEquals("system", system.partition)
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `secondary images use the other slot unless skipped`() = runBlocking {
        val dir =
            directory(
                mapOf(
                    "boot.img" to ByteArray(8),
                    "system.img" to ByteArray(8),
                    "boot_other.img" to ByteArray(8),
                    "system_other.img" to ByteArray(8),
                ),
            )
        try {
            DirectoryUpdateSource(dir).use { source ->
                val plan = FastbootUpdatePlanner.plan(source, FastbootStep.UpdateOptions(), device())
                val secondary =
                    plan.tasks.filterIsInstance<UpdateTask.Flash>()
                        .filter { it.imageName.endsWith("_other.img") }
                assertEquals(2, secondary.size)
                assertTrue(secondary.all { it.slot == "b" })

                val skipped =
                    FastbootUpdatePlanner.plan(
                        source,
                        FastbootStep.UpdateOptions(skipSecondary = true),
                        device(),
                    )
                assertTrue(
                    skipped.tasks.filterIsInstance<UpdateTask.Flash>().none {
                        it.imageName.endsWith("_other.img")
                    },
                )
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `dynamic partitions add resize tasks and can be excluded`() = runBlocking {
        val dir =
            directory(
                mapOf(
                    "boot.img" to ByteArray(8),
                    "system.img" to ByteArray(8),
                    "super_empty.img" to superEmpty(listOf("system" to 2)),
                ),
            )
        try {
            DirectoryUpdateSource(dir).use { source ->
                val plan = FastbootUpdatePlanner.plan(source, FastbootStep.UpdateOptions(), device())
                val system = plan.tasks.filterIsInstance<UpdateTask.Flash>().single { it.partition == "system" }
                assertTrue(system.dynamic)
                val resize = plan.tasks.filterIsInstance<UpdateTask.Resize>().single()
                assertEquals("system", resize.partition)
                val resizeIndex = plan.tasks.indexOf(resize)
                val flashIndex = plan.tasks.indexOf(system)
                assertTrue(resizeIndex < flashIndex)

                val excluded =
                    FastbootUpdatePlanner.plan(
                        source,
                        FastbootStep.UpdateOptions(excludeDynamicPartitions = true),
                        device(),
                    )
                assertTrue(excluded.tasks.filterIsInstance<UpdateTask.Flash>().none { it.partition == "system" })
                assertTrue(excluded.tasks.none { it is UpdateTask.Resize })
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `android-info mismatch aborts unless forced`() = runBlocking {
        val dir = directory(mapOf("boot.img" to ByteArray(8), "system.img" to ByteArray(8)))
        try {
            DirectoryUpdateSource(dir).use { source ->
                val error =
                    org.junit.Assert.assertThrows(FastbootExecException::class.java) {
                        runBlocking {
                            FastbootUpdatePlanner.plan(source, FastbootStep.UpdateOptions(), device(product = "other"))
                        }
                    }
                assertEquals(FastbootExecCodes.ANDROID_INFO_MISMATCH, error.code)
                val forced =
                    FastbootUpdatePlanner.plan(
                        source,
                        FastbootStep.UpdateOptions(force = true),
                        device(product = "other"),
                    )
                assertEquals(2, forced.tasks.size)
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `partition-exists makes an optional image mandatory`() = runBlocking {
        val dir =
            directory(
                mapOf("boot.img" to ByteArray(8), "system.img" to ByteArray(8)),
                androidInfo = "require product=test\nrequire partition-exists=vendor",
            )
        try {
            DirectoryUpdateSource(dir).use { source ->
                val error =
                    org.junit.Assert.assertThrows(FastbootExecException::class.java) {
                        runBlocking {
                            FastbootUpdatePlanner.plan(source, FastbootStep.UpdateOptions(), device())
                        }
                    }
                assertEquals(FastbootExecCodes.FILE_NOT_FOUND, error.code)
                assertTrue(error.message!!.contains("vendor.img"))
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `partition-exists rejects a partition unknown to the image table`() = runBlocking {
        val dir =
            directory(
                mapOf("boot.img" to ByteArray(8), "system.img" to ByteArray(8)),
                androidInfo = "require product=test\nrequire partition-exists=not_a_partition",
            )
        try {
            DirectoryUpdateSource(dir).use { source ->
                val error =
                    org.junit.Assert.assertThrows(FastbootExecException::class.java) {
                        runBlocking {
                            FastbootUpdatePlanner.plan(source, FastbootStep.UpdateOptions(), device())
                        }
                    }
                assertEquals(FastbootExecCodes.ANDROID_INFO_MISMATCH, error.code)
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun superEmpty(partitions: List<Pair<String, Int>>): ByteArray {
        val headerOffset = 12288
        val headerSize = 128
        val tablesOffset = headerOffset + headerSize
        val entrySize = 52
        val bytes = ByteArray(tablesOffset + entrySize * partitions.size + 512)
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        bb.putInt(4096, 0x616c4467) // LP_METADATA_GEOMETRY_MAGIC
        bb.putInt(4096 + 40, 4096) // metadata_max_size
        bb.putInt(headerOffset, 0x414c5030) // LP_METADATA_HEADER_MAGIC
        bb.putInt(headerOffset + 8, headerSize)
        bb.putInt(headerOffset + 80, 0) // partitions table offset (relative to tables end)
        bb.putInt(headerOffset + 84, partitions.size)
        bb.putInt(headerOffset + 88, entrySize)
        partitions.forEachIndexed { index, (name, attributes) ->
            val start = tablesOffset + index * entrySize
            val nameBytes = name.toByteArray(Charsets.US_ASCII)
            System.arraycopy(nameBytes, 0, bytes, start, nameBytes.size)
            bb.putInt(start + 36, attributes)
        }
        return bytes
    }

    @Test
    fun `fastboot-info txt drives task list and disable flag falls back`() = runBlocking {
        val dir =
            directory(
                mapOf(
                    "boot.img" to ByteArray(8) { 1 },
                    "system.img" to ByteArray(8) { 2 },
                    "vendor.img" to ByteArray(8) { 3 },
                ),
            )
        try {
            File(dir, "fastboot-info.txt").writeText(
                "# test script\n" +
                    "version 1\n" +
                    "flash boot boot.img\n" +
                    "update-super\n" +
                    "flash --apply-vbmeta vendor vendor.img\n" +
                    "erase cache\n" +
                    "reboot bootloader\n",
            )
            DirectoryUpdateSource(dir).use { source ->
                val plan =
                    FastbootUpdatePlanner.plan(
                        source,
                        FastbootStep.UpdateOptions(),
                        device(),
                    )
                val flash = plan.tasks.filterIsInstance<UpdateTask.Flash>()
                assertEquals(listOf("boot", "vendor"), flash.map { it.partition })
                assertTrue(flash.single { it.partition == "vendor" }.applyVbmeta)
                assertTrue(plan.tasks.any { it is UpdateTask.Erase && it.partition == "cache" })
                assertTrue(plan.tasks.any { it is UpdateTask.Reboot && it.target == "bootloader" })

                val fallback =
                    FastbootUpdatePlanner.plan(
                        source,
                        FastbootStep.UpdateOptions(disableFastbootInfo = true),
                        device(),
                    )
                assertTrue(fallback.tasks.filterIsInstance<UpdateTask.Erase>().isEmpty())
                assertTrue(fallback.tasks.filterIsInstance<UpdateTask.Reboot>().isEmpty())
            }
        } finally {
            dir.deleteRecursively()
        }
    }
}
