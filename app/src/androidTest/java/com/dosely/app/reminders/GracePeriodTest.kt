package com.dosely.app.reminders

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dosely.app.AppContainer
import com.dosely.app.FakeTimeProvider
import com.dosely.app.RecordingReminderPlatform
import com.dosely.app.data.DoseCommandResult
import com.dosely.app.data.DoseEntity
import com.dosely.app.data.DoseReminderEntity
import com.dosely.app.data.DoseStatus
import com.dosely.app.data.DoselyDatabase
import com.dosely.app.data.ItemSaveResult
import com.dosely.app.data.PlatformKeys
import com.dosely.app.data.ReminderKind
import com.dosely.app.data.ReminderState
import com.dosely.app.domain.DoseAction
import com.dosely.app.domain.ItemCategory
import com.dosely.app.domain.ItemForm
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Step 9: the 60-minute grace period for past PENDING plans (DESIGN.md section 8), checked for a scheduled and for a
 * snoozed plan due at 10:00 with the injected clock, a fresh in-memory Room database and a recording platform.
 */
@RunWith(AndroidJUnit4::class)
class GracePeriodTest {

    private val zone: ZoneId = ZoneId.of("Europe/Bratislava")
    private val moscow: ZoneId = ZoneId.of("Europe/Moscow")
    private lateinit var db: DoselyDatabase
    private lateinit var clock: FakeTimeProvider
    private lateinit var platform: RecordingReminderPlatform
    private lateinit var container: AppContainer

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, DoselyDatabase::class.java).build()
        clock = FakeTimeProvider(local("2026-12-04T05:00"), zone)
        platform = RecordingReminderPlatform()
        container = AppContainer(db, clock, platform)
    }

    @After
    fun tearDown() = db.close()

    // ---- helpers -----------------------------------------------------------------------------------------------

    private enum class Kind { SCHEDULED, SNOOZED }

    private fun local(text: String, z: ZoneId = zone): Instant = LocalDateTime.parse(text).atZone(z).toInstant()

    private fun setNow(text: String) {
        clock.instant = local(text)
    }

    private val ten: Instant get() = local("2026-12-04T10:00")

    private fun create(name: String, minute: Int): Long = runBlocking {
        val form = ItemForm(name = name, category = ItemCategory.SUPPLEMENT, dailyTimes = listOf(minute), remindersEnabled = true)
        (container.itemRepository.createItem(form) as ItemSaveResult.Saved).id
    }

    private fun todaysDose(itemId: Long): DoseEntity = runBlocking {
        db.doseDao().getDoses(itemId).single { it.originalDate == "2026-12-04" }
    }

    private fun plan(d: DoseEntity): DoseReminderEntity = runBlocking { db.doseDao().getReminder(d.id)!! }

    private fun status(d: DoseEntity): DoseStatus = runBlocking { db.doseDao().getDose(d.id)!!.status }

    private fun sync() = runBlocking { container.reminderCoordinator.sync() }

    private fun scheduleSync() = assertTrue(runBlocking { container.scheduleSync.run() })

    private fun cancellationKeys() = runBlocking { db.platformDao().getCancellations().map { it.platformKey } }

    /** Android fires the plan's one-shot alarm now and calls the receiver. */
    private fun deliver(d: DoseEntity): ReminderDelivery = runBlocking {
        val revision = plan(d).planRevision
        platform.fire(d.id, revision)
        container.reminderCoordinator.deliverReminder(d.id, revision)
    }

    /**
     * A PENDING plan due at 10:00 today: either the scheduled plan of a 10:00 dose, or the snooze of a 09:00 dose
     * selected with Remind later at 09:45. Leaves the clock at 05:00 (scheduled) or 09:45 (snoozed).
     */
    private fun planDueAtTen(kind: Kind, name: String = "Vitamin $kind"): DoseEntity {
        clock.instant = local("2026-12-04T05:00")
        return when (kind) {
            Kind.SCHEDULED -> todaysDose(create(name, 600))
            Kind.SNOOZED -> {
                val d = todaysDose(create(name, 540))
                setNow("2026-12-04T09:45")
                val result = runBlocking {
                    container.doseRepository.perform(d.id, DoseAction.REMIND_LATER, 0, null)
                }
                assertEquals(DoseCommandResult.APPLIED, result)
                d
            }
        }.also { d ->
            val p = plan(d)
            assertEquals(ReminderKind.valueOf(kind.name), p.kind)
            assertEquals(ReminderState.PENDING, p.state)
            assertEquals(ten.toEpochMilli(), p.dueAt)
            assertEquals(mapOf(p.planRevision to ten), platform.armedFor(d.id))
        }
    }

    private fun forBothKinds(block: (Kind) -> Unit) {
        for (kind in Kind.entries) {
            setUpFresh()
            block(kind)
        }
    }

    /** Each kind runs against its own database, clock and platform. */
    private fun setUpFresh() {
        if (::db.isInitialized) db.close()
        setUp()
    }

    // ---- a reconciliation pass ---------------------------------------------------------------------------------

    @Test
    fun aPassAt1059LeavesThePlanPendingAndItsArmedAlarmInPlace() = forBothKinds { kind ->
        val d = planDueAtTen(kind)
        val before = plan(d)
        val armsBefore = platform.armHistory.size
        val cancelsBefore = platform.cancelledAlarms.size

        setNow("2026-12-04T10:59")
        sync()
        scheduleSync()

        assertEquals("$kind", before, plan(d))
        assertEquals("$kind", mapOf(before.planRevision to ten), platform.armedFor(d.id))
        assertTrue("$kind", platform.cancelledAlarms.drop(cancelsBefore).none { it.first == d.id })
        // A plan whose time has passed is never armed again, even within the grace period.
        assertFalse("$kind", platform.everArmed(d.id, armsBefore))
        assertTrue("$kind", cancellationKeys().isEmpty())
        assertTrue("$kind", platform.dosePosts.isEmpty())
    }

    /** Exactly 60 minutes after the due time is still within the grace period, in a pass as at delivery. */
    @Test
    fun aPassExactlyAt1100LeavesThePlanPendingAndDoesNotCancelItsAlarm() = forBothKinds { kind ->
        val d = planDueAtTen(kind)
        val before = plan(d)
        val armsBefore = platform.armHistory.size
        val cancelsBefore = platform.cancelledAlarms.size

        setNow("2026-12-04T11:00")
        sync()
        scheduleSync()

        assertEquals("$kind", before, plan(d))
        assertEquals("$kind", mapOf(before.planRevision to ten), platform.armedFor(d.id))
        assertTrue("$kind", platform.cancelledAlarms.drop(cancelsBefore).none { it.first == d.id })
        assertFalse("$kind", platform.everArmed(d.id, armsBefore))
        assertTrue("$kind", cancellationKeys().isEmpty())
        assertTrue("$kind", platform.dosePosts.isEmpty())
        assertEquals("$kind", DoseStatus.PENDING, status(d))
    }

    @Test
    fun aPassAt1101ClosesThePlanAsProcessedRecordsTheAlarmCancellationAndPostsNothing() = forBothKinds { kind ->
        val d = planDueAtTen(kind)
        val before = plan(d)

        // The recorded cancellation is visible while Android cannot perform it yet.
        platform.failCancellations = true
        setNow("2026-12-04T11:01")
        sync()
        assertEquals("$kind", before.copy(state = ReminderState.PROCESSED), plan(d))
        assertEquals("$kind", listOf(PlatformKeys.alarm(d.id, before.planRevision)), cancellationKeys())

        // The next pass removes the alarm and clears the record.
        platform.failCancellations = false
        sync()
        assertTrue("$kind", platform.cancelledAlarms.contains(d.id to before.planRevision))
        assertTrue("$kind", platform.armedFor(d.id).isEmpty())
        assertTrue("$kind", cancellationKeys().isEmpty())
        assertTrue("$kind", platform.dosePosts.isEmpty())
        // A callback of the closed plan is stale; the dose stays Pending (Overdue in Today).
        assertEquals("$kind", ReminderDelivery.STALE, runBlocking { container.reminderCoordinator.deliverReminder(d.id, before.planRevision) })
        assertTrue("$kind", platform.dosePosts.isEmpty())
        assertEquals("$kind", DoseStatus.PENDING, status(d))
    }

    // ---- a delivery callback -----------------------------------------------------------------------------------

    @Test
    fun aCallbackAt1045PostsAt1100StillPostsAndAt1105PostsNothingAndLeavesThePlanProcessed() = forBothKinds { kind ->
        val early = planDueAtTen(kind, "Early $kind")
        val edge = planDueAtTen(kind, "Edge $kind")
        val late = planDueAtTen(kind, "Late $kind")

        setNow("2026-12-04T10:45")
        assertEquals("$kind", ReminderDelivery.POSTED, deliver(early))
        // Exactly 60 minutes after the due time is still within the grace period.
        setNow("2026-12-04T11:00")
        assertEquals("$kind", ReminderDelivery.POSTED, deliver(edge))
        assertEquals("$kind", listOf(early.id, edge.id), platform.dosePosts.map { it.doseId })

        setNow("2026-12-04T11:05")
        val latePlan = plan(late)
        assertEquals("$kind", ReminderDelivery.EXPIRED, deliver(late))
        assertEquals("$kind", latePlan.copy(state = ReminderState.PROCESSED), plan(late))
        assertTrue("$kind", platform.dosePosts.none { it.doseId == late.id })
        assertFalse("$kind", platform.shown.containsKey(PlatformKeys.doseNotification(late.id)))
        assertEquals("$kind", DoseStatus.PENDING, status(late))

        // A later pass changes nothing for it and arms nothing.
        val armsBefore = platform.armHistory.size
        scheduleSync()
        assertEquals("$kind", latePlan.copy(state = ReminderState.PROCESSED), plan(late))
        assertFalse("$kind", platform.everArmed(late.id, armsBefore))
        assertEquals("$kind", 2, platform.dosePosts.size)
    }

    // ---- an alarm cancelled by Android (exact alarm access revoked) -----------------------------------------------

    @Test
    fun aPastPlanWhoseAlarmWasCancelledIsNotArmedAgainAndClosesAfterTheGracePeriod() = forBothKinds { kind ->
        val d = planDueAtTen(kind)
        val before = plan(d)

        // Android dropped the armed alarm (exact alarm access revoked) and the time has passed by the next pass.
        setNow("2026-12-04T10:05")
        platform.armed.remove(d.id to before.planRevision)
        val armsBefore = platform.armHistory.size
        scheduleSync()
        setNow("2026-12-04T10:59")
        scheduleSync()
        assertFalse("$kind", platform.everArmed(d.id, armsBefore))
        assertEquals("$kind", before, plan(d))

        setNow("2026-12-04T11:01")
        scheduleSync()
        assertEquals("$kind", before.copy(state = ReminderState.PROCESSED), plan(d))
        assertFalse("$kind", platform.everArmed(d.id, armsBefore))
        assertTrue("$kind", platform.dosePosts.isEmpty())
        assertEquals("$kind", DoseStatus.PENDING, status(d))
    }

    /** The counterpart: a plan still in the future is armed again by the next pass after Android dropped its alarm. */
    @Test
    fun aFuturePlanWhoseAlarmWasCancelledIsArmedAgainOnTheNextPass() = forBothKinds { kind ->
        val d = planDueAtTen(kind)
        val before = plan(d)
        setNow("2026-12-04T09:50")
        platform.armed.remove(d.id to before.planRevision)
        scheduleSync()
        assertEquals("$kind", mapOf(before.planRevision to ten), platform.armedFor(d.id))
        assertEquals("$kind", before, plan(d))
    }

    // ---- zone change (DESIGN.md section 4.4): no grace for a scheduled plan, the snooze keeps its instant -----------

    @Test
    fun aScheduledPlanMovedIntoThePastByAZoneChangeStillExpiresAtOnce() {
        val d = planDueAtTen(Kind.SCHEDULED)
        val before = plan(d)
        // At 08:30 Bratislava time, Moscow's 10:00 is 08:00 Bratislava time: only 30 minutes ago, within what the
        // grace period would allow, yet the plan expires at once.
        setNow("2026-12-04T08:30")
        clock.zoneId = moscow
        scheduleSync()
        val moved = local("2026-12-04T10:00", moscow).toEpochMilli()
        assertEquals(DoseReminderEntity(d.id, ReminderKind.SCHEDULED, moved, before.planRevision, ReminderState.PROCESSED), plan(d))
        assertTrue(platform.armedFor(d.id).isEmpty())
        assertTrue(platform.cancelledAlarms.contains(d.id to before.planRevision))
        assertEquals(ReminderDelivery.STALE, runBlocking { container.reminderCoordinator.deliverReminder(d.id, before.planRevision) })
        assertTrue(platform.dosePosts.isEmpty())
    }

    @Test
    fun aSnoozedPlanKeepsItsInstantAcrossAZoneChangeAndTheGracePeriodCountsFromIt() {
        val delivered = planDueAtTen(Kind.SNOOZED, "Delivered")
        val closed = planDueAtTen(Kind.SNOOZED, "Closed")
        val deliveredPlan = plan(delivered)
        val closedPlan = plan(closed)

        // 30 minutes after the snoozes were due and their alarms have not fired yet, the zone changes.
        setNow("2026-12-04T10:30")
        clock.zoneId = moscow
        scheduleSync()
        assertEquals(deliveredPlan, plan(delivered))
        assertEquals(closedPlan, plan(closed))
        assertEquals(mapOf(deliveredPlan.planRevision to ten), platform.armedFor(delivered.id))
        assertEquals(mapOf(closedPlan.planRevision to ten), platform.armedFor(closed.id))

        // Within 60 minutes of the original instant the callback still posts.
        clock.instant = ten.plusSeconds(59 * 60)
        assertEquals(ReminderDelivery.POSTED, deliver(delivered))
        // More than 60 minutes after it, the pass closes the other one without posting.
        clock.instant = ten.plusSeconds(61 * 60)
        scheduleSync()
        assertEquals(closedPlan.copy(state = ReminderState.PROCESSED), plan(closed))
        assertTrue(platform.armedFor(closed.id).isEmpty())
        assertEquals(listOf(delivered.id), platform.dosePosts.map { it.doseId })
    }
}
