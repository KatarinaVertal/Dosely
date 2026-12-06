package com.dosely.app.reminders

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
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
import com.dosely.app.data.InMemoryZoneNoticeStore
import com.dosely.app.data.ItemSaveResult
import com.dosely.app.data.ReminderKind
import com.dosely.app.data.ReminderState
import com.dosely.app.domain.DoseAction
import com.dosely.app.domain.DoseDisplayStatus
import com.dosely.app.domain.DosePlanner
import com.dosely.app.domain.ItemCategory
import com.dosely.app.domain.ItemForm
import com.dosely.app.domain.TodayProjector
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
 * Step 11: restoring reminders after a restart (DESIGN.md sections 4.4 and 8, AC 2.3.6 and 2.3.7). The manifest check
 * and the handler checks mirror the step 9 receiver tests. A restart is simulated with the persisted Room database,
 * an advanced injected clock and a new [AppContainer] with an empty recording platform, because a restart clears every
 * Android alarm and notification. `BOOT_COMPLETED` itself is protected and is checked with a real reboot on the
 * emulator.
 */
@RunWith(AndroidJUnit4::class)
class BootReceiverTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val zone: ZoneId = ZoneId.of("Europe/Bratislava")
    private lateinit var db: DoselyDatabase
    private lateinit var clock: FakeTimeProvider
    private lateinit var before: RecordingReminderPlatform
    private lateinit var container: AppContainer

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(context, DoselyDatabase::class.java).build()
        clock = FakeTimeProvider(local("2026-12-03T05:00"), zone)
        before = RecordingReminderPlatform()
        container = AppContainer(db, clock, before)
    }

    @After
    fun tearDown() = db.close()

    private fun local(text: String, z: ZoneId = zone): Instant = LocalDateTime.parse(text).atZone(z).toInstant()

    private fun setNow(text: String) {
        clock.instant = local(text)
    }

    private fun create(name: String, minute: Int, reminders: Boolean = true): Long = runBlocking {
        val form = ItemForm(name = name, category = ItemCategory.SUPPLEMENT, dailyTimes = listOf(minute), remindersEnabled = reminders)
        (container.itemRepository.createItem(form) as ItemSaveResult.Saved).id
    }

    private fun dose(itemId: Long, date: String): DoseEntity = runBlocking {
        db.doseDao().getDoses(itemId).single { it.originalDate == date }
    }

    private fun plan(d: DoseEntity): DoseReminderEntity? = runBlocking { db.doseDao().getReminder(d.id) }

    private fun status(d: DoseEntity): DoseStatus = runBlocking { db.doseDao().getDose(d.id)!!.status }

    private fun perform(d: DoseEntity, action: DoseAction) = assertEquals(
        DoseCommandResult.APPLIED,
        runBlocking { container.doseRepository.perform(d.id, action, 0) },
    )

    /** The device restarted: nothing is armed or shown any more, only Room and the clock remain. */
    private fun restart(zoneNotice: InMemoryZoneNoticeStore = InMemoryZoneNoticeStore(zone.id)): Pair<AppContainer, RecordingReminderPlatform> {
        val platform = RecordingReminderPlatform()
        return AppContainer(db, clock, platform, zoneNotice) to platform
    }

    private fun boot(restarted: AppContainer) {
        assertTrue(BootReceiver.handles(Intent.ACTION_BOOT_COMPLETED))
        assertTrue(runBlocking { BootReceiver.restore(restarted) })
    }

    private fun plans(): List<DoseReminderEntity> = runBlocking {
        db.openHelper.readableDatabase.query("SELECT dose_id FROM dose_reminders ORDER BY dose_id").use { c ->
            buildList { while (c.moveToNext()) add(db.doseDao().getReminder(c.getLong(0))!!) }
        }
    }

    // ---- manifest and handler ----------------------------------------------------------------------------------

    @Test
    @Suppress("DEPRECATION") // The int flag overloads also run on API 26-32 (minSdk 26).
    fun theManifestRoutesBootCompletedToTheNonExportedReceiverAndRequestsThePermission() {
        val expected = ComponentName(context, BootReceiver::class.java)
        val receivers = context.packageManager.queryBroadcastReceivers(
            Intent(Intent.ACTION_BOOT_COMPLETED).setPackage(context.packageName),
            0,
        ).map { ComponentName(it.activityInfo.packageName, it.activityInfo.name) }
        assertEquals(listOf(expected), receivers)

        // The system delivers BOOT_COMPLETED to a receiver that is not exported; other apps cannot reach it.
        val info = context.packageManager.getReceiverInfo(expected, 0)
        assertFalse(info.exported)
        assertFalse(info.directBootAware)

        // Credential-protected Room: the locked-boot broadcast is not handled.
        val locked = context.packageManager.queryBroadcastReceivers(
            Intent(Intent.ACTION_LOCKED_BOOT_COMPLETED).setPackage(context.packageName),
            0,
        )
        assertTrue(locked.isEmpty())
        assertFalse(BootReceiver.handles(Intent.ACTION_LOCKED_BOOT_COMPLETED))
        assertFalse(BootReceiver.handles(Intent.ACTION_TIME_CHANGED))
        assertFalse(BootReceiver.handles(null))

        val requested = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
            .requestedPermissions.orEmpty().toList()
        assertTrue(requested.contains("android.permission.RECEIVE_BOOT_COMPLETED"))
    }

    // ---- a start after downtime --------------------------------------------------------------------------------

    @Test
    fun aStartAfterDowntimeRestoresFutureRemindersAndSnoozesAndExpiresThePassedOnesWithoutPosting() {
        val future = dose(create("Future", 720), "2026-12-05")
        val recent = dose(create("Recent", 585), "2026-12-05") // 09:45
        val snoozeGone = dose(create("Snooze gone", 480), "2026-12-05")
        val snoozeLive = dose(create("Snooze live", 480), "2026-12-05")
        val answered = dose(create("Answered", 480), "2026-12-05")
        val off = dose(create("Reminders off", 570, reminders = false), "2026-12-05") // 09:30
        assertNull(plan(off))

        setNow("2026-12-05T09:20")
        perform(snoozeGone, DoseAction.REMIND_LATER) // due 09:35
        perform(answered, DoseAction.TAKEN)
        setNow("2026-12-05T09:50")
        perform(snoozeLive, DoseAction.REMIND_LATER) // due 10:05
        val liveSnooze = plan(snoozeLive)!!
        val futurePlan = plan(future)!!
        assertEquals(ReminderKind.SNOOZED, liveSnooze.kind)
        assertEquals(ReminderState.CANCELLED, plan(answered)!!.state)

        // The device is turned off at 09:55 and starts at 10:00: the 09:45 reminder and the 09:35 snooze came due
        // before it was turned off, still within 60 minutes, which a running device would deliver. A restart expires
        // every plan that is due at boot, whenever its time passed.
        setNow("2026-12-05T10:00")
        val (restarted, after) = restart()
        boot(restarted)

        // Future reminder and unexpired snooze: same plans, re-armed at their instants with the same revisions.
        assertEquals(futurePlan, plan(future))
        assertEquals(liveSnooze, plan(snoozeLive))
        assertEquals(mapOf(futurePlan.planRevision to local("2026-12-05T12:00")), after.armedFor(future.id))
        assertEquals(mapOf(liveSnooze.planRevision to local("2026-12-05T10:05")), after.armedFor(snoozeLive.id))
        // The next days of the horizon inside the 48-hour arming window are armed as well.
        val tomorrowNoon = dose(future.itemId, "2026-12-06")
        assertEquals(mapOf(plan(tomorrowNoon)!!.planRevision to local("2026-12-06T12:00")), after.armedFor(tomorrowNoon.id))
        // The midnight maintenance alarm.
        assertEquals(DosePlanner.nextHorizonRefresh(clock.now(), zone), after.maintenanceAt)
        assertEquals(local("2026-12-06T00:00"), after.maintenanceAt)

        // Passed during downtime: expired at once, no notification, nothing armed, the dose stays Pending.
        for (d in listOf(recent, snoozeGone)) {
            assertEquals(ReminderState.PROCESSED, plan(d)!!.state)
            assertTrue(after.armedFor(d.id).isEmpty())
            assertEquals(DoseStatus.PENDING, status(d))
        }
        assertEquals(ReminderKind.SNOOZED, plan(snoozeGone)!!.kind)
        assertTrue(after.dosePosts.isEmpty())
        assertTrue(after.shown.isEmpty())
        assertTrue(after.stockPosts.isEmpty())
        // A late callback of an expired plan is stale.
        assertEquals(
            ReminderDelivery.STALE,
            runBlocking { restarted.reminderCoordinator.deliverReminder(recent.id, plan(recent)!!.planRevision) },
        )

        // Answered doses and reminders-off items are untouched and get no alarm.
        assertEquals(ReminderState.CANCELLED, plan(answered)!!.state)
        assertEquals(DoseStatus.TAKEN, status(answered))
        assertTrue(after.armedFor(answered.id).isEmpty())
        assertNull(plan(off))
        assertEquals(DoseStatus.PENDING, status(off))
        assertTrue(after.armedFor(off.id).isEmpty())

        // Nothing but the restored plans is armed.
        val armedDoses = after.armed.keys.map { it.first }.toSet()
        assertTrue(armedDoses.containsAll(setOf(future.id, snoozeLive.id, tomorrowNoon.id)))
        assertTrue(armedDoses.intersect(setOf(recent.id, snoozeGone.id, answered.id, off.id)).isEmpty())

        // The unanswered doses show as Overdue under the Today rules.
        val projection = runBlocking {
            TodayProjector.project(
                restarted.doseRepository.observeTodayOccurrences(TodayProjector.queryWindow(clock.now(), zone)).first(),
                clock.now(), zone, null,
            )
        }
        val overdue = projection.rows.filter { it.status == DoseDisplayStatus.OVERDUE }.map { it.doseId }.toSet()
        assertTrue(overdue.containsAll(setOf(recent.id, snoozeGone.id, off.id)))
        assertFalse(future.id in overdue)
    }

    @Test
    fun aRestartAfterTwoDaysExpiresEveryPassedPlanAtOnceAndADoseFromBeforeYesterdayDoesNotAppear() {
        val itemId = create("Old", 420) // 07:00; the doses of 12-03 to 12-08 get plans
        val future = create("Evening", 1200) // 20:00
        val dec3 = dose(itemId, "2026-12-03")
        val dec4 = dose(itemId, "2026-12-04")
        val dec5 = dose(itemId, "2026-12-05")
        val eveningToday = dose(future, "2026-12-05")

        // No pass ran during the two days of downtime: all three 07:00 plans are still PENDING.
        setNow("2026-12-05T10:00")
        assertTrue(listOf(dec3, dec4, dec5).all { plan(it)!!.state == ReminderState.PENDING })
        val (restarted, after) = restart()
        boot(restarted)

        // Even the plan of 12-05 07:00, three hours old, expires; a plain pass would also close it, but for the plans
        // inside 60 minutes only the restart path does (the previous test).
        assertTrue(listOf(dec3, dec4, dec5).all { plan(it)!!.state == ReminderState.PROCESSED })
        assertTrue(listOf(dec3, dec4, dec5).all { after.armedFor(it.id).isEmpty() })
        assertTrue(after.dosePosts.isEmpty())
        assertEquals(ReminderState.PENDING, plan(eveningToday)!!.state)
        assertEquals(mapOf(plan(eveningToday)!!.planRevision to local("2026-12-05T20:00")), after.armedFor(eveningToday.id))

        val projection = runBlocking {
            TodayProjector.project(
                restarted.doseRepository.observeTodayOccurrences(TodayProjector.queryWindow(clock.now(), zone)).first(),
                clock.now(), zone, null,
            )
        }
        // Today shows 12-05 as Overdue and Yesterday shows 12-04 as Overdue; 12-03 appears nowhere. Nothing was written.
        assertEquals(DoseDisplayStatus.OVERDUE, projection.rows.single { it.doseId == dec5.id }.status)
        assertEquals(DoseDisplayStatus.OVERDUE, projection.yesterdayRows.single { it.doseId == dec4.id }.status)
        assertFalse((projection.rows + projection.yesterdayRows).any { it.doseId == dec3.id })
        assertEquals(DoseStatus.PENDING, status(dec3))
        assertEquals(DoseStatus.PENDING, status(dec5))
    }

    @Test
    fun aPlainPassKeepsAPlanInsideTheGracePeriodButTheRestartExpiresIt() {
        val recent = dose(create("Recent", 585), "2026-12-05") // 09:45
        setNow("2026-12-05T10:00")
        val (plain, plainPlatform) = restart()
        assertTrue(runBlocking { plain.scheduleSync.run() })
        assertEquals(ReminderState.PENDING, plan(recent)!!.state) // a running device would still deliver it
        assertTrue(plainPlatform.armedFor(recent.id).isEmpty()) // never armed again once past

        val (restarted, after) = restart()
        boot(restarted)
        assertEquals(ReminderState.PROCESSED, plan(recent)!!.state)
        assertTrue(after.armedFor(recent.id).isEmpty())
        assertTrue(after.dosePosts.isEmpty())
    }

    @Test
    fun theReceiverRunningTwiceChangesNothing() {
        val future = dose(create("Future", 720), "2026-12-05")
        val recent = dose(create("Recent", 585), "2026-12-05")
        val snooze = dose(create("Snooze", 480), "2026-12-05")
        setNow("2026-12-05T09:50")
        perform(snooze, DoseAction.REMIND_LATER)
        setNow("2026-12-05T10:00")

        val (restarted, after) = restart()
        boot(restarted)
        val plansAfterFirst = plans()
        val armedAfterFirst = LinkedHashMap(after.armed)
        val maintenance = after.maintenanceAt
        val cancellationsLeft = runBlocking { db.platformDao().getCancellations() }

        boot(restarted)
        assertEquals(plansAfterFirst, plans())
        assertEquals(armedAfterFirst, after.armed)
        assertEquals(maintenance, after.maintenanceAt)
        assertEquals(cancellationsLeft, runBlocking { db.platformDao().getCancellations() })
        assertTrue(cancellationsLeft.isEmpty())
        assertTrue(after.dosePosts.isEmpty())
        assertEquals(ReminderState.PROCESSED, plan(recent)!!.state)
        assertEquals(ReminderState.PENDING, plan(future)!!.state)
        assertEquals(ReminderKind.SNOOZED, plan(snooze)!!.kind)

        // A second restart in a fresh process with the same data restores the same alarms.
        val (again, afterAgain) = restart()
        boot(again)
        assertEquals(plansAfterFirst, plans())
        assertEquals(armedAfterFirst, afterAgain.armed)
    }

    // ---- the time zone notice ----------------------------------------------------------------------------------

    @Test
    fun aBootInTheSameZoneRaisesNoNoticeAndADifferentStoredZoneDoes() {
        create("Vitamin", 720)
        setNow("2026-12-05T10:00")

        val first = InMemoryZoneNoticeStore() // first start of the app ever: nothing to compare with
        val (fresh, _) = restart(first)
        boot(fresh)
        assertFalse(fresh.zoneChangeNotice.pending.value)
        assertEquals(zone.id, first.lastZoneId())

        val same = InMemoryZoneNoticeStore(zone.id)
        val (sameZone, _) = restart(same)
        boot(sameZone)
        boot(sameZone)
        assertFalse(sameZone.zoneChangeNotice.pending.value)
        assertFalse(same.noticePending())

        // The zone really differs from the stored one after the restart: the notice is legitimate, and shows once.
        val moved = InMemoryZoneNoticeStore("America/New_York")
        val (changed, _) = restart(moved)
        boot(changed)
        assertTrue(changed.zoneChangeNotice.pending.value)
        assertEquals(zone.id, moved.lastZoneId())
        assertTrue(moved.noticePending())
    }
}
