package com.dosely.app.ui

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dosely.app.AppContainer
import com.dosely.app.FakeTimeProvider
import com.dosely.app.InMemoryDatabaseRule
import com.dosely.app.data.DoseCommandResult
import com.dosely.app.data.DoseEntity
import com.dosely.app.data.DoseStatus
import com.dosely.app.data.ItemSaveResult
import com.dosely.app.data.ReminderKind
import com.dosely.app.data.ReminderState
import com.dosely.app.domain.DoseAction
import com.dosely.app.domain.ItemCategory
import com.dosely.app.domain.ItemForm
import com.dosely.app.ui.theme.DoselyTheme
import com.dosely.app.ui.today.DOSE_ACTION_SAVE_ERROR
import com.dosely.app.ui.today.TodayTags
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Today's dose actions wired to the shared dose commands (DESIGN.md sections 4.4, 6 and 10 step 5; AC 3.1.4,
 * AC 3.2.1-3.2.8). Each test taps the card buttons on a fresh in-memory database with a fake clock and zone.
 */
@RunWith(AndroidJUnit4::class)
class DoseActionsUiTest {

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

    private fun seed(name: String, vararg times: Int, tracked: Boolean = false, count: Int = 0): Long = runBlocking {
        val form = ItemForm(
            name = name,
            category = ItemCategory.MEDICATION,
            dailyTimes = times.toList(),
            supplyTrackingEnabled = tracked,
            remainingCount = if (tracked) count.toString() else "",
            lowStockThreshold = if (tracked) "1" else "",
        )
        (container.itemRepository.createItem(form) as ItemSaveResult.Saved).id
    }

    private fun dose(itemId: Long, date: String, minute: Int): DoseEntity = runBlocking {
        databaseRule.db.doseDao().getDoses(itemId).single { it.originalDate == date && it.minuteOfDay == minute }
    }

    private fun reload(d: DoseEntity): DoseEntity = runBlocking { databaseRule.db.doseDao().getDose(d.id)!! }

    private fun plan(d: DoseEntity) = runBlocking { databaseRule.db.doseDao().getReminder(d.id) }

    private fun count(itemId: Long) = runBlocking { databaseRule.db.itemDao().getItem(itemId)!!.remainingCount }

    private fun exists(tag: String) = composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()

    private fun waitFor(condition: () -> Boolean) = composeRule.waitUntil(5_000, condition)

    private fun waitForText(text: String) = waitFor { composeRule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }

    /** Scrolls the lazy dose list until [tag] is composed; false when the list or the node does not exist. */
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

    private fun statusText(doseId: Long): String? =
        composeRule.onAllNodesWithTag(TodayTags.status(doseId)).fetchSemanticsNodes().singleOrNull()
            ?.config?.getOrNull(SemanticsProperties.Text)?.joinToString()

    private fun waitForStatus(doseId: Long, label: String) = waitFor { inList(TodayTags.row(doseId)) && statusText(doseId) == label }

    /** Waits until the row offers exactly [expected] actions. */
    private fun waitForActions(doseId: Long, vararg expected: DoseAction) = waitFor {
        inList(TodayTags.row(doseId)) && DoseAction.entries.all { exists(TodayTags.action(doseId, it)) == (it in expected) }
    }

    private fun tap(doseId: Long, action: DoseAction) {
        waitFor { inList(TodayTags.action(doseId, action)) }
        composeRule.onNodeWithTag(TodayTags.action(doseId, action)).performClick()
    }

    private fun inYesterday(doseId: Long): Boolean {
        val header = composeRule.onAllNodesWithTag(TodayTags.YESTERDAY_SECTION).fetchSemanticsNodes().singleOrNull() ?: return false
        val row = composeRule.onAllNodesWithTag(TodayTags.row(doseId)).fetchSemanticsNodes().singleOrNull() ?: return false
        return header.boundsInRoot.top < row.boundsInRoot.top
    }

    private val anyAction = SemanticsMatcher("is a dose action") {
        it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("today_row_action_") == true
    }

    private fun selectStripDate(index: Int) {
        composeRule.onNodeWithTag(TodayTags.DATE_STRIP).performScrollToNode(hasTestTag(TodayTags.date(index)))
        composeRule.onNodeWithTag(TodayTags.date(index)).performClick()
    }

    // ---- AC 3.2.1 / 3.2.6 / 3.2.7 / 3.2.8 ---------------------------------------------------------------------

    @Test
    fun takenSkipAndUndoFromTheCards() {
        val iron = seed("Iron", 480, tracked = true, count = 3)
        val zinc = seed("Zinc", 540, 1260)
        setNow("2026-12-04T09:00")
        launch()
        val ironDose = dose(iron, "2026-12-04", 480)
        val zincDose = dose(zinc, "2026-12-04", 540)
        val zincEvening = dose(zinc, "2026-12-04", 1260)
        waitForActions(ironDose.id, DoseAction.TAKEN, DoseAction.SKIP, DoseAction.REMIND_LATER)

        tap(ironDose.id, DoseAction.TAKEN)
        waitForStatus(ironDose.id, "Taken")
        waitForActions(ironDose.id, DoseAction.UNDO)
        assertEquals(DoseStatus.TAKEN, reload(ironDose).status)
        assertEquals(2, count(iron))
        assertEquals(ReminderState.CANCELLED, plan(ironDose)!!.state)

        setNow("2026-12-04T09:05")
        tap(zincDose.id, DoseAction.SKIP)
        waitForStatus(zincDose.id, "Missed")
        waitForActions(zincDose.id, DoseAction.UNDO)
        // The 21:00 dose keeps its time, status and reminder (AC 3.2.6).
        waitForStatus(zincEvening.id, "Pending")
        assertEquals(ReminderState.PENDING, plan(zincEvening)!!.state)

        // Undo returns the dose to Pending (Overdue, its time has passed) and restores the deducted dose.
        tap(ironDose.id, DoseAction.UNDO)
        waitForStatus(ironDose.id, "Overdue")
        waitForActions(ironDose.id, DoseAction.TAKEN, DoseAction.SKIP, DoseAction.REMIND_LATER)
        assertEquals(DoseStatus.PENDING, reload(ironDose).status)
        assertEquals(3, count(iron))
        assertEquals(ReminderState.CANCELLED, plan(ironDose)!!.state) // the old reminder stays cancelled

        // The Skip response's Undo ends 15 minutes after it was recorded; the row stays with its status.
        setNow("2026-12-04T09:19:59")
        waitForActions(zincDose.id, DoseAction.UNDO)
        setNow("2026-12-04T09:20")
        waitForActions(zincDose.id)
        waitForStatus(zincDose.id, "Missed")
    }

    // ---- AC 3.2.2 ----------------------------------------------------------------------------------------------

    @Test
    fun remindLaterKeepsTheDosePendingAndSnoozesItsReminder() {
        val id = seed("Vitamin D", 480, tracked = true, count = 4)
        setNow("2026-12-04T08:10")
        launch()
        val d = dose(id, "2026-12-04", 480)
        tap(d.id, DoseAction.REMIND_LATER)
        waitFor { plan(d)?.kind == ReminderKind.SNOOZED }
        assertEquals(local("2026-12-04T08:25").toEpochMilli(), plan(d)!!.dueAt)
        assertEquals(DoseStatus.PENDING, reload(d).status)
        assertEquals(4, count(id))
        waitForStatus(d.id, "Overdue")
        waitForActions(d.id, DoseAction.TAKEN, DoseAction.SKIP, DoseAction.REMIND_LATER)

        setNow("2026-12-04T08:12")
        tap(d.id, DoseAction.REMIND_LATER)
        waitFor { plan(d)?.dueAt == local("2026-12-04T08:27").toEpochMilli() }
    }

    // ---- Yesterday exception (DESIGN.md section 4.4, AC 3.2.8) ------------------------------------------------

    @Test
    fun aPreviousDayDoseUndoneAfterMidnightShowsUnderYesterdayAsOverdueAndCanBeMarkedAgain() {
        val id = seed("Magnesium", 1200)
        setNow("2026-12-04T23:55")
        launch()
        val d = dose(id, "2026-12-04", 1200)
        tap(d.id, DoseAction.TAKEN)
        waitForStatus(d.id, "Taken")

        setNow("2026-12-05T00:05")
        waitForText("Saturday, 5 December")
        waitFor { inList(TodayTags.row(d.id)) && inYesterday(d.id) }
        waitForActions(d.id, DoseAction.UNDO)

        tap(d.id, DoseAction.UNDO)
        waitForStatus(d.id, "Overdue")
        waitForActions(d.id, DoseAction.TAKEN, DoseAction.SKIP)
        assertTrue(inYesterday(d.id))
        assertTrue(composeRule.onAllNodesWithText("Fri, 4 Dec").fetchSemanticsNodes().isNotEmpty())
        assertEquals(ReminderState.CANCELLED, plan(d)!!.state)

        // Marked again from Yesterday: it stays there after its Undo window, through the day.
        tap(d.id, DoseAction.TAKEN)
        waitForStatus(d.id, "Taken")
        setNow("2026-12-05T00:30")
        waitForActions(d.id)
        waitForStatus(d.id, "Taken")
        assertTrue(inYesterday(d.id))
    }

    @Test
    fun undoOfADoseOlderThanYesterdayRemovesItFromTodayImmediately() {
        val id = seed("Iron", 480)
        setNow("2026-12-05T23:58")
        launch()
        val d = dose(id, "2026-12-04", 480)
        tap(d.id, DoseAction.SKIP) // answered from Yesterday just before the second midnight
        waitForStatus(d.id, "Missed")

        setNow("2026-12-06T00:05")
        waitForText("Sunday, 6 December")
        waitForActions(d.id, DoseAction.UNDO)
        tap(d.id, DoseAction.UNDO)
        waitFor { !inList(TodayTags.row(d.id)) }
        assertEquals(DoseStatus.PENDING, reload(d).status)
    }

    // ---- Undo after a zone change (DESIGN.md section 4.4, AC 3.2.8) -------------------------------------------

    @Test
    fun aWestwardZoneChangeMovesAnAnsweredDoseToTomorrowsPreviewWithoutUndo() {
        val id = seed("Iron", 15) // 00:15 daily
        setNow("2026-12-05T00:20")
        launch()
        val d = dose(id, "2026-12-05", 15)
        tap(d.id, DoseAction.TAKEN)
        waitForActions(d.id, DoseAction.UNDO)

        setNow("2026-12-05T00:30")
        clock.zoneId = ZoneId.of("Europe/London") // 23:30 on Friday: the dose now belongs to tomorrow
        waitForText("Friday, 4 December")
        waitFor { !inList(TodayTags.row(d.id)) }
        assertTrue(!exists(TodayTags.action(d.id, DoseAction.UNDO)))
        assertTrue(!exists(TodayTags.YESTERDAY_SECTION))

        selectStripDate(1)
        waitForText("Saturday, 5 December")
        waitForStatus(d.id, "Taken")
        assertEquals(0, composeRule.onAllNodes(anyAction).fetchSemanticsNodes().size)

        // The command rejects it too, even though the original 15-minute window is still open.
        val result = runBlocking { container.doseRepository.perform(d.id, DoseAction.UNDO, reload(d).responseRevision) }
        assertEquals(DoseCommandResult.UNAVAILABLE, result)
        assertEquals(DoseStatus.TAKEN, reload(d).status)
        assertEquals(ReminderState.CANCELLED, plan(d)!!.state)
    }

    // ---- A failed action write (DESIGN.md section 6) ----------------------------------------------------------

    private fun exec(sql: String) = databaseRule.db.runInTransaction {
        databaseRule.db.openHelper.writableDatabase.execSQL(sql)
    }

    // A real write failure (here a trigger that aborts every dose update, as a full disk would) rolls back: the dose
    // stays Pending with its reminder plan, and Today shows the brief "not saved" message. Once writes work again the
    // same tap is recorded.
    @Test
    fun aFailedActionWriteShowsABriefMessageAndChangesNothing() {
        val magnesium = seed("Magnesium", 480)
        setNow("2026-12-04T09:00")
        launch()
        val d = dose(magnesium, "2026-12-04", 480)
        waitForActions(d.id, DoseAction.TAKEN, DoseAction.SKIP, DoseAction.REMIND_LATER)
        val planBefore = plan(d)
        composeRule.onAllNodesWithText(DOSE_ACTION_SAVE_ERROR).assertCountEquals(0)

        exec("CREATE TRIGGER fail_dose_update BEFORE UPDATE ON doses BEGIN SELECT RAISE(ABORT, 'simulated write failure'); END")
        tap(d.id, DoseAction.TAKEN)

        waitForText(DOSE_ACTION_SAVE_ERROR)
        assertEquals(DoseStatus.PENDING, reload(d).status)
        assertEquals(d.responseRevision, reload(d).responseRevision)
        assertEquals(planBefore, plan(d))
        waitForStatus(d.id, "Overdue")
        waitForActions(d.id, DoseAction.TAKEN, DoseAction.SKIP, DoseAction.REMIND_LATER)

        exec("DROP TRIGGER fail_dose_update")
        tap(d.id, DoseAction.TAKEN)
        waitForStatus(d.id, "Taken")
        assertEquals(DoseStatus.TAKEN, reload(d).status)
    }
}
