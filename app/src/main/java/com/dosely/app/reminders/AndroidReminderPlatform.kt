package com.dosely.app.reminders

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.text.format.DateFormat
import android.util.Log
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.dosely.app.MainActivity
import com.dosely.app.R
import com.dosely.app.data.PlatformKeys
import com.dosely.app.domain.DoseAction
import com.dosely.app.ui.components.formatMinuteOfDay
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Intent actions, extras and identities shared by the Android adapter and its receivers. */
object ReminderIntents {
    const val ACTION_DOSE_REMINDER = "com.dosely.app.action.DOSE_REMINDER"
    const val ACTION_MAINTENANCE = "com.dosely.app.action.MAINTENANCE"
    const val ACTION_DOSE_RESPONSE = "com.dosely.app.action.DOSE_RESPONSE"
    const val ACTION_OPEN_TODAY = "com.dosely.app.action.OPEN_TODAY"

    const val EXTRA_DOSE_ID = "dose_id"
    const val EXTRA_PLAN_REVISION = "plan_revision"
    const val EXTRA_RESPONSE_REVISION = "response_revision"
    const val EXTRA_ACTION = "dose_action"

    /** One alarm identity per dose and plan revision (DESIGN.md section 8). */
    fun reminderUri(doseId: Long, planRevision: Long): Uri = Uri.parse("dosely://reminder/$doseId/$planRevision")

    fun maintenanceUri(): Uri = Uri.parse("dosely://maintenance")

    fun responseUri(doseId: Long, action: DoseAction, planRevision: Long, responseRevision: Long): Uri =
        Uri.parse("dosely://dose/$doseId/${action.name}/$planRevision/$responseRevision")

    fun openTodayUri(doseId: Long): Uri = Uri.parse("dosely://today/dose/$doseId")
}

/**
 * Android implementation of [ReminderPlatform] (DESIGN.md section 8): one-shot AlarmManager alarms with explicit,
 * immutable PendingIntents whose identity is the dose and plan revision; an exact alarm while exact alarm access is
 * available and an inexact, best-effort alarm otherwise (also when access is revoked between the check and the call);
 * separate channels for dose reminders and Low stock; notification permission checks.
 */
class AndroidReminderPlatform(context: Context) : ReminderPlatform {

    private val context: Context = context.applicationContext
    private val alarmManager: AlarmManager = this.context.getSystemService(AlarmManager::class.java)
    private val notifications: NotificationManagerCompat = NotificationManagerCompat.from(this.context)

    /** Tags posted or cancelled a moment ago, which Android may not have applied yet (see [removeEmptyGroupSummaries]). */
    private val recent = RecentNotificationTracker(System::currentTimeMillis)

    /** Creates (or updates) the two notification channels. Safe to call on every start. */
    fun createChannels() {
        notifications.createNotificationChannelsCompat(
            listOf(
                NotificationChannelCompat.Builder(CHANNEL_DOSE_REMINDERS, NotificationManagerCompat.IMPORTANCE_HIGH)
                    .setName("Dose reminders")
                    .setDescription("A reminder when a scheduled dose is due")
                    .build(),
                NotificationChannelCompat.Builder(CHANNEL_LOW_STOCK, NotificationManagerCompat.IMPORTANCE_DEFAULT)
                    .setName("Low stock")
                    .setDescription("A notice when a tracked item newly runs low")
                    .build(),
            ),
        )
    }

    override fun notificationsEnabled(): Boolean = notifications.areNotificationsEnabled()

    override fun canPostDoseReminders(): Boolean = notificationsEnabled() && channelAllowed(CHANNEL_DOSE_REMINDERS)

    override fun canPostLowStock(): Boolean = notificationsEnabled() && channelAllowed(CHANNEL_LOW_STOCK)

    override fun shouldRequestNotificationPermission(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED

    private fun channelAllowed(id: String): Boolean =
        notifications.getNotificationChannelCompat(id)?.importance != NotificationManagerCompat.IMPORTANCE_NONE

    // ---- alarms ------------------------------------------------------------------------------------------------

    override fun armReminder(doseId: Long, planRevision: Long, dueAt: Instant) {
        val intent = reminderIntent(doseId, planRevision)
        val pending = PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        setAlarm(dueAt.toEpochMilli(), pending, exact = true)
    }

    override fun cancelReminder(doseId: Long, planRevision: Long) {
        val pending = PendingIntent.getBroadcast(
            context, 0, reminderIntent(doseId, planRevision), PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE,
        ) ?: return
        alarmManager.cancel(pending)
        pending.cancel()
    }

    /** True while a reminder alarm with this identity is armed (used by instrumented checks). */
    fun isReminderArmed(doseId: Long, planRevision: Long): Boolean = PendingIntent.getBroadcast(
        context, 0, reminderIntent(doseId, planRevision), PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE,
    ) != null

    override fun armMaintenance(at: Instant) {
        val intent = Intent(context, ReminderAlarmReceiver::class.java)
            .setAction(ReminderIntents.ACTION_MAINTENANCE)
            .setData(ReminderIntents.maintenanceUri())
        val pending = PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        // Inexact is enough: the horizon covers five more days, so a delayed callback loses nothing.
        setAlarm(at.toEpochMilli(), pending, exact = false)
    }

    private fun reminderIntent(doseId: Long, planRevision: Long): Intent =
        Intent(context, ReminderAlarmReceiver::class.java)
            .setAction(ReminderIntents.ACTION_DOSE_REMINDER)
            .setData(ReminderIntents.reminderUri(doseId, planRevision))
            .putExtra(ReminderIntents.EXTRA_DOSE_ID, doseId)
            .putExtra(ReminderIntents.EXTRA_PLAN_REVISION, planRevision)

    private fun canScheduleExact(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarmManager.canScheduleExactAlarms()

    private fun setAlarm(triggerAt: Long, pending: PendingIntent, exact: Boolean) {
        if (exact && canScheduleExact()) {
            try {
                alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pending)
                return
            } catch (e: SecurityException) {
                // Exact alarm access was revoked between the check and the call: fall back to best effort.
                Log.w(TAG, "Exact alarm access unavailable; using an inexact alarm", e)
            }
        }
        alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pending)
    }

    // ---- notifications -----------------------------------------------------------------------------------------
    //
    // Dose reminders and Low stock notifications are posted in two explicit groups, each with its own summary, so
    // Android's automatic grouping never mixes them: opening or dismissing the dose reminder group never removes a
    // Low stock notification (DESIGN.md section 8).

    override fun postDoseReminder(content: DoseReminderContent) {
        notify(PlatformKeys.doseNotification(content.doseId), buildDoseReminder(content))
        notify(SUMMARY_TAG_DOSE_REMINDERS, buildDoseReminderSummary())
    }

    internal fun buildDoseReminder(content: DoseReminderContent): Notification {
        val time = formatMinuteOfDay(content.minuteOfDay, DateFormat.is24HourFormat(context))
        val text = if (content.previousDay) {
            "Dose scheduled for ${content.originalDate.format(previousDayFormat)} at $time"
        } else {
            "Dose scheduled for $time"
        }
        val builder = NotificationCompat.Builder(context, CHANNEL_DOSE_REMINDERS)
            .setSmallIcon(R.drawable.ic_bell)
            .setContentTitle(content.itemName)
            .setContentText(text)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(openTodayIntent(content.doseId))
            .setGroup(GROUP_DOSE_REMINDERS)
            // Dismissible: swiping it away records nothing (AC 3.2.5).
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
        for (action in content.actions) {
            builder.addAction(0, action.label, responseIntent(content, action))
        }
        return builder.build()
    }

    /** Tapping the collapsed group opens Today; it removes only the dose reminders of this group. */
    internal fun buildDoseReminderSummary(): Notification =
        NotificationCompat.Builder(context, CHANNEL_DOSE_REMINDERS)
            .setSmallIcon(R.drawable.ic_bell)
            .setContentTitle("Dose reminders")
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setContentIntent(
                PendingIntent.getActivity(
                    context, 0,
                    Intent(context, MainActivity::class.java)
                        .setAction(ReminderIntents.ACTION_OPEN_TODAY)
                        .setData(Uri.parse("dosely://today"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                ),
            )
            .setGroup(GROUP_DOSE_REMINDERS)
            .setGroupSummary(true)
            // The children already alerted; the summary itself never sounds again.
            .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN)
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
            .build()

    override fun postLowStock(content: LowStockContent) {
        notify(PlatformKeys.stockNotification(content.eventId), buildLowStock(content))
        notify(SUMMARY_TAG_LOW_STOCK, buildLowStockSummary())
    }

    internal fun buildLowStock(content: LowStockContent): Notification {
        val text = when (content.remainingCount) {
            0 -> "${content.itemName} is out of stock"
            1 -> "${content.itemName}: 1 dose left"
            else -> "${content.itemName}: ${content.remainingCount} doses left"
        }
        return NotificationCompat.Builder(context, CHANNEL_LOW_STOCK)
            .setSmallIcon(R.drawable.ic_nav_refills)
            .setContentTitle("Low stock")
            .setContentText(text)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setContentIntent(openAppIntent(Uri.parse("dosely://stock/${content.eventId}")))
            .setGroup(GROUP_LOW_STOCK)
            .setAutoCancel(true)
            .build()
    }

    internal fun buildLowStockSummary(): Notification =
        NotificationCompat.Builder(context, CHANNEL_LOW_STOCK)
            .setSmallIcon(R.drawable.ic_nav_refills)
            .setContentTitle("Low stock")
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setContentIntent(openAppIntent(Uri.parse("dosely://stock")))
            .setGroup(GROUP_LOW_STOCK)
            .setGroupSummary(true)
            .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN)
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
            .build()

    private fun openAppIntent(data: Uri): PendingIntent = PendingIntent.getActivity(
        context, 0,
        Intent(context, MainActivity::class.java)
            .setAction(Intent.ACTION_MAIN)
            .setData(data)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    override fun cancelNotification(key: String) {
        recent.cancelled(key)
        notifications.cancel(key, NOTIFICATION_ID)
        removeEmptyGroupSummaries()
    }

    /**
     * A summary whose group has no notification left is removed, so no empty group stays in the shade. Android applies
     * a cancel asynchronously, so a child cancelled a moment ago can still be listed: [recent] makes every tag
     * cancelled during the last seconds count as gone, however many were cancelled in one pass.
     */
    override fun removeEmptyGroupSummaries() {
        try {
            val active = context.getSystemService(NotificationManager::class.java)?.activeNotifications ?: return
            val activeTags = active.mapNotNull { it.tag }
            for ((childPrefix, summaryTag) in listOf(
                CHILD_PREFIX_DOSE to SUMMARY_TAG_DOSE_REMINDERS,
                CHILD_PREFIX_STOCK to SUMMARY_TAG_LOW_STOCK,
            )) {
                if (summaryTag in activeTags && recent.children(activeTags, childPrefix).isEmpty()) {
                    notifications.cancel(summaryTag, NOTIFICATION_ID)
                }
            }
        } catch (e: RuntimeException) {
            Log.w(TAG, "Could not tidy notification group summaries", e)
        }
    }

    @SuppressLint("MissingPermission") // Checked by the caller; a revoke in between is caught below.
    private fun notify(tag: String, notification: android.app.Notification) {
        try {
            recent.posted(tag)
            notifications.notify(tag, NOTIFICATION_ID, notification)
        } catch (e: SecurityException) {
            Log.w(TAG, "Notification permission was revoked before posting", e)
        } catch (e: RuntimeException) {
            // Any other posting failure must not roll back the delivery transaction: the plan stays processed (it
            // is never replayed late) instead of remaining PENDING after its time has passed.
            Log.w(TAG, "Posting notification $tag failed", e)
        }
    }

    /** A tap opens Today and carries the stable ID of the original dose (DESIGN.md section 8). */
    private fun openTodayIntent(doseId: Long): PendingIntent = PendingIntent.getActivity(
        context, 0,
        Intent(context, MainActivity::class.java)
            .setAction(ReminderIntents.ACTION_OPEN_TODAY)
            .setData(ReminderIntents.openTodayUri(doseId))
            .putExtra(ReminderIntents.EXTRA_DOSE_ID, doseId)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    /** Each action carries the dose ID, the action and both revisions; the identity differs per action and plan. */
    private fun responseIntent(content: DoseReminderContent, action: DoseAction): PendingIntent = PendingIntent.getBroadcast(
        context, 0,
        Intent(context, NotificationActionReceiver::class.java)
            .setAction(ReminderIntents.ACTION_DOSE_RESPONSE)
            .setData(ReminderIntents.responseUri(content.doseId, action, content.planRevision, content.responseRevision))
            .putExtra(ReminderIntents.EXTRA_DOSE_ID, content.doseId)
            .putExtra(ReminderIntents.EXTRA_ACTION, action.name)
            .putExtra(ReminderIntents.EXTRA_PLAN_REVISION, content.planRevision)
            .putExtra(ReminderIntents.EXTRA_RESPONSE_REVISION, content.responseRevision),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    companion object {
        private const val TAG = "AndroidReminderPlatform"
        const val CHANNEL_DOSE_REMINDERS = "dose_reminders"
        const val CHANNEL_LOW_STOCK = "low_stock"

        /** Notifications are told apart by their tag (a PlatformKeys key); the numeric ID is constant. */
        const val NOTIFICATION_ID = 1

        /** Explicit groups, so Android never groups dose reminders and Low stock together (DESIGN.md section 8). */
        const val GROUP_DOSE_REMINDERS = "com.dosely.app.group.DOSE_REMINDERS"
        const val GROUP_LOW_STOCK = "com.dosely.app.group.LOW_STOCK"
        const val SUMMARY_TAG_DOSE_REMINDERS = "summary:dose"
        const val SUMMARY_TAG_LOW_STOCK = "summary:stock"

        /** Tag prefixes of the children of each group (the PlatformKeys notification keys). */
        private const val CHILD_PREFIX_DOSE = "dose:"
        private const val CHILD_PREFIX_STOCK = "stock:"

        private val previousDayFormat = DateTimeFormatter.ofPattern("EEE, d MMM", Locale.ENGLISH)

        /** Dosely's notification settings screen, for "Open settings" (AC 2.3.3). */
        fun notificationSettingsIntent(context: Context): Intent =
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
