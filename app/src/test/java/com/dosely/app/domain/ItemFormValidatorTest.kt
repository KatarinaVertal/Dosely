package com.dosely.app.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Save-time validation (DESIGN.md section 3.1; AC 1.1.1, 1.1.2, 1.1.3, and the number rules of AC 4.1.1). */
class ItemFormValidatorTest {

    private val minimal = ItemForm(name = "Vitamin D", category = ItemCategory.SUPPLEMENT)

    private fun valid(form: ItemForm): ValidItem =
        (ItemFormValidator.validate(form) as? ItemValidation.Valid)?.item
            ?: throw AssertionError("Expected valid form: ${ItemFormValidator.validate(form)}")

    private fun errors(form: ItemForm): ItemFormErrors =
        (ItemFormValidator.validate(form) as? ItemValidation.Invalid)?.errors
            ?: throw AssertionError("Expected invalid form")

    @Test
    fun nameAndCategoryAloneAreEnough() {
        val item = valid(minimal)
        assertEquals("Vitamin D", item.name)
        assertEquals(ItemCategory.SUPPLEMENT, item.category)
        assertNull(item.notes)
        assertTrue(item.dailyTimes.isEmpty())
        assertEquals(false, item.supplyTrackingEnabled)
        assertNull(item.remainingCount)
        assertNull(item.lowStockThreshold)
    }

    @Test
    fun blankOrWhitespaceNameIsRejected() {
        listOf("", " ", "   ", "\t", "\n", " \u00A0\u2003").forEach { name ->
            assertEquals("name '$name'", ItemFormError.NAME_BLANK, errors(minimal.copy(name = name)).name)
        }
    }

    @Test
    fun nameIsTrimmedAndUnicodeKept() {
        assertEquals("Ibuprofén 400 – ľadový čaj 💊", valid(minimal.copy(name = "  Ibuprofén 400 – ľadový čaj 💊  ")).name)
    }

    @Test
    fun missingCategoryIsRejected() {
        val result = errors(minimal.copy(category = null))
        assertEquals(ItemFormError.CATEGORY_MISSING, result.category)
        assertNull(result.name)
    }

    @Test
    fun allErrorsAreReportedTogether() {
        val result = errors(ItemForm(name = " ", category = null, supplyTrackingEnabled = true))
        assertEquals(ItemFormError.NAME_BLANK, result.name)
        assertEquals(ItemFormError.CATEGORY_MISSING, result.category)
        assertEquals(ItemFormError.NUMBER_MISSING, result.remainingCount)
        assertEquals(ItemFormError.NUMBER_MISSING, result.lowStockThreshold)
    }

    @Test
    fun multilineNotesAreKeptVerbatimAndBlankNotesClear() {
        val notes = "Take with food.\n\n  Second line – ž\n"
        assertEquals(notes, valid(minimal.copy(notes = notes)).notes)
        assertNull(valid(minimal.copy(notes = "   \n ")).notes)
        assertNull(valid(minimal.copy(notes = "")).notes)
    }

    @Test
    fun duplicateDailyTimeIsFlaggedOnTheRepeatedRow() {
        val result = errors(minimal.copy(dailyTimes = listOf(360, 1320, 360)))
        assertEquals(mapOf(2 to ItemFormError.TIME_DUPLICATE), result.timeRows)
    }

    @Test
    fun outOfRangeTimeIsRejected() {
        assertEquals(mapOf(0 to ItemFormError.TIME_OUT_OF_RANGE), errors(minimal.copy(dailyTimes = listOf(1440))).timeRows)
        assertEquals(mapOf(1 to ItemFormError.TIME_OUT_OF_RANGE), errors(minimal.copy(dailyTimes = listOf(0, -1))).timeRows)
    }

    @Test
    fun dailyTimesAreSortedOnSave() {
        assertEquals(listOf(0, 360, 1320, 1439), valid(minimal.copy(dailyTimes = listOf(1320, 360, 1439, 0))).dailyTimes)
    }

    @Test
    fun countAndThresholdAreIgnoredWhileTrackingIsOff() {
        val item = valid(minimal.copy(supplyTrackingEnabled = false, remainingCount = "-4", lowStockThreshold = "x"))
        assertNull(item.remainingCount)
        assertNull(item.lowStockThreshold)
    }

    @Test
    fun trackingAcceptsZeroAndPositiveWholeNumbers() {
        val item = valid(minimal.copy(supplyTrackingEnabled = true, remainingCount = "0", lowStockThreshold = " 12 "))
        assertEquals(0, item.remainingCount)
        assertEquals(12, item.lowStockThreshold)
    }

    @Test
    fun editedFlagsAreCarriedToTheValidItem() {
        val untouched = valid(minimal.copy(supplyTrackingEnabled = true, remainingCount = "5", lowStockThreshold = "1"))
        assertEquals(false, untouched.remainingCountEdited)
        assertEquals(false, untouched.lowStockThresholdEdited)
        val edited = valid(
            minimal.copy(
                supplyTrackingEnabled = true, remainingCount = "5", lowStockThreshold = "1",
                remainingCountEdited = true, lowStockThresholdEdited = true,
            ),
        )
        assertEquals(true, edited.remainingCountEdited)
        assertEquals(true, edited.lowStockThresholdEdited)
    }

    @Test
    fun wholeNumberParsing() {
        fun parse(text: String) = ItemFormValidator.parseWholeNumber(text)
        assertEquals(WholeNumberParse.Value(0), parse("0"))
        assertEquals(WholeNumberParse.Value(0), parse("000"))
        assertEquals(WholeNumberParse.Value(7), parse("007"))
        assertEquals(WholeNumberParse.Value(30), parse("+30"))
        assertEquals(WholeNumberParse.Value(Int.MAX_VALUE), parse("2147483647"))
        assertEquals(WholeNumberParse.Error(ItemFormError.NUMBER_MISSING), parse(""))
        assertEquals(WholeNumberParse.Error(ItemFormError.NUMBER_MISSING), parse("   "))
        assertEquals(WholeNumberParse.Error(ItemFormError.NUMBER_NEGATIVE), parse("-1"))
        assertEquals(WholeNumberParse.Error(ItemFormError.NUMBER_NOT_WHOLE), parse("1.5"))
        assertEquals(WholeNumberParse.Error(ItemFormError.NUMBER_NOT_WHOLE), parse("1,5"))
        assertEquals(WholeNumberParse.Error(ItemFormError.NUMBER_NOT_WHOLE), parse("1e3"))
        assertEquals(WholeNumberParse.Error(ItemFormError.NUMBER_NOT_WHOLE), parse("ten"))
        assertEquals(WholeNumberParse.Error(ItemFormError.NUMBER_NOT_WHOLE), parse("1 000"))
        assertEquals(WholeNumberParse.Error(ItemFormError.NUMBER_TOO_LARGE), parse("2147483648"))
        assertEquals(WholeNumberParse.Error(ItemFormError.NUMBER_TOO_LARGE), parse("99999999999999999999"))
    }

    @Test
    fun invalidNumbersWhileTrackingAreFieldErrors() {
        val result = errors(minimal.copy(supplyTrackingEnabled = true, remainingCount = "-3", lowStockThreshold = "2.5"))
        assertEquals(ItemFormError.NUMBER_NEGATIVE, result.remainingCount)
        assertEquals(ItemFormError.NUMBER_NOT_WHOLE, result.lowStockThreshold)
        assertTrue(result.hasSupplyErrors)
        assertTrue(!result.hasBasicErrors)
    }
}
