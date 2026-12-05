package com.dosely.app.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dosely.app.FakeTimeProvider
import com.dosely.app.domain.DoseAction
import com.dosely.app.domain.ItemCategory
import com.dosely.app.domain.ItemForm
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Supply tracking on a fresh in-memory Room database per test (DESIGN.md sections 6, 7 and 9): the single manual
 * count command and its revision rules, Undo after manual edits and tracking toggles, and Low stock transitions
 * (AC 4.2.3, 4.3.1, 4.3.3, 4.4.1-4.4.3). A transition persists one durable PENDING stock alert event; posting it on
 * Android is step 7.
 */
@RunWith(AndroidJUnit4::class)
class StockCommandsTest {

    private val zone: ZoneId = ZoneId.of("Europe/Bratislava")
    private lateinit var db: DoselyDatabase
    private lateinit var clock: FakeTimeProvider
    private lateinit var stock: StockRepository
    private lateinit var items: ItemRepository
    private lateinit var doses: DoseRepository

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, DoselyDatabase::class.java).build()
        clock = FakeTimeProvider(local("2026-12-04T05:00"), zone)
        stock = StockRepository(db, clock)
        items = ItemRepository(db, clock, ScheduleReconciler(db, clock), stock)
        doses = DoseRepository(db, clock, stock)
    }

    @After
    fun tearDown() = db.close()

    // ---- helpers -------------------------------------------------------------------------------------------

    private fun local(text: String): Instant = LocalDateTime.parse(text).atZone(zone).toInstant()

    private fun setNow(text: String) {
        clock.instant = local(text)
    }

    private fun form(
        vararg times: Int,
        tracked: Boolean = true,
        count: Int = 5,
        threshold: Int = 3,
        countEdited: Boolean = false,
        thresholdEdited: Boolean = false,
        reminders: Boolean = true,
    ) = ItemForm(
        name = "Iron",
        category = ItemCategory.SUPPLEMENT,
        dailyTimes = times.toList(),
        remindersEnabled = reminders,
        supplyTrackingEnabled = tracked,
        remainingCount = count.toString(),
        lowStockThreshold = threshold.toString(),
        remainingCountEdited = countEdited,
        lowStockThresholdEdited = thresholdEdited,
    )

    private suspend fun create(form: ItemForm): Long = (items.createItem(form) as ItemSaveResult.Saved).id

    private suspend fun update(id: Long, form: ItemForm) = assertEquals(ItemSaveResult.Saved(id), items.updateItem(id, form))

    private suspend fun item(id: Long) = db.itemDao().getItem(id)!!

    private suspend fun events(id: Long) = db.stockDao().getAlertEvents(id)

    private suspend fun dose(id: Long, minute: Int, date: String = "2026-12-04"): DoseEntity =
        db.doseDao().getDoses(id).single { it.originalDate == date && it.minuteOfDay == minute }

    private suspend fun act(dose: DoseEntity, action: DoseAction): DoseCommandResult =
        doses.perform(dose.id, action, db.doseDao().getDose(dose.id)!!.responseRevision)

    // ---- the single stock update command (DESIGN.md section 7, AC 4.2.3) -------------------------------------

    @Test
    fun manualCountUpdateSavesTheCountAndAdvancesTheRevisionEvenForTheSameValue() = runBlocking {
        val id = create(form(tracked = true, count = 10, threshold = 2))
        assertEquals(0L, item(id).manualCountRevision)

        assertEquals(StockUpdateResult.SAVED, stock.updateRemainingCount(id, 7))
        assertEquals(7, item(id).remainingCount)
        assertEquals(1L, item(id).manualCountRevision)

        // An explicit save of the same count is still a committed manual update.
        assertEquals(StockUpdateResult.SAVED, stock.updateRemainingCount(id, 7))
        assertEquals(7, item(id).remainingCount)
        assertEquals(2L, item(id).manualCountRevision)
        assertEquals(2, item(id).lowStockThreshold)
        assertTrue(item(id).supplyTrackingEnabled)

        // Zero is valid; a negative count is rejected without a write.
        assertEquals(StockUpdateResult.SAVED, stock.updateRemainingCount(id, 0))
        assertEquals(StockUpdateResult.INVALID, stock.updateRemainingCount(id, -1))
        assertEquals(0, item(id).remainingCount)
        assertEquals(3L, item(id).manualCountRevision)
    }

    @Test
    fun manualCountUpdateIsRejectedForUntrackedAndMissingItems() = runBlocking {
        val id = create(form(tracked = true, count = 10, threshold = 2))
        update(id, form(tracked = false)) // preserves 10 / 2
        val before = item(id)

        assertEquals(StockUpdateResult.NOT_TRACKED, stock.updateRemainingCount(id, 4))
        assertEquals(before, item(id))
        assertEquals(StockUpdateResult.NOT_FOUND, stock.updateRemainingCount(Long.MAX_VALUE, 4))
    }

    @Test
    fun aManualCountUpdateLeavesDoseStatusesUnchanged() = runBlocking {
        val id = create(form(480, 1200, count = 10, threshold = 2))
        setNow("2026-12-04T08:05")
        act(dose(id, 480), DoseAction.TAKEN)
        val taken = dose(id, 480)
        val pending = dose(id, 1200)

        assertEquals(StockUpdateResult.SAVED, stock.updateRemainingCount(id, 30))

        assertEquals(taken, dose(id, 480))
        assertEquals(pending, dose(id, 1200))
        assertEquals(30, item(id).remainingCount)
    }

    // User-confirmed rule: the first manual entry of a count advances the revision; toggling tracking off and on
    // with the count unchanged does not. The form, Item Details and Refills all follow the same rule.
    @Test
    fun theFormFollowsTheSameRevisionRulesAsTheStockCommand() = runBlocking {
        val id = create(form(tracked = false))
        assertEquals(0L, item(id).manualCountRevision)

        update(id, form(tracked = true, count = 8, countEdited = true, thresholdEdited = true)) // first entry
        assertEquals(8, item(id).remainingCount)
        assertEquals(1L, item(id).manualCountRevision)

        update(id, form(tracked = false))
        update(id, form(tracked = true, count = 8)) // re-enabled, preloaded and unedited
        assertEquals(1L, item(id).manualCountRevision)

        update(id, form(tracked = true, count = 8, threshold = 4, thresholdEdited = true)) // threshold only
        assertEquals(1L, item(id).manualCountRevision)
        assertEquals(4, item(id).lowStockThreshold)

        update(id, form(tracked = true, count = 8, countEdited = true)) // same value, explicitly saved
        assertEquals(2L, item(id).manualCountRevision)

        assertEquals(StockUpdateResult.SAVED, stock.updateRemainingCount(id, 8))
        assertEquals(3L, item(id).manualCountRevision)
    }

    // ---- Undo after manual edits and tracking toggles (AC 4.3.3) --------------------------------------------

    @Test
    fun undoAfterARefillsCountUpdateKeepsTheManualCount() = runBlocking {
        val id = create(form(480, count = 5, threshold = 1))
        setNow("2026-12-04T08:00")
        act(dose(id, 480), DoseAction.TAKEN)
        assertEquals(4, item(id).remainingCount)

        setNow("2026-12-04T08:05")
        assertEquals(StockUpdateResult.SAVED, stock.updateRemainingCount(id, 30))
        assertEquals(DoseCommandResult.APPLIED, act(dose(id, 480), DoseAction.UNDO))

        assertEquals(DoseStatus.PENDING, dose(id, 480).status)
        assertEquals(30, item(id).remainingCount) // manual save wins
    }

    @Test
    fun undoAfterTurningTrackingOffAndOnWithoutACountEditRestoresOneDose() = runBlocking {
        val id = create(form(480, count = 5, threshold = 1))
        setNow("2026-12-04T08:00")
        act(dose(id, 480), DoseAction.TAKEN)

        setNow("2026-12-04T08:03")
        update(id, form(480, tracked = false))
        update(id, form(480, tracked = true, count = 5)) // the stale preloaded draft is not an edit
        assertEquals(4, item(id).remainingCount)
        assertEquals(DoseCommandResult.APPLIED, act(dose(id, 480), DoseAction.UNDO))

        assertEquals(5, item(id).remainingCount)
        assertTrue(item(id).supplyTrackingEnabled)
    }

    @Test
    fun undoWhileTrackingIsOffRestoresThePreservedCountWithoutEnablingTracking() = runBlocking {
        val id = create(form(480, count = 5, threshold = 1))
        setNow("2026-12-04T08:00")
        act(dose(id, 480), DoseAction.TAKEN)
        update(id, form(480, tracked = false))

        assertEquals(DoseCommandResult.APPLIED, act(dose(id, 480), DoseAction.UNDO))
        assertEquals(5, item(id).remainingCount)
        assertFalse(item(id).supplyTrackingEnabled)
        assertTrue(events(id).isEmpty())
    }

    @Test
    fun undoAfterTheFirstManualEntryRestoresOnlyDeductionsMadeAfterIt() = runBlocking {
        val id = create(form(480, 1200, tracked = false))
        setNow("2026-12-04T08:00")
        act(dose(id, 480), DoseAction.TAKEN) // untracked: nothing to deduct

        setNow("2026-12-04T08:02")
        update(id, form(480, 1200, tracked = true, count = 6, threshold = 1, countEdited = true, thresholdEdited = true))
        assertEquals(1L, item(id).manualCountRevision)
        act(dose(id, 1200), DoseAction.TAKEN) // early; deducts with snapshot 1
        assertEquals(5, item(id).remainingCount)

        assertEquals(DoseCommandResult.APPLIED, act(dose(id, 480), DoseAction.UNDO))
        assertEquals(5, item(id).remainingCount) // that response deducted nothing
        assertEquals(DoseCommandResult.APPLIED, act(dose(id, 1200), DoseAction.UNDO))
        assertEquals(6, item(id).remainingCount)
    }

    @Test
    fun undoOfATakenAtZeroLeavesTheCountAtZero() = runBlocking {
        val id = create(form(480, count = 0, threshold = 0))
        setNow("2026-12-04T08:00")
        act(dose(id, 480), DoseAction.TAKEN)
        assertEquals(0, item(id).remainingCount)
        assertEquals(DoseCommandResult.APPLIED, act(dose(id, 480), DoseAction.UNDO))
        assertEquals(0, item(id).remainingCount)
    }

    // ---- Low stock transitions (DESIGN.md section 7, AC 4.4.1-4.4.3) -----------------------------------------

    @Test
    fun aCountChangeFromFiveToThreeAtThresholdThreeRecordsOneEventAndMovingWithinLowStockRecordsNoMore() = runBlocking {
        val id = create(form(480, count = 5, threshold = 3))
        assertTrue(events(id).isEmpty())

        setNow("2026-12-04T06:00")
        stock.updateRemainingCount(id, 3)
        val first = events(id).single()
        assertEquals(StockAlertState.PENDING, first.state)
        assertEquals(local("2026-12-04T06:00").toEpochMilli(), first.createdAt)

        // Still Low stock, including at zero: no repeat (AC 4.4.3).
        stock.updateRemainingCount(id, 2)
        stock.updateRemainingCount(id, 0)
        stock.updateRemainingCount(id, 3)
        assertEquals(1, events(id).size)

        // Leaving Low stock withdraws the alert: the still pending event is discarded (DESIGN.md section 7, step 7).
        stock.updateRemainingCount(id, 20)
        assertTrue(events(id).isEmpty())
        // Re-entering Low stock is a new qualification with its own event.
        stock.updateRemainingCount(id, 1)
        assertNotEquals(first.id, events(id).single().id)
    }

    @Test
    fun addingAScheduleToATrackedItemAtTwoWithThresholdThreeRecordsOneEvent() = runBlocking {
        val id = create(form(count = 2, threshold = 3)) // tracked, no schedule: not Low stock
        assertTrue(events(id).isEmpty())

        update(id, form(480, count = 2, threshold = 3))
        assertEquals(1, events(id).size)
        update(id, form(480, 1200, count = 2, threshold = 3)) // still qualifies
        assertEquals(1, events(id).size)

        // Removing the schedule leaves Low stock and discards the pending event (DESIGN.md section 7, step 7); a later
        // schedule qualifies again with a new event.
        val first = events(id).single()
        update(id, form(count = 2, threshold = 3))
        assertTrue(events(id).isEmpty())
        update(id, form(600, count = 2, threshold = 3))
        assertNotEquals(first.id, events(id).single().id)
    }

    @Test
    fun raisingTheThresholdFromThreeToFiveForAScheduledItemAtFourRecordsOneEvent() = runBlocking {
        val id = create(form(480, count = 4, threshold = 3))
        assertTrue(events(id).isEmpty())

        update(id, form(480, count = 4, threshold = 5, thresholdEdited = true))
        assertEquals(1, events(id).size)
        update(id, form(480, count = 4, threshold = 6, thresholdEdited = true))
        assertEquals(1, events(id).size)
    }

    @Test
    fun atThresholdZeroTheFirstDropToZeroRecordsAnEvent() = runBlocking {
        val id = create(form(480, 1200, count = 1, threshold = 0))
        setNow("2026-12-04T08:00")
        assertTrue(events(id).isEmpty())

        act(dose(id, 480), DoseAction.TAKEN)
        assertEquals(0, item(id).remainingCount)
        assertEquals(1, events(id).size)
        act(dose(id, 1200), DoseAction.TAKEN) // Taken at zero: no deduction, no repeat
        assertEquals(1, events(id).size)
    }

    @Test
    fun takenIntoLowStockRecordsAnEventAndUndoOutOfItLetsTheNextTakenAlertAgain() = runBlocking {
        val id = create(form(480, 1200, count = 4, threshold = 3))
        setNow("2026-12-04T08:00")

        act(dose(id, 480), DoseAction.TAKEN)
        assertEquals(3, item(id).remainingCount)
        assertEquals(1, events(id).size)

        // Undo restores 4: the item leaves Low stock, Undo records no event and the still pending one is discarded
        // (DESIGN.md section 7, step 7).
        assertEquals(DoseCommandResult.APPLIED, act(dose(id, 480), DoseAction.UNDO))
        assertEquals(4, item(id).remainingCount)
        assertTrue(events(id).isEmpty())

        // A new Taken is a new qualification; Skip, Remind later and a further Taken in Low stock are not.
        act(dose(id, 480), DoseAction.TAKEN)
        assertEquals(1, events(id).size)
        act(dose(id, 1200), DoseAction.SKIP)
        assertEquals(DoseCommandResult.APPLIED, act(dose(id, 1200), DoseAction.UNDO))
        act(dose(id, 1200), DoseAction.TAKEN)
        assertEquals(2, item(id).remainingCount)
        assertEquals(1, events(id).size)
    }

    @Test
    fun skipAndRemindLaterLeaveTheCountAndRecordNoEvent() = runBlocking {
        val id = create(form(480, 1200, count = 4, threshold = 4)) // qualifies at creation
        assertEquals(1, events(id).size)
        update(id, form(480, 1200, count = 5, countEdited = true, threshold = 4)) // leaves Low stock
        assertTrue(events(id).isEmpty()) // the pending event is discarded (DESIGN.md section 7, step 7)
        setNow("2026-12-04T08:00")

        act(dose(id, 480), DoseAction.REMIND_LATER)
        act(dose(id, 480), DoseAction.SKIP)
        assertEquals(5, item(id).remainingCount)
        assertTrue(events(id).isEmpty())
    }

    @Test
    fun creatingAnItemThatAlreadyQualifiesRecordsOneEventWhateverTheReminderSetting() = runBlocking {
        val remindersOff = create(form(480, count = 1, threshold = 3, reminders = false))
        val remindersOn = create(form(480, count = 3, threshold = 3))
        val unscheduled = create(form(count = 1, threshold = 3))
        val untracked = create(form(480, tracked = false, count = 1, threshold = 3))
        val above = create(form(480, count = 4, threshold = 3))

        assertEquals(1, events(remindersOff).size)
        assertEquals(1, events(remindersOn).size)
        assertTrue(events(unscheduled).isEmpty())
        assertTrue(events(untracked).isEmpty())
        assertTrue(events(above).isEmpty())
    }

    @Test
    fun turningTrackingBackOnWhileAtOrBelowTheThresholdIsANewQualification() = runBlocking {
        val id = create(form(480, count = 2, threshold = 3))
        assertEquals(1, events(id).size)

        val first = events(id).single()
        // Tracking off leaves Low stock: the pending event is discarded (DESIGN.md section 7, step 7).
        update(id, form(480, tracked = false))
        assertTrue(events(id).isEmpty())
        update(id, form(480, tracked = true, count = 2, threshold = 3))
        assertNotEquals(first.id, events(id).single().id)
    }

    @Test
    fun simultaneousTakenCommandsRecordAtMostOneEvent() = runBlocking {
        val id = create(form(480, count = 4, threshold = 3))
        setNow("2026-12-04T08:05")
        val target = dose(id, 480)

        val results = (1..4).map { async(Dispatchers.Default) { doses.perform(target.id, DoseAction.TAKEN, 0) } }.awaitAll()

        assertEquals(1, results.count { it == DoseCommandResult.APPLIED })
        assertEquals(3, item(id).remainingCount)
        assertEquals(1, events(id).size)
    }

    @Test
    fun simultaneousCountUpdatesFromTwoScreensAreSerializedAndEachAdvancesTheRevision() = runBlocking {
        val id = create(form(480, count = 10, threshold = 3))

        listOf(2, 7).map { value -> async(Dispatchers.Default) { stock.updateRemainingCount(id, value) } }.awaitAll()

        assertEquals(2L, item(id).manualCountRevision)
        val count = item(id).remainingCount
        assertTrue(count == 2 || count == 7)
        // Either order enters Low stock (2 <= 3) exactly once. 10 -> 7 -> 2 ends in Low stock with one event;
        // 10 -> 2 -> 7 leaves it again, which withdraws the pending event (DESIGN.md section 7, step 7).
        assertEquals(if (count == 2) 1 else 0, events(id).size)
    }

    // The alert event is written inside the same transaction as the change that caused it: if the event cannot be
    // stored, the count change rolls back with it, and a Taken that would alert is not recorded either.
    @Test
    fun aFailedEventWriteRollsBackTheWholeTransaction() = runBlocking {
        val id = create(form(480, count = 4, threshold = 3))
        val before = item(id)
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER fail_alert_insert BEFORE INSERT ON stock_alert_events BEGIN SELECT RAISE(ABORT, 'simulated'); END",
        )

        assertTrue(runCatching { stock.updateRemainingCount(id, 1) }.isFailure)
        assertEquals(before, item(id))
        setNow("2026-12-04T08:00")
        val pending = dose(id, 480)
        assertTrue(runCatching { act(pending, DoseAction.TAKEN) }.isFailure)
        assertEquals(pending, dose(id, 480))
        assertEquals(4, item(id).remainingCount)

        db.openHelper.writableDatabase.execSQL("DROP TRIGGER fail_alert_insert")
        assertEquals(DoseCommandResult.APPLIED, act(pending, DoseAction.TAKEN))
        assertEquals(3, item(id).remainingCount)
        assertEquals(1, events(id).size)
    }

    @Test
    fun aRejectedSaveRecordsNoEventAndChangesNothing() = runBlocking {
        val id = create(form(480, count = 5, threshold = 3))
        val before = item(id)

        val invalid = items.updateItem(id, form(480, count = -1, countEdited = true))
        assertTrue(invalid is ItemSaveResult.Invalid)
        assertEquals(StockUpdateResult.INVALID, stock.updateRemainingCount(id, -2))

        assertEquals(before, item(id))
        assertTrue(events(id).isEmpty())
    }
}
