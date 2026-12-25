package io.github.rhythmcache.dioxamine.fastboot

import io.github.rhythmcache.fastboot.FastbootClient
import io.github.rhythmcache.fastboot.FastbootException

/**
 * Resolves `--slot` the way AOSP fastboot's do_for_partitions() does:
 *
 * - `getvar has-slot:<partition>` decides whether a partition carries a slot suffix;
 * - if has-slot is not supported, the answer is "no" (AOSP's fallback);
 * - a missing slot selection uses `getvar current-slot`;
 * - `--slot=other` uses `getvar current-slot` and `getvar slot-count`;
 * - `--slot=all` expands using `getvar slot-count`.
 *
 * `has-slot` / `current-slot` / `slot-count` are cached per plan so a
 * multi-partition command does not issue the same getvar repeatedly.
 */
object FastbootSlotResolver {
    class SlotCache {
        val hasSlot = mutableMapOf<String, Boolean>()
        var currentSlot: String? = null
        var slotCount: Int? = null
    }

    suspend fun partitionsFor(
        client: FastbootClient,
        partition: String,
        slot: String?,
        cache: SlotCache = SlotCache(),
    ): List<String> {
        if (slot != null && slot !in setOf("a", "b", "all", "other")) {
            throw FastbootExecException(
                FastbootExecCodes.INVALID_ARGUMENT,
                "Invalid slot '$slot'; expected a, b, all or other",
            )
        }
        val (base, existingSuffix) = FastbootArgvParser.stripSlotSuffix(partition)
        if (existingSuffix != null && slot == null) return listOf(partition)
        if (!hasSlot(client, base, cache)) return listOf(partition)
        val resolved =
            when (slot) {
                null -> currentSlot(client, cache)
                "other" -> otherSlot(client, cache)
                "all" -> "all"
                else -> slot
            }
        if (resolved == "all") {
            val count = slotCount(client, cache)
            return (0 until count).map { "${base}_${('a'.code + it).toChar()}" }
        }
        return listOf("${base}_$resolved")
    }

    private suspend fun hasSlot(
        client: FastbootClient,
        base: String,
        cache: SlotCache,
    ): Boolean {
        cache.hasSlot[base]?.let { return it }
        val value =
            try {
                client.getVar("has-slot:$base").trim().equals("yes", ignoreCase = true)
            } catch (_: FastbootException.DeviceFail) {
                // AOSP: "If has-slot is not supported, the answer is no."
                false
            }
        cache.hasSlot[base] = value
        return value
    }

    private suspend fun currentSlot(
        client: FastbootClient,
        cache: SlotCache,
    ): String {
        cache.currentSlot?.let { return it }
        val value =
            try {
                client.getVar("current-slot").trim().lowercase()
            } catch (_: FastbootException.DeviceFail) {
                ""
            }
        if (value.isEmpty()) {
            throw FastbootExecException(
                FastbootExecCodes.UNSUPPORTED_ARG,
                "Failed to identify the current slot",
            )
        }
        cache.currentSlot = value
        return value
    }

    private suspend fun slotCount(
        client: FastbootClient,
        cache: SlotCache,
    ): Int {
        cache.slotCount?.let { return it }
        val value =
            try {
                client.getVar("slot-count").trim().toIntOrNull()
            } catch (_: FastbootException.DeviceFail) {
                null
            } ?: 0
        if (value <= 0) {
            throw FastbootExecException(
                FastbootExecCodes.UNSUPPORTED_ARG,
                "Device did not report a valid slot-count",
            )
        }
        cache.slotCount = value
        return value
    }

    suspend fun resolveOther(
        client: FastbootClient,
        cache: SlotCache = SlotCache(),
    ): String = otherSlot(client, cache)

    private suspend fun otherSlot(
        client: FastbootClient,
        cache: SlotCache,
    ): String {
        val current = currentSlot(client, cache)
        val count = slotCount(client, cache)
        val currentIndex = current.firstOrNull()?.let { it - 'a' } ?: -1
        if (currentIndex !in 0 until count) {
            throw FastbootExecException(
                FastbootExecCodes.UNSUPPORTED_ARG,
                "Cannot resolve --slot=other: invalid current-slot='$current'",
            )
        }
        return ('a' + ((currentIndex + 1) % count)).toString()
    }

    suspend fun expandStep(
        client: FastbootClient,
        step: FastbootStep,
        slot: String?,
        cache: SlotCache = SlotCache(),
    ): List<FastbootStep> =
        when (step) {
            is FastbootStep.Flash ->
                partitionsFor(client, step.partition, slot, cache).map { step.copy(partition = it) }
            is FastbootStep.FlashRaw ->
                partitionsFor(client, step.partition, slot, cache).map { step.copy(partition = it) }
            is FastbootStep.Format ->
                partitionsFor(client, step.partition, slot, cache).map { step.copy(partition = it) }
            is FastbootStep.Erase ->
                partitionsFor(client, step.partition, slot, cache).map { step.copy(partition = it) }
            is FastbootStep.Fetch ->
                partitionsFor(client, step.partition, slot, cache).map { step.copy(partition = it) }
            is FastbootStep.CreateLogicalPartition ->
                partitionsFor(client, step.name, slot, cache).map { step.copy(name = it) }
            is FastbootStep.DeleteLogicalPartition ->
                partitionsFor(client, step.name, slot, cache).map { step.copy(name = it) }
            is FastbootStep.ResizeLogicalPartition ->
                partitionsFor(client, step.name, slot, cache).map { step.copy(name = it) }
            is FastbootStep.UpdateSuper ->
                partitionsFor(client, step.name, slot, cache).map { step.copy(name = it) }
            else -> listOf(step)
        }

    /**
     * Offline expansion for dry runs. `other` and the implicit current slot
     * cannot be resolved without a device, so those are left as base names.
     */
    fun expandStepFallback(
        step: FastbootStep,
        slot: String?,
    ): List<FastbootStep> {
        if (slot == null || slot == "other") return listOf(step)
        return when (step) {
            is FastbootStep.Flash ->
                FastbootArgvParser.applySlot(step.partition, slot).map { step.copy(partition = it) }
            is FastbootStep.FlashRaw ->
                FastbootArgvParser.applySlot(step.partition, slot).map { step.copy(partition = it) }
            is FastbootStep.Format ->
                FastbootArgvParser.applySlot(step.partition, slot).map { step.copy(partition = it) }
            is FastbootStep.Erase ->
                FastbootArgvParser.applySlot(step.partition, slot).map { step.copy(partition = it) }
            is FastbootStep.Fetch ->
                FastbootArgvParser.applySlot(step.partition, slot).map { step.copy(partition = it) }
            is FastbootStep.CreateLogicalPartition ->
                FastbootArgvParser.applySlot(step.name, slot).map { step.copy(name = it) }
            is FastbootStep.DeleteLogicalPartition ->
                FastbootArgvParser.applySlot(step.name, slot).map { step.copy(name = it) }
            is FastbootStep.ResizeLogicalPartition ->
                FastbootArgvParser.applySlot(step.name, slot).map { step.copy(name = it) }
            is FastbootStep.UpdateSuper ->
                FastbootArgvParser.applySlot(step.name, slot).map { step.copy(name = it) }
            else -> listOf(step)
        }
    }
}
