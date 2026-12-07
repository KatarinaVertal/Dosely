package com.dosely.app.reminders

import android.content.Context
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dosely.app.AppContainer
import com.dosely.app.FakeTimeProvider
import com.dosely.app.RecordingReminderPlatform
import com.dosely.app.data.DoseCommandResult
import com.dosely.app.data.DoseEntity
import com.dosely.app.data.DoseReminderEntity
import com.dosely.app.data.DoseRepository
import com.dosely.app.data.DoseStatus
import com.dosely.app.data.DoselyDatabase
import com.dosely.app.data.ItemRepository
import com.dosely.app.data.ItemSaveResult
import com.dosely.app.data.LowStockPermissionWait
import com.dosely.app.data.PlatformCancellationKind
import com.dosely.app.data.PlatformKeys
import com.dosely.app.data.ReminderKind
import com.dosely.app.data.ReminderState
import com.dosely.app.data.ScheduleReconciler
import com.dosely.app.data.StockAlertState
import com.dosely.app.data.StockRepository
import com.dosely.app.data.StockUpdateResult
import com.dosely.app.domain.DoseAction
import com.dosely.app.domain.ItemCategory
import com.dosely.app.domain.ItemForm
import com.dosely.app.ui.items.ItemFormViewModel
import com.dosely.app.ui.navigation.FormSection
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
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
 * Step 7: the Android side of reminders and Low stock wired to the shared commands, on a fresh in-memory Room
 * database with a fake clock and a recording platform adapter (DESIGN.md sections 4.2, 6, 7, 8 and 10 step 7;
 * AC 1.4.1, 2.2.1, 2.3.1, 2.3.2, 3.2.1-3.2.6, 4.3.2 and 4.4.1).
 */
@RunWith(AndroidJUnit4::class)
class ReminderCoordinatorTest {

    private val zone: ZoneId = ZoneId.of("Europe/Bratislava")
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

    private fun local(text: String, z: ZoneId = zone): Instant = LocalDateTime.parse(text).atZone(z).toInstant()

    private fun setNow(text: String) {
        clock.instant = local(text)
    }

    private fun form(
        vararg times: Int,
        name: String = "Vitamin D",
        reminders: Boolean = true,
        tracked: Boolean = false,
        count: Int = 5,
        threshold: Int = 1,
    ) = ItemForm(
        name = name,
        category = ItemCategory.SUPPLEMENT,
        dailyTimes = times.toList(),
        remindersEnabled = reminders,
        supplyTrackingEnabled = tracked,
        remainingCount = if (tracked) count.toString() else "",
        lowStockThreshold = if (tracked) threshold.toString() else "",
    )

    private fun create(form: ItemForm): Long = runBlocking {
        (container.itemRepository.createItem(form) as ItemSaveResult.Saved).id
    }

    private fun update(id: Long, form: ItemForm) = runBlocking {
        assertTrue(container.itemRepository.updateItem(id, form) is ItemSaveResult.Saved)
    }

    private fun dose(itemId: Long, date: String, minute: Int): DoseEntity = runBlocking {
        db.doseDao().getDoses(itemId).single { it.originalDate == date && it.minuteOfDay == minute }
    }

    private fun reload(d: DoseEntity): DoseEntity? = runBlocking { db.doseDao().getDose(d.id) }

    private fun plan(d: DoseEntity) = runBlocking { db.doseDao().getReminder(d.id) }

    private fun perform(d: DoseEntity, action: DoseAction, planRevision: Long? = null) = runBlocking {
        container.doseRepository.perform(d.id, action, reload(d)!!.responseRevision, planRevision)
    }

    /** The plan's alarm fires: Android drops the one-shot alarm and calls the receiver. */
    private fun deliver(d: DoseEntity) = runBlocking {
        val revision = plan(d)!!.planRevision
        platform.fire(d.id, revision)
        container.reminderCoordinator.deliverReminder(d.id, revision)
    }

    private fun tap(content: DoseReminderContent, action: DoseAction) = runBlocking {
        container.notificationActions.handle(content.doseId, action, content.responseRevision, content.planRevision)
    }

    private fun cancellations() = runBlocking { db.platformDao().getCancellations() }

    private fun count(id: Long) = runBlocking { container.itemRepository.observeItem(id).first()!!.remainingCount }

    private fun events(id: Long) = runBlocking { db.stockDao().getAlertEvents(id) }

    private fun sync() = runBlocking { container.reminderCoordinator.sync() }

    // ---- arming and delivery (AC 2.3.1) --------------------------------------------------------------------------

    @Test
    fun eachFutureDoseGetsItsOwnAlarmWithItsPlanRevision() {
        val id = create(form(480, 1200))
        val morning = dose(id, "2026-12-04", 480)
        val evening = dose(id, "2026-12-04", 1200)
        assertEquals(mapOf(1L to local("2026-12-04T08:00")), platform.armedFor(morning.id))
        assertEquals(mapOf(1L to local("2026-12-04T20:00")), platform.armedFor(evening.id))
        // Tomorrow's doses are armed as well; later ones follow with the maintenance pass.
        assertEquals(1, platform.armedFor(dose(id, "2026-12-05", 480).id).size)
        assertTrue(platform.armedFor(dose(id, "2026-12-09", 480).id).isEmpty())
        // The maintenance alarm extends the rolling horizon at the next local midnight.
        assertEquals(local("2026-12-05T00:00"), platform.maintenanceAt)

        setNow("2026-12-04T08:00")
        assertEquals(ReminderDelivery.POSTED, deliver(morning))
        setNow("2026-12-04T20:00")
        assertEquals(ReminderDelivery.POSTED, deliver(evening))
        // A separate notification per dose, each with its own identity and actions.
        assertEquals(listOf(morning.id, evening.id), platform.dosePosts.map { it.doseId })
        assertTrue(platform.shown.containsKey(PlatformKeys.doseNotification(morning.id)))
        assertTrue(platform.shown.containsKey(PlatformKeys.doseNotification(evening.id)))
        val content = platform.dosePosts.first()
        assertEquals("Vitamin D", content.itemName)
        assertEquals(listOf(DoseAction.TAKEN, DoseAction.SKIP, DoseAction.REMIND_LATER), content.actions)
        assertEquals(0L, content.responseRevision)
        assertEquals(1L, content.planRevision)
        assertEquals(ReminderState.PROCESSED, plan(morning)!!.state)
    }

    @Test
    fun alarmCallbacksPostOnceAndStaleOrDeletedOnesExitWithoutAWrite() {
        val id = create(form(480))
        val d = dose(id, "2026-12-04", 480)
        setNow("2026-12-04T08:00")
        assertEquals(ReminderDelivery.POSTED, deliver(d))
        // Process each plan once.
        assertEquals(ReminderDelivery.STALE, runBlocking { container.reminderCoordinator.deliverReminder(d.id, 1) })
        // An obsolete revision is stale.
        assertEquals(ReminderDelivery.STALE, runBlocking { container.reminderCoordinator.deliverReminder(d.id, 0) })
        assertEquals(1, platform.dosePosts.size)

        // A callback for a deleted dose exits without a write or a post.
        runBlocking { container.itemRepository.deleteItem(id) }
        assertEquals(ReminderDelivery.STALE, runBlocking { container.reminderCoordinator.deliverReminder(d.id, 1) })
        assertEquals(1, platform.dosePosts.size)
    }

    @Test
    fun aCurrentAlarmStaysArmedAndAPassedPlanIsNeverArmedAgain() {
        val id = create(form(480))
        val d = dose(id, "2026-12-04", 480)
        sync()
        sync()
        assertEquals(mapOf(1L to local("2026-12-04T08:00")), platform.armedFor(d.id))
        assertTrue(platform.cancelledAlarms.isEmpty())
        // The alarm is due but Android has not called back yet: a pass leaves it valid and does not re-arm it late.
        setNow("2026-12-04T08:00:30")
        val armsBefore = platform.armHistory.size
        sync()
        assertTrue(platform.cancelledAlarms.isEmpty())
        assertFalse(platform.everArmed(d.id, armsBefore))
        // A delayed callback for the current plan still posts.
        assertEquals(ReminderDelivery.POSTED, deliver(d))
    }

    @Test
    fun blockedNotificationsProcessThePlanWithoutPostingAndAreNotReplayed() {
        val id = create(form(480))
        val d = dose(id, "2026-12-04", 480)
        platform.enabled = false
        setNow("2026-12-04T08:00")
        assertEquals(ReminderDelivery.BLOCKED, deliver(d))
        assertEquals(ReminderState.PROCESSED, plan(d)!!.state)
        platform.enabled = true
        sync()
        assertTrue(platform.dosePosts.isEmpty())
        // The dose and its in-app actions are unaffected (AC 2.3.3).
        assertEquals(DoseCommandResult.APPLIED, perform(d, DoseAction.TAKEN))
    }

    // ---- Taken and Skip cancel their own plan (AC 3.2.1, 3.2.6; DESIGN.md section 4.2) ---------------------------

    @Test
    fun takenAndSkipCancelOnlyTheirOwnAlarmAndNotification() {
        val id = create(form(360, 1320))
        val early = dose(id, "2026-12-04", 360)
        val late = dose(id, "2026-12-04", 1320)
        setNow("2026-12-04T06:00")
        assertEquals(ReminderDelivery.POSTED, deliver(early))

        // Skip the 06:00 dose from its notification: its notification is dismissed; 22:00 keeps its alarm.
        assertEquals(DoseCommandResult.APPLIED, tap(platform.dosePosts.last(), DoseAction.SKIP))
        assertEquals(DoseStatus.MISSED, reload(early)!!.status)
        assertFalse(platform.shown.containsKey(PlatformKeys.doseNotification(early.id)))
        assertEquals(mapOf(1L to local("2026-12-04T22:00")), platform.armedFor(late.id))
        assertEquals(ReminderState.PENDING, plan(late)!!.state)

        // Taken early (before its time) cancels the armed 22:00 alarm.
        assertEquals(DoseCommandResult.APPLIED, perform(late, DoseAction.TAKEN))
        assertTrue(platform.armedFor(late.id).isEmpty())
        assertTrue(platform.cancelledAlarms.contains(late.id to 1L))
        assertTrue(platform.cancelledNotifications.contains(PlatformKeys.doseNotification(late.id)))
        assertEquals(ReminderState.CANCELLED, plan(late)!!.state)
        // Records are cleared after the successful Android cancellation.
        assertTrue(cancellations().isEmpty())
        // Tomorrow's doses keep their alarms.
        assertEquals(1, platform.armedFor(dose(id, "2026-12-05", 360).id).size)
    }

    @Test
    fun cancellationsAreRecordedInTheCommandTransactionAndRetriedFromStoredState() {
        val id = create(form(1200))
        val d = dose(id, "2026-12-04", 1200)
        // The process stops between the Room commit and the Android cancellation.
        platform.failCancellations = true
        assertEquals(DoseCommandResult.APPLIED, perform(d, DoseAction.TAKEN))
        assertEquals(
            setOf(
                PlatformCancellationKind.ALARM to PlatformKeys.alarm(d.id, 1),
                PlatformCancellationKind.NOTIFICATION to PlatformKeys.doseNotification(d.id),
            ),
            cancellations().map { it.kind to it.platformKey }.toSet(),
        )
        assertEquals(mapOf(1L to local("2026-12-04T20:00")), platform.armedFor(d.id))

        // The next entry point retries from the stored records.
        platform.failCancellations = false
        sync()
        assertTrue(platform.armedFor(d.id).isEmpty())
        assertTrue(cancellations().isEmpty())
    }

    // ---- Remind later and stale notification actions (AC 3.2.2-3.2.4, 4.3.2) ------------------------------------

    @Test
    fun remindLaterReplacesTheAlarmAndOnlyTheLatestSnoozeIsArmed() {
        val id = create(form(480, tracked = true, count = 5))
        val d = dose(id, "2026-12-04", 480)
        setNow("2026-12-04T08:00")
        deliver(d)
        val notification = platform.dosePosts.last()

        setNow("2026-12-04T08:01")
        assertEquals(DoseCommandResult.APPLIED, tap(notification, DoseAction.REMIND_LATER))
        assertEquals(ReminderKind.SNOOZED, plan(d)!!.kind)
        assertEquals(mapOf(2L to local("2026-12-04T08:16")), platform.armedFor(d.id))
        assertFalse(platform.shown.containsKey(PlatformKeys.doseNotification(d.id)))
        // The same notification action again is stale.
        assertEquals(DoseCommandResult.STALE, tap(notification, DoseAction.REMIND_LATER))

        // A fresh in-app Remind later replaces the pending snooze: only the replacement alarm stays.
        setNow("2026-12-04T08:05")
        assertEquals(DoseCommandResult.APPLIED, perform(d, DoseAction.REMIND_LATER))
        assertEquals(mapOf(3L to local("2026-12-04T08:20")), platform.armedFor(d.id))
        assertTrue(platform.cancelledAlarms.contains(d.id to 2L))
        assertEquals(DoseStatus.PENDING, reload(d)!!.status)
        assertEquals(5, count(id))

        setNow("2026-12-04T08:20")
        assertEquals(ReminderDelivery.POSTED, deliver(d))
        assertEquals(3L, platform.dosePosts.last().planRevision)
    }

    @Test
    fun notificationActionsCarryRevisionsAndStaleOnesAreRejected() {
        val id = create(form(480, tracked = true, count = 5))
        val d = dose(id, "2026-12-04", 480)
        setNow("2026-12-04T08:00")
        deliver(d)
        val notification = platform.dosePosts.last()

        assertEquals(DoseCommandResult.APPLIED, tap(notification, DoseAction.TAKEN))
        assertEquals(DoseStatus.TAKEN, reload(d)!!.status)
        assertEquals(4, count(id))
        assertFalse(platform.shown.containsKey(PlatformKeys.doseNotification(d.id)))
        // A repeated tap does not deduct again.
        assertEquals(DoseCommandResult.STALE, tap(notification, DoseAction.TAKEN))
        assertEquals(4, count(id))

        // After an in-app Undo, the old intent cannot mutate the newly pending dose.
        assertEquals(DoseCommandResult.APPLIED, perform(d, DoseAction.UNDO))
        assertEquals(DoseCommandResult.STALE, tap(notification, DoseAction.SKIP))
        assertEquals(DoseStatus.PENDING, reload(d)!!.status)
        assertEquals(5, count(id))
        // Undo is not a notification action.
        assertEquals(
            DoseCommandResult.UNAVAILABLE,
            runBlocking { container.notificationActions.handle(d.id, DoseAction.UNDO, reload(d)!!.responseRevision, plan(d)!!.planRevision) },
        )
    }

    @Test
    fun remindLaterFromANotificationIsRejectedOnceTheOriginalDateHasPassed() {
        val id = create(form(1430))
        val d = dose(id, "2026-12-04", 1430)
        setNow("2026-12-04T23:50")
        deliver(d)
        val beforeMidnight = platform.dosePosts.last()
        assertTrue(DoseAction.REMIND_LATER in beforeMidnight.actions)

        setNow("2026-12-05T00:01")
        assertEquals(DoseCommandResult.UNAVAILABLE, tap(beforeMidnight, DoseAction.REMIND_LATER))
        assertEquals(ReminderState.PROCESSED, plan(d)!!.state)
        assertEquals(1L, plan(d)!!.planRevision)
        // The notification is refreshed without the old action.
        val refreshed = platform.dosePosts.last()
        assertEquals(listOf(DoseAction.TAKEN, DoseAction.SKIP), refreshed.actions)
        assertTrue(refreshed.previousDay)

        // Taken still targets the original dose and leaves the new day's dose and alarm alone (AC 3.2.4).
        val next = dose(id, "2026-12-05", 1430)
        assertEquals(DoseCommandResult.APPLIED, tap(refreshed, DoseAction.TAKEN))
        assertEquals(DoseStatus.TAKEN, reload(d)!!.status)
        assertEquals(DoseStatus.PENDING, reload(next)!!.status)
        assertEquals(mapOf(1L to local("2026-12-05T23:50")), platform.armedFor(next.id))
    }

    @Test
    fun aSnoozedReminderDeliveredAfterMidnightOffersOnlyTakenAndSkip() {
        val id = create(form(1430))
        val d = dose(id, "2026-12-04", 1430)
        setNow("2026-12-04T23:50")
        assertEquals(DoseCommandResult.APPLIED, perform(d, DoseAction.REMIND_LATER))
        assertEquals(mapOf(2L to local("2026-12-05T00:05")), platform.armedFor(d.id))

        setNow("2026-12-05T00:05")
        assertEquals(ReminderDelivery.POSTED, deliver(d))
        val content = platform.dosePosts.last()
        assertEquals(d.id, content.doseId)
        assertEquals(LocalDate.parse("2026-12-04"), content.originalDate)
        assertEquals(listOf(DoseAction.TAKEN, DoseAction.SKIP), content.actions)
        assertTrue(content.previousDay)
    }

    // ---- Undo precedence (DESIGN.md section 6) -------------------------------------------------------------------

    @Test
    fun noAlarmIsArmedAgainForAnUndoneDoseEvenAfterRemindersOffAndOn() {
        val id = create(form(480, 1200))
        val morning = dose(id, "2026-12-04", 480)
        val evening = dose(id, "2026-12-04", 1200)
        setNow("2026-12-04T06:00")
        assertEquals(DoseCommandResult.APPLIED, perform(evening, DoseAction.TAKEN))
        setNow("2026-12-04T06:05")
        assertEquals(DoseCommandResult.APPLIED, perform(evening, DoseAction.UNDO))
        assertEquals(DoseStatus.PENDING, reload(evening)!!.status)
        val armsAfterUndo = platform.armHistory.size
        assertTrue(platform.armedFor(evening.id).isEmpty())

        update(id, form(480, 1200, reminders = false))
        assertTrue(platform.armed.isEmpty())
        update(id, form(480, 1200, reminders = true))
        sync()

        assertFalse(platform.everArmed(evening.id, armsAfterUndo))
        assertTrue(platform.armedFor(evening.id).isEmpty())
        assertEquals(ReminderState.CANCELLED, plan(evening)!!.state)
        // A never-answered dose of the same item is armed again.
        assertEquals(1, platform.armedFor(morning.id).size)
        // Even at its time, the undone dose gets no reminder.
        setNow("2026-12-04T20:00")
        sync()
        assertTrue(platform.dosePosts.none { it.doseId == evening.id })
    }

    // ---- Reminders off and schedule edits (AC 2.2.1, 2.2.2, 2.3.2) -------------------------------------------------

    @Test
    fun turningRemindersOffCancelsOrdinaryAndSnoozedAlarms() {
        val id = create(form(480, 1200))
        val morning = dose(id, "2026-12-04", 480)
        setNow("2026-12-04T08:00")
        assertEquals(DoseCommandResult.APPLIED, perform(morning, DoseAction.REMIND_LATER))
        assertEquals(1, platform.armedFor(morning.id).size)

        update(id, form(480, 1200, reminders = false))
        assertTrue(platform.armed.isEmpty())
        assertTrue(platform.cancelledAlarms.contains(morning.id to 2L))
        assertTrue(cancellations().isEmpty())
        // The doses stay.
        assertEquals(DoseStatus.PENDING, reload(morning)!!.status)
    }

    @Test
    fun removingATimeRecordsItsAlarmsBeforeTheDeleteAndCancelsThemAfterCommit() {
        val id = create(form(480, 1200))
        val evening = dose(id, "2026-12-04", 1200)
        val eveningTomorrow = dose(id, "2026-12-05", 1200)
        val morning = dose(id, "2026-12-04", 480)

        // Without the after-commit step the records stay, which shows they were written in the save transaction.
        val reconciler = ScheduleReconciler(db, clock)
        val items = ItemRepository(db, clock, reconciler, StockRepository(db, clock))
        assertTrue(runBlocking { items.updateItem(id, form(480)) } is ItemSaveResult.Saved)
        assertNull(reload(evening))
        val keys = cancellations().map { it.platformKey }.toSet()
        assertTrue(PlatformKeys.alarm(evening.id, 1) in keys)
        assertTrue(PlatformKeys.alarm(eveningTomorrow.id, 1) in keys)

        sync()
        assertTrue(platform.armedFor(evening.id).isEmpty())
        assertTrue(platform.armedFor(eveningTomorrow.id).isEmpty())
        assertEquals(1, platform.armedFor(morning.id).size)
        assertTrue(cancellations().isEmpty())

        // Removing the last time cancels every pending plan (AC 2.2.2).
        update(id, form())
        assertTrue(platform.armed.isEmpty())
    }

    // ---- Deletion (AC 1.4.1) -------------------------------------------------------------------------------------

    @Test
    fun deletingAnItemCancelsAllItsAlarmsAndNotifications() {
        val id = create(form(480, 1200, tracked = true, count = 5, threshold = 3))
        val other = create(form(480, name = "Iron"))
        val otherDose = dose(other, "2026-12-04", 480)
        val morning = dose(id, "2026-12-04", 480)
        val evening = dose(id, "2026-12-04", 1200)
        setNow("2026-12-04T08:00")
        deliver(morning)
        assertEquals(StockUpdateResult.SAVED, runBlocking { container.stockRepository.updateRemainingCount(id, 2) })
        val stockEvent = events(id).single()
        assertEquals(StockAlertState.POSTED, stockEvent.state)
        assertTrue(platform.shown.containsKey(PlatformKeys.stockNotification(stockEvent.id)))

        // Delete without the after-commit step: the records exist after the cascade removed the rows.
        val items = ItemRepository(db, clock, ScheduleReconciler(db, clock), StockRepository(db, clock))
        assertTrue(runBlocking { items.deleteItem(id) })
        assertNull(reload(morning))
        val keys = cancellations().map { it.platformKey }.toSet()
        assertTrue(PlatformKeys.alarm(evening.id, 1) in keys)
        assertTrue(PlatformKeys.doseNotification(morning.id) in keys)
        assertTrue(PlatformKeys.stockNotification(stockEvent.id) in keys)

        sync()
        assertFalse(platform.shown.containsKey(PlatformKeys.doseNotification(morning.id)))
        assertFalse(platform.shown.containsKey(PlatformKeys.stockNotification(stockEvent.id)))
        assertTrue(cancellations().isEmpty())
        // Only the other item's reminders stay armed.
        val otherDoseIds = runBlocking { db.doseDao().getDoses(other) }.map { it.id }.toSet()
        assertTrue(platform.armed.isNotEmpty())
        assertTrue(platform.armed.keys.all { (doseId, _) -> doseId in otherDoseIds })
        assertEquals(1, platform.armedFor(otherDose.id).size)
        // A stale alarm for the deleted dose exits without posting.
        assertEquals(ReminderDelivery.STALE, runBlocking { container.reminderCoordinator.deliverReminder(evening.id, 1) })
    }

    @Test
    fun deletingThroughTheAppCancelsEverythingAfterCommit() {
        val id = create(form(480, 1200))
        val morning = dose(id, "2026-12-04", 480)
        setNow("2026-12-04T08:00")
        deliver(morning)
        assertTrue(runBlocking { container.itemRepository.deleteItem(id) })
        assertTrue(platform.armed.isEmpty())
        assertTrue(platform.shown.isEmpty())
        assertTrue(cancellations().isEmpty())
    }

    // ---- Empty group summaries (DESIGN.md section 8) --------------------------------------------------------------

    private val doseSummary = "summary:dose"
    private val stockSummary = "summary:stock"

    @Test
    fun cancellingTheLastDoseNotificationRemovesTheGroupSummaryButNotTheLowStockGroup() {
        val tracked = create(form(480, name = "Tracked", reminders = false, tracked = true, count = 5, threshold = 3))
        assertEquals(StockUpdateResult.SAVED, runBlocking { container.stockRepository.updateRemainingCount(tracked, 2) })
        val id = create(form(480, name = "Iron"))
        val morning = dose(id, "2026-12-04", 480)
        setNow("2026-12-04T08:00")
        deliver(morning)
        assertEquals(setOf(doseSummary, stockSummary), platform.summaries)

        assertEquals(DoseCommandResult.APPLIED, tap(platform.dosePosts.last(), DoseAction.TAKEN))
        assertFalse(platform.shown.containsKey(PlatformKeys.doseNotification(morning.id)))
        assertEquals(setOf(stockSummary), platform.summaries)
    }

    @Test
    fun severalCancellationsInOnePassRemoveTheSummaryOfTheEmptiedGroup() {
        val first = create(form(480, name = "First"))
        val second = create(form(480, name = "Second"))
        val third = create(form(480, name = "Third"))
        setNow("2026-12-04T08:00")
        val delivered = listOf(first, second, third).map { dose(it, "2026-12-04", 480) }
        delivered.forEach { deliver(it) }
        assertEquals(3, platform.shown.keys.count { it.startsWith("dose:") })

        // Delete all three without the after-commit step, so one pass cancels all three notifications.
        val items = ItemRepository(db, clock, ScheduleReconciler(db, clock), StockRepository(db, clock))
        for (id in listOf(first, second, third)) assertTrue(runBlocking { items.deleteItem(id) })
        assertEquals(setOf(doseSummary), platform.summaries)
        sync()
        assertTrue(platform.shown.keys.none { it.startsWith("dose:") })
        assertTrue(platform.summaries.isEmpty())
        assertTrue(platform.cancelledNotifications.containsAll(delivered.map { PlatformKeys.doseNotification(it.id) }))
    }

    @Test
    fun aSummaryMissedByACancellationIsRemovedByTheNextPass() {
        val id = create(form(480, name = "Iron"))
        val morning = dose(id, "2026-12-04", 480)
        setNow("2026-12-04T08:00")
        deliver(morning)
        // Android has not applied the cancel when Dosely looks for remaining children, so the summary stays.
        platform.leaveSummaryOnCancel = true
        assertEquals(DoseCommandResult.APPLIED, tap(platform.dosePosts.last(), DoseAction.SKIP))
        assertTrue(platform.shown.keys.none { it.startsWith("dose:") })
        assertEquals(setOf(doseSummary), platform.summaries)

        val sweepsBefore = platform.sweeps
        sync()
        assertTrue("sync starts with the sweep", platform.sweeps > sweepsBefore)
        assertTrue(platform.summaries.isEmpty())
    }

    @Test
    fun aSummaryWithARemainingChildIsNeverRemoved() {
        val first = create(form(480, name = "First"))
        val second = create(form(480, name = "Second"))
        setNow("2026-12-04T08:00")
        deliver(dose(first, "2026-12-04", 480))
        deliver(dose(second, "2026-12-04", 480))

        assertEquals(DoseCommandResult.APPLIED, tap(platform.dosePosts.first(), DoseAction.TAKEN))
        assertEquals(1, platform.shown.keys.count { it.startsWith("dose:") })
        assertEquals(setOf(doseSummary), platform.summaries)
        val sweepsBefore = platform.sweeps
        sync()
        assertTrue(platform.sweeps > sweepsBefore)
        assertEquals(setOf(doseSummary), platform.summaries)
        assertEquals(1, platform.shown.keys.count { it.startsWith("dose:") })
    }

    // ---- Low stock (DESIGN.md section 7, AC 4.4.1) ---------------------------------------------------------------

    @Test
    fun lowStockIsPostedWithRemindersOffAndABlockedEventIsNeverReplayed() {
        val id = create(form(480, reminders = false, tracked = true, count = 5, threshold = 3))
        assertEquals(StockUpdateResult.SAVED, runBlocking { container.stockRepository.updateRemainingCount(id, 3) })
        assertEquals(1, platform.stockPosts.size)
        assertEquals(id, platform.stockPosts.single().itemId)
        assertEquals(3, platform.stockPosts.single().remainingCount)
        assertEquals(StockAlertState.POSTED, events(id).single().state)
        // Moving within Low stock does not alert again (AC 4.4.3).
        runBlocking { container.stockRepository.updateRemainingCount(id, 0) }
        assertEquals(1, platform.stockPosts.size)

        val blocked = create(form(480, name = "Iron", reminders = false, tracked = true, count = 5, threshold = 3))
        platform.enabled = false
        runBlocking { container.stockRepository.updateRemainingCount(blocked, 2) }
        assertEquals(StockAlertState.BLOCKED, events(blocked).single().state)
        platform.enabled = true
        sync()
        assertEquals(1, platform.stockPosts.size)
    }

    @Test
    fun aPendingLowStockEventIsRecheckedBeforePosting() {
        // Commands without the after-commit step leave the events pending, as an interrupted dispatch would.
        val doses = DoseRepository(db, clock, StockRepository(db, clock))
        val id = create(form(480, reminders = false, tracked = true, count = 4, threshold = 3))
        val d = dose(id, "2026-12-04", 480)
        setNow("2026-12-04T08:00")

        // 4 -> Taken -> 3 -> Undo -> 4: the event no longer qualifies and is discarded without a notification.
        assertEquals(DoseCommandResult.APPLIED, runBlocking { doses.perform(d.id, DoseAction.TAKEN, 0) })
        assertEquals(3, count(id))
        assertEquals(StockAlertState.PENDING, events(id).single().state)
        assertEquals(DoseCommandResult.APPLIED, runBlocking { doses.perform(d.id, DoseAction.UNDO, 1) })
        assertEquals(4, count(id))
        sync()
        assertTrue(platform.stockPosts.isEmpty())
        assertTrue(events(id).isEmpty())

        // A new drop to 3 posts exactly one notification.
        assertEquals(DoseCommandResult.APPLIED, runBlocking { doses.perform(d.id, DoseAction.TAKEN, 2) })
        assertEquals(3, count(id))
        sync()
        sync()
        assertEquals(1, platform.stockPosts.size)
        assertEquals(StockAlertState.POSTED, events(id).single().state)
    }

    @Test
    fun aSupersededPendingLowStockEventIsDiscardedSoOnlyOneIsPosted() {
        val doses = DoseRepository(db, clock, StockRepository(db, clock))
        val id = create(form(480, reminders = false, tracked = true, count = 4, threshold = 3))
        val d = dose(id, "2026-12-04", 480)
        setNow("2026-12-04T08:00")
        // Taken -> Undo -> Taken before any dispatch: two pending events, one Low stock interval now.
        runBlocking {
            doses.perform(d.id, DoseAction.TAKEN, 0)
            doses.perform(d.id, DoseAction.UNDO, 1)
            doses.perform(d.id, DoseAction.TAKEN, 2)
        }
        // Undo already discarded the first event when the item left Low stock; only the current interval's remains.
        assertEquals(1, events(id).size)
        sync()
        assertEquals(1, platform.stockPosts.size)
        assertEquals(listOf(StockAlertState.POSTED), events(id).map { it.state })
    }

    // ---- Withdrawing a Low stock notification when Undo ends Low stock (DESIGN.md section 7, step 7) -------------

    @Test
    fun undoBeforePostingDiscardsThePendingLowStockEventAndTheNextDropPostsExactlyOne() {
        // The Taken commits without dispatch, as when the process stops right after commit.
        val doses = DoseRepository(db, clock, StockRepository(db, clock))
        val id = create(form(480, reminders = false, tracked = true, count = 4, threshold = 3))
        val d = dose(id, "2026-12-04", 480)
        setNow("2026-12-04T08:00")
        assertEquals(DoseCommandResult.APPLIED, runBlocking { doses.perform(d.id, DoseAction.TAKEN, 0) })
        assertEquals(StockAlertState.PENDING, events(id).single().state)

        // Undo back to 4 discards the pending event in its own transaction; nothing was shown, so nothing to cancel.
        assertEquals(DoseCommandResult.APPLIED, runBlocking { doses.perform(d.id, DoseAction.UNDO, 1) })
        assertEquals(4, count(id))
        assertTrue(events(id).isEmpty())
        assertTrue(cancellations().isEmpty())
        sync()
        assertTrue(platform.stockPosts.isEmpty())

        // The next drop to 3, through the app, posts exactly one notification right after commit.
        assertEquals(DoseCommandResult.APPLIED, perform(d, DoseAction.TAKEN))
        assertEquals(3, count(id))
        sync()
        assertEquals(1, platform.stockPosts.size)
        assertEquals(1, platform.shown.keys.count { it.startsWith("stock:") })
        assertEquals(StockAlertState.POSTED, events(id).single().state)
    }

    @Test
    fun undoAfterPostingRemovesTheShownLowStockNotificationAndTheNextDropPostsExactlyOne() {
        val id = create(form(480, reminders = false, tracked = true, count = 4, threshold = 3))
        val d = dose(id, "2026-12-04", 480)
        setNow("2026-12-04T08:00")

        // 4 -> Taken -> 3 posts one notification right after commit.
        assertEquals(DoseCommandResult.APPLIED, perform(d, DoseAction.TAKEN))
        val first = events(id).single()
        assertEquals(StockAlertState.POSTED, first.state)
        assertEquals(1, platform.stockPosts.size)
        assertTrue(platform.shown.containsKey(PlatformKeys.stockNotification(first.id)))

        // Undo back to 4 records the cancellation in its transaction (seen here without the after-commit step) ...
        val doses = DoseRepository(db, clock, StockRepository(db, clock))
        assertEquals(DoseCommandResult.APPLIED, runBlocking { doses.perform(d.id, DoseAction.UNDO, 1) })
        assertEquals(4, count(id))
        assertEquals(
            listOf(PlatformCancellationKind.NOTIFICATION to PlatformKeys.stockNotification(first.id)),
            cancellations().map { it.kind to it.platformKey },
        )
        // ... and the next pass removes the shown notification.
        sync()
        assertFalse(platform.shown.containsKey(PlatformKeys.stockNotification(first.id)))
        assertTrue(platform.cancelledNotifications.contains(PlatformKeys.stockNotification(first.id)))
        assertTrue(cancellations().isEmpty())

        // The next drop to 3 posts exactly one new notification.
        assertEquals(DoseCommandResult.APPLIED, perform(d, DoseAction.TAKEN))
        assertEquals(2, platform.stockPosts.size)
        val second = events(id).single { it.id != first.id }
        assertEquals(StockAlertState.POSTED, second.state)
        assertEquals(listOf(PlatformKeys.stockNotification(second.id)), platform.shown.keys.filter { it.startsWith("stock:") })
        sync()
        assertEquals(2, platform.stockPosts.size)
    }

    @Test
    fun undoInTheAppWithdrawsThePostedLowStockNotificationAfterCommit() {
        val id = create(form(480, reminders = false, tracked = true, count = 4, threshold = 3))
        val d = dose(id, "2026-12-04", 480)
        setNow("2026-12-04T08:00")
        perform(d, DoseAction.TAKEN)
        assertEquals(1, platform.shown.keys.count { it.startsWith("stock:") })
        assertEquals(DoseCommandResult.APPLIED, perform(d, DoseAction.UNDO))
        assertTrue(platform.shown.keys.none { it.startsWith("stock:") })
        assertTrue(cancellations().isEmpty())
    }

    @Test
    fun aPendingEventIsRecheckedBeforePostingEvenWhenTheItemChangedOutsideACommand() {
        val doses = DoseRepository(db, clock, StockRepository(db, clock))
        val id = create(form(480, reminders = false, tracked = true, count = 4, threshold = 3))
        val d = dose(id, "2026-12-04", 480)
        setNow("2026-12-04T08:00")
        runBlocking { doses.perform(d.id, DoseAction.TAKEN, 0) }
        assertEquals(StockAlertState.PENDING, events(id).single().state)
        // The stored item no longer qualifies; no command evaluated the change, so only the re-check can catch it.
        db.runInTransaction { db.openHelper.writableDatabase.execSQL("UPDATE items SET remaining_count = 9 WHERE id = $id") }
        sync()
        assertTrue(platform.stockPosts.isEmpty())
        assertTrue(events(id).isEmpty())
    }

    // ---- Dosely's own permission request: a wait tied to the save's own event (DESIGN.md section 7 exception) ----

    private val gate get() = container.reminderCoordinator

    /** A save that is followed by the permission request: opens the wait and passes it to the repository. */
    private fun createAskingPermission(form: ItemForm): Pair<Long, LowStockPermissionWait> {
        val wait = gate.openWait()
        val id = runBlocking { (container.itemRepository.createItem(form, permissionWait = wait) as ItemSaveResult.Saved).id }
        return id to wait
    }

    private fun itemIdNamed(name: String): Long = db.runInTransaction<Long> {
        db.query("SELECT id FROM items WHERE name = ?", arrayOf(name)).use { it.moveToFirst(); it.getLong(0) }
    }

    private fun lowItem(name: String) = form(480, name = name, reminders = false, tracked = true, count = 2, threshold = 3)

    private fun awaitState(id: Long, state: StockAlertState) {
        val deadline = System.currentTimeMillis() + 5_000
        while (events(id).singleOrNull()?.state != state) {
            check(System.currentTimeMillis() < deadline) { "event of item $id is ${events(id)}, expected $state" }
            Thread.sleep(20)
        }
    }

    @Test
    fun theEventOfTheSaveThatAsksPostsExactlyOneWhenGranted() {
        platform.enabled = false
        platform.requestNeeded = true
        val (id, wait) = createAskingPermission(lowItem("Zinc"))
        // The save's own after-commit pass leaves its event waiting instead of blocking it.
        assertEquals(StockAlertState.PENDING, events(id).single().state)
        gate.handOff(wait)
        sync()
        assertEquals(StockAlertState.PENDING, events(id).single().state)
        assertTrue(platform.stockPosts.isEmpty())

        platform.enabled = true
        platform.requestNeeded = false
        runBlocking { gate.requestAnswered(true) }
        assertEquals(1, platform.stockPosts.size)
        assertEquals(StockAlertState.POSTED, events(id).single().state)
        sync()
        assertEquals(1, platform.stockPosts.size)
    }

    @Test
    fun anOpenRequestNeverHoldsBackAnUnrelatedEvent() {
        platform.enabled = false
        platform.requestNeeded = true
        val (asking, wait) = createAskingPermission(lowItem("Zinc"))
        gate.handOff(wait)
        // Another command creates an event while the request is open: the normal rule blocks it at once.
        val other = create(lowItem("Iron"))
        assertEquals(StockAlertState.BLOCKED, events(other).single().state)
        assertEquals(StockAlertState.PENDING, events(asking).single().state)

        platform.enabled = true
        runBlocking { gate.requestAnswered(true) }
        assertEquals(listOf(asking), platform.stockPosts.map { it.itemId })
        assertEquals(StockAlertState.BLOCKED, events(other).single().state)
    }

    @Test
    fun aDeniedRequestBlocksItsEventEvenAfterALaterGrantInSettings() {
        platform.enabled = false
        platform.requestNeeded = true
        val (id, wait) = createAskingPermission(lowItem("Zinc"))
        gate.handOff(wait)
        runBlocking { gate.requestAnswered(false) }
        assertEquals(StockAlertState.BLOCKED, events(id).single().state)

        // Allowing notifications later in Settings does not replay it.
        platform.enabled = true
        platform.requestNeeded = false
        runBlocking { gate.requestAnswered(true) }
        sync()
        assertTrue(platform.stockPosts.isEmpty())
    }

    @Test
    fun onGrantAWaitingEventIsRecheckedAndDiscardedWhenTheItemNoLongerQualifies() {
        platform.enabled = false
        platform.requestNeeded = true
        val (id, wait) = createAskingPermission(lowItem("Zinc"))
        gate.handOff(wait)
        // The stored item stops qualifying without a command evaluating it; only the re-check on grant can tell.
        db.runInTransaction { db.openHelper.writableDatabase.execSQL("UPDATE items SET remaining_count = 9 WHERE id = $id") }

        platform.enabled = true
        runBlocking { gate.requestAnswered(true) }
        assertTrue(platform.stockPosts.isEmpty())
        assertTrue(events(id).isEmpty())
    }

    @Test
    fun aWaitAbandonedBeforeTheRequestIsLaunchedBlocksItsEventForGood() {
        platform.enabled = false
        platform.requestNeeded = true
        val (id, wait) = createAskingPermission(lowItem("Zinc"))
        // The screen was left before the request was launched.
        gate.abandonWait(wait)
        awaitState(id, StockAlertState.BLOCKED)

        platform.enabled = true
        platform.requestNeeded = false
        runBlocking { gate.requestAnswered(true) }
        sync()
        assertTrue(platform.stockPosts.isEmpty())
    }

    @Test
    fun withoutAnOpenRequestABlockedEventIsStillNeverReplayed() {
        platform.enabled = false
        val id = create(lowItem("Zinc"))
        assertEquals(StockAlertState.BLOCKED, events(id).single().state)
        platform.enabled = true
        runBlocking { gate.requestAnswered(true) }
        assertTrue(platform.stockPosts.isEmpty())
    }

    private fun formViewModel(store: ViewModelStore, repository: ItemRepository = container.itemRepository): ItemFormViewModel {
        val factory = viewModelFactory { initializer { ItemFormViewModel(null, FormSection.BASIC, repository, gate) } }
        return ViewModelProvider.create(store, factory)[ItemFormViewModel::class.java]
    }

    private fun ItemFormViewModel.fillLowItem(name: String) {
        onNameChange(name)
        onCategorySelect(ItemCategory.SUPPLEMENT)
        onAddTime(480)
        onRemindersChange(false)
        onTrackingChange(true)
        onRemainingCountChange("2")
        onThresholdChange("3")
    }

    @Test
    fun theFormHandsItsWaitToTheRequestAndTheAnswerEndsIt() {
        platform.enabled = false
        platform.requestNeeded = true
        val store = ViewModelStore()
        try {
            val viewModel = formViewModel(store)
            viewModel.fillLowItem("Zinc")
            viewModel.onSave()
            val saved = runBlocking { withTimeoutOrNull(5_000) { viewModel.uiState.first { it.savedItemId != null } } }
                ?: error("not saved: ${viewModel.uiState.value}")
            assertTrue(saved.requestNotificationPermission)
            val id = saved.savedItemId!!
            assertEquals(StockAlertState.PENDING, events(id).single().state)
            // The screen launches the request and navigates away; clearing the form no longer ends the wait.
            assertTrue(viewModel.onPermissionRequestLaunching())
            assertFalse(viewModel.onPermissionRequestLaunching())
            store.clear()
            sync()
            assertEquals(StockAlertState.PENDING, events(id).single().state)

            platform.enabled = true
            runBlocking { gate.requestAnswered(true) }
            assertEquals(1, platform.stockPosts.size)
        } finally {
            store.clear()
        }
    }

    @Test
    fun anInvalidSaveOrBackAfterSavingEndsTheWaitAndBlocksTheEvent() {
        platform.enabled = false
        platform.requestNeeded = true
        val store = ViewModelStore()
        try {
            val viewModel = formViewModel(store)
            viewModel.fillLowItem("")
            // An invalid save opens and ends a wait; an unrelated event afterwards is blocked by the normal rule.
            viewModel.onSave()
            runBlocking { withTimeoutOrNull(5_000) { viewModel.uiState.first { !it.saving } } } ?: error("still saving")
            assertTrue(viewModel.uiState.value.errors.name != null)
            val other = create(lowItem("Iron"))
            assertEquals(StockAlertState.BLOCKED, events(other).single().state)

            viewModel.onNameChange("Zinc")
            viewModel.onSave()
            val saved = runBlocking { withTimeoutOrNull(5_000) { viewModel.uiState.first { it.savedItemId != null } } }
                ?: error("not saved: ${viewModel.uiState.value}")
            val id = saved.savedItemId!!
            assertEquals(StockAlertState.PENDING, events(id).single().state)
            // Back before the request was launched: the form is cleared and its wait ends.
            store.clear()
            awaitState(id, StockAlertState.BLOCKED)

            platform.enabled = true
            platform.requestNeeded = false
            runBlocking { gate.requestAnswered(true) }
            sync()
            assertTrue(platform.stockPosts.isEmpty())
        } finally {
            store.clear()
        }
    }

    @Test
    fun aSaveCancelledAfterItsCommitEndsTheWaitAndBlocksTheEvent() {
        platform.enabled = false
        platform.requestNeeded = true
        // The after-commit pass of this repository never returns, so Back cancels the save after its commit.
        val committed = CompletableDeferred<Unit>()
        val repository = ItemRepository(
            db,
            clock,
            platformSync = {
                committed.complete(Unit)
                awaitCancellation()
            },
        )
        val store = ViewModelStore()
        try {
            val viewModel = formViewModel(store, repository)
            viewModel.fillLowItem("Zinc")
            viewModel.onSave()
            runBlocking { withTimeout(5_000) { committed.await() } }
            val id = itemIdNamed("Zinc")
            assertEquals(StockAlertState.PENDING, events(id).single().state)
            store.clear()
            awaitState(id, StockAlertState.BLOCKED)

            platform.enabled = true
            platform.requestNeeded = false
            runBlocking { gate.requestAnswered(true) }
            sync()
            assertTrue(platform.stockPosts.isEmpty())
        } finally {
            store.clear()
        }
    }

    // ---- Round 3: delivery versus Taken during the cancellation pass (DESIGN.md sections 4.2 and 8) -------------

    @Test
    fun aTakenRecordedWhileTheCancellationPassRunsStillRemovesTheNotificationForGood() {
        val id = create(form(480))
        val d = dose(id, "2026-12-04", 480)
        setNow("2026-12-04T08:00")
        deliver(d)
        // Remind later commits without its after-commit pass, so the dismissal of the 08:00 notification is pending.
        val doses = DoseRepository(db, clock, StockRepository(db, clock))
        setNow("2026-12-04T08:01")
        assertEquals(DoseCommandResult.APPLIED, runBlocking { doses.perform(d.id, DoseAction.REMIND_LATER, 0) })
        assertTrue(cancellations().any { it.platformKey == PlatformKeys.doseNotification(d.id) })

        // While the pass cancels that record, the snooze fires and the user taps Taken on the new notification.
        setNow("2026-12-04T08:16")
        val scope = CoroutineScope(Dispatchers.IO)
        var concurrent: Deferred<DoseCommandResult>? = null
        platform.onCancelNotification = { key ->
            if (concurrent == null && key == PlatformKeys.doseNotification(d.id)) {
                concurrent = scope.async {
                    platform.fire(d.id, 2)
                    container.reminderCoordinator.deliverReminder(d.id, 2)
                    container.notificationActions.handle(d.id, DoseAction.TAKEN, 0, 2)
                }
                // Give the concurrent work every chance to run between the pass's Android call and its delete.
                Thread.sleep(500)
            }
        }
        sync()
        val result = runBlocking { concurrent!!.await() }
        platform.onCancelNotification = null

        assertEquals(DoseCommandResult.APPLIED, result)
        assertEquals(DoseStatus.TAKEN, reload(d)!!.status)
        assertFalse(platform.shown.containsKey(PlatformKeys.doseNotification(d.id)))
        assertTrue(cancellations().isEmpty())
        // Nothing for the dose appears later.
        assertEquals(ReminderDelivery.STALE, runBlocking { container.reminderCoordinator.deliverReminder(d.id, 2) })
        sync()
        assertFalse(platform.shown.containsKey(PlatformKeys.doseNotification(d.id)))
    }

    @Test
    fun aLateCancellationRetryDoesNotRemoveANewerNotificationOfTheSameDose() {
        val id = create(form(480))
        val d = dose(id, "2026-12-04", 480)
        setNow("2026-12-04T08:00")
        deliver(d)
        // Dismissing the 08:00 notification after Remind later fails and is kept for retry.
        platform.failCancellations = true
        setNow("2026-12-04T08:01")
        assertEquals(DoseCommandResult.APPLIED, perform(d, DoseAction.REMIND_LATER))
        assertTrue(cancellations().any { it.platformKey == PlatformKeys.doseNotification(d.id) })

        // The snooze is delivered before the retry: its post makes the old record obsolete.
        setNow("2026-12-04T08:16")
        assertEquals(ReminderDelivery.POSTED, deliver(d))
        platform.failCancellations = false
        sync()
        assertTrue(platform.shown.containsKey(PlatformKeys.doseNotification(d.id)))
        assertEquals(2L, (platform.shown[PlatformKeys.doseNotification(d.id)] as DoseReminderContent).planRevision)
        assertTrue(cancellations().isEmpty())
    }

    // ---- Round 3: a rejected Remind later keeps Taken and Skip (DESIGN.md sections 6 and 8) ---------------------

    @Test
    fun aStaleRemindLaterAfterRemindersAreTurnedOffArmsNothingAndKeepsTakenAndSkip() {
        val id = create(form(480))
        val d = dose(id, "2026-12-04", 480)
        setNow("2026-12-04T08:00")
        deliver(d)
        val shown = platform.dosePosts.last()
        assertTrue(DoseAction.REMIND_LATER in shown.actions)

        update(id, form(480, reminders = false))
        setNow("2026-12-04T08:05")
        val armsBefore = platform.armHistory.size
        assertEquals(DoseCommandResult.UNAVAILABLE, tap(shown, DoseAction.REMIND_LATER))
        assertFalse(platform.everArmed(d.id, armsBefore))
        assertTrue(platform.armed.isEmpty())
        assertEquals(ReminderKind.SCHEDULED, plan(d)!!.kind)

        // The shown notification stays, with only the actions that are still valid.
        val refreshed = platform.shown[PlatformKeys.doseNotification(d.id)] as DoseReminderContent
        assertEquals(listOf(DoseAction.TAKEN, DoseAction.SKIP), refreshed.actions)
        assertEquals(DoseCommandResult.APPLIED, tap(refreshed, DoseAction.TAKEN))
        assertFalse(platform.shown.containsKey(PlatformKeys.doseNotification(d.id)))
    }

    @Test
    fun aStaleRemindLaterAfterTheScheduleIsRemovedKeepsTakenAndSkip() {
        val id = create(form(480))
        val d = dose(id, "2026-12-04", 480)
        setNow("2026-12-04T08:00")
        deliver(d)
        val shown = platform.dosePosts.last()
        setNow("2026-12-04T08:05")
        update(id, form())
        assertEquals(DoseStatus.PENDING, reload(d)!!.status)

        val armsBefore = platform.armHistory.size
        assertEquals(DoseCommandResult.UNAVAILABLE, tap(shown, DoseAction.REMIND_LATER))
        assertFalse(platform.everArmed(d.id, armsBefore))
        val refreshed = platform.shown[PlatformKeys.doseNotification(d.id)] as DoseReminderContent
        assertEquals(listOf(DoseAction.TAKEN, DoseAction.SKIP), refreshed.actions)
        assertEquals(DoseCommandResult.APPLIED, tap(refreshed, DoseAction.SKIP))
        assertEquals(DoseStatus.MISSED, reload(d)!!.status)
    }

    @Test
    fun aRejectedActionRemovesTheNotificationOnlyWhenNoActionIsValidAnyMore() {
        val id = create(form(480))
        val d = dose(id, "2026-12-04", 480)
        setNow("2026-12-04T08:00")
        deliver(d)
        val shown = platform.dosePosts.last()
        // Two days later the dose can no longer be answered.
        setNow("2026-12-06T08:30")
        assertEquals(DoseCommandResult.UNAVAILABLE, tap(shown, DoseAction.TAKEN))
        assertFalse(platform.shown.containsKey(PlatformKeys.doseNotification(d.id)))
        assertEquals(DoseStatus.PENDING, reload(d)!!.status)
    }

    // ---- Horizon maintenance (DESIGN.md section 4.4) -------------------------------------------------------------

    @Test
    fun theMaintenancePassExtendsTheHorizonAndArmsTheNextOne() {
        val id = create(form(480))
        assertEquals(local("2026-12-05T00:00"), platform.maintenanceAt)
        assertTrue(runBlocking { db.doseDao().getDoses(id) }.none { it.originalDate == "2026-12-10" })

        // The maintenance alarm fires after midnight with no visible activity: the receiver runs the sync pass.
        setNow("2026-12-05T00:01")
        assertTrue(runBlocking { container.scheduleSync.run() })
        assertTrue(runBlocking { db.doseDao().getDoses(id) }.any { it.originalDate == "2026-12-10" })
        assertEquals(local("2026-12-06T00:00"), platform.maintenanceAt)
        // The plans that came into the arming window are armed.
        assertEquals(1, platform.armedFor(dose(id, "2026-12-06", 480).id).size)
    }

    // ---- Zone change (DESIGN.md section 4.4, verified with step 8) -----------------------------------------------

    @Test
    fun aZoneChangeMovesScheduledAlarmsDoesNotArmPassedOnesAndKeepsTheSnoozeInstant() {
        val id = create(form(480, 600))
        val eight = dose(id, "2026-12-04", 480)
        val ten = dose(id, "2026-12-04", 600)
        setNow("2026-12-04T08:00")
        assertEquals(DoseCommandResult.APPLIED, perform(eight, DoseAction.REMIND_LATER))
        val snoozeDue = local("2026-12-04T08:15")
        setNow("2026-12-04T08:05")

        // Eastward to Moscow (+2 h): 10:00 local becomes 08:00 Bratislava time, which has already passed.
        clock.zoneId = ZoneId.of("Europe/Moscow")
        assertTrue(runBlocking { container.scheduleSync.run() })
        assertEquals(mapOf(2L to snoozeDue), platform.armedFor(eight.id))
        assertTrue(platform.cancelledAlarms.contains(ten.id to 1L))
        assertTrue(platform.armedFor(ten.id).isEmpty())
        // Tomorrow's 08:00 follows the new zone.
        assertEquals(
            setOf(LocalDateTime.parse("2026-12-05T08:00").atZone(ZoneId.of("Europe/Moscow")).toInstant()),
            platform.armedFor(dose(id, "2026-12-05", 480).id).values.toSet(),
        )
    }

    // ---- Step 8: zone change reconciliation (DESIGN.md section 4.4) -----------------------------------------------

    private val moscow: ZoneId = ZoneId.of("Europe/Moscow")

    private fun scheduleSync() = assertTrue(runBlocking { container.scheduleSync.run() })

    /**
     * Same local date (Friday 4 December in both zones). The 10:00 reminder, now 08:00 Bratislava time and passed,
     * expires: PROCESSED, its alarm cancelled, never posted, and a late callback of its alarm is stale. The snooze
     * set at 08:00 still fires at its original absolute instant.
     */
    @Test
    fun aZoneChangeWithoutADateChangeExpiresAPassedReminderAndDeliversTheSnoozeAtItsInstant() {
        val id = create(form(480, 600))
        val eight = dose(id, "2026-12-04", 480)
        val ten = dose(id, "2026-12-04", 600)
        setNow("2026-12-04T08:00")
        assertEquals(ReminderDelivery.POSTED, deliver(eight))
        assertEquals(DoseCommandResult.APPLIED, perform(eight, DoseAction.REMIND_LATER))
        val snooze = plan(eight)!!
        val snoozeDue = local("2026-12-04T08:15")
        assertEquals(snoozeDue.toEpochMilli(), snooze.dueAt)
        setNow("2026-12-04T08:05")

        clock.zoneId = moscow
        assertEquals(LocalDate.parse("2026-12-04"), LocalDate.ofInstant(clock.now(), moscow))
        scheduleSync()

        assertEquals(
            DoseReminderEntity(ten.id, ReminderKind.SCHEDULED, local("2026-12-04T10:00", moscow).toEpochMilli(), 1, ReminderState.PROCESSED),
            plan(ten),
        )
        assertTrue(platform.cancelledAlarms.contains(ten.id to 1L))
        assertTrue(platform.armedFor(ten.id).isEmpty())
        assertTrue(cancellations().none { it.platformKey == PlatformKeys.alarm(ten.id, 1) }) // cleared after success
        assertEquals(ReminderDelivery.STALE, runBlocking { container.reminderCoordinator.deliverReminder(ten.id, 1) })
        assertEquals(snooze, plan(eight))
        assertEquals(mapOf(snooze.planRevision to snoozeDue), platform.armedFor(eight.id))

        // The snooze is delivered at its original instant; the expired reminder never is.
        clock.instant = snoozeDue
        assertEquals(ReminderDelivery.POSTED, deliver(eight))
        assertEquals(snooze.planRevision, platform.dosePosts.last().planRevision)
        scheduleSync()
        assertTrue(platform.dosePosts.none { it.doseId == ten.id })
        assertTrue(platform.armedFor(ten.id).isEmpty())
    }

    /**
     * Round trip: the plan expires in Moscow; after the return it is PENDING again with a higher revision and an armed
     * alarm, while a callback or a notification action carrying the old revision is rejected.
     */
    @Test
    fun aRoundTripPlansTheExpiredReminderAgainAndRejectsTheOldRevision() {
        val id = create(form(600))
        val ten = dose(id, "2026-12-04", 600)
        assertEquals(mapOf(1L to local("2026-12-04T10:00")), platform.armedFor(ten.id))
        setNow("2026-12-04T08:05")
        clock.zoneId = moscow
        scheduleSync()
        assertEquals(ReminderState.PROCESSED, plan(ten)!!.state)
        assertTrue(platform.armedFor(ten.id).isEmpty())

        clock.zoneId = zone
        scheduleSync()
        val replanned = plan(ten)!!
        assertEquals(
            DoseReminderEntity(ten.id, ReminderKind.SCHEDULED, local("2026-12-04T10:00").toEpochMilli(), 2, ReminderState.PENDING),
            replanned,
        )
        assertEquals(mapOf(2L to local("2026-12-04T10:00")), platform.armedFor(ten.id))

        // The old revision is stale for alarm callbacks and notification actions.
        assertEquals(ReminderDelivery.STALE, runBlocking { container.reminderCoordinator.deliverReminder(ten.id, 1) })
        assertEquals(
            DoseCommandResult.STALE,
            runBlocking { container.notificationActions.handle(ten.id, DoseAction.TAKEN, 0, 1) },
        )
        assertEquals(DoseStatus.PENDING, reload(ten)!!.status)
        assertEquals(replanned, plan(ten))
        assertTrue(platform.dosePosts.isEmpty())

        // The new plan delivers once at 10:00 with its own revision.
        setNow("2026-12-04T10:00")
        assertEquals(ReminderDelivery.POSTED, deliver(ten))
        assertEquals(2L, platform.dosePosts.single().planRevision)
    }

    /** 08:00 and 20:00 at 07:00 CET; at 07:30 CET Moscow puts 08:00 into the past: the 08:00 dose is displaced. */
    private fun displaceTheMorningDose(): Long {
        val id = create(form(480, 1200))
        setNow("2026-12-04T07:30")
        clock.zoneId = moscow
        scheduleSync()
        val eight = dose(id, "2026-12-04", 480)
        assertTrue(eight.zoneDisplaced)
        assertEquals(ReminderState.PROCESSED, plan(eight)!!.state)
        assertTrue(platform.armedFor(eight.id).isEmpty())
        return id
    }

    private fun assertNoPlanOrAlarmForTheOrphanAfterTheReturn(id: Long) {
        val eight = dose(id, "2026-12-04", 480)
        val planBefore = plan(eight)
        assertNull(eight.dailyDoseTimeId)
        clock.zoneId = zone
        scheduleSync()
        scheduleSync()
        // The dose of the removed time does not return to the future: it keeps its stored past instant and flag ...
        assertEquals(eight, reload(eight))
        assertTrue(reload(eight)!!.scheduledAt < clock.now().toEpochMilli())
        // ... and gets no plan and no alarm.
        assertEquals(planBefore, plan(eight)) // still PROCESSED/CANCELLED at its old revision
        assertTrue(platform.armedFor(eight.id).isEmpty())
        // The kept 20:00 dose keeps exactly one armed alarm.
        assertEquals(1, platform.armedFor(dose(id, "2026-12-04", 1200).id).size)
    }

    /** The removed 08:00 time of a displaced dose: after the return no plan, no alarm; 20:00 stays armed. */
    @Test
    fun aRemovedTimeOfADisplacedDoseIsNotPlannedOrArmedAfterTheReturn() {
        val id = displaceTheMorningDose()
        update(id, form(1200))
        assertNoPlanOrAlarmForTheOrphanAfterTheReturn(id)
    }

    @Test
    fun aRemovedTimeStaysUnarmedWhenRemindersAreTurnedOffAndOnWhileDisplaced() {
        val id = displaceTheMorningDose()
        update(id, form(1200))
        update(id, form(1200, reminders = false))
        assertTrue(platform.armed.isEmpty())
        update(id, form(1200))
        assertNoPlanOrAlarmForTheOrphanAfterTheReturn(id)
    }

    /** The other order: reminders are toggled while displaced first, the time is removed afterwards. */
    @Test
    fun aTimeRemovedAfterTheTogglesWhileDisplacedIsNotArmedAfterTheReturn() {
        val id = displaceTheMorningDose()
        update(id, form(480, 1200, reminders = false))
        update(id, form(480, 1200))
        update(id, form(1200))
        assertNoPlanOrAlarmForTheOrphanAfterTheReturn(id)
    }

    /** Control: the time is kept, so the displaced dose is planned and armed again exactly once after the return. */
    @Test
    fun aKeptTimeOfADisplacedDoseIsArmedAgainExactlyOnceAfterTheReturn() {
        val id = displaceTheMorningDose()
        update(id, form(480, 1200, reminders = false))
        update(id, form(480, 1200))
        val eight = dose(id, "2026-12-04", 480)
        clock.zoneId = zone
        scheduleSync()
        scheduleSync()
        assertEquals(mapOf(2L to local("2026-12-04T08:00")), platform.armedFor(eight.id))
        assertEquals(
            DoseReminderEntity(eight.id, ReminderKind.SCHEDULED, local("2026-12-04T08:00").toEpochMilli(), 2, ReminderState.PENDING),
            plan(eight),
        )
    }

    /** A re-linked orphan is an ordinary dose of a kept time: one new plan and one armed alarm; 20:00 stays armed once. */
    private fun assertRelinkedEightIsArmedOnce(id: Long, eightId: Long) {
        val eight = dose(id, "2026-12-04", 480)
        assertEquals(eightId, eight.id)
        assertNotNull(eight.dailyDoseTimeId)
        assertFalse(eight.zoneDisplaced)
        assertEquals(local("2026-12-04T08:00").toEpochMilli(), eight.scheduledAt)
        assertEquals(
            DoseReminderEntity(eight.id, ReminderKind.SCHEDULED, eight.scheduledAt, 2, ReminderState.PENDING),
            plan(eight),
        )
        scheduleSync()
        scheduleSync()
        assertEquals(mapOf(2L to local("2026-12-04T08:00")), platform.armedFor(eight.id))
        assertEquals(2L, plan(eight)!!.planRevision)
        assertEquals(1, platform.armedFor(dose(id, "2026-12-04", 1200).id).size)
    }

    /** A1: removed, re-added while still displaced, re-linked by the return pass: planned and armed once. */
    @Test
    fun aDoseRelinkedDuringTheReturnPassIsArmedExactlyOnce() {
        val id = displaceTheMorningDose()
        val eight = dose(id, "2026-12-04", 480)
        update(id, form(1200))
        update(id, form(480, 1200))
        assertNull(dose(id, "2026-12-04", 480).dailyDoseTimeId)
        clock.zoneId = zone
        scheduleSync()
        assertRelinkedEightIsArmedOnce(id, eight.id)
    }

    /** A2: reminders off at removal, return, then the time is re-added with reminders on in one save. */
    @Test
    fun reAddingTheTimeWithRemindersOnInOneSaveArmsTheDose() {
        val id = displaceTheMorningDose()
        val eight = dose(id, "2026-12-04", 480)
        update(id, form(1200, reminders = false))
        clock.zoneId = zone
        scheduleSync()
        assertTrue(platform.armedFor(eight.id).isEmpty())
        update(id, form(480, 1200))
        assertRelinkedEightIsArmedOnce(id, eight.id)
    }

    /** The last time is removed while displaced: no move, no plan, no alarm after the return; re-adding arms it once. */
    @Test
    fun removingTheLastTimeLeavesTheDisplacedDosePastAndReAddingItArmsOnce() {
        val id = create(form(480))
        setNow("2026-12-04T07:30")
        clock.zoneId = moscow
        scheduleSync()
        val eight = dose(id, "2026-12-04", 480)
        assertTrue(eight.zoneDisplaced)
        update(id, form())
        assertTrue(platform.armed.isEmpty())
        val before = dose(id, "2026-12-04", 480)
        val planBefore = plan(eight)
        val armsBefore = platform.armHistory.size

        clock.zoneId = zone
        scheduleSync()
        scheduleSync()
        assertEquals(before, reload(eight))
        assertEquals(planBefore, plan(eight))
        assertFalse(platform.everArmed(eight.id, armsBefore))
        assertTrue(platform.armed.isEmpty())

        setNow("2026-12-04T07:45")
        update(id, form(480))
        val after = reload(eight)!!
        assertEquals(local("2026-12-04T08:00").toEpochMilli(), after.scheduledAt)
        assertFalse(after.zoneDisplaced)
        assertEquals(
            DoseReminderEntity(eight.id, ReminderKind.SCHEDULED, after.scheduledAt, 2, ReminderState.PENDING),
            plan(eight),
        )
        scheduleSync()
        assertEquals(mapOf(2L to local("2026-12-04T08:00")), platform.armedFor(eight.id))
        assertEquals(1, runBlocking { db.doseDao().getDoses(id).count { it.originalDate == "2026-12-04" && it.minuteOfDay == 480 } })
    }

    /** A3: the time is re-added after the return: the re-linked dose gets its 08:00 alarm. */
    @Test
    fun reAddingTheTimeAfterTheReturnArmsTheDose() {
        val id = displaceTheMorningDose()
        val eight = dose(id, "2026-12-04", 480)
        update(id, form(1200))
        clock.zoneId = zone
        scheduleSync()
        assertTrue(platform.armedFor(eight.id).isEmpty()) // still an orphan: no alarm
        setNow("2026-12-04T07:45")
        update(id, form(480, 1200))
        assertRelinkedEightIsArmedOnce(id, eight.id)
    }

    // ---- A Pending orphan that was never displaced (Taken -> time removed -> Undo; DESIGN.md 4.4, 6) ----------------

    private val kiritimati: ZoneId = ZoneId.of("Pacific/Kiritimati")

    /**
     * 20:00 and 22:00 created at 07:00 CET; the 20:00 dose is answered Taken at [takenAt], the 20:00 time is removed
     * at [removedAt] (the answered dose survives as an orphan) and Undo runs at [undoneAt]: Pending, never displaced,
     * future, no link, CANCELLED plan, no alarm. Returns the item id.
     */
    private fun answerRemoveAndUndoTheEveningDose(takenAt: String, removedAt: String, undoneAt: String): Long {
        setNow("2026-12-04T07:00")
        val id = create(form(1200, 1320))
        val twenty = dose(id, "2026-12-04", 1200)
        setNow(takenAt)
        assertEquals(DoseCommandResult.APPLIED, perform(twenty, DoseAction.TAKEN))
        setNow(removedAt)
        update(id, form(1320))
        setNow(undoneAt)
        assertEquals(DoseCommandResult.APPLIED, perform(twenty, DoseAction.UNDO))
        val orphan = reload(twenty)!!
        assertNull(orphan.dailyDoseTimeId)
        assertEquals(DoseStatus.PENDING, orphan.status)
        assertFalse(orphan.zoneDisplaced)
        assertEquals(local("2026-12-04T20:00").toEpochMilli(), orphan.scheduledAt)
        assertEquals(ReminderState.CANCELLED, plan(orphan)!!.state)
        assertTrue(platform.armedFor(orphan.id).isEmpty())
        return id
    }

    /** A zone change and the return leave the orphan's row and plan as they were: no plan change, no alarm. */
    private fun assertOrphanUntouchedByTheRoundTrip(id: Long, other: ZoneId) {
        val before = dose(id, "2026-12-04", 1200)
        val planBefore = plan(before)
        val armsBefore = platform.armHistory.size
        val twentyTwo = dose(id, "2026-12-04", 1320)

        clock.zoneId = other
        scheduleSync()
        assertEquals(before, reload(before)) // same scheduled_at, zone_displaced still 0
        assertEquals(planBefore, plan(before))
        assertTrue(platform.armedFor(before.id).isEmpty())

        clock.zoneId = zone
        scheduleSync()
        scheduleSync()
        assertEquals(before, reload(before))
        assertEquals(planBefore, plan(before))
        assertTrue(platform.armedFor(before.id).isEmpty())
        assertFalse(platform.everArmed(before.id, armsBefore))
        assertEquals(local("2026-12-04T22:00").toEpochMilli(), reload(twentyTwo)!!.scheduledAt)
        assertEquals(1, platform.armedFor(twentyTwo.id).size) // the kept 22:00 time stays armed once
    }

    @Test
    fun aPendingOrphanThatWasNeverDisplacedGetsNoPlanOrAlarmInAZoneChangeAndTheReturn() {
        val id = answerRemoveAndUndoTheEveningDose("2026-12-04T07:10", "2026-12-04T07:15", "2026-12-04T07:20")
        assertOrphanUntouchedByTheRoundTrip(id, kiritimati) // 20:00 there (06:00 UTC) is past at 06:20 UTC
    }

    @Test
    fun theRealisticMoscowTripLeavesAnUndoneRemovedEveningDoseAtTwentyHundred() {
        val id = answerRemoveAndUndoTheEveningDose("2026-12-04T18:20", "2026-12-04T18:20", "2026-12-04T18:20")
        assertOrphanUntouchedByTheRoundTrip(id, moscow) // 20:00 Moscow (17:00 UTC) is past at 17:20 UTC
    }

    /** Re-adding 20:00 re-links the dose, but it was answered: Undo precedence keeps the CANCELLED plan and arms nothing. */
    @Test
    fun reAddingTheTimeAfterTheRoundTripRelinksTheUndoneDoseWithoutAnAlarm() {
        val id = answerRemoveAndUndoTheEveningDose("2026-12-04T07:10", "2026-12-04T07:15", "2026-12-04T07:20")
        assertOrphanUntouchedByTheRoundTrip(id, kiritimati)
        val orphan = dose(id, "2026-12-04", 1200)
        val cancelled = plan(orphan)
        val armsBefore = platform.armHistory.size

        setNow("2026-12-04T07:45")
        update(id, form(1200, 1320))
        scheduleSync()
        val relinked = reload(orphan)!!
        assertNotNull(relinked.dailyDoseTimeId)
        assertEquals(orphan.scheduledAt, relinked.scheduledAt)
        assertFalse(relinked.zoneDisplaced)
        assertEquals(cancelled, plan(relinked))
        assertFalse(platform.everArmed(orphan.id, armsBefore))
        assertTrue(platform.armedFor(orphan.id).isEmpty())
        assertEquals(1, runBlocking { db.doseDao().getDoses(id).count { it.originalDate == "2026-12-04" && it.minuteOfDay == 1200 } })
        assertEquals(1, platform.armedFor(dose(id, "2026-12-04", 1320).id).size)
    }

    /**
     * Accepted trade-off (DESIGN.md section 4.4): a delivered but unanswered reminder whose displaced dose a later zone
     * change moves back into the future gets exactly one new reminder, which replaces the earlier notification (same
     * identity). A delivery can precede the dose time by up to [ReminderCoordinator.EARLY_TOLERANCE_MS], so the dose
     * is still in the future when the eastward change displaces it. A dose delivered on time and left Overdue is never
     * displaced, so a westward change does not plan it again.
     */
    @Test
    fun aDeliveredUnansweredDoseMovedBackIntoTheFutureGetsOneNewReminderThatReplacesTheOldNotification() {
        val id = create(form(480, 600))
        val eight = dose(id, "2026-12-04", 480)
        val d = dose(id, "2026-12-04", 600)

        // The 08:00 reminder is delivered on time and left unanswered: Overdue, not displaced.
        setNow("2026-12-04T08:00")
        assertEquals(ReminderDelivery.POSTED, deliver(eight))

        // The 10:00 reminder arrives 30 s early; the dose is still in the future.
        clock.instant = local("2026-12-04T09:59:30")
        assertEquals(ReminderDelivery.POSTED, deliver(d))
        val first = platform.dosePosts.last()
        assertEquals(d.id, first.doseId)

        // Eastward to Moscow: 10:00 there has passed, so the dose is displaced; its plan is already PROCESSED.
        clock.instant = local("2026-12-04T09:59:40")
        clock.zoneId = moscow
        scheduleSync()
        assertTrue(reload(d)!!.zoneDisplaced)
        assertEquals(1L, plan(d)!!.planRevision)
        assertEquals(ReminderState.PROCESSED, plan(d)!!.state)

        // Back home: the displaced dose returns to 10:00 and gets one new plan on the same row.
        clock.instant = local("2026-12-04T09:59:50")
        clock.zoneId = zone
        scheduleSync()
        val newDue = local("2026-12-04T10:00")
        assertEquals(DoseReminderEntity(d.id, ReminderKind.SCHEDULED, newDue.toEpochMilli(), 2, ReminderState.PENDING), plan(d))
        assertEquals(mapOf(2L to newDue), platform.armedFor(d.id))
        assertFalse(reload(d)!!.zoneDisplaced)
        scheduleSync()
        assertEquals(2L, plan(d)!!.planRevision) // planned once, not again on the next pass
        // The 08:00 dose was Overdue before the zone changes: no new plan.
        assertEquals(ReminderState.PROCESSED, plan(eight)!!.state)
        assertEquals(1L, plan(eight)!!.planRevision)
        assertTrue(platform.armedFor(eight.id).isEmpty())

        // An action from the earlier notification is stale.
        assertEquals(DoseCommandResult.STALE, tap(first, DoseAction.TAKEN))
        assertEquals(DoseStatus.PENDING, reload(d)!!.status)

        clock.instant = newDue
        val postsBefore = platform.dosePosts.size
        assertEquals(ReminderDelivery.POSTED, deliver(d))
        assertEquals(postsBefore + 1, platform.dosePosts.size)
        val key = PlatformKeys.doseNotification(d.id)
        assertEquals(1, platform.shown.keys.count { it == key })
        assertEquals(2L, (platform.shown[key] as DoseReminderContent).planRevision)

        // No further reminder for the dose.
        scheduleSync()
        assertEquals(ReminderState.PROCESSED, plan(d)!!.state)
        assertTrue(platform.armedFor(d.id).isEmpty())
        assertEquals(postsBefore + 1, platform.dosePosts.size)
    }

    /** A displaced dose of an item with reminders off returns to its future time without a plan or an alarm. */
    @Test
    fun aDisplacedDoseOfAnItemWithRemindersOffReturnsWithoutAPlanOrAlarm() {
        val id = create(form(600, reminders = false))
        val d = dose(id, "2026-12-04", 600)
        assertNull(plan(d))
        setNow("2026-12-04T08:05")
        clock.zoneId = moscow
        scheduleSync()
        assertTrue(reload(d)!!.zoneDisplaced)
        assertEquals(local("2026-12-04T10:00", moscow).toEpochMilli(), reload(d)!!.scheduledAt)

        clock.zoneId = zone
        scheduleSync()
        assertEquals(d, reload(d)) // original time, zone_displaced = 0
        assertNull(plan(d))
        assertFalse(platform.everArmed(d.id))
        assertTrue(platform.dosePosts.isEmpty())
    }

    /**
     * A displaced dose marked Taken and then undone stays displaced (responses and Undo leave the flag alone). After the
     * return to the original zone its future time is restored, but its cancelled reminder is not planned again.
     */
    @Test
    fun aDisplacedDoseTakenAndUndoneReturnsToItsTimeWithoutANewReminder() {
        val id = create(form(600))
        val d = dose(id, "2026-12-04", 600)
        setNow("2026-12-04T08:05")
        clock.zoneId = moscow
        scheduleSync()
        assertTrue(reload(d)!!.zoneDisplaced)
        assertEquals(ReminderState.PROCESSED, plan(d)!!.state)

        assertEquals(DoseCommandResult.APPLIED, perform(d, DoseAction.TAKEN))
        assertTrue(reload(d)!!.zoneDisplaced)
        assertEquals(DoseCommandResult.APPLIED, perform(d, DoseAction.UNDO))
        val undone = reload(d)!!
        assertEquals(DoseStatus.PENDING, undone.status)
        assertTrue(undone.zoneDisplaced)
        val cancelled = plan(d)!!
        assertEquals(ReminderState.CANCELLED, cancelled.state)
        val armsBefore = platform.armHistory.size

        clock.zoneId = zone
        scheduleSync()
        val back = reload(d)!!
        assertEquals(local("2026-12-04T10:00").toEpochMilli(), back.scheduledAt)
        assertFalse(back.zoneDisplaced)
        assertEquals(DoseStatus.PENDING, back.status)
        assertEquals(cancelled, plan(d))
        assertFalse(platform.everArmed(d.id, armsBefore))
        assertTrue(platform.armedFor(d.id).isEmpty())
    }

    /**
     * After the same round trip, an answered dose, an undone dose whose plan is CANCELLED, an item whose reminders were
     * turned off and an item whose schedule was removed get no new plan; a control item does.
     */
    @Test
    fun answeredCancelledRemindersOffAndUnscheduledDosesGetNoNewPlanAfterARoundTrip() {
        val control = create(form(600, name = "Control"))
        val answeredItem = create(form(600, name = "Answered"))
        val undoneItem = create(form(600, name = "Undone"))
        val offItem = create(form(600, name = "Off"))
        val unscheduledItem = create(form(600, name = "Unscheduled"))
        val controlDose = dose(control, "2026-12-04", 600)
        val answered = dose(answeredItem, "2026-12-04", 600)
        val undone = dose(undoneItem, "2026-12-04", 600)
        val off = dose(offItem, "2026-12-04", 600)
        val unscheduled = dose(unscheduledItem, "2026-12-04", 600)

        setNow("2026-12-04T08:05")
        assertEquals(DoseCommandResult.APPLIED, perform(answered, DoseAction.TAKEN))
        assertEquals(DoseCommandResult.APPLIED, perform(undone, DoseAction.TAKEN))
        assertEquals(DoseCommandResult.APPLIED, perform(undone, DoseAction.UNDO))
        assertEquals(ReminderState.CANCELLED, plan(undone)!!.state)

        clock.zoneId = moscow
        scheduleSync()
        assertEquals(ReminderState.PROCESSED, plan(off)!!.state)
        assertEquals(ReminderState.PROCESSED, plan(unscheduled)!!.state)
        update(offItem, form(600, name = "Off", reminders = false))
        update(unscheduledItem, form(name = "Unscheduled"))
        val before = listOf(answered, undone, off, unscheduled).associate { it.id to plan(it) }
        val unscheduledBefore = reload(unscheduled)!!
        assertTrue(unscheduledBefore.zoneDisplaced)
        assertNull(unscheduledBefore.dailyDoseTimeId) // the removed (last) time left an orphan
        val armsBefore = platform.armHistory.size

        clock.zoneId = zone
        scheduleSync()

        // The control dose is planned again, so the round trip did happen.
        assertEquals(ReminderState.PENDING, plan(controlDose)!!.state)
        assertEquals(2L, plan(controlDose)!!.planRevision)
        assertEquals(1, platform.armedFor(controlDose.id).size)

        assertEquals(DoseStatus.TAKEN, reload(answered)!!.status)
        assertEquals(DoseStatus.PENDING, reload(undone)!!.status)
        // The undone dose (time kept) is Pending and back in the future, still without a reminder. The dose of the
        // removed last time does not move: it keeps its stored past instant and flag (DESIGN.md section 4.4).
        assertEquals(local("2026-12-04T10:00").toEpochMilli(), reload(undone)!!.scheduledAt)
        assertEquals(unscheduledBefore, reload(unscheduled))
        for (d in listOf(answered, undone, off, unscheduled)) {
            assertEquals(before[d.id], plan(d))
            assertFalse(platform.everArmed(d.id, armsBefore))
            assertTrue(platform.armedFor(d.id).isEmpty())
        }
        assertEquals(ReminderState.CANCELLED, plan(answered)!!.state)
        assertEquals(ReminderState.CANCELLED, plan(undone)!!.state)
        assertTrue(platform.dosePosts.isEmpty())
    }

    // ---- reminders cancelled only by turning them off, then a zone round trip (DESIGN.md sections 4.4 and 6) ------

    /** Plan revisions armed for [d] since [fromIndex] of the arm history; repeated arming of one identity counts once. */
    private fun armedRevisionsSince(d: DoseEntity, fromIndex: Int): Set<Long> =
        platform.armHistory.drop(fromIndex).filter { it.first == d.id }.map { it.second }.toSet()

    /** Exactly one SCHEDULED/PENDING plan at 10:00 with one armed alarm, and a further pass changes nothing. */
    private fun assertPlannedOnceAtTen(d: DoseEntity, armsFrom: Int) {
        val ten = local("2026-12-04T10:00")
        val p = plan(d)!!
        assertEquals(ReminderKind.SCHEDULED, p.kind)
        assertEquals(ReminderState.PENDING, p.state)
        assertEquals(ten.toEpochMilli(), p.dueAt)
        assertEquals(mapOf(p.planRevision to ten), platform.armedFor(d.id))
        assertEquals(setOf(p.planRevision), armedRevisionsSince(d, armsFrom))
        scheduleSync()
        sync()
        assertEquals(p, plan(d))
        assertEquals(mapOf(p.planRevision to ten), platform.armedFor(d.id))
        assertEquals(setOf(p.planRevision), armedRevisionsSince(d, armsFrom))
    }

    /**
     * A never-answered dose whose plan was CANCELLED only because reminders were turned off is displaced and returns.
     * Turning reminders on while it is displaced or only after its return gives the same result: exactly one
     * SCHEDULED/PENDING plan at its original time with one armed alarm.
     */
    @Test
    fun remindersTurnedOnWhileDisplacedOrAfterTheReturnPlanTheCancelledReminderExactlyOnce() {
        val duringItem = create(form(600, name = "During"))
        val afterItem = create(form(600, name = "After"))
        val during = dose(duringItem, "2026-12-04", 600)
        val after = dose(afterItem, "2026-12-04", 600)

        setNow("2026-12-04T08:00")
        update(duringItem, form(600, name = "During", reminders = false))
        update(afterItem, form(600, name = "After", reminders = false))
        assertEquals(ReminderState.CANCELLED, plan(during)!!.state)
        assertEquals(ReminderState.CANCELLED, plan(after)!!.state)

        setNow("2026-12-04T08:05")
        clock.zoneId = moscow
        scheduleSync()
        assertTrue(reload(during)!!.zoneDisplaced)
        assertTrue(reload(after)!!.zoneDisplaced)
        assertEquals(ReminderState.CANCELLED, plan(during)!!.state)

        // Order 1: reminders on while the dose is displaced (its time is past, so nothing is armed yet).
        val armsDuring = platform.armHistory.size
        update(duringItem, form(600, name = "During"))
        assertEquals(ReminderState.CANCELLED, plan(during)!!.state)
        assertFalse(platform.everArmed(during.id, armsDuring))

        clock.zoneId = zone
        scheduleSync()
        assertFalse(reload(during)!!.zoneDisplaced)
        assertPlannedOnceAtTen(during, armsDuring)
        // Order 2: reminders are still off at the return, so nothing is planned yet.
        assertEquals(ReminderState.CANCELLED, plan(after)!!.state)
        assertTrue(platform.armedFor(after.id).isEmpty())

        val armsAfter = platform.armHistory.size
        update(afterItem, form(600, name = "After"))
        assertPlannedOnceAtTen(after, armsAfter)

        // Both orders end in the same plan.
        assertEquals(plan(during)!!.copy(doseId = 0), plan(after)!!.copy(doseId = 0))
        assertTrue(platform.dosePosts.isEmpty())
    }

    /**
     * A plan the zone change expired (PROCESSED) while reminders were then turned off during the displacement: turning
     * reminders on before or after the return gives the same single reminder at the original time.
     */
    @Test
    fun anExpiredPlanWithRemindersOffDuringTheDisplacementIsPlannedOnceInEitherOrder() {
        val duringItem = create(form(600, name = "During"))
        val afterItem = create(form(600, name = "After"))
        val during = dose(duringItem, "2026-12-04", 600)
        val after = dose(afterItem, "2026-12-04", 600)

        setNow("2026-12-04T08:05")
        clock.zoneId = moscow
        scheduleSync()
        assertEquals(ReminderState.PROCESSED, plan(during)!!.state)
        assertEquals(ReminderState.PROCESSED, plan(after)!!.state)
        update(duringItem, form(600, name = "During", reminders = false))
        update(afterItem, form(600, name = "After", reminders = false))

        val armsDuring = platform.armHistory.size
        update(duringItem, form(600, name = "During"))
        clock.zoneId = zone
        scheduleSync()
        assertPlannedOnceAtTen(during, armsDuring)
        assertEquals(ReminderState.PROCESSED, plan(after)!!.state)
        assertTrue(platform.armedFor(after.id).isEmpty())

        val armsAfter = platform.armHistory.size
        update(afterItem, form(600, name = "After"))
        assertPlannedOnceAtTen(after, armsAfter)
        assertEquals(plan(during)!!.copy(doseId = 0), plan(after)!!.copy(doseId = 0))
    }

    /** Turning reminders off and on does not repeat a reminder already delivered at the dose's current time. */
    @Test
    fun turningRemindersBackOnDoesNotRepeatADeliveredReminder() {
        val id = create(form(600))
        val d = dose(id, "2026-12-04", 600)
        setNow("2026-12-04T09:59:30")
        sync()
        deliver(d)
        assertEquals(ReminderState.PROCESSED, plan(d)!!.state)
        val delivered = plan(d)!!
        val posts = platform.dosePosts.size

        setNow("2026-12-04T09:59:40")
        update(id, form(600, reminders = false))
        val armsBefore = platform.armHistory.size
        update(id, form(600))
        assertEquals(delivered, plan(d))
        assertFalse(platform.everArmed(d.id, armsBefore))
        assertEquals(posts, platform.dosePosts.size)
    }

    /**
     * Undo precedence: a displaced dose answered with Taken and undone keeps its cancelled reminder whether reminders
     * are turned off and on while it is displaced or after its return.
     */
    @Test
    fun anUndoneDisplacedDoseGetsNoReminderWhenRemindersAreToggledInEitherOrder() {
        val duringItem = create(form(600, name = "During"))
        val afterItem = create(form(600, name = "After"))
        val during = dose(duringItem, "2026-12-04", 600)
        val after = dose(afterItem, "2026-12-04", 600)

        setNow("2026-12-04T08:05")
        for (d in listOf(during, after)) {
            assertEquals(DoseCommandResult.APPLIED, perform(d, DoseAction.TAKEN))
            assertEquals(DoseCommandResult.APPLIED, perform(d, DoseAction.UNDO))
        }
        clock.zoneId = moscow
        scheduleSync()
        assertTrue(reload(during)!!.zoneDisplaced)
        val armsBefore = platform.armHistory.size

        update(duringItem, form(600, name = "During", reminders = false))
        update(duringItem, form(600, name = "During"))
        clock.zoneId = zone
        scheduleSync()
        update(afterItem, form(600, name = "After", reminders = false))
        update(afterItem, form(600, name = "After"))
        scheduleSync()

        for (d in listOf(during, after)) {
            val back = reload(d)!!
            assertEquals(DoseStatus.PENDING, back.status)
            assertEquals(local("2026-12-04T10:00").toEpochMilli(), back.scheduledAt)
            assertFalse(back.zoneDisplaced)
            assertEquals(ReminderState.CANCELLED, plan(d)!!.state)
            assertFalse(platform.everArmed(d.id, armsBefore))
            assertTrue(platform.armedFor(d.id).isEmpty())
        }
    }
}
