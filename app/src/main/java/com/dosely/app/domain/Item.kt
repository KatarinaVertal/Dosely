package com.dosely.app.domain

/**
 * A saved item with its sorted daily dose times (minutes after local midnight).
 * Derived concepts follow DESIGN.md section 4.3.
 */
data class Item(
    val id: Long,
    val name: String,
    val category: ItemCategory,
    val notes: String?,
    val remindersEnabled: Boolean,
    val hasEverHadSchedule: Boolean,
    val supplyTrackingEnabled: Boolean,
    val remainingCount: Int?,
    val lowStockThreshold: Int?,
    val manualCountRevision: Long,
    val dailyTimes: List<Int>,
) {
    /** At least one daily time exists. */
    val hasSchedule: Boolean get() = dailyTimes.isNotEmpty()

    /** Notes indicator in My Items. Blank notes are never stored, but guard anyway. */
    val hasNotes: Boolean get() = !notes.isNullOrBlank()
}
