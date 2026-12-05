package com.dosely.app.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Low stock qualification and Refills grouping and ordering (DESIGN.md sections 4.3 and 7; AC 4.2.1, 4.2.2, 4.4.x). */
class StockRulesTest {

    private fun item(
        id: Long,
        name: String,
        count: Int?,
        threshold: Int? = 3,
        scheduled: Boolean = true,
        tracked: Boolean = true,
    ) = Item(
        id = id, name = name, category = ItemCategory.MEDICATION, notes = null, remindersEnabled = scheduled,
        hasEverHadSchedule = scheduled, supplyTrackingEnabled = tracked, remainingCount = count,
        lowStockThreshold = threshold, manualCountRevision = 0, dailyTimes = if (scheduled) listOf(480) else emptyList(),
    )

    @Test
    fun lowStockNeedsTrackingAScheduleAndACountAtOrBelowTheThreshold() {
        assertTrue(StockRules.isLowStock(true, true, 3, 3))
        assertTrue(StockRules.isLowStock(true, true, 0, 3))
        assertTrue(StockRules.isLowStock(true, true, 0, 0)) // threshold zero qualifies at zero (AC 4.4.3)
        assertFalse(StockRules.isLowStock(true, true, 4, 3))
        assertFalse(StockRules.isLowStock(false, true, 1, 3))
        assertFalse(StockRules.isLowStock(true, false, 1, 3))
        assertFalse(StockRules.isLowStock(true, true, null, 3))
        assertFalse(StockRules.isLowStock(true, true, 1, null))
    }

    @Test
    fun onlyAFalseToTrueChangeIsANewTransition() {
        assertTrue(StockRules.isNewLowStockTransition(before = false, after = true))
        assertFalse(StockRules.isNewLowStockTransition(before = true, after = true))
        assertFalse(StockRules.isNewLowStockTransition(before = true, after = false))
        assertFalse(StockRules.isNewLowStockTransition(before = false, after = false))
    }

    // AC 4.2.1
    @Test
    fun groupsAreLowStockInUseAndNoScheduleInThatOrderAndUntrackedItemsAreHidden() {
        val below = item(1, "Below", count = 2)
        val at = item(2, "At", count = 3)
        val above = item(3, "Above", count = 4)
        val unscheduled = item(4, "Loose", count = 1, scheduled = false)
        val untracked = item(5, "Off", count = 1, tracked = false)

        assertEquals(RefillGroup.LOW_STOCK, RefillsGrouping.groupOf(below))
        assertEquals(RefillGroup.LOW_STOCK, RefillsGrouping.groupOf(at))
        assertEquals(RefillGroup.IN_USE, RefillsGrouping.groupOf(above))
        assertEquals(RefillGroup.NO_SCHEDULE, RefillsGrouping.groupOf(unscheduled))
        assertNull(RefillsGrouping.groupOf(untracked))

        val sections = RefillsGrouping.sections(listOf(unscheduled, above, untracked, at, below))
        assertEquals(listOf(RefillGroup.LOW_STOCK, RefillGroup.IN_USE, RefillGroup.NO_SCHEDULE), sections.map { it.group })
        assertEquals(listOf(listOf(1L, 2L), listOf(3L), listOf(4L)), sections.map { s -> s.rows.map { it.itemId } })
    }

    @Test
    fun emptyGroupsAreOmitted() {
        val sections = RefillsGrouping.sections(listOf(item(1, "Loose", count = 0, scheduled = false)))
        assertEquals(listOf(RefillGroup.NO_SCHEDULE), sections.map { it.group })
        assertTrue(RefillsGrouping.sections(listOf(item(2, "Off", count = 1, tracked = false))).isEmpty())
    }

    // AC 4.2.2 and AC 4.2.4: count ascending with zero first; Out of stock only inside Low stock.
    @Test
    fun rowsSortByCountThenNameThenIdAndOutOfStockIsScopedToLowStock() {
        val items = listOf(
            item(10, "beta", count = 2),
            item(11, "Alpha", count = 2),
            item(12, "alpha", count = 2),
            item(13, "Zero", count = 0),
            item(14, "Big", count = 50, threshold = 5),
            item(15, "Mid", count = 9, threshold = 5),
            item(16, "Loose zero", count = 0, scheduled = false),
            item(17, "Loose", count = 7, scheduled = false),
        )
        val sections = RefillsGrouping.sections(items).associateBy { it.group }

        val low = sections.getValue(RefillGroup.LOW_STOCK).rows
        assertEquals(listOf(13L, 11L, 12L, 10L), low.map { it.itemId })
        assertEquals(listOf(true, false, false, false), low.map { it.outOfStock })
        assertEquals(listOf(15L, 14L), sections.getValue(RefillGroup.IN_USE).rows.map { it.itemId })
        val loose = sections.getValue(RefillGroup.NO_SCHEDULE).rows
        assertEquals(listOf(16L, 17L), loose.map { it.itemId })
        assertTrue(loose.none { it.outOfStock })
    }
}
