package com.dosely.app.ui

import android.content.Context
import android.text.format.DateFormat
import android.util.Log
import android.view.inputmethod.InputMethodManager
import android.view.KeyEvent as AndroidKeyEvent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.dosely.app.AppContainer
import com.dosely.app.FakeTimeProvider
import com.dosely.app.InMemoryDatabaseRule
import com.dosely.app.data.ItemSaveResult
import com.dosely.app.domain.CategoryFilter
import com.dosely.app.domain.ItemCategory
import com.dosely.app.domain.ItemForm
import com.dosely.app.ui.components.formatMinuteOfDay
import com.dosely.app.ui.items.ItemDetailsTags
import com.dosely.app.ui.items.ItemFormTags
import com.dosely.app.ui.items.MyItemsTags
import com.dosely.app.ui.navigation.FormSection
import com.dosely.app.ui.navigation.TopLevelDestination
import com.dosely.app.ui.theme.DoselyTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

private const val TYPING_LOG_TAG = "DoselySearchTyping"

/**
 * Compose UI tests for item management on a fresh in-memory database: navigation, the Add / Edit form
 * and its validation, search with category filters, row indicators, Item Details and deletion.
 */
@RunWith(AndroidJUnit4::class)
class ItemManagementUiTest {

    // The database rule is ordered outside the Compose rule so the composition and its ViewModels are disposed
    // before the database closes (see InMemoryDatabaseRule).
    @get:Rule(order = 0)
    val databaseRule = InMemoryDatabaseRule()

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var container: AppContainer

    // 07:00 local today, so an 08:00 dose is "today" and deterministic.
    private val zone = ZoneId.systemDefault()
    private val clock = FakeTimeProvider(LocalDate.now(zone).atTime(LocalTime.of(7, 0)).atZone(zone).toInstant(), zone)
    private val is24Hour get() = DateFormat.is24HourFormat(context)

    @Before
    fun setUp() {
        container = AppContainer(databaseRule.db, clock)
    }

    private fun launch(fontScale: Float? = null) {
        composeRule.setContent {
            if (fontScale == null) {
                DoselyTheme { DoselyApp(container = container) }
            } else {
                val density = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
                    DoselyTheme { DoselyApp(container = container) }
                }
            }
        }
    }

    private fun seed(form: ItemForm): Long = runBlocking {
        (container.itemRepository.createItem(form) as ItemSaveResult.Saved).id
    }

    private fun saved(id: Long) = runBlocking { container.itemRepository.observeItem(id).first() }

    private fun allItems() = runBlocking { container.itemRepository.observeItems().first() }

    private fun waitForTag(tag: String) = composeRule.waitUntil(5_000) {
        composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
    }

    private fun waitForText(text: String) = composeRule.waitUntil(5_000) {
        composeRule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    }

    private fun waitForNoTag(tag: String) = composeRule.waitUntil(5_000) {
        composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isEmpty()
    }

    // A successful save commits asynchronously and then pops the form. Waiting for the saved name alone is not
    // enough, because the form's own Name field already shows it.
    private fun waitForFormClosed() = waitForNoTag(ItemFormTags.SCREEN)

    private fun openMyItems() {
        composeRule.onNodeWithTag(TopLevelDestination.MY_ITEMS.tabTestTag).performClick()
        composeRule.onNodeWithTag(TopLevelDestination.MY_ITEMS.screenTestTag).assertIsDisplayed()
    }

    private fun rowTag(id: Long) = MyItemsTags.row(id)

    private fun hasStateDescription(value: String) = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, value)

    // After text input the IME animates in and imePadding shrinks the form viewport, which can push a button that
    // performScrollTo just revealed back out of view before the click lands. Close the keyboard first.
    private fun scrollToAndClick(tag: String) {
        Espresso.closeSoftKeyboard()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(tag).performScrollTo().performClick()
    }

    private fun save() = scrollToAndClick(ItemFormTags.SAVE)

    @Test
    fun emptyCabinetAddFirstItemOpensFormWithAddModeSections() {
        launch()
        openMyItems()
        waitForText("Your cabinet is empty")
        composeRule.onNodeWithText("Your cabinet is empty").assertIsDisplayed()
        waitForText("Add your first item")
        composeRule.onNodeWithText("Add your first item").performClick()

        composeRule.onNodeWithText("Add Item").assertIsDisplayed()
        composeRule.onNodeWithTag(ItemFormTags.section(FormSection.BASIC)).assert(hasStateDescription("Expanded"))
        composeRule.onNodeWithTag(ItemFormTags.section(FormSection.SCHEDULE)).assert(hasStateDescription("Collapsed"))
        composeRule.onNodeWithTag(ItemFormTags.section(FormSection.SUPPLY)).assert(hasStateDescription("Collapsed"))
        composeRule.onNodeWithTag(ItemFormTags.NAME).assertIsDisplayed()
        composeRule.onAllNodesWithTag(ItemFormTags.ADD_TIME).assertCountEquals(0)
        composeRule.onAllNodesWithTag(ItemFormTags.TRACKING).assertCountEquals(0)
        composeRule.onNodeWithTag(ItemFormTags.SAVE).performScrollTo().assertTextContains("Save item")

        // Cancel closes the form without saving and hides the bottom bar only while the form is open.
        composeRule.onAllNodesWithTag(TopLevelDestination.TODAY.tabTestTag).assertCountEquals(0)
        composeRule.onNodeWithTag(ItemFormTags.CANCEL).performScrollTo().performClick()
        composeRule.onNodeWithText("Your cabinet is empty").assertIsDisplayed()
        composeRule.onNodeWithTag(TopLevelDestination.MY_ITEMS.tabTestTag).assertIsSelected()
        assertEquals(0, allItems().size)
    }

    // AC 1.1.1
    @Test
    fun addItemWithNameAndCategoryAppearsInMyItems() {
        launch()
        openMyItems()
        waitForText("Add your first item")
        composeRule.onNodeWithText("Add your first item").performClick()
        composeRule.onNodeWithTag(ItemFormTags.NAME).performTextInput("Ibuprofen 400")
        composeRule.onNodeWithTag(ItemFormTags.category(ItemCategory.MEDICATION)).performClick()
        save()

        waitForFormClosed()
        waitForText("Ibuprofen 400")
        val id = allItems().single().id
        composeRule.onNodeWithTag(rowTag(id))
            .assertIsDisplayed()
            .assert(hasText("Medication"))
            .assert(hasText("No schedule"))
            .assert(hasContentDescription("Dose reminders on").not())
            .assert(hasContentDescription("Dose reminders off").not())
            .assert(hasContentDescription("Has notes").not())
        composeRule.onAllNodesWithText("doses left", substring = true).assertCountEquals(0)
        composeRule.onNodeWithTag(TopLevelDestination.MY_ITEMS.tabTestTag).assertIsSelected()
        composeRule.onNodeWithTag(MyItemsTags.ADD_ITEM).assertIsDisplayed()
    }

    // AC 1.1.3 (Add) and draft retention on failure
    @Test
    fun addFormRejectsMissingOrWhitespaceNameAndKeepsTheDraft() {
        launch()
        openMyItems()
        waitForText("Add your first item")
        composeRule.onNodeWithText("Add your first item").performClick()
        save()
        waitForText("Enter a name")
        waitForText("Choose a category")
        composeRule.onNodeWithText("Enter a name").assertIsDisplayed()
        composeRule.onNodeWithText("Choose a category").assertIsDisplayed()

        composeRule.onNodeWithTag(ItemFormTags.NAME).performTextInput("   ")
        composeRule.onNodeWithTag(ItemFormTags.category(ItemCategory.SUPPLEMENT)).performClick()
        composeRule.onNodeWithTag(ItemFormTags.NOTES).performTextInput("Keep me")
        save()
        // Typing cleared the error, so it reappears only when the save result arrives.
        waitForText("Enter a name")
        composeRule.onNodeWithText("Enter a name").assertIsDisplayed()
        composeRule.onAllNodesWithText("Choose a category").assertCountEquals(0)
        composeRule.onNodeWithTag(ItemFormTags.category(ItemCategory.SUPPLEMENT)).assertIsSelected()
        composeRule.onNodeWithTag(ItemFormTags.NOTES).assertTextContains("Keep me")
        composeRule.onNodeWithText("Add Item").assertIsDisplayed()
        assertEquals(0, allItems().size)
    }

    // AC 4.1.1 field errors at save; opening or closing a section keeps the draft.
    @Test
    fun supplyFieldsRejectNegativeAndFractionalValuesAndSectionsKeepDrafts() {
        launch()
        openMyItems()
        waitForText("Add your first item")
        composeRule.onNodeWithText("Add your first item").performClick()
        composeRule.onNodeWithTag(ItemFormTags.NAME).performTextInput("Omega 3")
        composeRule.onNodeWithTag(ItemFormTags.category(ItemCategory.SUPPLEMENT)).performClick()
        scrollToAndClick(ItemFormTags.section(FormSection.SUPPLY))
        scrollToAndClick(ItemFormTags.TRACKING)
        composeRule.onNodeWithTag(ItemFormTags.REMAINING).performScrollTo().performTextInput("-2")
        composeRule.onNodeWithTag(ItemFormTags.THRESHOLD).performScrollTo().performTextInput("1.5")

        // Collapse and reopen the sections: values survive.
        scrollToAndClick(ItemFormTags.section(FormSection.BASIC))
        scrollToAndClick(ItemFormTags.section(FormSection.SUPPLY))
        composeRule.onAllNodesWithTag(ItemFormTags.REMAINING).assertCountEquals(0)
        save()
        // Save expands the section that holds errors, once the result has arrived.
        waitForTag(ItemFormTags.REMAINING)
        waitForText("Enter 0 or more")
        waitForText("Enter a whole number")
        composeRule.onNodeWithTag(ItemFormTags.REMAINING).performScrollTo().assertTextContains("-2")
        composeRule.onNodeWithText("Enter 0 or more").assertExists()
        composeRule.onNodeWithText("Enter a whole number").assertExists()
        scrollToAndClick(ItemFormTags.section(FormSection.BASIC))
        composeRule.onNodeWithTag(ItemFormTags.NAME).assertTextContains("Omega 3")
        assertEquals(0, allItems().size)

        composeRule.onNodeWithTag(ItemFormTags.REMAINING).performScrollTo().performTextReplacement("0")
        composeRule.onNodeWithTag(ItemFormTags.THRESHOLD).performScrollTo().performTextReplacement("2")
        save()
        waitForFormClosed()
        waitForText("Omega 3")
        val item = allItems().single()
        assertEquals(0, item.remainingCount)
        assertEquals(2, item.lowStockThreshold)
        composeRule.onNodeWithTag(rowTag(item.id)).assert(hasText("0 doses left"))
    }

    // Daily times through the picker; reminders default on with the first schedule (AC 2.3.4 default).
    @Test
    fun addTimesWithThePickerAndSave() {
        launch()
        openMyItems()
        waitForText("Add your first item")
        composeRule.onNodeWithText("Add your first item").performClick()
        composeRule.onNodeWithTag(ItemFormTags.NAME).performTextInput("Metformin")
        composeRule.onNodeWithTag(ItemFormTags.category(ItemCategory.MEDICATION)).performClick()
        scrollToAndClick(ItemFormTags.section(FormSection.SCHEDULE))
        composeRule.onAllNodesWithTag(ItemFormTags.REMINDERS).assertCountEquals(0)

        // Wait for each picker dialog window to open and close before the next tap.
        repeat(2) { index ->
            scrollToAndClick(ItemFormTags.ADD_TIME)
            waitForTag(ItemFormTags.TIME_DIALOG)
            composeRule.onNodeWithTag(ItemFormTags.TIME_DIALOG).assertIsDisplayed()
            composeRule.onNodeWithTag(ItemFormTags.TIME_CONFIRM).performClick()
            waitForNoTag(ItemFormTags.TIME_DIALOG)
            waitForTag(ItemFormTags.timeRow(index))
        }

        composeRule.onNodeWithTag(ItemFormTags.timeRow(0)).assert(hasAnyDescendant(hasText(formatMinuteOfDay(480, is24Hour))))
        composeRule.onNodeWithTag(ItemFormTags.timeRow(1)).assert(hasAnyDescendant(hasText(formatMinuteOfDay(540, is24Hour))))
        composeRule.onNodeWithTag(ItemFormTags.REMINDERS).performScrollTo().assertIsDisplayed()
        save()

        waitForFormClosed()
        waitForText("Metformin")
        val item = allItems().single()
        assertEquals(listOf(480, 540), item.dailyTimes)
        assertEquals(true, item.remindersEnabled)
        composeRule.onNodeWithTag(rowTag(item.id))
            .assert(hasText("Next dose today at ${formatMinuteOfDay(480, is24Hour)}"))
            .assert(hasContentDescription("Dose reminders on"))
    }

    // AC 1.2.1, 1.2.3, 1.2.4
    @Test
    fun searchWorksWithCategoryFilters() {
        val ibuprofen = seed(ItemForm(name = "Ibuprofen", category = ItemCategory.MEDICATION, dailyTimes = listOf(480), remindersEnabled = false))
        val vitaminD = seed(ItemForm(name = "Vitamin D3", category = ItemCategory.SUPPLEMENT))
        val vitaminC = seed(ItemForm(name = "vitamin C", category = ItemCategory.SUPPLEMENT, dailyTimes = listOf(600)))
        val bandages = seed(ItemForm(name = "Bandages", category = ItemCategory.OTHER))
        launch()
        openMyItems()
        waitForTag(rowTag(ibuprofen))

        // All shows every item, including unscheduled and reminders-off items.
        composeRule.onNodeWithTag(MyItemsTags.filter(CategoryFilter.ALL)).assertIsSelected()
        listOf(ibuprofen, vitaminD, vitaminC, bandages).forEach { composeRule.onNodeWithTag(rowTag(it)).assertExists() }

        composeRule.onNodeWithTag(MyItemsTags.filter(CategoryFilter.SUPPLEMENT)).performClick()
        composeRule.onNodeWithTag(MyItemsTags.filter(CategoryFilter.SUPPLEMENT)).assertIsSelected()
        composeRule.onNodeWithTag(MyItemsTags.filter(CategoryFilter.ALL)).assertIsNotSelected()
        composeRule.onNodeWithTag(rowTag(vitaminD)).assertExists()
        composeRule.onNodeWithTag(rowTag(vitaminC)).assertExists()
        composeRule.onAllNodesWithTag(rowTag(ibuprofen)).assertCountEquals(0)
        composeRule.onAllNodesWithTag(rowTag(bandages)).assertCountEquals(0)

        composeRule.onNodeWithTag(MyItemsTags.filter(CategoryFilter.MEDICATION)).performClick()
        composeRule.onNodeWithTag(rowTag(ibuprofen)).assertExists()
        composeRule.onAllNodesWithTag(rowTag(vitaminD)).assertCountEquals(0)
        composeRule.onNodeWithTag(MyItemsTags.filter(CategoryFilter.OTHER)).performClick()
        composeRule.onNodeWithTag(rowTag(bandages)).assertExists()
        composeRule.onAllNodesWithTag(rowTag(ibuprofen)).assertCountEquals(0)

        // Mixed-case partial query, updating as the user types, within the selected category.
        composeRule.onNodeWithTag(MyItemsTags.filter(CategoryFilter.SUPPLEMENT)).performClick()
        composeRule.onNodeWithTag(MyItemsTags.SEARCH).performTextInput("VITAMIN ")
        composeRule.onNodeWithTag(rowTag(vitaminD)).assertExists()
        composeRule.onNodeWithTag(rowTag(vitaminC)).assertExists()
        composeRule.onNodeWithTag(MyItemsTags.SEARCH).performTextInput("d")
        composeRule.onNodeWithTag(rowTag(vitaminD)).assertExists()
        composeRule.onAllNodesWithTag(rowTag(vitaminC)).assertCountEquals(0)

        // Clearing the search keeps the category.
        composeRule.onNodeWithTag(MyItemsTags.CLEAR_SEARCH).performClick()
        composeRule.onNodeWithTag(MyItemsTags.filter(CategoryFilter.SUPPLEMENT)).assertIsSelected()
        composeRule.onNodeWithTag(rowTag(vitaminD)).assertExists()
        composeRule.onNodeWithTag(rowTag(vitaminC)).assertExists()
        composeRule.onAllNodesWithTag(rowTag(ibuprofen)).assertCountEquals(0)

        // Search for a name that is absent from the category.
        composeRule.onNodeWithTag(MyItemsTags.SEARCH).performTextInput("ibu")
        composeRule.onNodeWithTag(MyItemsTags.NO_MATCHES).assertIsDisplayed().assertTextContains("No matching items")
        composeRule.onNodeWithTag(MyItemsTags.filter(CategoryFilter.ALL)).performClick()
        composeRule.onNodeWithTag(rowTag(ibuprofen)).assertExists()
        composeRule.onAllNodesWithTag(MyItemsTags.NO_MATCHES).assertCountEquals(0)
    }

    // AC 1.2.5
    @Test
    fun rowsShowScheduleReminderNotesAndSupplyIndicators() {
        val full = seed(
            ItemForm(
                name = "Levothyroxine", category = ItemCategory.MEDICATION, notes = "Empty stomach",
                dailyTimes = listOf(1200, 480), remindersEnabled = true,
                supplyTrackingEnabled = true, remainingCount = "12", lowStockThreshold = "3",
            ),
        )
        val remindersOff = seed(ItemForm(name = "Magnesium", category = ItemCategory.SUPPLEMENT, dailyTimes = listOf(360), remindersEnabled = false))
        val plain = seed(ItemForm(name = "Thermometer", category = ItemCategory.OTHER))
        val trackedUnscheduled = seed(
            ItemForm(name = "Plasters", category = ItemCategory.OTHER, supplyTrackingEnabled = true, remainingCount = "1", lowStockThreshold = "0"),
        )
        launch()
        openMyItems()
        waitForTag(rowTag(full))

        composeRule.onNodeWithTag(rowTag(full))
            .assert(hasText("Levothyroxine"))
            .assert(hasText("Medication"))
            .assert(hasText("Next dose today at ${formatMinuteOfDay(480, is24Hour)}"))
            .assert(hasContentDescription("Has notes"))
            .assert(hasContentDescription("Dose reminders on"))
            .assert(hasText("12 doses left"))

        // 06:00 has already passed at 07:00, so the next dose is tomorrow.
        composeRule.onNodeWithTag(rowTag(remindersOff))
            .assert(hasText("Next dose tomorrow at ${formatMinuteOfDay(360, is24Hour)}"))
            .assert(hasContentDescription("Dose reminders off"))
            .assert(hasContentDescription("Dose reminders on").not())
            .assert(hasContentDescription("Has notes").not())
            .assert(hasText("doses left", substring = true).not())

        composeRule.onNodeWithTag(rowTag(plain))
            .assert(hasText("No schedule"))
            .assert(hasContentDescription("Dose reminders on").not())
            .assert(hasContentDescription("Dose reminders off").not())
            .assert(hasText("doses left", substring = true).not())

        composeRule.onNodeWithTag(rowTag(trackedUnscheduled))
            .assert(hasText("No schedule"))
            .assert(hasText("1 dose left"))
            .assert(hasContentDescription("Dose reminders off").not())

        composeRule.onNodeWithTag(rowTag(full)).performClick()
        composeRule.onNodeWithTag(ItemDetailsTags.SCREEN).assertIsDisplayed()
    }

    // AC 1.2.2
    @Test
    fun detailsShowAllSavedValues() {
        val id = seed(
            ItemForm(
                name = "Levothyroxine", category = ItemCategory.MEDICATION, notes = "Empty stomach\n30 min before breakfast",
                dailyTimes = listOf(1200, 480), remindersEnabled = true,
                supplyTrackingEnabled = true, remainingCount = "12", lowStockThreshold = "3",
            ),
        )
        launch()
        openMyItems()
        waitForTag(rowTag(id))
        composeRule.onNodeWithTag(rowTag(id)).performClick()
        waitForTag(ItemDetailsTags.EDIT_SCHEDULE)

        composeRule.onNodeWithText("Levothyroxine").assertIsDisplayed()
        composeRule.onNodeWithText("Medication").assertIsDisplayed()
        composeRule.onNodeWithText("Empty stomach\n30 min before breakfast").assertIsDisplayed()
        composeRule.onNodeWithText("${formatMinuteOfDay(480, is24Hour)}, ${formatMinuteOfDay(1200, is24Hour)}").assertIsDisplayed()
        composeRule.onNodeWithText("Dose reminders").assertIsDisplayed()
        composeRule.onNodeWithText("On").assertIsDisplayed()
        composeRule.onNodeWithText("Remaining doses").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("12").assertIsDisplayed()
        composeRule.onNodeWithText("Low stock threshold").assertIsDisplayed()
        composeRule.onNodeWithText("3").assertIsDisplayed()
        composeRule.onNodeWithTag(ItemDetailsTags.EDIT_SCHEDULE).performScrollTo().assertTextContains("Edit schedule")
        composeRule.onAllNodesWithTag(TopLevelDestination.MY_ITEMS.tabTestTag).assertCountEquals(0)

        // Back returns to the list the item was opened from.
        composeRule.onNodeWithContentDescription("Back").performClick()
        composeRule.onNodeWithTag(TopLevelDestination.MY_ITEMS.screenTestTag).assertIsDisplayed()
    }

    @Test
    fun detailsOfAnUnscheduledUntrackedItem() {
        val id = seed(ItemForm(name = "Thermometer", category = ItemCategory.OTHER))
        launch()
        openMyItems()
        waitForTag(rowTag(id))
        composeRule.onNodeWithTag(rowTag(id)).performClick()
        waitForTag(ItemDetailsTags.EDIT_SCHEDULE)
        composeRule.onNodeWithText("No notes").assertIsDisplayed()
        composeRule.onNodeWithText("No schedule").assertIsDisplayed()
        composeRule.onAllNodesWithText("Dose reminders").assertCountEquals(0)
        composeRule.onNodeWithText("Supply tracking is off").assertIsDisplayed()
        composeRule.onNodeWithTag(ItemDetailsTags.EDIT_SCHEDULE).performScrollTo().assertTextContains("Add schedule")
    }

    // AC 1.3.1 and AC 1.1.3 (Edit)
    @Test
    fun editFormIsPrefilledAndSavesChanges() {
        val id = seed(ItemForm(name = "Vit D", category = ItemCategory.SUPPLEMENT, notes = "With breakfast"))
        launch()
        openMyItems()
        waitForTag(rowTag(id))
        composeRule.onNodeWithTag(rowTag(id)).performClick()
        waitForTag(ItemDetailsTags.EDIT_ITEM)
        composeRule.onNodeWithTag(ItemDetailsTags.EDIT_ITEM).performScrollTo().performClick()
        waitForTag(ItemFormTags.NAME)

        composeRule.onNodeWithText("Edit Item").assertIsDisplayed()
        composeRule.onNodeWithTag(ItemFormTags.NAME).assertTextContains("Vit D")
        composeRule.onNodeWithTag(ItemFormTags.category(ItemCategory.SUPPLEMENT)).assertIsSelected()
        composeRule.onNodeWithTag(ItemFormTags.NOTES).assertTextContains("With breakfast")
        composeRule.onNodeWithTag(ItemFormTags.SAVE).performScrollTo().assertTextContains("Save changes")

        // Whitespace-only name is rejected in Edit too.
        composeRule.onNodeWithTag(ItemFormTags.NAME).performTextReplacement("   ")
        save()
        waitForText("Enter a name")
        composeRule.onNodeWithText("Enter a name").assertIsDisplayed()
        assertEquals("Vit D", saved(id)!!.name)

        composeRule.onNodeWithTag(ItemFormTags.NAME).performTextReplacement("Vitamin D3")
        composeRule.onNodeWithTag(ItemFormTags.NOTES).performTextClearance()
        save()

        // Back on Item Details with the saved values.
        waitForFormClosed()
        waitForText("Vitamin D3")
        composeRule.onNodeWithTag(ItemDetailsTags.SCREEN).assertIsDisplayed()
        composeRule.onNodeWithText("No notes").assertIsDisplayed()
        assertEquals("Vitamin D3", saved(id)!!.name)
        assertNull(saved(id)!!.notes)
    }

    @Test
    fun scheduleAndSupplyEntryPointsOpenTheirSection() {
        val id = seed(ItemForm(name = "Zinc", category = ItemCategory.SUPPLEMENT))
        launch()
        openMyItems()
        waitForTag(rowTag(id))
        composeRule.onNodeWithTag(rowTag(id)).performClick()
        waitForTag(ItemDetailsTags.EDIT_SCHEDULE)

        composeRule.onNodeWithTag(ItemDetailsTags.EDIT_SCHEDULE).performScrollTo().performClick()
        waitForTag(ItemFormTags.section(FormSection.SCHEDULE))
        composeRule.onNodeWithTag(ItemFormTags.section(FormSection.SCHEDULE)).assert(hasStateDescription("Expanded"))
        composeRule.onNodeWithTag(ItemFormTags.ADD_TIME).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(ItemFormTags.section(FormSection.SUPPLY)).assert(hasStateDescription("Collapsed"))
        composeRule.onNodeWithTag(ItemFormTags.CANCEL).performScrollTo().performClick()

        waitForTag(ItemDetailsTags.EDIT_SUPPLY)
        composeRule.onNodeWithTag(ItemDetailsTags.EDIT_SUPPLY).performScrollTo().performClick()
        waitForTag(ItemFormTags.section(FormSection.SUPPLY))
        composeRule.onNodeWithTag(ItemFormTags.section(FormSection.SUPPLY)).assert(hasStateDescription("Expanded"))
        composeRule.onNodeWithTag(ItemFormTags.TRACKING).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(ItemFormTags.section(FormSection.SCHEDULE)).assert(hasStateDescription("Collapsed"))
        composeRule.onNodeWithTag(ItemFormTags.CANCEL).performScrollTo().performClick()
        composeRule.onNodeWithTag(ItemDetailsTags.SCREEN).assertIsDisplayed()
    }

    // DESIGN.md 3.1: the entry point opens the form "with the relevant section in focus". With a large font the
    // expanded Basic information section fills the viewport, so the target section must be scrolled into view
    // without any scrolling by the test.
    @Test
    fun scheduleAndSupplyEntryPointsBringTheirSectionIntoViewWithLargeFont() {
        val id = seed(
            ItemForm(
                name = "Magnesium",
                category = ItemCategory.SUPPLEMENT,
                notes = "Line one\nLine two\nLine three\nLine four\nLine five\nLine six",
            ),
        )
        launch(fontScale = 2f)
        openMyItems()
        waitForTag(rowTag(id))
        composeRule.onNodeWithTag(rowTag(id)).performScrollTo().performClick()
        waitForTag(ItemDetailsTags.EDIT_SCHEDULE)

        composeRule.onNodeWithTag(ItemDetailsTags.EDIT_SCHEDULE).performScrollTo().performClick()
        waitForTag(ItemFormTags.ADD_TIME)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(ItemFormTags.section(FormSection.SCHEDULE)).assertIsDisplayed()
        composeRule.onNodeWithTag(ItemFormTags.ADD_TIME).assertIsDisplayed()
        composeRule.onNodeWithTag(ItemFormTags.CANCEL).performScrollTo().performClick()

        waitForTag(ItemDetailsTags.EDIT_SUPPLY)
        composeRule.onNodeWithTag(ItemDetailsTags.EDIT_SUPPLY).performScrollTo().performClick()
        waitForTag(ItemFormTags.TRACKING)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(ItemFormTags.section(FormSection.SUPPLY)).assertIsDisplayed()
        composeRule.onNodeWithTag(ItemFormTags.TRACKING).assertIsDisplayed()
        // Basic information stays available above the focused section.
        composeRule.onNodeWithTag(ItemFormTags.section(FormSection.BASIC)).assert(hasStateDescription("Expanded"))
        composeRule.onNodeWithTag(ItemFormTags.CANCEL).performScrollTo().performClick()
        composeRule.onNodeWithTag(ItemDetailsTags.SCREEN).assertIsDisplayed()
    }

    // AC 1.1.4
    @Test
    fun duplicateNamesAreManagedIndependently() {
        val first = seed(ItemForm(name = "Aspirin", category = ItemCategory.MEDICATION))
        launch()
        openMyItems()
        waitForTag(rowTag(first))
        composeRule.onNodeWithTag(MyItemsTags.ADD_ITEM).performClick()
        composeRule.onNodeWithTag(ItemFormTags.NAME).performTextInput("Aspirin")
        composeRule.onNodeWithTag(ItemFormTags.category(ItemCategory.MEDICATION)).performClick()
        composeRule.onNodeWithTag(ItemFormTags.NOTES).performTextInput("Spare box")
        save()
        // A same-named item asks for confirmation first (AC 1.1.4); Add anyway keeps the items independent.
        waitForTag(ItemFormTags.DUPLICATE_DIALOG)
        composeRule.onNodeWithTag(ItemFormTags.DUPLICATE_ADD_ANYWAY).performClick()

        composeRule.waitUntil(5_000) { allItems().size == 2 }
        val second = allItems().single { it.id != first }.id
        waitForTag(rowTag(second))
        composeRule.onAllNodesWithText("Aspirin").assertCountEquals(2)

        composeRule.onNodeWithTag(rowTag(second)).performClick()
        waitForTag(ItemDetailsTags.EDIT_ITEM)
        composeRule.onNodeWithTag(ItemDetailsTags.EDIT_ITEM).performScrollTo().performClick()
        waitForTag(ItemFormTags.NAME)
        composeRule.onNodeWithTag(ItemFormTags.category(ItemCategory.OTHER)).performClick()
        save()
        composeRule.waitUntil(5_000) { saved(second)!!.category == ItemCategory.OTHER }
        assertEquals(ItemCategory.MEDICATION, saved(first)!!.category)
        assertNull(saved(first)!!.notes)
        assertEquals("Spare box", saved(second)!!.notes)
    }

    private fun startAddingDuplicateOfAspirin(typedName: String): Long {
        val existing = seed(ItemForm(name = "Aspirin", category = ItemCategory.MEDICATION, notes = "Original"))
        launch()
        openMyItems()
        waitForTag(rowTag(existing))
        composeRule.onNodeWithTag(MyItemsTags.ADD_ITEM).performClick()
        composeRule.onNodeWithTag(ItemFormTags.NAME).performTextInput(typedName)
        composeRule.onNodeWithTag(ItemFormTags.category(ItemCategory.SUPPLEMENT)).performClick()
        composeRule.onNodeWithTag(ItemFormTags.NOTES).performTextInput("Second box")
        save()
        return existing
    }

    // AC 1.1.4: a duplicate name (ignoring case and surrounding whitespace) asks first; Cancel keeps the filled form.
    @Test
    fun duplicateNameDialogCancelKeepsTheFilledForm() {
        val existing = startAddingDuplicateOfAspirin("  aSPIRIN  ")

        waitForTag(ItemFormTags.DUPLICATE_DIALOG)
        composeRule.onNodeWithText("You already have an item named ‘aSPIRIN’. Add another one?").assertIsDisplayed()
        composeRule.onNodeWithTag(ItemFormTags.DUPLICATE_ADD_ANYWAY).assertTextContains("Add anyway")
        composeRule.onNodeWithTag(ItemFormTags.DUPLICATE_CANCEL).assertTextContains("Cancel").performClick()

        waitForNoTag(ItemFormTags.DUPLICATE_DIALOG)
        composeRule.onNodeWithTag(ItemFormTags.SCREEN).assertIsDisplayed()
        composeRule.onNodeWithText("Add Item").assertIsDisplayed()
        composeRule.onNodeWithTag(ItemFormTags.NAME).assert(hasText("  aSPIRIN  "))
        composeRule.onNodeWithTag(ItemFormTags.category(ItemCategory.SUPPLEMENT)).assertIsSelected()
        composeRule.onNodeWithTag(ItemFormTags.NOTES).assert(hasText("Second box"))
        // Nothing was saved and the existing item is untouched.
        assertEquals(listOf(existing), allItems().map { it.id })
        assertEquals("Original", saved(existing)!!.notes)

        // Saving again asks again; the dialog is not a one-time warning.
        save()
        waitForTag(ItemFormTags.DUPLICATE_DIALOG)
        assertEquals(1, allItems().size)
    }

    // AC 1.1.4: Add anyway saves a new, separate item.
    @Test
    fun duplicateNameDialogAddAnywaySavesASeparateItem() {
        val existing = startAddingDuplicateOfAspirin(" aspirin ")

        waitForTag(ItemFormTags.DUPLICATE_DIALOG)
        composeRule.onNodeWithText("You already have an item named ‘aspirin’. Add another one?").assertIsDisplayed()
        composeRule.onNodeWithTag(ItemFormTags.DUPLICATE_ADD_ANYWAY).performClick()

        waitForFormClosed()
        composeRule.waitUntil(5_000) { allItems().size == 2 }
        val added = allItems().single { it.id != existing }
        assertEquals("aspirin", added.name)
        assertEquals(ItemCategory.SUPPLEMENT, added.category)
        assertEquals("Second box", added.notes)
        val original = saved(existing)!!
        assertEquals("Aspirin", original.name)
        assertEquals(ItemCategory.MEDICATION, original.category)
        assertEquals("Original", original.notes)
        waitForTag(rowTag(added.id))
        composeRule.onNodeWithTag(rowTag(existing)).assertIsDisplayed()
        composeRule.onNodeWithTag(TopLevelDestination.MY_ITEMS.screenTestTag).assertIsDisplayed()
    }

    // AC 1.1.4: a name without a match (a different name that merely contains an existing one) saves immediately.
    @Test
    fun uniqueNameSavesImmediatelyWithoutTheDialog() {
        val existing = seed(ItemForm(name = "Aspirin", category = ItemCategory.MEDICATION))
        launch()
        openMyItems()
        waitForTag(rowTag(existing))
        composeRule.onNodeWithTag(MyItemsTags.ADD_ITEM).performClick()
        composeRule.onNodeWithTag(ItemFormTags.NAME).performTextInput("Aspirin Plus")
        composeRule.onNodeWithTag(ItemFormTags.category(ItemCategory.MEDICATION)).performClick()
        save()

        waitForFormClosed()
        composeRule.onAllNodesWithTag(ItemFormTags.DUPLICATE_DIALOG).assertCountEquals(0)
        composeRule.waitUntil(5_000) { allItems().size == 2 }
        val added = allItems().single { it.id != existing }
        assertEquals("Aspirin Plus", added.name)
        waitForTag(rowTag(added.id))
    }

    // Editing an item to a name another item already has never shows the dialog (Add Item only).
    @Test
    fun editingToAnExistingNameSavesWithoutTheDialog() {
        seed(ItemForm(name = "Aspirin", category = ItemCategory.MEDICATION))
        val other = seed(ItemForm(name = "Ibuprofen", category = ItemCategory.MEDICATION))
        launch()
        openMyItems()
        waitForTag(rowTag(other))
        composeRule.onNodeWithTag(rowTag(other)).performClick()
        waitForTag(ItemDetailsTags.EDIT_ITEM)
        composeRule.onNodeWithTag(ItemDetailsTags.EDIT_ITEM).performScrollTo().performClick()
        waitForTag(ItemFormTags.NAME)
        composeRule.onNodeWithTag(ItemFormTags.NAME).performTextReplacement("ASPIRIN")
        save()

        waitForFormClosed()
        composeRule.onAllNodesWithTag(ItemFormTags.DUPLICATE_DIALOG).assertCountEquals(0)
        composeRule.waitUntil(5_000) { saved(other)!!.name == "ASPIRIN" }
        assertEquals(2, allItems().size)
    }

    // AC 1.4.1
    @Test
    fun deleteAsksForConfirmation() {
        val id = seed(ItemForm(name = "Old syrup", category = ItemCategory.MEDICATION, dailyTimes = listOf(480)))
        val other = seed(ItemForm(name = "Bandages", category = ItemCategory.OTHER))
        launch()
        openMyItems()
        waitForTag(rowTag(id))
        composeRule.onNodeWithTag(rowTag(id)).performClick()
        waitForTag(ItemDetailsTags.DELETE)

        composeRule.onNodeWithTag(ItemDetailsTags.DELETE).performScrollTo().performClick()
        waitForTag(ItemDetailsTags.DELETE_DIALOG)
        composeRule.onNodeWithTag(ItemDetailsTags.DELETE_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(ItemDetailsTags.CANCEL_DELETE).performClick()
        waitForNoTag(ItemDetailsTags.DELETE_DIALOG)
        composeRule.onNodeWithTag(ItemDetailsTags.SCREEN).assertIsDisplayed()
        assertEquals("Old syrup", saved(id)!!.name)

        composeRule.onNodeWithTag(ItemDetailsTags.DELETE).performScrollTo().performClick()
        waitForTag(ItemDetailsTags.CONFIRM_DELETE)
        composeRule.onNodeWithTag(ItemDetailsTags.CONFIRM_DELETE).performClick()

        // Returns to My Items, where the item is gone and the other item stays.
        waitForNoTag(ItemDetailsTags.SCREEN)
        composeRule.onNodeWithTag(TopLevelDestination.MY_ITEMS.screenTestTag).assertIsDisplayed()
        waitForNoTag(rowTag(id))
        composeRule.onNodeWithTag(rowTag(other)).assertIsDisplayed()
        assertNull(saved(id))
        assertEquals(listOf(other), allItems().map { it.id })
    }

    @Test
    fun deletingTheLastItemShowsTheEmptyCabinet() {
        val id = seed(ItemForm(name = "Only item", category = ItemCategory.OTHER))
        launch()
        openMyItems()
        waitForTag(rowTag(id))
        composeRule.onNodeWithTag(rowTag(id)).performClick()
        waitForTag(ItemDetailsTags.DELETE)
        composeRule.onNodeWithTag(ItemDetailsTags.DELETE).performScrollTo().performClick()
        waitForTag(ItemDetailsTags.CONFIRM_DELETE)
        composeRule.onNodeWithTag(ItemDetailsTags.CONFIRM_DELETE).performClick()
        waitForText("Your cabinet is empty")
        composeRule.onNodeWithText("Add your first item").assertIsDisplayed()
        composeRule.onNodeWithTag(TopLevelDestination.MY_ITEMS.tabTestTag).assertIsSelected()
    }

    // --- Fast typing in search -----------------------------------------------------------------------------------

    private val fastInput = "abcdefghijklmnopqrstuvwxyz0123456789"

    private fun searchText(): String =
        composeRule.onNodeWithTag(MyItemsTags.SEARCH).fetchSemanticsNode().config[SemanticsProperties.EditableText].text

    private val isItemRow = SemanticsMatcher("is an item row") {
        it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("my_items_row_") == true
    }

    private fun displayedRowTags(): Set<String> =
        composeRule.onAllNodes(isItemRow).fetchSemanticsNodes().map { it.config[SemanticsProperties.TestTag] }.toSet()

    /** Waits for the text to settle, then requires it to equal [expected] exactly. */
    private fun assertSearchTextIs(expected: String) {
        runCatching { composeRule.waitUntil(5_000) { searchText() == expected } }
        assertEquals(expected, searchText())
    }

    /** Rows are derived asynchronously from the text; wait for them, then require exactly [ids]. */
    private fun assertRowsAre(vararg ids: Long) {
        val expected = ids.map { rowTag(it) }.toSet()
        runCatching { composeRule.waitUntil(5_000) { displayedRowTags() == expected } }
        assertEquals(expected, displayedRowTags())
    }

    private fun seedFastTypingItems(): List<Long> = listOf(
        seed(ItemForm(name = "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789", category = ItemCategory.SUPPLEMENT)),
        seed(ItemForm(name = "Box abcdefghijklmnopqrstuvwxyz0123456789 refill", category = ItemCategory.OTHER)),
        seed(ItemForm(name = "abcdefghij", category = ItemCategory.SUPPLEMENT)),
        seed(ItemForm(name = "abcdefghijklmnopqrstuvwxyz012345678", category = ItemCategory.MEDICATION)),
        seed(ItemForm(name = "Ibuprofen", category = ItemCategory.MEDICATION)),
    )

    /**
     * True once the search field has Compose focus, this test's resumed window has input focus, and the input
     * method serves an open connection to the focused view of that window. Checking the window as well keeps a
     * connection left over from the previous test's activity from counting as ready.
     */
    private fun searchFieldReadyForKeyEvents(): Boolean {
        val focused = composeRule.onNodeWithTag(MyItemsTags.SEARCH).fetchSemanticsNode()
            .config.getOrNull(SemanticsProperties.Focused) == true
        if (!focused) return false
        var connected = false
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val activity = ActivityLifecycleMonitorRegistry.getInstance()
                .getActivitiesInStage(Stage.RESUMED).singleOrNull() ?: return@runOnMainSync
            val decor = activity.window.decorView
            val focusedView = decor.findFocus() ?: return@runOnMainSync
            val imm = activity.getSystemService(InputMethodManager::class.java)
            connected = decor.hasWindowFocus() && imm.isActive(focusedView) && imm.isAcceptingText
        }
        return connected
    }

    // A click and waitForIdle settle Compose, but the IME binds its input connection to the newly focused field
    // asynchronously. A key injected before that binding is finished can be dropped, so the test waits for focus and
    // the open connection before typing. The typing itself stays one fast, uninterrupted burst.
    private fun focusSearchFieldForKeyEvents(round: Int) {
        composeRule.onNodeWithTag(MyItemsTags.SEARCH).performClick()
        composeRule.waitForIdle()
        val readyAfterIdle = searchFieldReadyForKeyEvents()
        composeRule.waitUntil(5_000) { searchFieldReadyForKeyEvents() }
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        Log.i(TYPING_LOG_TAG, "round=$round readyRightAfterClickAndIdle=$readyAfterIdle")
    }

    // AC 1.2.3 / 1.2.4. Real key events injected back to back through the Android input pipeline, repeated several
    // times. Every round must keep the exact text and rows. The Compose test rule drives frames itself, so the
    // real-frame race regression lives in SearchFastTypingTest.
    @Test
    fun fastKeyEventTypingKeepsTheExactSearchTextAndMatchingRows() {
        val (exact, longer, prefix, almost, ibuprofen) = seedFastTypingItems()
        launch()
        openMyItems()
        waitForTag(rowTag(ibuprofen))

        repeat(5) { round ->
            focusSearchFieldForKeyEvents(round)
            InstrumentationRegistry.getInstrumentation().sendStringSync(fastInput)
            assertSearchTextIs(fastInput)
            assertRowsAre(exact, longer)
            // Rows that match only a prefix of the input are gone.
            composeRule.onAllNodesWithTag(rowTag(prefix)).assertCountEquals(0)
            composeRule.onAllNodesWithTag(rowTag(almost)).assertCountEquals(0)

            composeRule.onNodeWithTag(MyItemsTags.CLEAR_SEARCH).performClick()
            assertSearchTextIs("")
            assertRowsAre(exact, longer, prefix, almost, ibuprofen)
        }
    }

    // Deterministic variant without the IME: 36 key presses dispatched to the focused field in one batch, then the
    // same with a category selected. Clearing keeps the category.
    @Test
    fun rapidKeyPressesKeepTheExactSearchTextWithinTheSelectedCategory() {
        val (exact, longer, prefix, almost, ibuprofen) = seedFastTypingItems()
        launch()
        openMyItems()
        waitForTag(rowTag(ibuprofen))
        val keys = fastInput.map { char ->
            if (char.isDigit()) Key(AndroidKeyEvent.KEYCODE_0 + (char - '0')) else Key(AndroidKeyEvent.KEYCODE_A + (char - 'a'))
        }

        composeRule.onNodeWithTag(MyItemsTags.filter(CategoryFilter.SUPPLEMENT)).performClick()
        repeat(3) {
            composeRule.onNodeWithTag(MyItemsTags.SEARCH).performClick()
            composeRule.onNodeWithTag(MyItemsTags.SEARCH).performKeyInput { keys.forEach { pressKey(it) } }
            assertSearchTextIs(fastInput)
            assertRowsAre(exact)
            composeRule.onNodeWithTag(MyItemsTags.filter(CategoryFilter.SUPPLEMENT)).assertIsSelected()

            composeRule.onNodeWithTag(MyItemsTags.CLEAR_SEARCH).performClick()
            assertSearchTextIs("")
            composeRule.onNodeWithTag(MyItemsTags.filter(CategoryFilter.SUPPLEMENT)).assertIsSelected()
            assertRowsAre(exact, prefix)
        }

        composeRule.onNodeWithTag(MyItemsTags.filter(CategoryFilter.ALL)).performClick()
        assertRowsAre(exact, longer, prefix, almost, ibuprofen)
    }

    // --- Stale Edit form ------------------------------------------------------------------------------------------

    // The Edit form shows 10; the stored count becomes 9 while it is open; saving only a new name keeps 9.
    @Test
    fun editFormSavingOnlyANewNameDoesNotRollBackANewerCount() {
        val id = seed(
            ItemForm(name = "Zinc", category = ItemCategory.SUPPLEMENT, supplyTrackingEnabled = true, remainingCount = "10", lowStockThreshold = "2"),
        )
        launch()
        openMyItems()
        waitForTag(rowTag(id))
        composeRule.onNodeWithTag(rowTag(id)).performClick()
        waitForTag(ItemDetailsTags.EDIT_SUPPLY)
        composeRule.onNodeWithTag(ItemDetailsTags.EDIT_SUPPLY).performScrollTo().performClick()
        waitForTag(ItemFormTags.REMAINING)
        composeRule.onNodeWithTag(ItemFormTags.REMAINING).performScrollTo().assertTextContains("10")

        databaseRule.db.openHelper.writableDatabase.execSQL("UPDATE items SET remaining_count = 9 WHERE id = $id")
        val revisionBefore = saved(id)!!.manualCountRevision

        composeRule.onNodeWithTag(ItemFormTags.NAME).performScrollTo().performTextReplacement("Zinc 25 mg")
        save()
        waitForFormClosed()
        val after = saved(id)!!
        assertEquals("Zinc 25 mg", after.name)
        assertEquals(9, after.remainingCount)
        assertEquals(2, after.lowStockThreshold)
        assertEquals(revisionBefore, after.manualCountRevision)
    }

    @Test
    fun searchAndFilterSurviveOpeningDetails() {
        val vitamin = seed(ItemForm(name = "Vitamin C", category = ItemCategory.SUPPLEMENT))
        seed(ItemForm(name = "Ibuprofen", category = ItemCategory.MEDICATION))
        launch()
        openMyItems()
        waitForTag(rowTag(vitamin))
        composeRule.onNodeWithTag(MyItemsTags.filter(CategoryFilter.SUPPLEMENT)).performClick()
        composeRule.onNodeWithTag(MyItemsTags.SEARCH).performTextInput("vit")
        composeRule.onNodeWithTag(rowTag(vitamin)).performClick()
        composeRule.onNodeWithContentDescription("Back").performClick()
        composeRule.onNodeWithTag(MyItemsTags.filter(CategoryFilter.SUPPLEMENT)).assertIsSelected()
        composeRule.onNodeWithTag(MyItemsTags.SEARCH).assertTextContains("vit")
    }
}
