package com.dosely.app.reminders

import android.app.AlarmManager
import android.app.Notification
import android.content.Context
import androidx.core.app.NotificationManagerCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dosely.app.domain.DoseAction
import org.junit.After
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

    @After
    fun tearDown() {
        (1L..3L).forEach { platform.cancelReminder(doseId, it) }
    }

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

    @Test
    fun separateChannelsExistForDoseRemindersAndLowStock() {
        platform.createChannels()
        val notifications = NotificationManagerCompat.from(context)
        assertNotNull(notifications.getNotificationChannelCompat(AndroidReminderPlatform.CHANNEL_DOSE_REMINDERS))
        assertNotNull(notifications.getNotificationChannelCompat(AndroidReminderPlatform.CHANNEL_LOW_STOCK))
    }
}
