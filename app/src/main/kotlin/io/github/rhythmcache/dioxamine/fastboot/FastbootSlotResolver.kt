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
        val requested = slot?.lowercase()
        if (requested != null) {
            if (requested != "all" && requested != "other" &&
                !(requested.length == 1 && requested[0] in 'a'..'z')
            ) {
                throw FastbootExecException(
                    FastbootExecCodes.INVALID_ARGUMENT,
                    "Slot $requested does not exist.",
                )
            }
            if (requested != "all") {
                // AOSP Main(): verify_slot(fp->slot_override) runs before any task.
                verifySlot(client, requested, cache)
            }
        }
        val hasSlot = hasSlot(client, partition, cache)
        if (requested == "all") {
            if (hasSlot == null) {
                throw FastbootExecException(
                    FastbootExecCodes.UNSUPPORTED_ARG,
                    "Could not check if partition $partition has slot all",
                )
            }
            if (hasSlot) {
                val count = slotCount(client, cache)
                return (0 until count).map { "${partition}_${('a'.code + it).toChar()}" }
            }
            return listOf(partition)
        }
        if (hasSlot != true) return listOf(partition)
        val resolved =
            when (requested) {
                null -> currentSlot(client, cache)
                "other" -> otherSlot(client, cache)
                else -> requested
            }
        return listOf("${partition}_$resolved")
    }

    /** AOSP verify_slot(): validates a non-all slot against getvar slot-count. */
    private suspend fun verifySlot(
        client: FastbootClient,
        slot: String,
        cache: SlotCache,
    ): String {
        val count = slotCount(client, cache)
        if (slot == "other") {
            return otherSlot(client, cache)
        }
        if (slot.length == 1 && slot[0] in 'a'..'z' && (slot[0] - 'a') < count) {
            return slot
        }
        throw FastbootExecException(
            FastbootExecCodes.INVALID_ARGUMENT,
            "Slot $slot does not exist; supported slots: " + (0 until count).joinToString(", ") { ('a' + it).toString() },
        )
    }

    /** AOSP: If has-slot is not supported, the answer is no; null remembers the FAIL for --slot=all. */
    private suspend fun hasSlot(
        client: FastbootClient,
        partition: String,
        cache: SlotCache,
    ): Boolean? {
        cache.hasSlot[partition]?.let { return it }
        val value =
            try {
                client.getVar("has-slot:$partition").trim().equals("yes", ignoreCase = true)
            } catch (_: FastbootException.DeviceFail) {
                null
            }
        if (value != null) cache.hasSlot[partition] = value
        return value
    }

    private suspend fun currentSlot(
        client: FastbootClient,
        cache: SlotCache,
    ): String {
        cache.currentSlot?.let { return it }
        val value =
            try {
                client.getVar("current-slot").trim().lowercase().removePrefix("_")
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
                if (step.wipe) listOf(step)
                else partitionsFor(client, step.partition, slot, cache).map { step.copy(partition = it) }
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
                if (step.wipe) listOf(step)
                else FastbootArgvParser.applySlot(step.partition, slot).map { step.copy(partition = it) }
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
