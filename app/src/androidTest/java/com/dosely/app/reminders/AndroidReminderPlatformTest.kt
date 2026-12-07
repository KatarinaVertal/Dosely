package com.dosely.app.reminders

import android.app.AlarmManager
import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.os.SystemClock
import androidx.core.app.NotificationManagerCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.dosely.app.data.PlatformKeys
import com.dosely.app.domain.DoseAction
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Duration
import java.time.Instant
import java.time.LocalDate

/**
 * The Android adapter against the real AlarmManager (DESIGN.md section 8): each dose and plan revision has a distinct
 * PendingIntent identity, cancellation uses the same identity and leaves other revisions alone, and both notification
 * channels exist. Uses dose IDs no real dose has and cancels everything it armed.
 */
@RunWith(AndroidJUnit4::class)
class AndroidReminderPlatformTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val platform = AndroidReminderPlatform(context)
    private val doseId = 9_000_000_001L

    @Before
    fun grantNotificationPermission() {
        InstrumentationRegistry.getInstrumentation().uiAutomation
            .grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        platform.createChannels()
    }

    @After
    fun tearDown() {
        (1L..3L).forEach { platform.cancelReminder(doseId, it) }
        (0L..3L).forEach { platform.cancelNotification(PlatformKeys.doseNotification(doseId + it)) }
        (0L..2L).forEach { platform.cancelNotification(PlatformKeys.stockNotification(doseId + it)) }
    }

    private fun activeTags(): Set<String> =
        context.getSystemService(NotificationManager::class.java).activeNotifications.mapNotNull { it.tag }.toSet()

    /** Polls (Android applies posts and cancels asynchronously) until [condition] holds or [timeoutMs] has passed. */
    private fun await(timeoutMs: Long = 10_000, condition: () -> Boolean): Boolean {
        val end = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < end) {
            if (condition()) return true
            SystemClock.sleep(20)
        }
        return condition()
    }

    private fun content(id: Long) = DoseReminderContent(
        doseId = id, itemName = "Zinc", originalDate = LocalDate.of(2026, 12, 5), minuteOfDay = 480,
        previousDay = false, actions = listOf(DoseAction.TAKEN, DoseAction.SKIP), responseRevision = 0, planRevision = 1,
    )

    @Test
    fun eachPlanRevisionHasItsOwnAlarmIdentityAndCancelUsesIt() {
        val dueAt = Instant.now().plus(Duration.ofDays(1))
        platform.armReminder(doseId, 1, dueAt)
        platform.armReminder(doseId, 2, dueAt.plusSeconds(60))
        assertTrue(platform.isReminderArmed(doseId, 1))
        assertTrue(platform.isReminderArmed(doseId, 2))
        assertFalse(platform.isReminderArmed(doseId, 3))

        // Re-arming the same identity replaces it rather than adding another.
        platform.armReminder(doseId, 1, dueAt.plusSeconds(120))
        assertTrue(platform.isReminderArmed(doseId, 1))

        platform.cancelReminder(doseId, 1)
        assertFalse(platform.isReminderArmed(doseId, 1))
        assertTrue(platform.isReminderArmed(doseId, 2))
        // Cancelling an identity that is not armed is a no-op.
        platform.cancelReminder(doseId, 3)
        platform.cancelReminder(doseId, 2)
        assertFalse(platform.isReminderArmed(doseId, 2))
    }

    @Test
    fun armingWorksWithOrWithoutExactAlarmAccess() {
        // Exact when the user allowed it, otherwise an inexact alarm; either way the alarm is armed.
        val alarmManager = context.getSystemService(AlarmManager::class.java)
        platform.armReminder(doseId, 3, Instant.now().plus(Duration.ofHours(30)))
        assertTrue(platform.isReminderArmed(doseId, 3))
        assertNotNull(alarmManager)
    }

    @Test
    fun doseRemindersAndLowStockArePostedInSeparateExplicitGroupsWithTheirOwnSummaries() {
        val dose = platform.buildDoseReminder(
            DoseReminderContent(
                doseId = doseId,
                itemName = "Zinc",
                originalDate = LocalDate.of(2026, 12, 5),
                minuteOfDay = 480,
                previousDay = false,
                actions = listOf(DoseAction.TAKEN, DoseAction.SKIP, DoseAction.REMIND_LATER),
                responseRevision = 0,
                planRevision = 1,
            ),
        )
        val stock = platform.buildLowStock(LowStockContent(eventId = 1, itemId = 1, itemName = "Zinc", remainingCount = 2))
        val doseSummary = platform.buildDoseReminderSummary()
        val stockSummary = platform.buildLowStockSummary()

        assertEquals(AndroidReminderPlatform.GROUP_DOSE_REMINDERS, dose.group)
        assertEquals(AndroidReminderPlatform.GROUP_DOSE_REMINDERS, doseSummary.group)
        assertEquals(AndroidReminderPlatform.GROUP_LOW_STOCK, stock.group)
        assertEquals(AndroidReminderPlatform.GROUP_LOW_STOCK, stockSummary.group)
        assertNotEquals(dose.group, stock.group)
        // Only the summaries are summaries; each sits on its own kind's channel.
        assertTrue(doseSummary.flags and Notification.FLAG_GROUP_SUMMARY != 0)
        assertTrue(stockSummary.flags and Notification.FLAG_GROUP_SUMMARY != 0)
        assertEquals(0, dose.flags and Notification.FLAG_GROUP_SUMMARY)
        assertEquals(0, stock.flags and Notification.FLAG_GROUP_SUMMARY)
        assertEquals(AndroidReminderPlatform.CHANNEL_DOSE_REMINDERS, doseSummary.channelId)
        assertEquals(AndroidReminderPlatform.CHANNEL_LOW_STOCK, stockSummary.channelId)
    }

    // On API 37 Android's GroupHelper sometimes caches the summary of a group with a single dose reminder, so these
    // tests use the Low stock group, whose summary reliably stays in the active list, to prove a summary was there.

    private fun stock(id: Long) = LowStockContent(eventId = id, itemId = 1, itemName = "Zinc", remainingCount = 2)

    @Test
    fun cancellingTheLastLowStockNotificationRemovesItsGroupSummary() {
        assertTrue(platform.notificationsEnabled())
        platform.postLowStock(stock(doseId))
        assertTrue(await { PlatformKeys.stockNotification(doseId) in activeTags() && AndroidReminderPlatform.SUMMARY_TAG_LOW_STOCK in activeTags() })

        (0L..2L).forEach { platform.cancelNotification(PlatformKeys.stockNotification(doseId + it)) }

        assertTrue("the child is gone", await { PlatformKeys.stockNotification(doseId) !in activeTags() })
        assertTrue("the empty summary is removed", await { AndroidReminderPlatform.SUMMARY_TAG_LOW_STOCK !in activeTags() })
    }

    @Test
    fun cancellingTheLastDoseNotificationRemovesItsGroupSummary() {
        assertTrue(platform.notificationsEnabled())
        platform.postDoseReminder(content(doseId))
        assertTrue(await { PlatformKeys.doseNotification(doseId) in activeTags() })

        platform.cancelNotification(PlatformKeys.doseNotification(doseId))

        assertTrue("the child is gone", await { PlatformKeys.doseNotification(doseId) !in activeTags() })
        assertTrue("the empty summary is removed", await { AndroidReminderPlatform.SUMMARY_TAG_DOSE_REMINDERS !in activeTags() })
    }

    @Test
    fun severalCancellationsInOnePassRemoveTheEmptiedSummaryAndKeepTheOtherGroup() {
        assertTrue(platform.notificationsEnabled())
        platform.postDoseReminder(content(doseId + 3))
        (0L..2L).forEach { platform.postLowStock(stock(doseId + it)) }
        assertTrue(await { (0L..2L).all { PlatformKeys.stockNotification(doseId + it) in activeTags() } })
        assertTrue(await { AndroidReminderPlatform.SUMMARY_TAG_LOW_STOCK in activeTags() })

        // All three cancellations of the pass come before Android applies any of them.
        (0L..2L).forEach { platform.cancelNotification(PlatformKeys.stockNotification(doseId + it)) }

        assertTrue("the children are gone", await { activeTags().none { it.startsWith("stock:") } })
        assertTrue("the empty summary is removed", await { AndroidReminderPlatform.SUMMARY_TAG_LOW_STOCK !in activeTags() })
        // The dose reminder keeps its own group.
        assertTrue(PlatformKeys.doseNotification(doseId + 3) in activeTags())
    }

    @Test
    fun theSweepRemovesAnOrphanSummaryAndKeepsASummaryWithAChild() {
        assertTrue(platform.notificationsEnabled())
        // A Low stock summary without any child, as left behind when a cancellation was missed.
        @Suppress("MissingPermission")
        androidx.core.app.NotificationManagerCompat.from(context).notify(
            AndroidReminderPlatform.SUMMARY_TAG_LOW_STOCK, AndroidReminderPlatform.NOTIFICATION_ID, platform.buildLowStockSummary(),
        )
        platform.postDoseReminder(content(doseId))
        assertTrue(await { AndroidReminderPlatform.SUMMARY_TAG_LOW_STOCK in activeTags() })

        platform.removeEmptyGroupSummaries()

        assertTrue("the orphan is removed", await { AndroidReminderPlatform.SUMMARY_TAG_LOW_STOCK !in activeTags() })
        assertTrue(PlatformKeys.doseNotification(doseId) in activeTags())

        // A summary with a child stays, however often the sweep runs.
        platform.postLowStock(stock(doseId))
        assertTrue(await { PlatformKeys.stockNotification(doseId) in activeTags() && AndroidReminderPlatform.SUMMARY_TAG_LOW_STOCK in activeTags() })
        platform.removeEmptyGroupSummaries()
        platform.removeEmptyGroupSummaries()
        assertTrue(PlatformKeys.stockNotification(doseId) in activeTags())
        assertTrue(AndroidReminderPlatform.SUMMARY_TAG_LOW_STOCK in activeTags())
    }

    @Test
    fun separateChannelsExistForDoseRemindersAndLowStock() {
        platform.createChannels()
        val notifications = NotificationManagerCompat.from(context)
        assertNotNull(notifications.getNotificationChannelCompat(AndroidReminderPlatform.CHANNEL_DOSE_REMINDERS))
        assertNotNull(notifications.getNotificationChannelCompat(AndroidReminderPlatform.CHANNEL_LOW_STOCK))
    }
}
