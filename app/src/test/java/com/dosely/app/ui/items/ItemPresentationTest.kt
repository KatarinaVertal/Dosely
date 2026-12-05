package com.dosely.app.ui.items

import com.dosely.app.domain.Item
import com.dosely.app.domain.ItemCategory
import com.dosely.app.domain.ItemFormError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Form prefill and row text helpers (AC 1.2.5, 1.3.1, 2.3.4 default, 4.1.4 prefill). */
class ItemPresentationTest {

    private val saved = Item(
        id = 9, name = "Magnesium", category = ItemCategory.SUPPLEMENT, notes = "Evening\nwith water",
        remindersEnabled = false, hasEverHadSchedule = true, supplyTrackingEnabled = false,
        remainingCount = 14, lowStockThreshold = 3, manualCountRevision = 2, dailyTimes = listOf(480, 1260),
    )

    @Test
    fun editFormIsPrefilledWithSavedValues() {
        val form = saved.toForm()
        assertEquals("Magnesium", form.name)
        assertEquals(ItemCategory.SUPPLEMENT, form.category)
        assertEquals("Evening\nwith water", form.notes)
        assertEquals(listOf(480, 1260), form.dailyTimes)
        assertFalse(form.remindersEnabled)
        assertFalse(form.supplyTrackingEnabled)
        // Preserved values are ready for when tracking is turned back on.
        assertEquals("14", form.remainingCount)
        assertEquals("3", form.lowStockThreshold)
        assertFalse(form.remainingCountEdited)
        assertFalse(form.lowStockThresholdEdited)
    }

    @Test
    fun remindersDefaultOnBeforeTheFirstSchedule() {
        val neverScheduled = saved.copy(hasEverHadSchedule = false, remindersEnabled = false, dailyTimes = emptyList())
        assertTrue(neverScheduled.toForm().remindersEnabled)
    }

    @Test
    fun missingNotesPrefillAsEmpty() {
        assertEquals("", saved.copy(notes = null).toForm().notes)
    }

    @Test
    fun scheduleSummaryText() {
        assertEquals("No schedule", scheduleSummary(null, is24Hour = true))
        assertEquals("Next dose today at 06:00", scheduleSummary(NextDose(360, 0), is24Hour = true))
        assertEquals("Next dose tomorrow at 10:00 PM", scheduleSummary(NextDose(1320, 1), is24Hour = false))
    }

    @Test
    fun remainingDosesText() {
        assertEquals("0 doses left", remainingDosesText(0))
        assertEquals("1 dose left", remainingDosesText(1))
        assertEquals("30 doses left", remainingDosesText(30))
    }

    @Test
    fun everyValidationErrorHasCopy() {
        ItemFormError.entries.forEach { assertTrue(errorMessage(it).isNotBlank()) }
    }
}
