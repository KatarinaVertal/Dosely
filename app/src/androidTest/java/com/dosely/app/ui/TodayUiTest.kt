package com.dosely.app.ui

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dosely.app.AppContainer
import com.dosely.app.FakeTimeProvider
import com.dosely.app.InMemoryDatabaseRule
import com.dosely.app.data.DoseEntity
import com.dosely.app.data.DoseStatus
import com.dosely.app.data.ItemSaveResult
import com.dosely.app.data.ReminderState
import com.dosely.app.domain.DoseAction
import com.dosely.app.domain.ItemCategory
import com.dosely.app.domain.ItemForm
import com.dosely.app.ui.items.ItemDetailsTags
import com.dosely.app.ui.items.MyItemsTags
import com.dosely.app.ui.navigation.TopLevelDestination
import com.dosely.app.ui.theme.DoselyTheme
import com.dosely.app.ui.today.TodayTags
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Compose UI tests for Today on a fresh in-memory database with a fake clock and zone (DESIGN.md sections 3.1, 4.4
 * and 9; AC 3.1.1-3.1.5 and the Today part of AC 1.4.1). Responses are written with SQL because the dose commands
 * arrive in step 5. Advancing the fake clock wakes the open screen, so midnight is crossed without reopening it.
 */
@RunWith(AndroidJUnit4::class)
class TodayUiTest {

    @get:Rule(order = 0)
    val databaseRule = InMemoryDatabaseRule()

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    private val zone: ZoneId = ZoneId.of("Europe/Bratislava")
    private val clock = FakeTimeProvider(local("2026-12-04T05:00"), zone)
    private lateinit var container: AppContainer

    @Before
    fun setUp() {
        container = AppContainer(databaseRule.db, clock)
    }

    // ---- helpers -----------------------------------------------------------------------------------------------

    private fun local(text: String, z: ZoneId = zone): Instant = LocalDateTime.parse(text).atZone(z).toInstant()

    private fun setNow(text: String) {
        clock.instant = local(text)
    }

    private fun launch() = composeRule.setContent { DoselyTheme { DoselyApp(container = container) } }

    private fun seed(
        name: String,
        vararg times: Int,
        reminders: Boolean = true,
        tracked: Boolean = false,
        count: Int = 0,
    ): Long = runBlocking {
        val form = ItemForm(
            name = name,
            category = ItemCategory.MEDICATION,
            dailyTimes = times.toList(),
            remindersEnabled = reminders,
            supplyTrackingEnabled = tracked,
            remainingCount = if (tracked) count.toString() else "",
            lowStockThreshold = if (tracked) "1" else "",
        )
        (container.itemRepository.createItem(form) as ItemSaveResult.Saved).id
    }

    private fun doses(itemId: Long): List<DoseEntity> = runBlocking { databaseRule.db.doseDao().getDoses(itemId) }

    private fun dose(itemId: Long, date: String, minute: Int): DoseEntity =
        doses(itemId).single { it.originalDate == date && it.minuteOfDay == minute }

    /** Runs [sql] in a Room transaction so Room's invalidation tracker re-runs the open Today query afterwards. */
    @Suppress("DEPRECATION")
    private fun exec(sql: String) = databaseRule.db.runInTransaction {
        databaseRule.db.openHelper.writableDatabase.execSQL(sql)
    }

    /** Stand-in for the step 5 commands: records a response at [at] (local text) with its local date. */
    private fun respond(doseId: Long, status: DoseStatus, at: String) {
        val instant = local(at)
        exec(
            "UPDATE doses SET status = '${status.name}', responded_at = ${instant.toEpochMilli()}, " +
                "response_local_date = '${LocalDate.ofInstant(instant, zone)}', response_revision = response_revision + 1 " +
                "WHERE id = $doseId",
        )
        exec("UPDATE dose_reminders SET state = 'CANCELLED', plan_revision = plan_revision + 1 WHERE dose_id = $doseId")
    }

    private fun exists(tag: String) = composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()

    private fun waitFor(condition: () -> Boolean) = composeRule.waitUntil(5_000, condition)

    private fun waitForTag(tag: String) = waitFor { exists(tag) }

    private fun waitForNoTag(tag: String) = waitFor { !exists(tag) }

    private fun waitForText(text: String) = waitFor { composeRule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }

    /**
     * The dose list is lazy and only composes what fits on screen. Scrolls it until [tag] is composed; false when the
     * list (or a node with [tag] in it) does not exist.
     */
    private fun inList(tag: String): Boolean {
        if (!exists(TodayTags.LIST)) return false
        return try {
            composeRule.onNodeWithTag(TodayTags.LIST).performScrollToNode(hasTestTag(tag))
            true
        } catch (e: AssertionError) {
            false
        } catch (e: IllegalStateException) {
            false
        }
    }

    private fun waitForRow(doseId: Long) = waitFor { inList(TodayTags.row(doseId)) }

    private fun statusOf(doseId: Long) = composeRule.onNodeWithTag(TodayTags.status(doseId))

    private fun waitForStatus(doseId: Long, label: String) = waitFor {
        inList(TodayTags.row(doseId)) &&
            composeRule.onAllNodesWithTag(TodayTags.status(doseId)).fetchSemanticsNodes().singleOrNull()
                ?.config?.getOrNull(SemanticsProperties.Text)?.joinToString() == label
    }

    private fun top(tag: String): Float = composeRule.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot.top

    private val anyAction = SemanticsMatcher("is a dose action") {
        it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("today_row_action_") == true
    }

    private fun actionCount() = composeRule.onAllNodes(anyAction).fetchSemanticsNodes().size

    private fun selectStripDate(index: Int) {
        composeRule.onNodeWithTag(TodayTags.DATE_STRIP).performScrollToNode(hasTestTag(TodayTags.date(index)))
        composeRule.onNodeWithTag(TodayTags.date(index)).performClick()
    }

    private fun assertActions(doseId: Long, vararg expected: DoseAction) {
        assertTrue(inList(TodayTags.row(doseId)))
        DoseAction.entries.forEach { action ->
            val tag = TodayTags.action(doseId, action)
            if (action in expected) {
                composeRule.onNodeWithTag(tag).assertIsDisplayed().assertIsEnabled()
            } else {
                assertTrue("$action must not be offered for dose $doseId", !exists(tag))
            }
        }
    }

    // ---- AC 3.1.1 ----------------------------------------------------------------------------------------------

    @Test
    fun opensOnTheCurrentDateWithChronologicalRowsIncludingRemindersOff() {
        val magnesium = seed("Magnesium", 1260)
        val iron = seed("Iron", 390, reminders = false)
        val zinc = seed("Zinc", 720)
        setNow("2026-12-04T07:00")
        launch()

        val ironDose = dose(iron, "2026-12-04", 390).id
        val zincDose = dose(zinc, "2026-12-04", 720).id
        val magnesiumDose = dose(magnesium, "2026-12-04", 1260).id
        waitForRow(magnesiumDose)
        waitForRow(ironDose)
        composeRule.onNodeWithText("Friday, 4 December").assertIsDisplayed()
        composeRule.onNodeWithTag(TodayTags.date(0)).assertIsSelected()
        listOf(ironDose, zincDose, magnesiumDose).forEach { composeRule.onNodeWithTag(TodayTags.row(it)).assertIsDisplayed() }
        assertTrue(top(TodayTags.row(ironDose)) < top(TodayTags.row(zincDose)))
        assertTrue(top(TodayTags.row(zincDose)) < top(TodayTags.row(magnesiumDose)))
        composeRule.onNodeWithText("Iron").assertIsDisplayed()

        statusOf(ironDose).assertTextEquals("Overdue")
        statusOf(zincDose).assertTextEquals("Pending")
        assertActions(ironDose, DoseAction.TAKEN, DoseAction.SKIP) // reminders off: no Remind later
        assertActions(zincDose, DoseAction.TAKEN, DoseAction.SKIP) // before its time: no Remind later
        assertTrue(!exists(TodayTags.YESTERDAY_SECTION))
    }

    // ---- AC 3.1.3 ----------------------------------------------------------------------------------------------

    @Test
    fun overdueAppearsWhenTheClockPassesTheDoseWhileTheStoredStatusStaysPending() {
        val id = seed("Vitamin D", 480)
        setNow("2026-12-04T07:59")
        launch()
        val doseId = dose(id, "2026-12-04", 480).id
        waitForStatus(doseId, "Pending")
        assertActions(doseId, DoseAction.TAKEN, DoseAction.SKIP)

        setNow("2026-12-04T08:00")
        waitForStatus(doseId, "Overdue")
        assertActions(doseId, DoseAction.TAKEN, DoseAction.SKIP, DoseAction.REMIND_LATER)
        assertEquals(DoseStatus.PENDING, dose(id, "2026-12-04", 480).status)
    }

    // ---- AC 3.1.2 ----------------------------------------------------------------------------------------------

    @Test
    fun theDateStripOffersFiveReadOnlyPreviewDays() {
        val id = seed("Vitamin D", 480, 1200)
        setNow("2026-12-04T10:00")
        launch()
        waitForTag(TodayTags.DATE_STRIP)
        assertTrue(actionCount() > 0)

        val labels = listOf("Sat 5", "Sun 6", "Mon 7", "Tue 8", "Wed 9")
        val headers = listOf("Saturday, 5 December", "Sunday, 6 December", "Monday, 7 December", "Tuesday, 8 December", "Wednesday, 9 December")
        for (index in 1..5) {
            val date = LocalDate.parse("2026-12-04").plusDays(index.toLong()).toString()
            selectStripDate(index)
            waitForText(headers[index - 1])
            composeRule.onNodeWithTag(TodayTags.date(index)).assertIsSelected().assertTextEquals(labels[index - 1])
            val previewDoses = doses(id).filter { it.originalDate == date }
            assertEquals(listOf(480, 1200), previewDoses.map { it.minuteOfDay })
            previewDoses.forEach {
                waitForTag(TodayTags.row(it.id))
                statusOf(it.id).assertTextEquals("Pending")
            }
            assertTrue(top(TodayTags.row(previewDoses[0].id)) < top(TodayTags.row(previewDoses[1].id)))
            assertEquals("preview $date must have no actions", 0, actionCount())
            assertTrue(!exists(TodayTags.YESTERDAY_SECTION))
        }

        // Back to Today: the current-day timeline with its actions.
        selectStripDate(0)
        waitForText("Friday, 4 December")
        composeRule.onNodeWithTag(TodayTags.date(0)).assertIsSelected()
        assertActions(dose(id, "2026-12-04", 1200).id, DoseAction.TAKEN, DoseAction.SKIP)
    }

    // ---- AC 3.1.4 ----------------------------------------------------------------------------------------------

    @Test
    fun yesterdayIsVisibleOnlyWhileItHasRows() {
        val id = seed("Vitamin D", 480, 1200, tracked = true, count = 5)
        setNow("2026-12-04T21:00")
        launch()
        val morning = dose(id, "2026-12-04", 480).id
        val evening = dose(id, "2026-12-04", 1200).id
        waitForRow(evening)
        assertTrue(!inList(TodayTags.YESTERDAY_SECTION))

        // Next day: both unanswered doses are Overdue under Yesterday with their original date and time.
        setNow("2026-12-05T09:00")
        waitFor { inList(TodayTags.YESTERDAY_SECTION) }
        waitForStatus(morning, "Overdue")
        waitForStatus(evening, "Overdue") // scrolled to the end: header and both Yesterday rows are composed
        assertTrue(top(TodayTags.YESTERDAY_SECTION) < top(TodayTags.row(morning)))
        assertTrue(top(TodayTags.row(morning)) < top(TodayTags.row(evening)))
        assertEquals(2, composeRule.onAllNodesWithText("Fri, 4 Dec").fetchSemanticsNodes().size)
        assertActions(morning, DoseAction.TAKEN, DoseAction.SKIP)

        // Answered from the Yesterday section: Undo for 15 minutes, then the row stays with its status.
        respond(morning, DoseStatus.TAKEN, "2026-12-05T09:05")
        setNow("2026-12-05T09:06")
        waitForStatus(morning, "Taken")
        assertActions(morning, DoseAction.UNDO)
        setNow("2026-12-05T09:20")
        waitFor { inList(TodayTags.row(morning)) && !exists(TodayTags.action(morning, DoseAction.UNDO)) }
        setNow("2026-12-05T23:59")
        waitForStatus(morning, "Taken")
        assertTrue(inList(TodayTags.row(evening)))

        // Today's doses answered before midnight and past Undo do not carry over.
        respond(dose(id, "2026-12-05", 480).id, DoseStatus.TAKEN, "2026-12-05T08:30")
        respond(dose(id, "2026-12-05", 1200).id, DoseStatus.MISSED, "2026-12-05T21:00")

        // Second midnight: the answered row leaves, the unanswered row disappears without a write, and the section
        // goes away with its last row.
        setNow("2026-12-06T00:00:30")
        waitForText("Sunday, 6 December")
        waitFor { !inList(TodayTags.YESTERDAY_SECTION) }
        assertTrue(!inList(TodayTags.row(morning)))
        assertTrue(!inList(TodayTags.row(evening)))
        assertEquals(DoseStatus.PENDING, dose(id, "2026-12-04", 1200).status)
        assertEquals(5, runBlocking { databaseRule.db.itemDao().getItem(id)!!.remainingCount })
    }

    // ---- Midnight rollover of an open Today --------------------------------------------------------------------

    @Test
    fun anOpenTodayRollsOverAtMidnight() {
        val id = seed("Vitamin D", 480, 1200)
        setNow("2026-12-04T23:59")
        launch()
        val oldMorning = dose(id, "2026-12-04", 480).id
        val oldEvening = dose(id, "2026-12-04", 1200).id
        waitForRow(oldEvening)
        composeRule.onNodeWithText("Friday, 4 December").assertIsDisplayed()
        assertTrue(!inList(TodayTags.YESTERDAY_SECTION))
        composeRule.onNodeWithTag(TodayTags.DATE_STRIP).performScrollToNode(hasTestTag(TodayTags.date(5)))
        composeRule.onNodeWithTag(TodayTags.date(5)).assertTextEquals("Wed 9")

        setNow("2026-12-05T00:00:05")
        waitForText("Saturday, 5 December")
        val newMorning = dose(id, "2026-12-05", 480).id
        waitForStatus(newMorning, "Pending") // first row, list scrolled to the top
        waitFor { exists(TodayTags.YESTERDAY_SECTION) }
        assertTrue(top(TodayTags.row(newMorning)) < top(TodayTags.YESTERDAY_SECTION))
        waitForStatus(oldEvening, "Overdue") // last row, list scrolled to the end
        statusOf(oldMorning).assertTextEquals("Overdue")
        assertTrue(top(TodayTags.YESTERDAY_SECTION) < top(TodayTags.row(oldMorning)))
        assertTrue(top(TodayTags.row(oldMorning)) < top(TodayTags.row(oldEvening)))
        composeRule.onNodeWithTag(TodayTags.date(0)).assertIsSelected()
        composeRule.onNodeWithTag(TodayTags.DATE_STRIP).performScrollToNode(hasTestTag(TodayTags.date(5)))
        composeRule.onNodeWithTag(TodayTags.date(5)).assertTextEquals("Thu 10")

        // The rollover reconciles, so the new fifth preview day is planned without reopening the app.
        waitFor { doses(id).any { it.originalDate == "2026-12-10" } }
        selectStripDate(5)
        waitForText("Thursday, 10 December")
        doses(id).filter { it.originalDate == "2026-12-10" }.forEach { waitForRow(it.id) }
        assertEquals(0, actionCount())
    }

    @Test
    fun aZoneChangeRecomputesTheCurrentDateImmediately() {
        val id = seed("Vitamin D", 1200)
        setNow("2026-12-05T00:30") // Saturday in Bratislava, still Friday 23:30 in London
        launch()
        waitForText("Saturday, 5 December")
        val friday = dose(id, "2026-12-04", 1200).id
        waitForTag(TodayTags.YESTERDAY_SECTION)

        clock.zoneId = ZoneId.of("Europe/London")
        waitForText("Friday, 4 December")
        waitForNoTag(TodayTags.YESTERDAY_SECTION)
        waitForStatus(friday, "Overdue")
        assertActions(friday, DoseAction.TAKEN, DoseAction.SKIP, DoseAction.REMIND_LATER)
    }

    // Step 8 (DESIGN.md section 4.4, finding for step 8): a zone change while Today stays open and the local date does
    // not change still reconciles the reminder plans, not only the projection. No resume or sync call is made here.
    @Test
    fun aZoneChangeWithoutADateChangeReconcilesRemindersWhileTodayStaysOpen() {
        val id = seed("Vitamin D", 600, 1200)
        val ten = dose(id, "2026-12-04", 600).id
        val twenty = dose(id, "2026-12-04", 1200).id
        fun plan(doseId: Long) = runBlocking { databaseRule.db.doseDao().getReminder(doseId) }
        setNow("2026-12-04T08:05")
        launch()
        waitForText("Friday, 4 December")
        waitForStatus(ten, "Pending")

        val moscow = ZoneId.of("Europe/Moscow") // 10:05 there, still Friday 4 December
        clock.zoneId = moscow
        waitFor { plan(ten)?.state == ReminderState.PROCESSED }
        waitFor { plan(twenty)?.dueAt == local("2026-12-04T20:00", moscow).toEpochMilli() }
        assertEquals(ReminderState.PENDING, plan(twenty)!!.state)
        assertEquals(local("2026-12-04T10:00", moscow).toEpochMilli(), dose(id, "2026-12-04", 600).scheduledAt)
        composeRule.onNodeWithText("Friday, 4 December").assertIsDisplayed()
        waitForStatus(ten, "Overdue")
    }

    // ---- Empty state -------------------------------------------------------------------------------------------

    @Test
    fun emptyTodayShowsTheWireframeCopyAndOpensMyItems() {
        seed("Bandages") // no schedule: no doses anywhere
        setNow("2026-12-04T10:00")
        launch()
        waitForTag(TodayTags.EMPTY)
        composeRule.onNodeWithText("No scheduled doses").assertIsDisplayed()
        composeRule.onNodeWithText("Add an item with a daily schedule to see your upcoming doses here.").assertIsDisplayed()
        composeRule.onNodeWithText("Friday, 4 December").assertIsDisplayed()
        // The mini calendar stays visible with Today selected; the empty state sits below it.
        composeRule.onNodeWithTag(TodayTags.DATE_STRIP).assertIsDisplayed()
        composeRule.onNodeWithTag(TodayTags.date(0)).assertIsSelected()
        composeRule.onNodeWithText("Go to My Items").performClick()
        composeRule.onNodeWithTag(TopLevelDestination.MY_ITEMS.tabTestTag).assertIsSelected()
    }

    /** First launch of a clean install: no item at all, yet the date strip shows right away with Today selected. */
    @Test
    fun theDateStripIsVisibleOnFirstLaunchWithNoData() {
        setNow("2026-12-04T10:00")
        launch()
        waitForTag(TodayTags.EMPTY)
        composeRule.onNodeWithTag(TodayTags.DATE_STRIP).assertIsDisplayed()
        composeRule.onNodeWithTag(TodayTags.date(0)).assertIsDisplayed().assertIsSelected().assertTextEquals("Today")
        composeRule.onNodeWithText("Friday, 4 December").assertIsDisplayed()
        composeRule.onNodeWithText("No scheduled doses").assertIsDisplayed()
        composeRule.onNodeWithText("Go to My Items").assertIsDisplayed()
    }

    @Test
    fun theEmptyStateIsBelowTheDateStrip() {
        setNow("2026-12-04T10:00")
        launch()
        waitForTag(TodayTags.EMPTY)
        val strip = composeRule.onNodeWithTag(TodayTags.DATE_STRIP).fetchSemanticsNode().boundsInRoot
        val empty = composeRule.onNodeWithTag(TodayTags.EMPTY).fetchSemanticsNode().boundsInRoot
        assertTrue("empty state (${empty.top}) must start below the strip (${strip.bottom})", empty.top >= strip.bottom)
        assertTrue(top(TodayTags.DATE_STRIP) < top(TodayTags.EMPTY))
    }

    /** Switching days works without any dose: another day shows its own text, Today shows the empty state again. */
    @Test
    fun switchingDaysWorksInTheEmptyState() {
        setNow("2026-12-04T10:00")
        launch()
        waitForTag(TodayTags.EMPTY)
        selectStripDate(2)
        waitForText("Sunday, 6 December")
        composeRule.onNodeWithTag(TodayTags.date(2)).assertIsSelected()
        composeRule.onNodeWithTag(TodayTags.date(0)).assertIsNotSelected()
        waitForTag(TodayTags.NO_DOSES_ON_DAY)
        composeRule.onNodeWithText("No doses scheduled for this day.").assertIsDisplayed()
        assertTrue(!exists(TodayTags.EMPTY))
        assertEquals(0, actionCount())
        composeRule.onNodeWithTag(TodayTags.DATE_STRIP).assertIsDisplayed()

        selectStripDate(0)
        waitForTag(TodayTags.EMPTY)
        composeRule.onNodeWithTag(TodayTags.date(0)).assertIsSelected()
        waitForText("Friday, 4 December")
        assertTrue(!exists(TodayTags.NO_DOSES_ON_DAY))
    }

    // ---- AC 1.4.1 (Today part) ---------------------------------------------------------------------------------

    @Test
    fun deletingAnItemRemovesItsRowsFromToday() {
        setNow("2026-12-03T05:00")
        val gone = seed("Old syrup", 480)
        val kept = seed("Vitamin D", 540)
        setNow("2026-12-04T07:00")
        runBlocking { container.scheduleSync.run() } // launch reconciliation: today and the new preview day
        launch()

        val goneToday = dose(gone, "2026-12-04", 480).id
        val goneYesterday = dose(gone, "2026-12-03", 480).id
        val keptToday = dose(kept, "2026-12-04", 540).id
        val keptYesterday = dose(kept, "2026-12-03", 540).id
        listOf(goneToday, goneYesterday, keptToday, keptYesterday).forEach { waitForRow(it) }

        // Delete through Item Details with confirmation, then return to Today.
        composeRule.onNodeWithTag(TopLevelDestination.MY_ITEMS.tabTestTag).performClick()
        waitForTag(MyItemsTags.row(gone))
        composeRule.onNodeWithTag(MyItemsTags.row(gone)).performClick()
        composeRule.onNodeWithTag(ItemDetailsTags.DELETE).performScrollTo().performClick()
        waitForTag(ItemDetailsTags.CONFIRM_DELETE)
        composeRule.onNodeWithTag(ItemDetailsTags.CONFIRM_DELETE).performClick()
        waitForNoTag(ItemDetailsTags.SCREEN)
        composeRule.onNodeWithTag(TopLevelDestination.TODAY.tabTestTag).performClick()

        waitForRow(keptToday)
        waitForRow(keptYesterday)
        assertTrue(!inList(TodayTags.row(goneToday)))
        assertTrue(!inList(TodayTags.row(goneYesterday)))
        assertTrue(composeRule.onAllNodesWithText("Old syrup").fetchSemanticsNodes().isEmpty())
        assertTrue(doses(gone).isEmpty())
        selectStripDate(1)
        doses(kept).filter { it.originalDate == "2026-12-05" }.forEach { waitForRow(it.id) }
        assertTrue(composeRule.onAllNodesWithText("Old syrup").fetchSemanticsNodes().isEmpty())

        // A deletion while Today is on screen removes the rows live; with nothing left, the empty state shows.
        selectStripDate(0)
        waitForRow(keptToday)
        runBlocking { container.itemRepository.deleteItem(kept) }
        waitForTag(TodayTags.EMPTY)
        assertTrue(!exists(TodayTags.row(keptToday)))
        assertTrue(!exists(TodayTags.row(keptYesterday)))
    }

    // ---- AC 3.1.5 (display; the stock commands arrive in step 6) -----------------------------------------------

    @Test
    fun aScheduledDoseAtZeroStockShowsOutOfStockAndKeepsItsReminder() {
        val empty = seed("Iron", 480, tracked = true, count = 0)
        val stocked = seed("Zinc", 540, tracked = true, count = 2)
        setNow("2026-12-04T07:00")
        launch()
        val emptyDose = dose(empty, "2026-12-04", 480).id
        val stockedDose = dose(stocked, "2026-12-04", 540).id
        waitForTag(TodayTags.row(stockedDose))

        composeRule.onNodeWithTag(TodayTags.outOfStock(emptyDose)).assertIsDisplayed().assertTextEquals("Out of stock")
        statusOf(emptyDose).assertTextEquals("Pending")
        assertActions(emptyDose, DoseAction.TAKEN, DoseAction.SKIP)
        assertTrue(!exists(TodayTags.outOfStock(stockedDose)))
        // Its schedule and enabled reminder stay active.
        assertEquals(ReminderState.PENDING, runBlocking { databaseRule.db.doseDao().getReminder(emptyDose) }!!.state)

        // Previews show the badge as well, without actions.
        selectStripDate(1)
        val tomorrow = dose(empty, "2026-12-05", 480).id
        waitForTag(TodayTags.outOfStock(tomorrow))
        assertEquals(0, actionCount())
    }
}
