package com.dosely.app.domain

/** Stock qualification from DESIGN.md section 4.3. Pure, so Today, Refills and the stock commands share one definition. */
object StockRules {

    /** Out of stock: supply tracking is enabled, a schedule exists, and the remaining count is zero. */
    fun isOutOfStock(trackingEnabled: Boolean, hasSchedule: Boolean, remainingCount: Int?): Boolean =
        trackingEnabled && hasSchedule && remainingCount == 0

    /**
     * Low stock: supply tracking is enabled, a schedule exists, and the remaining count is at or below the threshold
     * (DESIGN.md sections 4.3 and 7). Missing values never qualify.
     */
    fun isLowStock(trackingEnabled: Boolean, hasSchedule: Boolean, remainingCount: Int?, lowStockThreshold: Int?): Boolean =
        trackingEnabled && hasSchedule && remainingCount != null && lowStockThreshold != null &&
            remainingCount <= lowStockThreshold

    fun isLowStock(item: Item): Boolean =
        isLowStock(item.supplyTrackingEnabled, item.hasSchedule, item.remainingCount, item.lowStockThreshold)

    /**
     * A Low stock notification is due only for a false-to-true transition across one whole transaction
     * (DESIGN.md section 7). New items count as initially ineligible, so pass `false` for [before] on creation.
     */
    fun isNewLowStockTransition(before: Boolean, after: Boolean): Boolean = !before && after
}

/** Refills groups in display order (DESIGN.md sections 3.1 and 4.3, AC 4.2.1). */
enum class RefillGroup(val label: String) {
    LOW_STOCK("Low stock"),
    IN_USE("In use"),
    NO_SCHEDULE("No schedule"),
}

data class RefillRow(
    val itemId: Long,
    val name: String,
    val remainingCount: Int,
    val group: RefillGroup,
    /** Zero count inside Low stock only; No schedule rows never show it (AC 4.2.1, 4.2.4). */
    val outOfStock: Boolean,
)

data class RefillSection(val group: RefillGroup, val rows: List<RefillRow>)

object RefillsGrouping {

    /** Count ascending, then name (case-insensitive) and the stable item ID (DESIGN.md section 3.1, AC 4.2.2). */
    val rowOrder: Comparator<RefillRow> = compareBy<RefillRow> { it.remainingCount }
        .thenBy(String.CASE_INSENSITIVE_ORDER) { it.name }
        .thenBy { it.itemId }

    /** Tracked items only: Low stock first, In use for scheduled items above threshold, No schedule otherwise. */
    fun groupOf(item: Item): RefillGroup? = when {
        !item.supplyTrackingEnabled || item.remainingCount == null -> null
        !item.hasSchedule -> RefillGroup.NO_SCHEDULE
        StockRules.isLowStock(item) -> RefillGroup.LOW_STOCK
        else -> RefillGroup.IN_USE
    }

    /** Nonempty groups in display order, each sorted by [rowOrder]. */
    fun sections(items: List<Item>): List<RefillSection> {
        val rows = items.mapNotNull { item ->
            val group = groupOf(item) ?: return@mapNotNull null
            val count = item.remainingCount!!
            RefillRow(
                itemId = item.id,
                name = item.name,
                remainingCount = count,
                group = group,
                outOfStock = group == RefillGroup.LOW_STOCK && count == 0,
            )
        }
        return RefillGroup.entries.mapNotNull { group ->
            rows.filter { it.group == group }.sortedWith(rowOrder).takeIf { it.isNotEmpty() }?.let { RefillSection(group, it) }
        }
    }
}
