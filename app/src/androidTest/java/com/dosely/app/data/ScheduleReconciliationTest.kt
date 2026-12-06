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

    // ---- Step 8: zone change reconciliation of reminder plans (DESIGN.md section 4.4) -------------------------

    private suspend fun alarmKeys(): List<String> =
        db.platformDao().getCancellations().filter { it.kind == PlatformCancellationKind.ALARM }.map { it.platformKey }

    /**
     * Eastward to Moscow (+2 h) at 08:05 CET: the local date stays Friday 4 December. The 10:00 plan (now 07:00 UTC,
     * already past) expires as PROCESSED, the 20:00 plan follows the new zone, the elapsed 08:00 dose keeps its
     * instant and its snooze keeps its absolute delivery instant.
     */
    @Test
    fun aZoneChangeWithoutADateChangeExpiresPassedPlansMovesFutureOnesAndKeepsTheSnooze() = runBlocking {
        val id = create(form(480, 600, 1200))
        val eight = slot(id, "2026-12-04", 480)!!
        val ten = slot(id, "2026-12-04", 600)!!
        val twenty = slot(id, "2026-12-04", 1200)!!
        setNow("2026-12-04T08:05")
        snooze(eight.id, local("2026-12-04T08:05"))
        val snoozed = plan(eight.id)!!

        clock.zoneId = moscow
        assertEquals(LocalDate.parse("2026-12-04"), LocalDate.ofInstant(clock.now(), moscow)) // no date change
        val result = reconciler.reconcileAll()

        // Elapsed dose and its snooze: unchanged.
        assertEquals(eight, slot(id, "2026-12-04", 480))
        assertEquals(snoozed, plan(eight.id))
        assertEquals(local("2026-12-04T08:20").toEpochMilli(), plan(eight.id)!!.dueAt)

        // 10:00 Moscow has already passed: the dose follows the zone and its plan expires without a new revision.
        val tenMs = local("2026-12-04T10:00", moscow).toEpochMilli()
        assertEquals(tenMs, slot(id, "2026-12-04", 600)!!.scheduledAt)
        assertTrue(slot(id, "2026-12-04", 600)!!.zoneDisplaced) // displaced in the same transaction
        assertEquals(DoseReminderEntity(ten.id, ReminderKind.SCHEDULED, tenMs, 1, ReminderState.PROCESSED), plan(ten.id))
        assertTrue(PlatformKeys.alarm(ten.id, 1) in alarmKeys())
        assertFalse(slot(id, "2026-12-04", 1200)!!.zoneDisplaced)

        // 20:00 follows the new zone with an advanced revision; the old alarm is recorded for cancellation.
        val twentyMs = local("2026-12-04T20:00", moscow).toEpochMilli()
        assertEquals(DoseReminderEntity(twenty.id, ReminderKind.SCHEDULED, twentyMs, 2, ReminderState.PENDING), plan(twenty.id))
        assertTrue(PlatformKeys.alarm(twenty.id, 1) in alarmKeys())
        assertEquals(1, result.expiredPlans)
        assertEquals(0, result.replannedPlans)

        // A second pass in the same zone changes nothing.
        val again = reconciler.reconcileAll()
        assertEquals(0, again.reResolvedDoses)
        assertEquals(0, again.expiredPlans)
        assertEquals(DoseReminderEntity(ten.id, ReminderKind.SCHEDULED, tenMs, 1, ReminderState.PROCESSED), plan(ten.id))
    }

    /**
     * Return to the original zone: the displaced dose moves back to its original time, `zone_displaced` returns to 0
     * and the expired plan is planned again on the same row with a higher revision.
     */
    @Test
    fun aRoundTripPlansTheExpiredReminderAgainWithAHigherRevision() = runBlocking {
        val id = create(form(480, 600))
        val eight = slot(id, "2026-12-04", 480)!!
        val ten = slot(id, "2026-12-04", 600)!!
        setNow("2026-12-04T08:05")
        clock.zoneId = ZoneId.of("Europe/Moscow")
        assertEquals(1, reconciler.reconcileAll().expiredPlans)
        assertEquals(ReminderState.PROCESSED, plan(ten.id)!!.state)

        clock.zoneId = zone
        val back = reconciler.reconcileAll()
        assertEquals(1, back.replannedPlans)
        assertEquals(ten, slot(id, "2026-12-04", 600)) // original time and zone_displaced = 0 again
        assertEquals(
            DoseReminderEntity(ten.id, ReminderKind.SCHEDULED, local("2026-12-04T10:00").toEpochMilli(), 2, ReminderState.PENDING),
            plan(ten.id),
        )
        assertEquals(1L, count("SELECT COUNT(*) FROM dose_reminders WHERE dose_id = ${ten.id}"))
        // The elapsed 08:00 dose stays elapsed in both zones: unchanged, its plan is not touched.
        assertEquals(eight, slot(id, "2026-12-04", 480))
        assertEquals(1L, plan(eight.id)!!.planRevision)

        // Further passes in the same zone do not plan it again.
        assertEquals(0, reconciler.reconcileAll().replannedPlans)
        assertEquals(2L, plan(ten.id)!!.planRevision)
    }

    private val moscow: ZoneId = ZoneId.of("Europe/Moscow")
    private val dubai: ZoneId = ZoneId.of("Asia/Dubai")
    private val london: ZoneId = ZoneId.of("Europe/London")

    /** A -> B -> C -> A: the dose stays in the past in Moscow and Dubai, keeping instant and flag, and returns in A. */
    @Test
    fun severalZoneChangesKeepADisplacedDoseInThePastUntilTheReturnToTheOriginalZone() = runBlocking {
        val id = create(form(600))
        val ten = slot(id, "2026-12-04", 600)!!
        setNow("2026-12-04T08:05")

        clock.zoneId = moscow
        reconciler.reconcileAll()
        val inB = slot(id, "2026-12-04", 600)!!
        assertEquals(local("2026-12-04T10:00", moscow).toEpochMilli(), inB.scheduledAt)
        assertTrue(inB.zoneDisplaced)
        assertEquals(ReminderState.PROCESSED, plan(ten.id)!!.state)

        // Dubai: 10:00 there is 06:00 UTC, still past. Nothing changes.
        clock.zoneId = dubai
        val inC = reconciler.reconcileAll()
        assertEquals(inB, slot(id, "2026-12-04", 600))
        assertEquals(0, inC.replannedPlans)
        assertEquals(DoseReminderEntity(ten.id, ReminderKind.SCHEDULED, inB.scheduledAt, 1, ReminderState.PROCESSED), plan(ten.id))

        clock.zoneId = zone
        assertEquals(1, reconciler.reconcileAll().replannedPlans)
        assertEquals(ten, slot(id, "2026-12-04", 600))
        assertEquals(
            DoseReminderEntity(ten.id, ReminderKind.SCHEDULED, ten.scheduledAt, 2, ReminderState.PENDING),
            plan(ten.id),
        )
    }

    /** A -> B -> C: London puts 10:00 at 10:00 UTC, in the future, so the dose returns already in C. */
    @Test
    fun aDisplacedDoseReturnsInAThirdZoneThatPutsItsTimeInTheFuture() = runBlocking {
        val id = create(form(600))
        val ten = slot(id, "2026-12-04", 600)!!
        setNow("2026-12-04T08:05")
        clock.zoneId = moscow
        reconciler.reconcileAll()
        assertTrue(slot(id, "2026-12-04", 600)!!.zoneDisplaced)

        clock.zoneId = london
        assertEquals(1, reconciler.reconcileAll().replannedPlans)
        val inC = slot(id, "2026-12-04", 600)!!
        val londonTen = local("2026-12-04T10:00", london).toEpochMilli()
        assertEquals(ten.copy(scheduledAt = londonTen), inC)
        assertFalse(inC.zoneDisplaced)
        assertEquals(DoseReminderEntity(ten.id, ReminderKind.SCHEDULED, londonTen, 2, ReminderState.PENDING), plan(ten.id))
    }

    /**
     * A dose already Overdue before the first zone change is not displaced: it keeps its stored instant after A -> B -> A,
     * even though New York puts 08:00 local in the future, and keeps zone_displaced = 0 and its plan.
     */
    @Test
    fun aDoseOverdueBeforeTheFirstZoneChangeStaysOverdueAfterARoundTrip() = runBlocking {
        val id = create(form(480))
        val eight = slot(id, "2026-12-04", 480)!!
        val eightPlan = plan(eight.id)
        setNow("2026-12-04T10:00") // 08:00 has passed: Overdue

        val newYork = ZoneId.of("America/New_York") // 04:00 there; 08:00 New York is 14:00 Bratislava time
        clock.zoneId = newYork
        assertTrue(local("2026-12-04T08:00", newYork).isAfter(clock.now()))
        reconciler.reconcileAll()
        assertEquals(eight, slot(id, "2026-12-04", 480))
        assertEquals(eightPlan, plan(eight.id))

        clock.zoneId = zone
        reconciler.reconcileAll()
        val after = slot(id, "2026-12-04", 480)!!
        assertEquals(eight, after)
        assertFalse(after.zoneDisplaced)
        assertTrue(after.scheduledAt < clock.now().toEpochMilli()) // still Overdue at its stored time
        assertEquals(eightPlan, plan(eight.id))
    }

    // ---- Removed schedule time of a displaced dose (DESIGN.md 4.4, orphan rule) ---------------------------

    /**
     * 08:00 and 20:00 saved at 07:00 CET; at 07:30 CET the zone changes to Moscow, which puts 08:00 local (05:00 UTC)
     * into the past: the 08:00 dose is displaced and its plan PROCESSED. 20:00 follows the zone and stays planned.
     */
    private suspend fun displaceTheMorningDose(): Long {
        val id = create(form(480, 1200))
        setNow("2026-12-04T07:30")
        clock.zoneId = moscow
        reconciler.reconcileAll()
        val eight = slot(id, "2026-12-04", 480)!!
        assertTrue(eight.zoneDisplaced)
        assertEquals(ReminderState.PROCESSED, plan(eight.id)!!.state)
        return id
    }

    /** Returns to the original zone and checks that the orphaned 08:00 dose got no plan, no alarm and did not move. */
    private suspend fun assertOrphanStaysUnplannedAfterTheReturn(id: Long) {
        val before = slot(id, "2026-12-04", 480)!!
        val planBefore = plan(before.id)
        assertNull(before.dailyDoseTimeId)
        assertTrue(before.zoneDisplaced)
        val twentyBefore = slot(id, "2026-12-04", 1200)!!

        clock.zoneId = zone
        val back = reconciler.reconcileAll()
        assertEquals(0, back.replannedPlans)
        assertEquals(0, back.createdPlans)
        // The dose of the removed time does not move back into the future: it keeps its stored past instant and its
        // flag, and stays an ordinary past Pending dose (Overdue / Yesterday under the Today rules).
        assertEquals(before, slot(id, "2026-12-04", 480))
        assertTrue(slot(id, "2026-12-04", 480)!!.scheduledAt < clock.now().toEpochMilli())
        assertEquals(1L, count("SELECT COUNT(*) FROM doses WHERE item_id = $id AND original_date = '2026-12-04' AND minute_of_day = 480"))
        assertEquals(planBefore, plan(before.id)) // no new revision, not PENDING again
        assertTrue(planBefore == null || planBefore.state != ReminderState.PENDING)
        assertEquals(0L, count("SELECT COUNT(*) FROM dose_reminders WHERE dose_id = ${before.id} AND state = 'PENDING'"))
        // The kept 20:00 time is unaffected by the orphan rule: its dose and plan are still planned once.
        assertEquals(twentyBefore.id, slot(id, "2026-12-04", 1200)!!.id)
        assertEquals(ReminderState.PENDING, plan(twentyBefore.id)!!.state)
        assertEquals(1L, count("SELECT COUNT(*) FROM dose_reminders WHERE dose_id = ${twentyBefore.id}"))
        // A later pass and a reminders toggle still do not touch it.
        assertEquals(0, reconciler.reconcileAll().replannedPlans)
        assertEquals(planBefore, plan(before.id))
    }

    @Test
    fun aRemovedTimeOfADisplacedDoseGetsNoPlanOrAlarmAfterTheReturn() = runBlocking {
        val id = displaceTheMorningDose()
        update(id, form(1200)) // remove 08:00, keep 20:00, while displaced in Moscow
        assertNull(slot(id, "2026-12-04", 480)!!.dailyDoseTimeId) // ON DELETE SET NULL
        assertOrphanStaysUnplannedAfterTheReturn(id)
    }

    @Test
    fun aRemovedTimeStaysUnplannedWhenRemindersAreTurnedOffAndOnWhileTheDoseIsDisplaced() = runBlocking {
        val id = displaceTheMorningDose()
        update(id, form(1200)) // remove first
        update(id, form(1200).copy(remindersEnabled = false))
        update(id, form(1200)) // reminders on again while displaced
        assertOrphanStaysUnplannedAfterTheReturn(id)
    }

    @Test
    fun aTimeRemovedAfterRemindersWereToggledWhileDisplacedStaysUnplannedAfterTheReturn() = runBlocking {
        val id = displaceTheMorningDose()
        update(id, form(480, 1200).copy(remindersEnabled = false))
        update(id, form(480, 1200))
        update(id, form(1200)) // then remove 08:00
        assertOrphanStaysUnplannedAfterTheReturn(id)
    }

    @Test
    fun aRemovedTimeWithRemindersOffWhileDisplacedStaysUnplannedWhenTheyAreTurnedOnAfterTheReturn() = runBlocking {
        val id = displaceTheMorningDose()
        update(id, form(480, 1200).copy(remindersEnabled = false))
        update(id, form(1200).copy(remindersEnabled = false))
        clock.zoneId = zone
        reconciler.reconcileAll()
        val eight = slot(id, "2026-12-04", 480)!!
        val unplanned = plan(eight.id)
        assertEquals(ReminderState.PROCESSED, unplanned!!.state) // the expired plan of the displaced dose
        update(id, form(1200)) // reminders on after the return
        assertEquals(unplanned, plan(eight.id)) // turning reminders on re-arms nothing for the orphan
    }

    /** Control: the time is kept, so the displaced dose returns and is planned again exactly once. */
    @Test
    fun aKeptTimeOfADisplacedDoseIsPlannedAgainExactlyOnce() = runBlocking {
        val id = displaceTheMorningDose()
        val eight = slot(id, "2026-12-04", 480)!!
        update(id, form(480, 1200)) // saving with the time kept changes nothing for it
        assertEquals(timeId(id, 480), slot(id, "2026-12-04", 480)!!.dailyDoseTimeId)

        clock.zoneId = zone
        assertEquals(1, reconciler.reconcileAll().replannedPlans)
        assertEquals(eight.copy(zoneDisplaced = false, scheduledAt = local("2026-12-04T08:00").toEpochMilli()), slot(id, "2026-12-04", 480))
        assertEquals(
            DoseReminderEntity(eight.id, ReminderKind.SCHEDULED, local("2026-12-04T08:00").toEpochMilli(), 2, ReminderState.PENDING),
            plan(eight.id),
        )
        assertEquals(1L, count("SELECT COUNT(*) FROM dose_reminders WHERE dose_id = ${eight.id}"))
        assertEquals(0, reconciler.reconcileAll().replannedPlans)
        assertEquals(2L, plan(eight.id)!!.planRevision)
    }

    /** Control: reminders turned off and on again while the dose is displaced, time kept: planned once on return. */
    @Test
    fun aKeptTimeIsPlannedExactlyOnceAfterRemindersWereToggledWhileDisplaced() = runBlocking {
        val id = displaceTheMorningDose()
        val eight = slot(id, "2026-12-04", 480)!!
        update(id, form(480, 1200).copy(remindersEnabled = false))
        update(id, form(480, 1200))
        val revisionWhileDisplaced = plan(eight.id)!!.planRevision

        clock.zoneId = zone
        reconciler.reconcileAll()
        reconciler.reconcileAll()
        val after = plan(eight.id)!!
        assertEquals(ReminderState.PENDING, after.state)
        assertEquals(local("2026-12-04T08:00").toEpochMilli(), after.dueAt)
        assertEquals(1L, after.planRevision - revisionWhileDisplaced)
        assertEquals(1L, count("SELECT COUNT(*) FROM dose_reminders WHERE dose_id = ${eight.id}"))
    }

    // ---- A re-linked orphan is an ordinary dose of a kept time (DESIGN.md 4.4, orphan rule) ---------------------

    private suspend fun assertTwentyPlannedOnce(id: Long) {
        val twenty = slot(id, "2026-12-04", 1200)!!
        assertEquals(1L, count("SELECT COUNT(*) FROM dose_reminders WHERE dose_id = ${twenty.id}"))
        assertEquals(ReminderState.PENDING, plan(twenty.id)!!.state)
        assertEquals(local("2026-12-04T20:00").toEpochMilli(), plan(twenty.id)!!.dueAt)
    }

    private suspend fun assertOneDosePerSlot(id: Long) {
        assertEquals(
            0L,
            count(
                "SELECT COUNT(*) FROM (SELECT 1 FROM doses WHERE item_id = $id GROUP BY original_date, minute_of_day HAVING COUNT(*) > 1)",
            ),
        )
    }

    private suspend fun assertEightPlannedOnceAfterRelink(id: Long, eightId: Long) {
        val eight = slot(id, "2026-12-04", 480)!!
        assertEquals(eightId, eight.id)
        assertEquals(timeId(id, 480), eight.dailyDoseTimeId) // re-linked: an ordinary dose of a kept time
        assertFalse(eight.zoneDisplaced)
        assertEquals(local("2026-12-04T08:00").toEpochMilli(), eight.scheduledAt)
        assertEquals(
            DoseReminderEntity(eightId, ReminderKind.SCHEDULED, eight.scheduledAt, 2, ReminderState.PENDING),
            plan(eightId),
        )
        assertEquals(1L, count("SELECT COUNT(*) FROM dose_reminders WHERE dose_id = $eightId"))
        assertEquals(1L, count("SELECT COUNT(*) FROM doses WHERE item_id = $id AND original_date = '2026-12-04' AND minute_of_day = 480"))
        assertOneDosePerSlot(id)
        // Later passes plan nothing again.
        assertEquals(0, reconciler.reconcileAll().replannedPlans)
        assertEquals(2L, plan(eightId)!!.planRevision)
        assertTwentyPlannedOnce(id)
    }

    /** A1: displaced, removed, re-added while still displaced (slot not generated yet), then the return pass re-links it. */
    @Test
    fun aDoseRelinkedDuringTheReturnPassIsPlannedExactlyOnce() = runBlocking {
        val id = displaceTheMorningDose()
        val eightId = slot(id, "2026-12-04", 480)!!.id
        update(id, form(1200))
        update(id, form(480, 1200)) // 08:00 is back, but today's slot is not generated: the dose is still an orphan
        val still = slot(id, "2026-12-04", 480)!!
        assertNull(still.dailyDoseTimeId)
        assertEquals(DoseReminderEntity(eightId, ReminderKind.SCHEDULED, still.scheduledAt, 1, ReminderState.PROCESSED), plan(eightId))

        clock.zoneId = zone
        val back = reconciler.reconcileAll()
        assertEquals(1, back.relinkedDoses)
        assertEquals(1, back.replannedPlans)
        assertEightPlannedOnceAfterRelink(id, eightId)
    }

    /** A2: reminders off while the time is removed, return, then re-add 08:00 with reminders on in one save. */
    @Test
    fun reAddingTheTimeWithRemindersOnInOneSaveArmsTheRelinkedDose() = runBlocking {
        val id = displaceTheMorningDose()
        val eightId = slot(id, "2026-12-04", 480)!!.id
        update(id, form(1200).copy(remindersEnabled = false))
        clock.zoneId = zone
        reconciler.reconcileAll()
        assertNull(slot(id, "2026-12-04", 480)!!.dailyDoseTimeId)
        assertEquals(ReminderState.PROCESSED, plan(eightId)!!.state) // an orphan: nothing planned yet

        update(id, form(480, 1200)) // reminders on and the time re-added in the same save
        assertEightPlannedOnceAfterRelink(id, eightId)
    }

    /** A3: the time is re-added after the return; the relinked dose is planned although its plan was PROCESSED. */
    @Test
    fun reAddingTheTimeAfterTheReturnPlansTheRelinkedDose() = runBlocking {
        val id = displaceTheMorningDose()
        val eightId = slot(id, "2026-12-04", 480)!!.id
        update(id, form(1200))
        clock.zoneId = zone
        reconciler.reconcileAll()
        val orphan = slot(id, "2026-12-04", 480)!!
        assertNull(orphan.dailyDoseTimeId)
        assertEquals(ReminderState.PROCESSED, plan(eightId)!!.state)
        assertEquals(1L, plan(eightId)!!.planRevision)

        setNow("2026-12-04T07:45")
        update(id, form(480, 1200))
        assertEightPlannedOnceAfterRelink(id, eightId)
    }

    /**
     * The LAST time is removed (the item is left without any schedule): the displaced dose does not move back after the
     * return, gets no plan; re-adding the time re-links it, moves it into the future and plans it exactly once.
     */
    @Test
    fun removingTheLastTimeKeepsTheDisplacedDoseInThePastAndReAddingItPlansItOnce() = runBlocking {
        val id = create(form(480))
        setNow("2026-12-04T07:30")
        clock.zoneId = moscow
        reconciler.reconcileAll()
        val eight = slot(id, "2026-12-04", 480)!!
        assertTrue(eight.zoneDisplaced)
        val processed = plan(eight.id)
        assertEquals(ReminderState.PROCESSED, processed!!.state)

        update(id, form()) // no schedule left
        val orphan = slot(id, "2026-12-04", 480)!!
        assertNull(orphan.dailyDoseTimeId)
        assertEquals(eight.copy(dailyDoseTimeId = null), orphan)
        clock.zoneId = zone
        val back = reconciler.reconcileAll()
        assertEquals(0, back.replannedPlans)
        assertEquals(0, back.createdPlans)
        assertEquals(orphan, slot(id, "2026-12-04", 480)) // stored past instant and flag kept
        assertEquals(processed, plan(eight.id))
        assertEquals(0L, count("SELECT COUNT(*) FROM dose_reminders WHERE state = 'PENDING'"))

        setNow("2026-12-04T07:45")
        update(id, form(480))
        assertEquals(timeId(id, 480), slot(id, "2026-12-04", 480)!!.dailyDoseTimeId)
        assertFalse(slot(id, "2026-12-04", 480)!!.zoneDisplaced)
        assertEquals(local("2026-12-04T08:00").toEpochMilli(), slot(id, "2026-12-04", 480)!!.scheduledAt)
        assertEquals(
            DoseReminderEntity(eight.id, ReminderKind.SCHEDULED, local("2026-12-04T08:00").toEpochMilli(), 2, ReminderState.PENDING),
            plan(eight.id),
        )
        assertEquals(1L, count("SELECT COUNT(*) FROM dose_reminders WHERE dose_id = ${eight.id}"))
        assertEquals(1L, count("SELECT COUNT(*) FROM doses WHERE item_id = $id AND original_date = '2026-12-04' AND minute_of_day = 480"))
        assertOneDosePerSlot(id)
        assertEquals(0, reconciler.reconcileAll().replannedPlans)
    }

    /** Control: a never-answered CANCELLED plan (reminders were off) is planned again once the dose is re-linked. */
    @Test
    fun aRelinkedDoseWithACancelledNeverAnsweredPlanIsPlannedAgain() = runBlocking {
        val id = displaceTheMorningDose()
        val eightId = slot(id, "2026-12-04", 480)!!.id
        exec("UPDATE dose_reminders SET state = 'CANCELLED' WHERE dose_id = $eightId")
        update(id, form(1200))
        clock.zoneId = zone
        reconciler.reconcileAll()
        setNow("2026-12-04T07:45")
        update(id, form(480, 1200))
        assertEightPlannedOnceAfterRelink(id, eightId)
    }

    /** Control: an answered-then-undone dose keeps its cancelled plan after it is re-linked (Undo precedence). */
    @Test
    fun aRelinkedDoseThatWasAnsweredAndUndoneStaysUnplanned() = runBlocking {
        val id = displaceTheMorningDose()
        val eightId = slot(id, "2026-12-04", 480)!!.id
        exec("UPDATE doses SET response_revision = 2 WHERE id = $eightId") // Taken, then Undo: Pending again
        exec("UPDATE dose_reminders SET state = 'CANCELLED', plan_revision = 2 WHERE dose_id = $eightId")
        val cancelled = plan(eightId)
        update(id, form(1200))
        clock.zoneId = zone
        reconciler.reconcileAll()
        setNow("2026-12-04T07:45")
        update(id, form(480, 1200))
        assertEquals(timeId(id, 480), slot(id, "2026-12-04", 480)!!.dailyDoseTimeId)
        assertEquals(cancelled, plan(eightId))
        assertEquals(0, reconciler.reconcileAll().replannedPlans)
        assertEquals(cancelled, plan(eightId))
        assertTwentyPlannedOnce(id)
    }

    /** Control: with reminders off after the re-link nothing is planned; turning them on later plans it once. */
    @Test
    fun aRelinkedDoseOfAnItemWithRemindersOffGetsNoPlanUntilTheyAreTurnedOn() = runBlocking {
        val id = displaceTheMorningDose()
        val eightId = slot(id, "2026-12-04", 480)!!.id
        update(id, form(1200).copy(remindersEnabled = false))
        clock.zoneId = zone
        reconciler.reconcileAll()
        setNow("2026-12-04T07:45")
        update(id, form(480, 1200).copy(remindersEnabled = false))
        assertEquals(timeId(id, 480), slot(id, "2026-12-04", 480)!!.dailyDoseTimeId)
        assertEquals(ReminderState.PROCESSED, plan(eightId)!!.state)
        assertEquals(1L, plan(eightId)!!.planRevision)

        update(id, form(480, 1200)) // reminders on: the ordinary re-arm path
        assertEquals(ReminderState.PENDING, plan(eightId)!!.state)
        assertEquals(2L, plan(eightId)!!.planRevision)
        assertEquals(1L, count("SELECT COUNT(*) FROM dose_reminders WHERE dose_id = $eightId"))
    }

    // ---- A Pending orphan that was never displaced (Taken -> time removed -> Undo; DESIGN.md 4.4) -----------

    private val kiritimati: ZoneId = ZoneId.of("Pacific/Kiritimati")

    /** Stand-in for the step 5 Undo command: Pending again, response metadata cleared, revision advanced, plan untouched. */
    private fun markUndone(doseId: Long) {
        exec(
            "UPDATE doses SET status = 'PENDING', responded_at = NULL, response_local_date = NULL, " +
                "stock_deducted = 0, response_revision = response_revision + 1 WHERE id = $doseId",
        )
    }

    /**
     * Creates 20:00 and 22:00 at [createAt], answers the 20:00 dose Taken at [takenAt], removes 20:00 at [removedAt]
     * (an answered dose survives the removal as an orphan) and undoes it at [undoneAt]: a Pending, never displaced,
     * future orphan with response_revision 2 and a CANCELLED plan (revision 2). Returns the item id.
     */
    private suspend fun answerRemoveAndUndoTheEveningDose(createAt: String, takenAt: String, removedAt: String, undoneAt: String): Long {
        setNow(createAt)
        val id = create(form(1200, 1320))
        val twenty = slot(id, "2026-12-04", 1200)!!
        setNow(takenAt)
        markTaken(twenty.id, clock.now())
        setNow(removedAt)
        update(id, form(1320))
        setNow(undoneAt)
        markUndone(twenty.id)
        val orphan = slot(id, "2026-12-04", 1200)!!
        assertNull(orphan.dailyDoseTimeId)
        assertEquals(DoseStatus.PENDING, orphan.status)
        assertFalse(orphan.zoneDisplaced)
        assertEquals(2L, orphan.responseRevision)
        assertTrue(orphan.scheduledAt > clock.now().toEpochMilli())
        assertEquals(local("2026-12-04T20:00").toEpochMilli(), orphan.scheduledAt)
        assertEquals(ReminderState.CANCELLED, plan(twenty.id)!!.state)
        assertEquals(2L, plan(twenty.id)!!.planRevision)
        return id
    }

    /** A zone change and the return must leave the orphan's row and plan exactly as they were, with no plan or alarm. */
    private suspend fun assertOrphanUntouchedByTheRoundTrip(id: Long, other: ZoneId) {
        val before = slot(id, "2026-12-04", 1200)!!
        val planBefore = plan(before.id)
        val twentyTwo = slot(id, "2026-12-04", 1320)!!

        clock.zoneId = other
        val away = reconciler.reconcileAll()
        assertEquals(before, slot(id, "2026-12-04", 1200)) // same scheduled_at, zone_displaced still 0, still no link
        assertEquals(planBefore, plan(before.id))
        assertEquals(0, away.replannedPlans)
        assertEquals(0L, count("SELECT COUNT(*) FROM dose_reminders WHERE dose_id = ${before.id} AND state = 'PENDING'"))

        clock.zoneId = zone
        val back = reconciler.reconcileAll()
        assertEquals(before, slot(id, "2026-12-04", 1200))
        assertEquals(planBefore, plan(before.id))
        assertEquals(0, back.replannedPlans)
        assertEquals(1L, count("SELECT COUNT(*) FROM dose_reminders WHERE dose_id = ${before.id}"))
        assertEquals(0L, count("SELECT COUNT(*) FROM dose_reminders WHERE dose_id = ${before.id} AND state = 'PENDING'"))
        assertEquals(1L, count("SELECT COUNT(*) FROM doses WHERE item_id = $id AND original_date = '2026-12-04' AND minute_of_day = 1200"))
        // The kept 22:00 time is not affected: it still has its single PENDING plan at its time.
        assertEquals(twentyTwo.id, slot(id, "2026-12-04", 1320)!!.id)
        assertEquals(1L, count("SELECT COUNT(*) FROM dose_reminders WHERE dose_id = ${twentyTwo.id}"))
        assertEquals(ReminderState.PENDING, plan(twentyTwo.id)!!.state)
    }

    @Test
    fun aPendingOrphanThatWasNeverDisplacedStaysPutInAZoneChangeAndTheReturn() = runBlocking {
        val id = answerRemoveAndUndoTheEveningDose("2026-12-04T07:00", "2026-12-04T07:10", "2026-12-04T07:15", "2026-12-04T07:20")
        // Kiritimati (+14 h): 20:00 local on 4 December is 06:00 UTC, already past at 06:20 UTC.
        assertOrphanUntouchedByTheRoundTrip(id, kiritimati)
        assertTrue(slot(id, "2026-12-04", 1200)!!.scheduledAt > clock.now().toEpochMilli()) // still tonight, never Overdue
    }

    @Test
    fun theRealisticMoscowTripLeavesAnUndoneRemovedEveningDoseAtTwentyHundred() = runBlocking {
        // Taken at 18:20 CET, time removed, Undo, then the trip to Moscow: 20:00 Moscow (17:00 UTC) is past at 17:20 UTC.
        val id = answerRemoveAndUndoTheEveningDose("2026-12-04T07:00", "2026-12-04T18:20", "2026-12-04T18:20", "2026-12-04T18:20")
        assertOrphanUntouchedByTheRoundTrip(id, moscow)
        assertEquals(local("2026-12-04T20:00").toEpochMilli(), slot(id, "2026-12-04", 1200)!!.scheduledAt)
    }

    /** Re-adding 20:00 afterwards re-links the dose; it was answered, so Undo precedence keeps its CANCELLED row and arms nothing. */
    @Test
    fun reAddingTheTimeAfterTheRoundTripRelinksTheUndoneDoseWithoutAnAlarm() = runBlocking {
        val id = answerRemoveAndUndoTheEveningDose("2026-12-04T07:00", "2026-12-04T07:10", "2026-12-04T07:15", "2026-12-04T07:20")
        assertOrphanUntouchedByTheRoundTrip(id, kiritimati)
        val orphan = slot(id, "2026-12-04", 1200)!!
        val cancelled = plan(orphan.id)

        setNow("2026-12-04T07:45")
        update(id, form(1200, 1320))
        val relinked = slot(id, "2026-12-04", 1200)!!
        assertEquals(orphan.id, relinked.id)
        assertEquals(timeId(id, 1200), relinked.dailyDoseTimeId)
        assertEquals(orphan.scheduledAt, relinked.scheduledAt)
        assertFalse(relinked.zoneDisplaced)
        assertEquals(cancelled, plan(orphan.id)) // answered and undone: no new plan, no alarm
        assertEquals(0, reconciler.reconcileAll().replannedPlans)
        assertEquals(cancelled, plan(orphan.id))
        assertOneDosePerSlot(id)
        val twentyTwo = slot(id, "2026-12-04", 1320)!!
        assertEquals(1L, count("SELECT COUNT(*) FROM dose_reminders WHERE dose_id = ${twentyTwo.id}"))
    }

    /**
     * Control for the eligible case: a never-answered, future, Pending orphan with a CANCELLED plan. The app cannot
     * produce it (removing a time deletes its future Pending doses), so it is simulated by deleting the time row with SQL. It stays put through
     * the round trip; re-adding the time reuses the plan row with revision + 1, exactly one PENDING plan.
     */
    @Test
    fun aNeverAnsweredFutureOrphanStaysPutAndIsPlannedOnceWhenTheTimeIsReAdded() = runBlocking {
        setNow("2026-12-04T07:00")
        val id = create(form(1200, 1320))
        val twenty = slot(id, "2026-12-04", 1200)!!
        exec("DELETE FROM daily_dose_times WHERE id = ${timeId(id, 1200)}") // ON DELETE SET NULL: the dose is an orphan
        exec("UPDATE dose_reminders SET state = 'CANCELLED' WHERE dose_id = ${twenty.id}")
        val cancelled = plan(twenty.id)

        clock.zoneId = kiritimati
        reconciler.reconcileAll()
        assertEquals(twenty.copy(dailyDoseTimeId = null), slot(id, "2026-12-04", 1200))
        clock.zoneId = zone
        reconciler.reconcileAll()
        assertEquals(twenty.copy(dailyDoseTimeId = null), slot(id, "2026-12-04", 1200))
        assertEquals(cancelled, plan(twenty.id))

        // A re-added time re-links only slots from the new time's activation cutoff on: re-link through the planner.
        update(id, form(1200, 1320))
        val relinked = slot(id, "2026-12-04", 1200)!!
        assertEquals(twenty.id, relinked.id)
        assertEquals(timeId(id, 1200), relinked.dailyDoseTimeId)
        assertEquals(DoseReminderEntity(twenty.id, ReminderKind.SCHEDULED, twenty.scheduledAt, 2, ReminderState.PENDING), plan(twenty.id))
        assertEquals(1L, count("SELECT COUNT(*) FROM dose_reminders WHERE dose_id = ${twenty.id}"))
        assertOneDosePerSlot(id)
        assertEquals(0, reconciler.reconcileAll().replannedPlans)
        assertEquals(2L, plan(twenty.id)!!.planRevision)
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
