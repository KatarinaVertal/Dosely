package com.dosely.app.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dosely.app.AppContainer
import com.dosely.app.FakeTimeProvider
import com.dosely.app.InMemoryDatabaseRule
import com.dosely.app.data.DoseCommandResult
import com.dosely.app.data.DoseStatus
import com.dosely.app.data.ItemSaveResult
import com.dosely.app.domain.DoseAction
import com.dosely.app.domain.ItemCategory
import com.dosely.app.domain.ItemForm
import com.dosely.app.domain.RefillGroup
import com.dosely.app.ui.components.COUNT_WRITE_FAILED
import com.dosely.app.ui.components.CountEditorTags
import com.dosely.app.ui.items.ItemDetailsTags
import com.dosely.app.ui.items.MyItemsTags
import com.dosely.app.ui.navigation.TopLevelDestination
import com.dosely.app.ui.refills.RefillsTags
import com.dosely.app.ui.theme.DoselyTheme
import com.dosely.app.ui.today.TodayTags
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Compose UI tests for Refills and the manual count editors on a fresh in-memory database (DESIGN.md sections 3.1
 * and 7; AC 1.4.1 for Refills, AC 4.1.2, 4.2.1-4.2.4).
 */
@RunWith(AndroidJUnit4::class)
class RefillsUiTest {

    @get:Rule(order = 0)
    val databaseRule = InMemoryDatabaseRule()

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    private val zone: ZoneId = ZoneId.of("Europe/Bratislava")
    private val clock = FakeTimeProvider(LocalDateTime.parse("2026-12-04T05:00").atZone(zone).toInstant(), zone)
    private lateinit var container: AppContainer

    @Before
    fun setUp() {
        container = AppContainer(databaseRule.db, clock)
    }

    // ---- helpers -----------------------------------------------------------------------------------------------

    private fun launch(fontScale: Float? = null) = composeRule.setContent {
        if (fontScale == null) {
            DoselyTheme { DoselyApp(container = container) }
        } else {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
                DoselyTheme { DoselyApp(container = container) }
            }
        }
    }

    private fun seed(
        name: String,
        vararg times: Int,
        count: Int,
        threshold: Int = 3,
        tracked: Boolean = true,
    ): Long = runBlocking {
        val form = ItemForm(
            name = name,
            category = ItemCategory.MEDICATION,
            dailyTimes = times.toList(),
            supplyTrackingEnabled = tracked,
            remainingCount = count.toString(),
            lowStockThreshold = threshold.toString(),
        )
        (container.itemRepository.createItem(form) as ItemSaveResult.Saved).id
    }

    private fun item(id: Long) = runBlocking { databaseRule.db.itemDao().getItem(id) }

    private fun events(id: Long) = runBlocking { databaseRule.db.stockDao().getAlertEvents(id) }

    @Suppress("DEPRECATION")
    private fun exec(sql: String) = databaseRule.db.runInTransaction {
        databaseRule.db.openHelper.writableDatabase.execSQL(sql)
    }

    private fun exists(tag: String) = composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()

    private fun waitForTag(tag: String) = composeRule.waitUntil(5_000) { exists(tag) }

    private fun waitForNoTag(tag: String) = composeRule.waitUntil(5_000) { !exists(tag) }

    private fun waitForText(text: String) = composeRule.waitUntil(5_000) {
        composeRule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    }

    private fun openRefills() {
        composeRule.onNodeWithTag(TopLevelDestination.REFILLS.tabTestTag).performClick()
        composeRule.onNodeWithTag(TopLevelDestination.REFILLS.screenTestTag).assertIsDisplayed()
    }

    /** Section headers and rows of the Refills list from top to bottom. */
    private fun listOrder(): List<String> = composeRule.onAllNodes(
        SemanticsMatcher("Refills header or row") { node ->
            val tag = node.config.getOrNull(SemanticsProperties.TestTag) ?: return@SemanticsMatcher false
            tag.startsWith("refills_section_") || tag.startsWith("refills_row_")
        },
    ).fetchSemanticsNodes().sortedBy { it.boundsInRoot.top }.map { it.config[SemanticsProperties.TestTag] }

    private fun waitForOrder(vararg expected: String) {
        composeRule.waitUntil(5_000) { listOrder() == expected.toList() }
        assertEquals(expected.toList(), listOrder())
    }

    private fun section(group: RefillGroup) = RefillsTags.section(group)

    private fun row(id: Long) = RefillsTags.row(id)

    private fun editorFieldShows(text: String) = composeRule.onNodeWithTag(CountEditorTags.FIELD)
        .assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString(text)))

    private fun enterInEditor(text: String) {
        composeRule.onNodeWithTag(CountEditorTags.FIELD).performTextReplacement(text)
        composeRule.onNodeWithTag(CountEditorTags.SAVE).performClick()
    }

    // ---- AC 4.2.1 / 4.2.2 / 4.2.4 ---------------------------------------------------------------------------------

    @Test
    fun groupsAppearInOrderSortedByCountWithOutOfStockOnlyInLowStock() {
        val aspirin = seed("Aspirin", 480, count = 2)
        val zinc = seed("Zinc", 480, count = 10)
        val iron = seed("Iron", 480, count = 0)
        val plasters = seed("Plasters", count = 0)
        val gauze = seed("Gauze", count = 4)
        val untracked = seed("Thermometer", 480, count = 1, tracked = false)
        launch()
        openRefills()

        waitForOrder(
            section(RefillGroup.LOW_STOCK), row(iron), row(aspirin),
            section(RefillGroup.IN_USE), row(zinc),
            section(RefillGroup.NO_SCHEDULE), row(plasters), row(gauze),
        )
        composeRule.onNodeWithTag(section(RefillGroup.LOW_STOCK)).assertTextEquals("Low stock")
        composeRule.onNodeWithTag(section(RefillGroup.IN_USE)).assertTextEquals("In use")
        composeRule.onNodeWithTag(section(RefillGroup.NO_SCHEDULE)).assertTextEquals("No schedule")
        assertTrue(!exists(row(untracked)))

        composeRule.onNodeWithTag(RefillsTags.count(iron), useUnmergedTree = true).assertTextEquals("0 doses left")
        composeRule.onNodeWithTag(RefillsTags.count(aspirin), useUnmergedTree = true).assertTextEquals("2 doses left")
        composeRule.onNodeWithTag(RefillsTags.count(plasters), useUnmergedTree = true).assertTextEquals("0 doses left")
        // Out of stock is a text label, scoped to zero inside Low stock.
        composeRule.onNodeWithTag(RefillsTags.outOfStock(iron), useUnmergedTree = true).assertIsDisplayed()
            .assertTextEquals("Out of stock")
        assertTrue(!exists(RefillsTags.outOfStock(aspirin)))
        assertTrue(composeRule.onAllNodesWithTag(RefillsTags.outOfStock(plasters), useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
        // Each row has a labelled pencil.
        composeRule.onNodeWithContentDescription("Edit count for Zinc").assertIsDisplayed()
    }

    @Test
    fun lowStockLabelsStayVisibleWithLargeText() {
        val iron = seed("Ferrous sulfate extended release", 480, count = 0)
        val aspirin = seed("Aspirin", 480, count = 1)
        launch(fontScale = 2f)
        openRefills()
        waitForTag(row(aspirin))

        composeRule.onNodeWithTag(section(RefillGroup.LOW_STOCK)).assertIsDisplayed()
        composeRule.onNodeWithTag(RefillsTags.outOfStock(iron), useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag(RefillsTags.LIST).performScrollToNode(hasTestTag(RefillsTags.edit(aspirin)))
        composeRule.onNodeWithTag(RefillsTags.edit(aspirin)).assertIsDisplayed().performClick()
        composeRule.onNodeWithTag(CountEditorTags.SAVE).assertIsDisplayed()
    }

    @Test
    fun emptyRefillsShowsTheEmptyStateAndGoesToMyItems() {
        seed("Thermometer", count = 1, tracked = false)
        launch()
        openRefills()
        waitForTag(RefillsTags.EMPTY)
        composeRule.onNodeWithText("No supplies tracked").assertIsDisplayed()
        composeRule.onNodeWithText("Enable supply tracking for an item to keep track of your remaining doses.").assertIsDisplayed()
        composeRule.onNodeWithText("Go to My Items").performClick()
        composeRule.onNodeWithTag(TopLevelDestination.MY_ITEMS.screenTestTag).assertIsDisplayed()
    }

    // ---- Quick count editor (WIREFRAMES.md Refills, AC 4.1.1, DESIGN.md section 7) ----------------------------------

    @Test
    fun pencilEditorSupportsMinusPlusAndDirectEntryAndSavingMovesTheRow() {
        val zinc = seed("Zinc", 480, count = 5)
        val iron = seed("Iron", 480, count = 1)
        launch()
        openRefills()
        waitForOrder(section(RefillGroup.LOW_STOCK), row(iron), section(RefillGroup.IN_USE), row(zinc))

        composeRule.onNodeWithTag(RefillsTags.edit(zinc)).performClick()
        composeRule.onNodeWithTag(CountEditorTags.DIALOG).assertIsDisplayed()
        composeRule.onNode(hasText("Zinc") and hasAnyAncestor(hasTestTag(CountEditorTags.DIALOG))).assertIsDisplayed()
        editorFieldShows("5")
        composeRule.onNodeWithTag(CountEditorTags.DECREASE).performClick()
        composeRule.onNodeWithTag(CountEditorTags.DECREASE).performClick()
        editorFieldShows("3")
        composeRule.onNodeWithTag(CountEditorTags.INCREASE).performClick()
        editorFieldShows("4")
        composeRule.onNodeWithTag(CountEditorTags.FIELD).performTextReplacement("3")
        composeRule.onNodeWithTag(CountEditorTags.SAVE).performClick()

        // Saved through the stock command: new group, new revision and one Low stock event.
        waitForNoTag(CountEditorTags.DIALOG)
        waitForOrder(section(RefillGroup.LOW_STOCK), row(iron), row(zinc))
        composeRule.onNodeWithTag(RefillsTags.count(zinc), useUnmergedTree = true).assertTextEquals("3 doses left")
        assertEquals(3, item(zinc)!!.remainingCount)
        assertEquals(1L, item(zinc)!!.manualCountRevision)
        assertEquals(1, events(zinc).size)

        // Cancel discards the draft.
        composeRule.onNodeWithTag(RefillsTags.edit(zinc)).performClick()
        composeRule.onNodeWithTag(CountEditorTags.FIELD).performTextReplacement("9")
        composeRule.onNodeWithTag(CountEditorTags.CANCEL).performClick()
        waitForNoTag(CountEditorTags.DIALOG)
        assertEquals(3, item(zinc)!!.remainingCount)
        assertEquals(1L, item(zinc)!!.manualCountRevision)
    }

    @Test
    fun theEditorRejectsNegativeFractionalAndOversizedCountsAndAcceptsZero() {
        val zinc = seed("Zinc", 480, count = 5)
        launch()
        openRefills()
        waitForTag(row(zinc))
        composeRule.onNodeWithTag(RefillsTags.edit(zinc)).performClick()

        enterInEditor("-1")
        composeRule.onNodeWithText("Enter 0 or more").assertIsDisplayed()
        enterInEditor("1.5")
        composeRule.onNodeWithText("Enter a whole number").assertIsDisplayed()
        enterInEditor("99999999999")
        composeRule.onNodeWithText("Enter a number up to ${Int.MAX_VALUE}").assertIsDisplayed()
        enterInEditor("")
        composeRule.onNodeWithText("Enter a number").assertIsDisplayed()
        composeRule.onNodeWithTag(CountEditorTags.DIALOG).assertIsDisplayed()
        assertEquals(5, item(zinc)!!.remainingCount)
        assertEquals(0L, item(zinc)!!.manualCountRevision)

        enterInEditor("0")
        waitForNoTag(CountEditorTags.DIALOG)
        composeRule.onNodeWithTag(RefillsTags.outOfStock(zinc), useUnmergedTree = true).assertTextEquals("Out of stock")
        composeRule.onNodeWithTag(RefillsTags.edit(zinc)).performClick()
        editorFieldShows("0")
        composeRule.onNodeWithTag(CountEditorTags.DECREASE).assertIsNotEnabled()
        composeRule.onNodeWithTag(CountEditorTags.CANCEL).performClick()

        // AC 3.1.5 after step 6: Today shows Out of stock for the scheduled dose at zero.
        composeRule.onNodeWithTag(TopLevelDestination.TODAY.tabTestTag).performClick()
        val doseId = runBlocking { databaseRule.db.doseDao().getDoses(zinc).first { it.originalDate == "2026-12-04" }.id }
        waitForTag(TodayTags.outOfStock(doseId))
    }

    @Test
    fun aFailedCountWriteKeepsTheEditorOpenWithAMessageAndChangesNothing() {
        val zinc = seed("Zinc", 480, count = 5)
        launch()
        openRefills()
        waitForTag(row(zinc))
        exec("CREATE TRIGGER fail_item_update BEFORE UPDATE ON items BEGIN SELECT RAISE(ABORT, 'simulated write failure'); END")

        composeRule.onNodeWithTag(RefillsTags.edit(zinc)).performClick()
        enterInEditor("2")
        waitForTag(CountEditorTags.WRITE_ERROR)
        composeRule.onNodeWithText(COUNT_WRITE_FAILED).assertIsDisplayed()
        assertEquals(5, item(zinc)!!.remainingCount)
        assertEquals(0L, item(zinc)!!.manualCountRevision)
        assertTrue(events(zinc).isEmpty())

        exec("DROP TRIGGER fail_item_update")
        composeRule.onNodeWithTag(CountEditorTags.SAVE).performClick()
        waitForNoTag(CountEditorTags.DIALOG)
        assertEquals(2, item(zinc)!!.remainingCount)
        assertEquals(1, events(zinc).size)
    }

    // ---- AC 4.2.3: both count entry points share the saved value --------------------------------------------------

    @Test
    fun refillsAndItemDetailsEditTheSameSavedCountAndBackReturnsToRefills() {
        val zinc = seed("Zinc", 480, 1200, count = 10)
        clock.instant = LocalDateTime.parse("2026-12-04T08:05").atZone(zone).toInstant()
        val morning = runBlocking { databaseRule.db.doseDao().getDoses(zinc).first { it.originalDate == "2026-12-04" && it.minuteOfDay == 480 } }
        assertEquals(DoseCommandResult.APPLIED, runBlocking { container.doseRepository.perform(morning.id, DoseAction.TAKEN, 0) })
        launch()
        openRefills()
        waitForTag(row(zinc))
        composeRule.onNodeWithTag(RefillsTags.count(zinc), useUnmergedTree = true).assertTextEquals("9 doses left")

        // Row -> Item Details, edit the count there.
        composeRule.onNodeWithTag(row(zinc)).performClick()
        waitForTag(ItemDetailsTags.SCREEN)
        composeRule.onNodeWithTag(ItemDetailsTags.REMAINING).performScrollTo().assertTextEquals("9")
        composeRule.onNodeWithTag(ItemDetailsTags.UPDATE_COUNT).performScrollTo().performClick()
        editorFieldShows("9")
        enterInEditor("7")
        waitForNoTag(CountEditorTags.DIALOG)
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithTag(ItemDetailsTags.REMAINING).fetchSemanticsNodes()
                .any { it.config.getOrNull(SemanticsProperties.Text)?.joinToString() == "7" }
        }

        // Back returns to Refills, which shows the same saved value.
        composeRule.onNodeWithContentDescription("Back").performClick()
        composeRule.onNodeWithTag(TopLevelDestination.REFILLS.screenTestTag).assertIsDisplayed()
        composeRule.onNodeWithTag(RefillsTags.count(zinc), useUnmergedTree = true).assertTextEquals("7 doses left")

        // Edit in Refills; Item Details and My Items show it.
        composeRule.onNodeWithTag(RefillsTags.edit(zinc)).performClick()
        enterInEditor("12")
        waitForNoTag(CountEditorTags.DIALOG)
        composeRule.onNodeWithTag(row(zinc)).performClick()
        waitForTag(ItemDetailsTags.SCREEN)
        composeRule.onNodeWithTag(ItemDetailsTags.REMAINING).performScrollTo().assertTextEquals("12")
        composeRule.onNodeWithContentDescription("Back").performClick()
        composeRule.onNodeWithTag(TopLevelDestination.MY_ITEMS.tabTestTag).performClick()
        waitForTag(MyItemsTags.row(zinc))
        composeRule.onNodeWithText("12 doses left", useUnmergedTree = true).assertIsDisplayed()

        // Both edits were manual updates; the dose status is unchanged.
        assertEquals(12, item(zinc)!!.remainingCount)
        assertEquals(2L, item(zinc)!!.manualCountRevision)
        assertEquals(DoseStatus.TAKEN, runBlocking { databaseRule.db.doseDao().getDose(morning.id) }!!.status)
    }

    @Test
    fun itemDetailsShowsLowStockAndOutOfStockStatus() {
        val low = seed("Aspirin", 480, count = 2)
        launch()
        composeRule.onNodeWithTag(TopLevelDestination.REFILLS.tabTestTag).performClick()
        waitForTag(row(low))
        composeRule.onNodeWithTag(row(low)).performClick()
        waitForTag(ItemDetailsTags.SCREEN)
        composeRule.onNodeWithTag(ItemDetailsTags.STOCK_STATUS).performScrollTo().assertTextEquals("Low stock")
        composeRule.onNodeWithTag(ItemDetailsTags.UPDATE_COUNT).performScrollTo().performClick()
        enterInEditor("0")
        waitForNoTag(CountEditorTags.DIALOG)
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithText("Out of stock").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag(ItemDetailsTags.STOCK_STATUS).assertTextEquals("Out of stock")
    }

    // ---- AC 4.1.2 and AC 1.4.1 ----------------------------------------------------------------------------------------

    @Test
    fun turningTrackingOffRemovesTheItemFromRefillsAndKeepsItInMyItems() {
        val zinc = seed("Zinc", 480, count = 5)
        launch()
        openRefills()
        waitForTag(row(zinc))

        runBlocking {
            container.itemRepository.updateItem(
                zinc,
                ItemForm(name = "Zinc", category = ItemCategory.MEDICATION, dailyTimes = listOf(480), supplyTrackingEnabled = false),
            )
        }
        waitForTag(RefillsTags.EMPTY)
        assertTrue(!exists(row(zinc)))
        composeRule.onNodeWithTag(TopLevelDestination.MY_ITEMS.tabTestTag).performClick()
        waitForTag(MyItemsTags.row(zinc))
        assertEquals(5, item(zinc)!!.remainingCount)
    }

    @Test
    fun deletingAnItemOpenedFromRefillsRemovesItsRowAndReturnsToRefills() {
        val doomed = seed("Iron", 480, count = 1)
        val kept = seed("Zinc", count = 4)
        launch()
        openRefills()
        waitForTag(row(doomed))

        composeRule.onNodeWithTag(row(doomed)).performClick()
        waitForTag(ItemDetailsTags.SCREEN)
        composeRule.onNodeWithTag(ItemDetailsTags.DELETE).performScrollTo().performClick()
        composeRule.onNodeWithTag(ItemDetailsTags.CANCEL_DELETE).performClick()
        composeRule.onNodeWithContentDescription("Back").performClick()
        waitForTag(row(doomed))

        composeRule.onNodeWithTag(row(doomed)).performClick()
        waitForTag(ItemDetailsTags.SCREEN)
        composeRule.onNodeWithTag(ItemDetailsTags.DELETE).performScrollTo().performClick()
        composeRule.onNodeWithTag(ItemDetailsTags.CONFIRM_DELETE).performClick()

        waitForNoTag(ItemDetailsTags.SCREEN)
        composeRule.onNodeWithTag(TopLevelDestination.REFILLS.screenTestTag).assertIsDisplayed()
        waitForNoTag(row(doomed))
        waitForOrder(section(RefillGroup.NO_SCHEDULE), row(kept))
        assertEquals(null, item(doomed))
        assertEquals(listOf(kept), runBlocking { container.itemRepository.observeItems().first() }.map { it.id })
    }
}
