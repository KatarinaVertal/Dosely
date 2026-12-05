package com.dosely.app.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dosely.app.FakeTimeProvider
import com.dosely.app.domain.DoseAction
import com.dosely.app.domain.DoseDisplayStatus
import com.dosely.app.domain.ItemCategory
import com.dosely.app.domain.ItemForm
import com.dosely.app.domain.TodayProjection
import com.dosely.app.domain.TodayProjector
import com.dosely.app.domain.TodayRow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * The shared dose commands on a fresh in-memory Room database per test (DESIGN.md sections 4.3, 4.4, 6 and 9;
 * AC 3.1.4, AC 3.2.1-3.2.8 and the command side of AC 4.3.1-4.3.3). The clock is a fake that each test moves.
 */
@RunWith(AndroidJUnit4::class)
class DoseCommandsTest {

    private val zone: ZoneId = ZoneId.of("Europe/Bratislava")
    private lateinit var db: DoselyDatabase
    private lateinit var clock: FakeTimeProvider
    private lateinit var reconciler: ScheduleReconciler
    private lateinit var items: ItemRepository
    private lateinit var doses: DoseRepository

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, DoselyDatabase::class.java).build()
        clock = FakeTimeProvider(local("2026-12-04T05:00"), zone)
        reconciler = ScheduleReconciler(db, clock)
        items = ItemRepository(db, clock, reconciler)
        doses = DoseRepository(db, clock)
    }

    @After
    fun tearDown() = db.close()

    // ---- helpers -------------------------------------------------------------------------------------------

    private fun local(text: String, z: ZoneId = zone): Instant = LocalDateTime.parse(text).atZone(z).toInstant()

    private fun setNow(text: String) {
        clock.instant = local(text)
    }

    private fun form(
        vararg times: Int,
        reminders: Boolean = true,
        tracked: Boolean = false,
        count: Int = 5,
        countEdited: Boolean = false,
    ) = ItemForm(
        name = "Vitamin D",
        category = ItemCategory.SUPPLEMENT,
        dailyTimes = times.toList(),
        remindersEnabled = reminders,
        supplyTrackingEnabled = tracked,
        remainingCount = if (tracked) count.toString() else "",
        lowStockThreshold = if (tracked) "1" else "",
        remainingCountEdited = countEdited,
    )

    private suspend fun create(form: ItemForm): Long = (items.createItem(form) as ItemSaveResult.Saved).id

    private suspend fun update(id: Long, form: ItemForm) = assertEquals(ItemSaveResult.Saved(id), items.updateItem(id, form))

    private suspend fun slot(id: Long, date: String, minute: Int): DoseEntity =
        db.doseDao().getDoses(id).single { it.originalDate == date && it.minuteOfDay == minute }

    private suspend fun reload(dose: DoseEntity): DoseEntity = db.doseDao().getDose(dose.id)!!

    private suspend fun plan(dose: DoseEntity) = db.doseDao().getReminder(dose.id)

    private suspend fun item(id: Long) = db.itemDao().getItem(id)!!

    /** Sends [action] with the dose's current response revision, as a freshly projected Today card does. */
    private suspend fun act(dose: DoseEntity, action: DoseAction): DoseCommandResult =
        doses.perform(dose.id, action, reload(dose).responseRevision)

    private suspend fun today(): TodayProjection {
        val now = clock.now()
        val occurrences = doses.observeTodayOccurrences(TodayProjector.queryWindow(now, clock.zone())).first()
        return TodayProjector.project(occurrences, now, clock.zone(), null)
    }

    private fun TodayProjection.find(dose: DoseEntity): TodayRow? = (rows + yesterdayRows).singleOrNull { it.doseId == dose.id }

    // ---- AC 3.2.1 / 3.2.6 / 4.3.1: Taken and Skip ---------------------------------------------------------

    @Test
    fun takenRecordsTheResponseDeductsOnceAndCancelsOnlyItsPlan() = runBlocking {
        val id = create(form(480, 1200, tracked = true, count = 5))
        setNow("2026-12-04T07:00")
        val morning = slot(id, "2026-12-04", 480)
        val evening = slot(id, "2026-12-04", 1200)
        val eveningPlan = plan(evening)

        // Taken is available before the scheduled time (AC 3.2.2).
        assertEquals(DoseCommandResult.APPLIED, act(morning, DoseAction.TAKEN))

        val taken = reload(morning)
        assertEquals(DoseStatus.TAKEN, taken.status)
        assertEquals(local("2026-12-04T07:00").toEpochMilli(), taken.respondedAt)
        assertEquals("2026-12-04", taken.responseLocalDate)
        assertEquals(1L, taken.responseRevision)
        assertTrue(taken.stockDeducted)
        assertEquals(item(id).manualCountRevision, taken.manualCountRevisionAtResponse)
        assertEquals(4, item(id).remainingCount)
        assertEquals(ReminderState.CANCELLED, plan(morning)!!.state)
        assertEquals(2L, plan(morning)!!.planRevision)
        // The other dose is untouched (AC 3.2.6).
        assertEquals(evening, reload(evening))
        assertEquals(eveningPlan, plan(evening))

        // A repeated request with the old revision is stale; one with the new revision is no longer eligible.
        assertEquals(DoseCommandResult.STALE, doses.perform(morning.id, DoseAction.TAKEN, 0))
        assertEquals(DoseCommandResult.UNAVAILABLE, doses.perform(morning.id, DoseAction.TAKEN, 1))
        assertEquals(DoseCommandResult.UNAVAILABLE, doses.perform(morning.id, DoseAction.SKIP, 1))
        assertEquals(4, item(id).remainingCount)
        assertEquals(taken, reload(morning))
    }

    @Test
    fun simultaneousTakenCommandsDeductAtMostOnce() = runBlocking {
        val id = create(form(480, tracked = true, count = 3))
        setNow("2026-12-04T08:05")
        val dose = slot(id, "2026-12-04", 480)

        val results = (1..4).map { async(Dispatchers.Default) { doses.perform(dose.id, DoseAction.TAKEN, 0) } }.awaitAll()

        assertEquals(1, results.count { it == DoseCommandResult.APPLIED })
        assertEquals(3, results.count { it == DoseCommandResult.STALE })
        assertEquals(2, item(id).remainingCount)
        assertEquals(1L, reload(dose).responseRevision)
    }

    @Test
    fun skipRecordsMissedWithoutChangingTheCountOrTheOtherDose() = runBlocking {
        val id = create(form(360, 1320, tracked = true, count = 5))
        setNow("2026-12-04T06:30")
        val early = slot(id, "2026-12-04", 360)
        val late = slot(id, "2026-12-04", 1320)
        val latePlan = plan(late)

        assertEquals(DoseCommandResult.APPLIED, act(early, DoseAction.SKIP))

        val skipped = reload(early)
        assertEquals(DoseStatus.MISSED, skipped.status)
        assertEquals(local("2026-12-04T06:30").toEpochMilli(), skipped.respondedAt)
        assertEquals(1L, skipped.responseRevision)
        assertFalse(skipped.stockDeducted)
        assertNull(skipped.manualCountRevisionAtResponse)
        assertEquals(5, item(id).remainingCount)
        assertEquals(ReminderState.CANCELLED, plan(early)!!.state)
        assertEquals(late, reload(late))
        assertEquals(latePlan, plan(late))
    }

    @Test
    fun takenWithTrackingOffOrAtZeroRecordsTheResponseWithoutADeduction() = runBlocking {
        val untracked = create(form(480))
        val empty = create(form(480, tracked = true, count = 0))
        setNow("2026-12-04T08:00")

        assertEquals(DoseCommandResult.APPLIED, act(slot(untracked, "2026-12-04", 480), DoseAction.TAKEN))
        assertEquals(DoseCommandResult.APPLIED, act(slot(empty, "2026-12-04", 480), DoseAction.TAKEN))

        for (id in listOf(untracked, empty)) {
            val dose = slot(id, "2026-12-04", 480)
            assertEquals(DoseStatus.TAKEN, dose.status)
            assertFalse(dose.stockDeducted)
            assertNull(dose.manualCountRevisionAtResponse)
        }
        assertNull(item(untracked).remainingCount)
        assertEquals(0, item(empty).remainingCount)
    }

    @Test
    fun takenAndSkipAreRejectedForPreviewAndOlderDoses() = runBlocking {
        setNow("2026-12-02T05:00")
        val id = create(form(480))
        setNow("2026-12-04T10:00")
        reconciler.reconcileAll()

        assertEquals(DoseCommandResult.UNAVAILABLE, act(slot(id, "2026-12-05", 480), DoseAction.TAKEN))
        assertEquals(DoseCommandResult.UNAVAILABLE, act(slot(id, "2026-12-02", 480), DoseAction.SKIP))
        assertEquals(DoseCommandResult.APPLIED, act(slot(id, "2026-12-03", 480), DoseAction.SKIP)) // Yesterday
        assertEquals(DoseCommandResult.UNAVAILABLE, doses.perform(Long.MAX_VALUE, DoseAction.TAKEN, 0))
    }

    // ---- AC 3.2.2 / 3.2.3 / 4.3.2: Remind later -------------------------------------------------------------

    @Test
    fun remindLaterReplacesThePlanWithASnoozeDueFifteenMinutesAfterTheLastAction() = runBlocking {
        val id = create(form(480, tracked = true, count = 5))
        val dose = slot(id, "2026-12-04", 480)
        assertEquals(1L, plan(dose)!!.planRevision)

        setNow("2026-12-04T07:59")
        assertEquals(DoseCommandResult.UNAVAILABLE, act(dose, DoseAction.REMIND_LATER)) // before its time

        setNow("2026-12-04T08:00")
        assertEquals(DoseCommandResult.APPLIED, act(dose, DoseAction.REMIND_LATER))
        assertEquals(
            DoseReminderEntity(dose.id, ReminderKind.SNOOZED, local("2026-12-04T08:15").toEpochMilli(), 2, ReminderState.PENDING),
            plan(dose),
        )

        setNow("2026-12-04T08:07")
        assertEquals(DoseCommandResult.APPLIED, act(dose, DoseAction.REMIND_LATER))
        assertEquals(
            DoseReminderEntity(dose.id, ReminderKind.SNOOZED, local("2026-12-04T08:22").toEpochMilli(), 3, ReminderState.PENDING),
            plan(dose),
        )
        assertEquals(1, db.doseDao().getReminders(id).count { it.kind == ReminderKind.SNOOZED })
        assertEquals(DoseStatus.PENDING, reload(dose).status)
        assertEquals(0L, reload(dose).responseRevision)
        assertEquals(5, item(id).remainingCount)

        // A notification action carrying an obsolete plan revision is stale; the current one is accepted.
        assertEquals(DoseCommandResult.STALE, doses.perform(dose.id, DoseAction.REMIND_LATER, 0, expectedPlanRevision = 2))
        assertEquals(DoseCommandResult.APPLIED, doses.perform(dose.id, DoseAction.REMIND_LATER, 0, expectedPlanRevision = 3))
        assertEquals(4L, plan(dose)!!.planRevision)
    }

    @Test
    fun remindLaterNeedsRemindersOnAScheduleAndTheCurrentDate() = runBlocking {
        val off = create(form(480, reminders = false))
        val removed = create(form(480, 1200))
        val recovered = create(form(480))
        setNow("2026-12-04T09:00")
        update(removed, form())
        assertEquals(DoseCommandResult.UNAVAILABLE, act(slot(off, "2026-12-04", 480), DoseAction.REMIND_LATER))
        assertEquals(DoseCommandResult.UNAVAILABLE, act(slot(removed, "2026-12-04", 480), DoseAction.REMIND_LATER))
        // Taken and Skip stay available for both (AC 3.2.3).
        assertEquals(DoseCommandResult.APPLIED, act(slot(off, "2026-12-04", 480), DoseAction.SKIP))
        assertEquals(DoseCommandResult.APPLIED, act(slot(removed, "2026-12-04", 480), DoseAction.TAKEN))

        // A previous-day dose offers only Taken and Skip, also after a snooze set before midnight (AC 3.2.3, 3.2.4).
        setNow("2026-12-04T23:50")
        val late = slot(recovered, "2026-12-04", 480)
        assertEquals(DoseCommandResult.APPLIED, act(late, DoseAction.REMIND_LATER))
        assertEquals(local("2026-12-05T00:05").toEpochMilli(), plan(late)!!.dueAt)
        setNow("2026-12-05T00:05")
        val nextDay = slot(recovered, "2026-12-05", 480)
        val nextDayPlan = plan(nextDay)
        assertEquals(DoseCommandResult.UNAVAILABLE, act(late, DoseAction.REMIND_LATER))
        assertEquals(DoseCommandResult.APPLIED, act(late, DoseAction.TAKEN))
        assertEquals(DoseStatus.TAKEN, reload(late).status)
        assertEquals(DoseStatus.PENDING, reload(nextDay).status)
        assertEquals(nextDayPlan, plan(nextDay))
    }

    @Test
    fun remindLaterCreatesASnoozedPlanForADoseWithoutOne() = runBlocking {
        val id = create(form(480, reminders = false)) // reminders off: no plans
        setNow("2026-12-04T08:10")
        update(id, form(480)) // on again after 08:00: the elapsed dose gets no plan
        val dose = slot(id, "2026-12-04", 480)
        assertNull(plan(dose))
        assertEquals(DoseCommandResult.APPLIED, act(dose, DoseAction.REMIND_LATER))
        assertEquals(
            DoseReminderEntity(dose.id, ReminderKind.SNOOZED, local("2026-12-04T08:25").toEpochMilli(), 1, ReminderState.PENDING),
            plan(dose),
        )
    }

    // ---- AC 3.2.7 / 3.2.8 / 4.3.3: Undo ----------------------------------------------------------------------

    @Test
    fun undoWithinTheWindowRestoresPendingAndOneDoseAndKeepsThePlanCancelled() = runBlocking {
        val id = create(form(480, tracked = true, count = 5))
        val dose = slot(id, "2026-12-04", 480)
        setNow("2026-12-04T08:02")
        assertEquals(DoseCommandResult.APPLIED, act(dose, DoseAction.TAKEN))
        val cancelled = plan(dose)
        assertEquals(4, item(id).remainingCount)

        setNow("2026-12-04T08:16:59")
        assertEquals(DoseCommandResult.STALE, doses.perform(dose.id, DoseAction.UNDO, 0))
        assertEquals(DoseCommandResult.APPLIED, act(dose, DoseAction.UNDO))

        val undone = reload(dose)
        assertEquals(DoseStatus.PENDING, undone.status)
        assertNull(undone.respondedAt)
        assertNull(undone.responseLocalDate)
        assertEquals(2L, undone.responseRevision)
        assertFalse(undone.stockDeducted)
        assertNull(undone.manualCountRevisionAtResponse)
        assertEquals(5, item(id).remainingCount)
        assertEquals(cancelled, plan(dose))
        assertEquals(DoseDisplayStatus.OVERDUE, today().find(dose)!!.status)
        // An older intent from before the Undo cannot mutate the newly pending dose.
        assertEquals(DoseCommandResult.STALE, doses.perform(dose.id, DoseAction.TAKEN, 1))
        assertEquals(DoseCommandResult.UNAVAILABLE, act(dose, DoseAction.UNDO))

        // The dose can be answered again; Remind later is available again as well (AC 3.2.8).
        assertEquals(DoseCommandResult.APPLIED, act(dose, DoseAction.REMIND_LATER))
        assertEquals(ReminderKind.SNOOZED, plan(dose)!!.kind)
        assertEquals(DoseCommandResult.APPLIED, act(dose, DoseAction.SKIP))
        assertEquals(5, item(id).remainingCount)
        assertEquals(DoseCommandResult.APPLIED, act(dose, DoseAction.UNDO))
        assertEquals(5, item(id).remainingCount) // undoing Skip leaves the count unchanged
    }

    @Test
    fun undoIsRejectedOnceTheWindowHasEnded() = runBlocking {
        val id = create(form(480, tracked = true, count = 5))
        val dose = slot(id, "2026-12-04", 480)
        setNow("2026-12-04T08:02")
        act(dose, DoseAction.TAKEN)
        val answered = reload(dose)

        setNow("2026-12-04T08:17")
        assertEquals(DoseCommandResult.UNAVAILABLE, act(dose, DoseAction.UNDO))
        assertEquals(answered, reload(dose))
        assertEquals(4, item(id).remainingCount)
        val row = today().find(dose)!!
        assertEquals(DoseDisplayStatus.TAKEN, row.status)
        assertTrue(row.actions.isEmpty())
    }

    @Test
    fun undoAfterAManualCountUpdateKeepsTheCountAndUndoWhileUntrackedRestoresThePreservedCount() = runBlocking {
        val edited = create(form(480, tracked = true, count = 5))
        val untracked = create(form(480, tracked = true, count = 5))
        setNow("2026-12-04T08:00")
        act(slot(edited, "2026-12-04", 480), DoseAction.TAKEN)
        act(slot(untracked, "2026-12-04", 480), DoseAction.TAKEN)

        setNow("2026-12-04T08:05")
        update(edited, form(480, tracked = true, count = 4, countEdited = true)) // manual save of the same count
        update(untracked, form(480)) // tracking off preserves the count
        assertEquals(DoseCommandResult.APPLIED, act(slot(edited, "2026-12-04", 480), DoseAction.UNDO))
        assertEquals(DoseCommandResult.APPLIED, act(slot(untracked, "2026-12-04", 480), DoseAction.UNDO))

        assertEquals(4, item(edited).remainingCount) // manual save wins
        assertEquals(5, item(untracked).remainingCount)
        assertFalse(item(untracked).supplyTrackingEnabled)
    }

    // ---- Yesterday exception (DESIGN.md section 4.4, AC 3.2.8) ----------------------------------------------

    @Test
    fun aPreviousDayDoseUndoneAfterMidnightIsOverdueUnderYesterdayAndCanBeMarkedAgain() = runBlocking {
        val id = create(form(1200, tracked = true, count = 5))
        val dose = slot(id, "2026-12-04", 1200)
        setNow("2026-12-04T23:55")
        assertEquals(DoseCommandResult.APPLIED, act(dose, DoseAction.TAKEN))
        assertEquals(4, item(id).remainingCount)

        setNow("2026-12-05T00:05")
        reconciler.reconcileAll() // the midnight pass
        assertEquals(listOf(DoseAction.UNDO), today().find(dose)!!.actions)
        assertEquals(DoseCommandResult.APPLIED, act(dose, DoseAction.UNDO))

        val row = today().yesterdayRows.single { it.doseId == dose.id }
        assertEquals(DoseDisplayStatus.OVERDUE, row.status)
        assertEquals(listOf(DoseAction.TAKEN, DoseAction.SKIP), row.actions)
        assertEquals("2026-12-04", row.originalDate.toString())
        assertEquals(1200, row.minuteOfDay)
        assertEquals(5, item(id).remainingCount)
        assertEquals(ReminderState.CANCELLED, plan(dose)!!.state)

        // The original reminder stays cancelled after reminders are turned off and on.
        update(id, form(1200, reminders = false, tracked = true))
        update(id, form(1200, tracked = true))
        reconciler.reconcileAll()
        assertEquals(ReminderState.CANCELLED, plan(dose)!!.state)

        // Marked again from Yesterday: it stays there through the day with its new status.
        setNow("2026-12-05T09:00")
        assertEquals(DoseCommandResult.APPLIED, act(dose, DoseAction.SKIP))
        setNow("2026-12-05T23:59")
        assertEquals(DoseDisplayStatus.MISSED, today().yesterdayRows.single { it.doseId == dose.id }.status)
        setNow("2026-12-06T00:00")
        assertNull(today().find(dose))
    }

    @Test
    fun aYesterdayResponseJustBeforeTheSecondMidnightKeepsUndoAndUndoRemovesTheOlderDose() = runBlocking {
        val id = create(form(480, tracked = true, count = 5))
        val dose = slot(id, "2026-12-04", 480)
        setNow("2026-12-05T23:58") // answered from the Yesterday section just before it expires
        assertEquals(DoseCommandResult.APPLIED, act(dose, DoseAction.TAKEN))

        setNow("2026-12-06T00:05")
        val carried = today().yesterdayRows.single { it.doseId == dose.id }
        assertEquals(listOf(DoseAction.UNDO), carried.actions)
        assertEquals(local("2026-12-06T00:13"), carried.undoUntil)

        assertEquals(DoseCommandResult.APPLIED, act(dose, DoseAction.UNDO))
        // Older than yesterday: Pending again, removed from Today, and no longer answerable.
        assertEquals(DoseStatus.PENDING, reload(dose).status)
        assertEquals(5, item(id).remainingCount)
        assertNull(today().find(dose))
        assertEquals(DoseCommandResult.UNAVAILABLE, act(dose, DoseAction.TAKEN))
    }

    @Test
    fun withoutUndoTheYesterdayResponseLeavesAtTheEndOfItsWindow() = runBlocking {
        val id = create(form(480))
        val dose = slot(id, "2026-12-04", 480)
        setNow("2026-12-05T23:58")
        act(dose, DoseAction.SKIP)
        setNow("2026-12-06T00:12:59")
        assertTrue(today().find(dose) != null)
        setNow("2026-12-06T00:13")
        assertNull(today().find(dose))
        assertEquals(DoseCommandResult.UNAVAILABLE, act(dose, DoseAction.UNDO))
    }

    // ---- Undo after a zone change (DESIGN.md section 4.4, AC 3.2.8) ---------------------------------------

    @Test
    fun undoIsRejectedWhileAZoneChangeMovesTheAnsweredDoseToTomorrow() = runBlocking {
        val id = create(form(15, tracked = true, count = 5)) // 00:15 daily
        val dose = slot(id, "2026-12-05", 15)
        setNow("2026-12-05T00:20")
        assertEquals(DoseCommandResult.APPLIED, act(dose, DoseAction.TAKEN))
        val answered = reload(dose)
        val cancelled = plan(dose)

        setNow("2026-12-05T00:30")
        clock.zoneId = ZoneId.of("Europe/London") // 23:30 on 12-04: the dose now belongs to tomorrow
        reconciler.reconcileAll()

        val projection = today()
        assertEquals("2026-12-04", projection.today.toString())
        assertNull(projection.find(dose))
        assertEquals(DoseCommandResult.UNAVAILABLE, act(dose, DoseAction.UNDO))
        assertEquals(answered, reload(dose))
        assertEquals(cancelled, plan(dose))
        assertEquals(4, item(id).remainingCount)

        val occurrences = doses.observeTodayOccurrences(TodayProjector.queryWindow(clock.now(), clock.zone())).first()
        val preview = TodayProjector.project(occurrences, clock.now(), clock.zone(), projection.today.plusDays(1))
        val row = preview.rows.single { it.doseId == dose.id }
        assertEquals(DoseDisplayStatus.TAKEN, row.status)
        assertTrue(row.actions.isEmpty())
    }

    // ---- Undo takes precedence over re-enabling reminders (DESIGN.md section 6) ----------------------------

    @Test
    fun turningRemindersOffAndOnDoesNotRestoreTheReminderOfAnUndoneDose() = runBlocking {
        val id = create(form(480, 1200))
        val evening = slot(id, "2026-12-04", 1200)
        val tomorrow = slot(id, "2026-12-05", 1200)
        setNow("2026-12-04T09:00")
        act(evening, DoseAction.TAKEN) // answered early
        setNow("2026-12-04T09:05")
        assertEquals(DoseCommandResult.APPLIED, act(evening, DoseAction.UNDO))
        assertEquals(ReminderState.CANCELLED, plan(evening)!!.state)

        update(id, form(480, 1200, reminders = false))
        assertEquals(ReminderState.CANCELLED, plan(tomorrow)!!.state)
        update(id, form(480, 1200))
        reconciler.reconcileAll()

        assertEquals(DoseStatus.PENDING, reload(evening).status)
        assertEquals(ReminderState.CANCELLED, plan(evening)!!.state)
        // A never-answered future dose is re-armed.
        assertEquals(ReminderState.PENDING, plan(tomorrow)!!.state)
        assertEquals(ReminderKind.SCHEDULED, plan(tomorrow)!!.kind)
    }

    @Test
    fun enablingRemindersCreatesNoPlanForADoseAnsweredAndUndoneWhileTheyWereOff() = runBlocking {
        val id = create(form(480, 1200, reminders = false))
        val evening = slot(id, "2026-12-04", 1200)
        setNow("2026-12-04T09:00")
        act(evening, DoseAction.SKIP)
        act(evening, DoseAction.UNDO)
        assertNull(plan(evening))

        update(id, form(480, 1200))
        reconciler.reconcileAll()

        assertNull(plan(evening))
        assertEquals(ReminderState.PENDING, plan(slot(id, "2026-12-05", 1200))!!.state)
    }
}
