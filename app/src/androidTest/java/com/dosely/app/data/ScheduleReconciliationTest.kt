package com.dosely.app.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dosely.app.FakeTimeProvider
import com.dosely.app.domain.ItemCategory
import com.dosely.app.domain.ItemForm
import com.dosely.app.domain.ItemFormError
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Schedule planning and reconciliation on a fresh in-memory Room database per test (DESIGN.md sections 4.4 and 9,
 * AC 2.1.1-2.1.3 and 2.2.1-2.2.2). Response and snooze state is written with SQL because the dose commands arrive
 * in step 5.
 */
@RunWith(AndroidJUnit4::class)
class ScheduleReconciliationTest {

    private val zone: ZoneId = ZoneId.of("Europe/Bratislava")
    private lateinit var db: DoselyDatabase
    private lateinit var clock: FakeTimeProvider
    private lateinit var reconciler: ScheduleReconciler
    private lateinit var repository: ItemRepository

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, DoselyDatabase::class.java).build()
        clock = FakeTimeProvider(local("2026-12-04T07:00"), zone)
        reconciler = ScheduleReconciler(db, clock)
        repository = ItemRepository(db, clock, reconciler)
    }

    @After
    fun tearDown() = db.close()

    // ---- helpers -------------------------------------------------------------------------------------------

    private fun local(text: String, z: ZoneId = zone): Instant = LocalDateTime.parse(text).atZone(z).toInstant()

    private fun setNow(text: String) {
        clock.instant = local(text)
    }

    private fun form(vararg times: Int, tracked: Boolean = false) = ItemForm(
        name = "Vitamin D",
        category = ItemCategory.SUPPLEMENT,
        dailyTimes = times.toList(),
        supplyTrackingEnabled = tracked,
        remainingCount = if (tracked) "5" else "",
        lowStockThreshold = if (tracked) "2" else "",
    )

    private suspend fun create(form: ItemForm): Long = (repository.createItem(form) as ItemSaveResult.Saved).id

    private suspend fun update(id: Long, form: ItemForm) {
        assertEquals(ItemSaveResult.Saved(id), repository.updateItem(id, form))
    }

    private suspend fun doses(id: Long) = db.doseDao().getDoses(id)

    private suspend fun minutesOn(id: Long, date: String) = doses(id).filter { it.originalDate == date }.map { it.minuteOfDay }

    private suspend fun slot(id: Long, date: String, minute: Int) =
        doses(id).singleOrNull { it.originalDate == date && it.minuteOfDay == minute }

    private suspend fun plan(doseId: Long) = db.doseDao().getReminder(doseId)

    private suspend fun timeId(id: Long, minute: Int) = db.itemDao().getDailyTimes(id).single { it.minuteOfDay == minute }.id

    private fun exec(sql: String) = db.openHelper.writableDatabase.execSQL(sql)

    private fun count(sql: String): Long =
        db.openHelper.readableDatabase.query(sql).use { cursor -> cursor.moveToFirst(); cursor.getLong(0) }

    /** Stand-in for the step 5 Taken command: record the response and cancel the plan. */
    private fun markTaken(doseId: Long, at: Instant) {
        val date = LocalDate.ofInstant(at, zone)
        exec(
            "UPDATE doses SET status = 'TAKEN', responded_at = ${at.toEpochMilli()}, response_local_date = '$date', " +
                "response_revision = response_revision + 1 WHERE id = $doseId",
        )
        exec("UPDATE dose_reminders SET state = 'CANCELLED', plan_revision = plan_revision + 1 WHERE dose_id = $doseId")
    }

    /** Stand-in for the step 5 Remind later command: replace the plan with a snoozed plan due in 15 minutes. */
    private fun snooze(doseId: Long, at: Instant) {
        exec(
            "UPDATE dose_reminders SET kind = 'SNOOZED', state = 'PENDING', due_at = ${at.toEpochMilli() + 900_000}, " +
                "plan_revision = plan_revision + 1 WHERE dose_id = $doseId",
        )
    }

    private val previewDates = (0L..5L).map { LocalDate.parse("2026-12-04").plusDays(it).toString() }

    // ---- AC 2.1.1 ------------------------------------------------------------------------------------------

    @Test
    fun twoTimesProduceTwoIndependentDailyOccurrencesWithPlans() = runBlocking {
        setNow("2026-12-04T05:00")
        val id = create(form(360, 1320))

        val all = doses(id)
        for (date in previewDates) assertEquals(listOf(360, 1320), minutesOn(id, date))
        assertEquals(12, all.size)
        assertEquals(12, all.map { it.id }.toSet().size)
        assertTrue(minutesOn(id, "2026-12-03").isEmpty())
        val morning = slot(id, "2026-12-04", 360)!!
        assertEquals(local("2026-12-04T06:00").toEpochMilli(), morning.scheduledAt)
        assertEquals(timeId(id, 360), morning.dailyDoseTimeId)
        assertEquals(DoseStatus.PENDING, morning.status)
        assertEquals(timeId(id, 1320), slot(id, "2026-12-04", 1320)!!.dailyDoseTimeId)

        // Reminders default on with the first schedule: one SCHEDULED plan per occurrence, due at its instant.
        for (dose in all) {
            assertEquals(DoseReminderEntity(dose.id, ReminderKind.SCHEDULED, dose.scheduledAt, 1, ReminderState.PENDING), plan(dose.id))
        }
    }

    @Test
    fun theSameTimeCannotBeSavedTwice() = runBlocking {
        val duplicate = repository.createItem(form(360, 360)) as ItemSaveResult.Invalid
        assertEquals(ItemFormError.TIME_DUPLICATE, duplicate.errors.timeRows[1])
        assertEquals(0L, count("SELECT COUNT(*) FROM items"))
        assertEquals(0L, count("SELECT COUNT(*) FROM doses"))

        val id = create(form(360, 1320))
        val before = doses(id)
        val rejected = repository.updateItem(id, form(360, 1320, 360)) as ItemSaveResult.Invalid
        assertEquals(ItemFormError.TIME_DUPLICATE, rejected.errors.timeRows[2])
        assertEquals(before, doses(id))
        assertEquals(listOf(360, 1320), db.itemDao().getDailyTimes(id).map { it.minuteOfDay })
    }

    // ---- AC 2.1.3 ------------------------------------------------------------------------------------------

    @Test
    fun savingAt1400CreatesOnlyTheLaterDoseToday() = runBlocking {
        setNow("2026-12-04T14:00")
        val id = create(form(480, 1200))

        assertEquals(listOf(1200), minutesOn(id, "2026-12-04"))
        for (date in previewDates.drop(1)) assertEquals(listOf(480, 1200), minutesOn(id, date))
        assertTrue(minutesOn(id, "2026-12-03").isEmpty())
        val activeFrom = db.itemDao().getDailyTimes(id).map { it.activeFrom }.toSet()
        assertEquals(setOf(local("2026-12-04T14:00").toEpochMilli()), activeFrom)

        // Later reconciliation keeps applying the original cutoff.
        reconciler.reconcileAll()
        assertNull(slot(id, "2026-12-04", 480))
    }

    // ---- AC 2.1.2 ------------------------------------------------------------------------------------------

    @Test
    fun trackedItemWithoutScheduleCreatesNoDosesAndKeepsItsCountEditable() = runBlocking {
        val id = create(form(tracked = true))
        reconciler.reconcileAll()
        setNow("2026-12-06T12:00")
        reconciler.reconcileAll()

        assertEquals(0L, count("SELECT COUNT(*) FROM doses"))
        assertEquals(0L, count("SELECT COUNT(*) FROM dose_reminders"))
        val saved = repository.observeItem(id).first()!!
        assertFalse(saved.hasSchedule)
        assertTrue(saved.supplyTrackingEnabled)

        update(id, form(tracked = true).copy(remainingCount = "9", remainingCountEdited = true))
        assertEquals(9, repository.observeItem(id).first()!!.remainingCount)
        assertEquals(1L, repository.observeItem(id).first()!!.manualCountRevision)
    }

    // ---- AC 2.2.1: add, change and remove times ------------------------------------------------------------

    @Test
    fun addingTimesCreatesOnlyFutureOccurrences() = runBlocking {
        val id = create(form(480))
        val existing = doses(id)

        setNow("2026-12-04T10:00")
        update(id, form(480, 540, 720))

        assertEquals(listOf(480, 720), minutesOn(id, "2026-12-04")) // 09:00 had passed: no retroactive dose
        for (date in previewDates.drop(1)) assertEquals(listOf(480, 540, 720), minutesOn(id, date))
        assertEquals(existing, doses(id).filter { it.minuteOfDay == 480 })
        assertNotNull(plan(slot(id, "2026-12-04", 720)!!.id))
    }

    @Test
    fun changingATimeIsARemovalPlusAnAddition() = runBlocking {
        setNow("2026-12-04T06:00")
        val id = create(form(480))
        val oldFuture = doses(id).map { it.id }

        setNow("2026-12-04T07:00")
        update(id, form(540)) // 08:00 -> 09:00 before 08:00 elapsed

        for (date in previewDates) assertEquals(listOf(540), minutesOn(id, date))
        oldFuture.forEach { assertNull(db.doseDao().getDose(it)) }
        oldFuture.forEach { assertNull(plan(it)) } // plans of removed occurrences went with them
        doses(id).forEach { assertEquals(ReminderState.PENDING, plan(it.id)!!.state) }

        setNow("2026-12-04T10:00")
        update(id, form(660)) // 09:00 -> 11:00 after 09:00 elapsed
        val elapsed = slot(id, "2026-12-04", 540)!!
        assertEquals(DoseStatus.PENDING, elapsed.status)
        assertNull(elapsed.dailyDoseTimeId)
        assertEquals(listOf(540, 660), minutesOn(id, "2026-12-04"))
        for (date in previewDates.drop(1)) assertEquals(listOf(660), minutesOn(id, date))
    }

    @Test
    fun removingATimePreservesElapsedAndAnsweredDosesAndLeavesTheCount() = runBlocking {
        val id = create(form(480, 840, 1200, tracked = true))
        val kept = doses(id).filter { it.minuteOfDay == 840 }

        setNow("2026-12-04T09:00")
        val evening = slot(id, "2026-12-04", 1200)!!
        markTaken(evening.id, clock.now()) // answered early

        setNow("2026-12-04T10:00")
        update(id, form(840, tracked = true))

        val morning = slot(id, "2026-12-04", 480)!!
        assertEquals(DoseStatus.PENDING, morning.status)
        assertNull(morning.dailyDoseTimeId)
        val answered = slot(id, "2026-12-04", 1200)!!
        assertEquals(evening.id, answered.id)
        assertEquals(DoseStatus.TAKEN, answered.status)
        assertNull(answered.dailyDoseTimeId)
        for (date in previewDates.drop(1)) assertEquals(listOf(840), minutesOn(id, date))
        assertEquals(kept, doses(id).filter { it.minuteOfDay == 840 })

        val item = repository.observeItem(id).first()!!
        assertEquals(5, item.remainingCount)
        assertEquals(0L, item.manualCountRevision)
    }

    // Elapsed occurrences missing after downtime are reconciled before the edit, so the removal preserves them.
    @Test
    fun removingATimeAfterDowntimeKeepsTheRecoveredElapsedDoses() = runBlocking {
        setNow("2026-11-20T10:00")
        val id = create(form(480, 1200))

        setNow("2026-12-04T10:00") // no launch, resume or maintenance callback since
        update(id, form(1200))

        val yesterday = slot(id, "2026-12-03", 480)!!
        val today = slot(id, "2026-12-04", 480)!!
        listOf(yesterday, today).forEach {
            assertEquals(DoseStatus.PENDING, it.status)
            assertNull(it.dailyDoseTimeId)
            assertNull(plan(it.id)) // elapsed during downtime: no plan is replayed
        }
        assertEquals(local("2026-12-04T08:00").toEpochMilli(), today.scheduledAt)
        for (date in previewDates.drop(1)) assertEquals(listOf(1200), minutesOn(id, date))
    }

    // ---- AC 2.2.2 (matrix: remove the last time while a dose is snoozed) ---------------------------------------

    @Test
    fun removingTheLastTimeWithASnoozedElapsedDoseCancelsAllPlansAndPreservesTheDose() = runBlocking {
        val id = create(form(480, tracked = true))
        val dose = slot(id, "2026-12-04", 480)!!

        setNow("2026-12-04T08:20")
        snooze(dose.id, clock.now())
        assertEquals(ReminderKind.SNOOZED, plan(dose.id)!!.kind)

        setNow("2026-12-04T08:30")
        update(id, form(tracked = true))

        val preserved = db.doseDao().getDose(dose.id)!!
        assertEquals(DoseStatus.PENDING, preserved.status)
        assertNull(preserved.dailyDoseTimeId)
        assertEquals(dose.scheduledAt, preserved.scheduledAt)
        assertEquals(listOf(preserved), doses(id)) // future occurrences are gone
        val cancelled = plan(dose.id)!!
        assertEquals(ReminderState.CANCELLED, cancelled.state)
        assertEquals(3L, cancelled.planRevision) // 1 scheduled, 2 snoozed, 3 cancelled
        assertEquals(0L, count("SELECT COUNT(*) FROM dose_reminders WHERE state = 'PENDING'"))

        val item = repository.observeItem(id).first()!!
        assertFalse(item.hasSchedule) // Refills groups it under No schedule (step 6)
        assertTrue(item.supplyTrackingEnabled)
        assertEquals(5, item.remainingCount)

        // No new doses or previews afterwards, and the count stays editable.
        setNow("2026-12-05T09:00")
        reconciler.reconcileAll()
        assertEquals(listOf(preserved), doses(id))
        assertEquals(cancelled, plan(dose.id))
        update(id, form(tracked = true).copy(remainingCount = "12", remainingCountEdited = true))
        assertEquals(12, repository.observeItem(id).first()!!.remainingCount)
    }

    @Test
    fun aSnoozeOfAPreservedDoseStaysWhileTheItemKeepsASchedule() = runBlocking {
        val id = create(form(480, 1200))
        val dose = slot(id, "2026-12-04", 480)!!
        setNow("2026-12-04T08:20")
        snooze(dose.id, clock.now())
        val snoozed = plan(dose.id)!!

        setNow("2026-12-04T08:30")
        update(id, form(1200))

        assertEquals(snoozed, plan(dose.id))
        assertEquals(ReminderState.PENDING, snoozed.state)
        assertNotNull(db.doseDao().getDose(dose.id))
    }

    // Room side of AC 2.3.2 / 2.3.4: reminders off cancels every pending plan; on again re-arms future plans only.
    @Test
    fun turningRemindersOffAndOnCancelsAndReArmsPlans() = runBlocking {
        val id = create(form(480, 1200))
        val morning = slot(id, "2026-12-04", 480)!!
        setNow("2026-12-04T08:20")
        snooze(morning.id, clock.now())

        update(id, form(480, 1200).copy(remindersEnabled = false))
        assertEquals(0L, count("SELECT COUNT(*) FROM dose_reminders WHERE state = 'PENDING'"))
        assertEquals(12, doses(id).size) // doses stay

        setNow("2026-12-04T09:00")
        update(id, form(480, 1200))
        assertEquals(ReminderState.CANCELLED, plan(morning.id)!!.state) // elapsed snooze is not restored
        val evening = slot(id, "2026-12-04", 1200)!!
        assertEquals(DoseReminderEntity(evening.id, ReminderKind.SCHEDULED, evening.scheduledAt, 3, ReminderState.PENDING), plan(evening.id))
    }

    // ---- Reuse an occurrence in the same item/date/time slot ------------------------------------------------

    @Test
    fun reAddingATimeReusesTheAnsweredOccurrenceInItsSlot() = runBlocking {
        val id = create(form(480, 1200))
        setNow("2026-12-04T09:00")
        val evening = slot(id, "2026-12-04", 1200)!!
        markTaken(evening.id, clock.now())
        setNow("2026-12-04T10:00")
        update(id, form(480))
        assertNull(slot(id, "2026-12-05", 1200))

        setNow("2026-12-04T11:00")
        update(id, form(480, 1200))

        val reused = slot(id, "2026-12-04", 1200)!!
        assertEquals(evening.id, reused.id)
        assertEquals(DoseStatus.TAKEN, reused.status)
        assertEquals(timeId(id, 1200), reused.dailyDoseTimeId)
        assertEquals(ReminderState.CANCELLED, plan(reused.id)!!.state)
        for (date in previewDates.drop(1)) assertEquals(listOf(480, 1200), minutesOn(id, date))
        assertEquals(1L, count("SELECT COUNT(*) FROM doses WHERE original_date = '2026-12-04' AND minute_of_day = 1200"))
    }

    // ---- Recovery fill after downtime and idempotency ------------------------------------------------------

    @Test
    fun recoveryFillsTodayAndYesterdayAfterDowntime() = runBlocking {
        setNow("2026-11-20T10:00")
        val id = create(form(540, 1260))
        assertEquals("2026-11-25", doses(id).maxOf { it.originalDate })

        setNow("2026-12-04T12:00")
        val result = reconciler.reconcileAll()

        assertEquals(listOf(540, 1260), minutesOn(id, "2026-12-03"))
        assertEquals(listOf(540, 1260), minutesOn(id, "2026-12-04"))
        for (date in previewDates.drop(1)) assertEquals(listOf(540, 1260), minutesOn(id, date))
        for (day in 26..30) assertTrue(minutesOn(id, "2026-11-$day").isEmpty())
        assertTrue(minutesOn(id, "2026-12-02").isEmpty())
        assertEquals(14, result.insertedDoses)
        // Elapsed recovered occurrences get no plan; future ones do.
        assertNull(plan(slot(id, "2026-12-03", 1260)!!.id))
        assertNull(plan(slot(id, "2026-12-04", 540)!!.id))
        assertNotNull(plan(slot(id, "2026-12-04", 1260)!!.id))
        assertEquals(local("2026-12-05T00:00"), result.nextHorizonRefresh)
    }

    @Test
    fun repeatedReconciliationCreatesNoDuplicates() = runBlocking {
        val a = create(form(480, 1200))
        create(form(360))
        val aDoses = db.doseDao().getDoses(a)
        val snapshot = { count("SELECT COUNT(*) FROM doses") to count("SELECT COUNT(*) FROM dose_reminders") }
        val before = snapshot()

        val first = reconciler.reconcileAll()
        val second = reconciler.reconcileAll()
        reconciler.reconcileItem(a)

        assertEquals(ReconcileResult(), first.copy(nextHorizonRefresh = null))
        assertEquals(ReconcileResult(), second.copy(nextHorizonRefresh = null))
        assertEquals(before, snapshot())
        assertEquals(aDoses, db.doseDao().getDoses(a))
        assertEquals(0L, count("SELECT COUNT(*) FROM (SELECT item_id, original_date, minute_of_day FROM doses GROUP BY 1, 2, 3 HAVING COUNT(*) > 1)"))
    }

    // ---- Zone change ---------------------------------------------------------------------------------------

    @Test
    fun zoneChangeReResolvesFuturePendingAndPreservesElapsedAndAnswered() = runBlocking {
        val id = create(form(480, 1200))
        val tomorrowMorning = slot(id, "2026-12-05", 480)!!
        markTaken(tomorrowMorning.id, local("2026-12-04T07:30"))
        setNow("2026-12-04T10:00")
        val elapsed = slot(id, "2026-12-04", 480)!!

        val london = ZoneId.of("Europe/London")
        clock.zoneId = london
        val result = reconciler.reconcileAll()

        assertEquals(elapsed, slot(id, "2026-12-04", 480)) // elapsed: unchanged instant
        assertEquals(tomorrowMorning.scheduledAt, slot(id, "2026-12-05", 480)!!.scheduledAt) // answered: unchanged
        val evening = slot(id, "2026-12-04", 1200)!!
        assertEquals(local("2026-12-04T20:00", london).toEpochMilli(), evening.scheduledAt)
        assertEquals(DoseReminderEntity(evening.id, ReminderKind.SCHEDULED, evening.scheduledAt, 2, ReminderState.PENDING), plan(evening.id))
        assertEquals(local("2026-12-06T08:00", london).toEpochMilli(), slot(id, "2026-12-06", 480)!!.scheduledAt)
        assertTrue(result.reResolvedDoses > 0)

        // Same zone again: nothing moves.
        assertEquals(0, reconciler.reconcileAll().reResolvedDoses)
    }

    // ---- Daylight saving transitions in Room (DESIGN.md 4.4) ------------------------------------------------

    private suspend fun doseOn(id: Long, date: String, minute: Int) = slot(id, date, minute)!!

    @Test
    fun springForwardGapShiftsTheTimeForwardAndKeepsOneDosePerSlot() = runBlocking {
        // Europe/Bratislava, 2027-03-28: clocks jump from 02:00 CET to 03:00 CEST; 02:30 does not exist.
        setNow("2027-03-26T10:00")
        val id = create(form(150, 480))

        val gap = doseOn(id, "2027-03-28", 150)
        assertEquals(Instant.parse("2027-03-28T01:30:00Z").toEpochMilli(), gap.scheduledAt) // 03:30 CEST, shifted by the gap
        assertEquals(Instant.parse("2027-03-28T06:00:00Z").toEpochMilli(), doseOn(id, "2027-03-28", 480).scheduledAt) // 08:00 CEST
        assertEquals(Instant.parse("2027-03-27T01:30:00Z").toEpochMilli(), doseOn(id, "2027-03-27", 150).scheduledAt) // 02:30 CET
        assertEquals(Instant.parse("2027-03-29T00:30:00Z").toEpochMilli(), doseOn(id, "2027-03-29", 150).scheduledAt) // 02:30 CEST
        assertEquals(DoseReminderEntity(gap.id, ReminderKind.SCHEDULED, gap.scheduledAt, 1, ReminderState.PENDING), plan(gap.id))
        for (date in listOf("2027-03-27", "2027-03-28", "2027-03-29")) assertEquals(listOf(150, 480), minutesOn(id, date))

        // Reconciling before, during and after the transition neither moves nor duplicates the shifted dose.
        val doseCount = count("SELECT COUNT(*) FROM doses")
        for (now in listOf("2027-03-27T23:00", "2027-03-28T03:10", "2027-03-28T04:00")) {
            setNow(now)
            assertEquals(0, reconciler.reconcileAll().reResolvedDoses)
        }
        assertEquals(gap.scheduledAt, doseOn(id, "2027-03-28", 150).scheduledAt)
        assertEquals(1L, count("SELECT COUNT(*) FROM doses WHERE original_date = '2027-03-28' AND minute_of_day = 150"))
        assertTrue(count("SELECT COUNT(*) FROM doses") >= doseCount)
    }

    @Test
    fun fallBackOverlapCreatesOneDoseAtTheEarlierOffset() = runBlocking {
        // Europe/Bratislava, 2027-10-31: clocks fall back from 03:00 CEST to 02:00 CET; 02:30 happens twice.
        setNow("2027-10-29T10:00")
        val id = create(form(150, 480))

        val overlap = doseOn(id, "2027-10-31", 150)
        assertEquals(Instant.parse("2027-10-31T00:30:00Z").toEpochMilli(), overlap.scheduledAt) // first 02:30, CEST (+02:00)
        assertEquals(Instant.parse("2027-10-31T07:00:00Z").toEpochMilli(), doseOn(id, "2027-10-31", 480).scheduledAt) // 08:00 CET
        assertEquals(Instant.parse("2027-11-01T01:30:00Z").toEpochMilli(), doseOn(id, "2027-11-01", 150).scheduledAt) // 02:30 CET
        assertEquals(1L, count("SELECT COUNT(*) FROM doses WHERE original_date = '2027-10-31' AND minute_of_day = 150"))
        assertEquals(DoseReminderEntity(overlap.id, ReminderKind.SCHEDULED, overlap.scheduledAt, 1, ReminderState.PENDING), plan(overlap.id))

        // Future pending re-resolution keeps the earlier offset.
        clock.instant = Instant.parse("2027-10-30T12:00:00Z")
        assertEquals(0, reconciler.reconcileAll().reResolvedDoses)
        assertEquals(overlap.scheduledAt, doseOn(id, "2027-10-31", 150).scheduledAt)

        // During the second 02:30 (CET) the dose has already elapsed: no second occurrence and no new plan.
        clock.instant = Instant.parse("2027-10-31T01:40:00Z") // 02:40 CET, after the repeated 02:30
        reconciler.reconcileAll()
        assertEquals(1L, count("SELECT COUNT(*) FROM doses WHERE original_date = '2027-10-31' AND minute_of_day = 150"))
        assertEquals(overlap.scheduledAt, doseOn(id, "2027-10-31", 150).scheduledAt)
        assertEquals(1L, plan(overlap.id)!!.planRevision)
    }

    // ---- Dose reminders off: no active plans ----------------------------------------------------------------

    private fun activePlans(): Long = count("SELECT COUNT(*) FROM dose_reminders WHERE state = 'PENDING'")

    @Test
    fun remindersOffCreatesDosesButNoActivePlans() = runBlocking {
        val id = create(form(480, 1200).copy(remindersEnabled = false))
        assertEquals(12, doses(id).size)
        assertEquals(0L, activePlans())

        // Downtime recovery and the rolling horizon add doses, still without active plans.
        setNow("2026-12-07T12:00")
        assertTrue(reconciler.reconcileAll().insertedDoses > 0)
        assertEquals(0L, activePlans())
        assertEquals(0, reconciler.reconcileAll().createdPlans)

        // A zone change re-resolves future doses without arming plans.
        clock.zoneId = ZoneId.of("Europe/London")
        assertTrue(reconciler.reconcileAll().reResolvedDoses > 0)
        assertEquals(0L, activePlans())

        // Editing the schedule while reminders stay off adds doses for the new time, still without active plans.
        update(id, form(480, 1200, 1320).copy(remindersEnabled = false))
        assertTrue(doses(id).any { it.minuteOfDay == 1320 })
        assertEquals(0L, activePlans())
        assertEquals(0L, count("SELECT COUNT(*) FROM dose_reminders WHERE kind = 'SNOOZED' AND state = 'PENDING'"))
    }

    @Test
    fun remindersOffKeepsOtherItemsPlansUntouched() = runBlocking {
        val off = create(form(480).copy(remindersEnabled = false))
        val on = create(form(600))
        val onPlans = doses(on).map { plan(it.id) }
        assertTrue(onPlans.all { it?.state == ReminderState.PENDING })

        setNow("2026-12-05T12:00")
        reconciler.reconcileAll()
        assertTrue(doses(off).none { dose -> plan(dose.id)?.state == ReminderState.PENDING })
        assertTrue(doses(on).filter { it.scheduledAt > clock.now().toEpochMilli() }.all { plan(it.id)?.state == ReminderState.PENDING })
    }

    // ---- Deletion ------------------------------------------------------------------------------------------

    @Test
    fun deletingAnItemRemovesItsOccurrencesAndPlans() = runBlocking {
        val id = create(form(480, 1200))
        val other = create(form(600))
        val otherDoses = doses(other)
        assertTrue(repository.deleteItem(id))
        assertTrue(doses(id).isEmpty())
        assertEquals(otherDoses, doses(other))
        assertEquals(otherDoses.size.toLong(), count("SELECT COUNT(*) FROM dose_reminders"))
    }
}
