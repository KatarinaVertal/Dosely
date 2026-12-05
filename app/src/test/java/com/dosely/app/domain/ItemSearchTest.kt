package com.dosely.app.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Search and category filters (AC 1.2.1, 1.2.3, 1.2.4). */
class ItemSearchTest {

    private fun item(id: Long, name: String, category: ItemCategory, times: List<Int> = emptyList(), reminders: Boolean = false) =
        Item(
            id = id, name = name, category = category, notes = null, remindersEnabled = reminders,
            hasEverHadSchedule = times.isNotEmpty(), supplyTrackingEnabled = false, remainingCount = null,
            lowStockThreshold = null, manualCountRevision = 0, dailyTimes = times,
        )

    private val ibuprofen = item(1, "Ibuprofen", ItemCategory.MEDICATION, times = listOf(480), reminders = false)
    private val vitaminD = item(2, "Vitamin D3", ItemCategory.SUPPLEMENT)
    private val vitaminC = item(3, "vitamin C", ItemCategory.SUPPLEMENT, times = listOf(600), reminders = true)
    private val bandages = item(4, "Bandages", ItemCategory.OTHER)
    private val all = listOf(ibuprofen, vitaminD, vitaminC, bandages)

    private fun ids(query: String, filter: CategoryFilter) = ItemSearch.filter(all, query, filter).map { it.id }

    @Test
    fun allShowsEveryItemIncludingUnscheduledAndRemindersOff() {
        assertEquals(listOf(1L, 2L, 3L, 4L), ids("", CategoryFilter.ALL))
    }

    @Test
    fun eachCategoryFilterShowsOnlyThatCategory() {
        assertEquals(listOf(1L), ids("", CategoryFilter.MEDICATION))
        assertEquals(listOf(2L, 3L), ids("", CategoryFilter.SUPPLEMENT))
        assertEquals(listOf(4L), ids("", CategoryFilter.OTHER))
    }

    @Test
    fun filtersAreInDisplayOrder() {
        assertEquals(listOf("All", "Medication", "Supplement", "Other"), CategoryFilter.entries.map { it.label })
    }

    @Test
    fun searchIsCaseInsensitiveSubstring() {
        assertEquals(listOf(2L, 3L), ids("VITa", CategoryFilter.ALL))
        assertEquals(listOf(2L, 3L), ids("amin", CategoryFilter.ALL))
        assertEquals(listOf(1L), ids("PROF", CategoryFilter.ALL))
        assertEquals(listOf(2L), ids("d3", CategoryFilter.ALL))
    }

    @Test
    fun eachTypedPrefixUpdatesResults() {
        val typed = "Vitamin C"
        val counts = (1..typed.length).map { ids(typed.take(it), CategoryFilter.ALL).size }
        assertEquals(2, counts.first())
        assertEquals(1, counts.last())
    }

    @Test
    fun searchCombinesWithCategory() {
        assertEquals(listOf(2L, 3L), ids("vit", CategoryFilter.SUPPLEMENT))
        assertTrue(ids("vit", CategoryFilter.MEDICATION).isEmpty())
        assertTrue(ids("zzz", CategoryFilter.ALL).isEmpty())
    }

    @Test
    fun blankOrClearedQueryRestoresTheCategory() {
        assertEquals(ids("", CategoryFilter.SUPPLEMENT), ids("   ", CategoryFilter.SUPPLEMENT))
        assertEquals(listOf(2L, 3L), ids("", CategoryFilter.SUPPLEMENT))
    }

    @Test
    fun unicodeNamesMatchCaseInsensitively() {
        val items = listOf(item(10, "Čaj ŠÍPKOVÝ", ItemCategory.OTHER), item(11, "Žihľava", ItemCategory.OTHER))
        assertEquals(listOf(10L), ItemSearch.filter(items, "šípk", CategoryFilter.ALL).map { it.id })
        assertEquals(listOf(11L), ItemSearch.filter(items, "ŽIH", CategoryFilter.OTHER).map { it.id })
    }

    @Test
    fun cabinetOrderIsByNameThenId() {
        val dupA = item(7, "aspirin", ItemCategory.MEDICATION)
        val dupB = item(5, "Aspirin", ItemCategory.MEDICATION)
        val sorted = listOf(vitaminD, dupA, bandages, dupB).sortedWith(ItemSearch.cabinetOrder).map { it.id }
        assertEquals(listOf(5L, 7L, 4L, 2L), sorted)
    }
}
