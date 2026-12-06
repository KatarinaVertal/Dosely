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
import com.dosely.app.data.DoselyDatabase
import com.dosely.app.data.ItemSaveResult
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
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Step 9: the receiver for `ACTION_TIMEZONE_CHANGED` and `ACTION_TIME_CHANGED` (DESIGN.md sections 4.4 and 8). Checks
 * that the manifest routes both system broadcasts to [SystemTimeReceiver], and that what the receiver runs reconciles
 * the step 8 zone rules and the 60-minute grace period, with an injected clock, an in-memory Room database and a
 * recording platform. The system broadcasts themselves are protected and are checked on the emulator.
 */
@RunWith(AndroidJUnit4::class)
class SystemTimeReceiverTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val zone: ZoneId = ZoneId.of("Europe/Bratislava")
    private lateinit var db: DoselyDatabase
    private lateinit var clock: FakeTimeProvider
    private lateinit var platform: RecordingReminderPlatform
    private lateinit var container: AppContainer

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(context, DoselyDatabase::class.java).build()
        clock = FakeTimeProvider(local("2026-12-04T05:00"), zone)
        platform = RecordingReminderPlatform()
        container = AppContainer(db, clock, platform)
    }

    @After
    fun tearDown() = db.close()

    private fun local(text: String, z: ZoneId = zone): Instant = LocalDateTime.parse(text).atZone(z).toInstant()

    private fun create(name: String, minute: Int): DoseEntity = runBlocking {
        val form = ItemForm(name = name, category = ItemCategory.SUPPLEMENT, dailyTimes = listOf(minute), remindersEnabled = true)
        val id = (container.itemRepository.createItem(form) as ItemSaveResult.Saved).id
        db.doseDao().getDoses(id).single { it.originalDate == "2026-12-04" }
    }

    private fun plan(d: DoseEntity): DoseReminderEntity = runBlocking { db.doseDao().getReminder(d.id)!! }

    private fun receive(action: String) {
        assertTrue(SystemTimeReceiver.handles(action))
        assertTrue(runBlocking { SystemTimeReceiver.reconcile(container) })
    }

    /** Android fires every alarm the moved clock has passed: deliver this plan's alarm now. */
    private fun fire(d: DoseEntity, revision: Long): ReminderDelivery = runBlocking {
        platform.fire(d.id, revision)
        container.reminderCoordinator.deliverReminder(d.id, revision)
    }

    @Test
    @Suppress("DEPRECATION") // The int flag overloads also run on API 26-32 (minSdk 26).
    fun theManifestRoutesBothSystemTimeBroadcastsToTheReceiver() {
        val expected = ComponentName(context, SystemTimeReceiver::class.java)
        for (action in listOf(Intent.ACTION_TIMEZONE_CHANGED, Intent.ACTION_TIME_CHANGED)) {
            val receivers = context.packageManager.queryBroadcastReceivers(
                Intent(action).setPackage(context.packageName),
                0,
            ).map { ComponentName(it.activityInfo.packageName, it.activityInfo.name) }
            assertEquals(action, listOf(expected), receivers)
        }
        // Only the system sends these broadcasts; the receiver is not exported to other apps.
        val info = context.packageManager.getReceiverInfo(expected, 0)
        assertFalse(info.exported)
        assertEquals("android.intent.action.TIME_SET", Intent.ACTION_TIME_CHANGED)
        assertFalse(SystemTimeReceiver.handles(Intent.ACTION_DATE_CHANGED))
        assertFalse(SystemTimeReceiver.handles(null))
    }

    @Test
    fun aZoneChangeBroadcastMovesFutureAlarmsExpiresPassedOnesAndKeepsTheSnoozeInstant() {
        val eight = create("Snoozed", 480)
        val ten = create("Passed", 600)
        val noon = create("Future", 720)
        clock.instant = local("2026-12-04T08:00")
        assertEquals(DoseCommandResult.APPLIED, runBlocking { container.doseRepository.perform(eight.id, DoseAction.REMIND_LATER, 0) })
        val snooze = plan(eight)
        clock.instant = local("2026-12-04T08:05")

        // Eastward to Moscow (+2 h), same local date: 10:00 Moscow is 08:00 here (passed), 12:00 Moscow is 10:00.
        val moscow = ZoneId.of("Europe/Moscow")
        clock.zoneId = moscow
        receive(Intent.ACTION_TIMEZONE_CHANGED)

        assertEquals(ReminderState.PROCESSED, plan(ten).state)
        assertTrue(platform.armedFor(ten.id).isEmpty())
        assertEquals(snooze, plan(eight))
        assertEquals(mapOf(snooze.planRevision to local("2026-12-04T08:15")), platform.armedFor(eight.id))
        val movedNoon = plan(noon)
        assertEquals(ReminderKind.SCHEDULED, movedNoon.kind)
        assertEquals(ReminderState.PENDING, movedNoon.state)
        assertEquals(local("2026-12-04T12:00", moscow).toEpochMilli(), movedNoon.dueAt)
        assertEquals(mapOf(movedNoon.planRevision to local("2026-12-04T12:00", moscow)), platform.armedFor(noon.id))
        assertTrue(platform.dosePosts.isEmpty())
    }

    @Test
    fun theTimeMovedForward10MinutesPastAReminderStillPostsIt() {
        val ten = create("Ten", 600)
        val revision = plan(ten).planRevision
        clock.instant = local("2026-12-04T09:55")
        receive(Intent.ACTION_TIME_CHANGED)

        // The user moves the clock forward to 10:05: the pass leaves the plan alone and Android's callback posts it.
        clock.instant = local("2026-12-04T10:05")
        receive(Intent.ACTION_TIME_CHANGED)
        assertEquals(ReminderState.PENDING, plan(ten).state)
        assertEquals(mapOf(revision to local("2026-12-04T10:00")), platform.armedFor(ten.id))
        assertEquals(ReminderDelivery.POSTED, fire(ten, revision))
        assertEquals(listOf(ten.id), platform.dosePosts.map { it.doseId })
    }

    @Test
    fun theTimeMovedForward2HoursPastAReminderPostsNothingInEitherOrder() {
        val passFirst = create("Pass first", 600)
        val callbackFirst = create("Callback first", 600)
        val passRevision = plan(passFirst).planRevision
        val callbackRevision = plan(callbackFirst).planRevision

        clock.instant = local("2026-12-04T09:55").plus(Duration.ofHours(2))
        // The callback arrives before the broadcast's pass: it closes its plan without posting.
        assertEquals(ReminderDelivery.EXPIRED, fire(callbackFirst, callbackRevision))
        receive(Intent.ACTION_TIME_CHANGED)
        // The pass closes the other plan; its callback arriving afterwards is stale.
        assertEquals(ReminderDelivery.STALE, fire(passFirst, passRevision))

        for (d in listOf(passFirst, callbackFirst)) {
            assertEquals(ReminderState.PROCESSED, plan(d).state)
            assertTrue(platform.armedFor(d.id).isEmpty())
        }
        assertTrue(platform.dosePosts.isEmpty())
    }
}
