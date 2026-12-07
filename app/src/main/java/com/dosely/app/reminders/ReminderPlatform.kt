package com.dosely.app.reminders

import com.dosely.app.domain.DoseAction
import java.time.Instant
import java.time.LocalDate

/** What a dose reminder notification shows and which actions it carries (DESIGN.md sections 6 and 8). */
data class DoseReminderContent(
    val doseId: Long,
    val itemName: String,
    /** Original local date of the occurrence; a snooze delivered after midnight still refers to it (AC 3.2.4). */
    val originalDate: LocalDate,
    val minuteOfDay: Int,
    /** True when [originalDate] is before the current local date (a previous-day dose). */
    val previousDay: Boolean,
    /** Taken and Skip, plus Remind later only while snoozing is eligible at posting time. */
    val actions: List<DoseAction>,
    /** Revisions every action intent carries, so an outdated action is rejected as stale. */
    val responseRevision: Long,
    val planRevision: Long,
)

/** A Low stock notification for one alert event; [eventId] is the stable identity of that transition. */
data class LowStockContent(
    val eventId: Long,
    val itemId: Long,
    val itemName: String,
    val remainingCount: Int,
)

/**
 * Platform adapter for AlarmManager, notification posting and permission checks (DESIGN.md section 5). The Android
 * implementation is [AndroidReminderPlatform]; tests use a recording fake. Every alarm identity is one dose and plan
 * revision, and every notification tag is the [com.dosely.app.data.PlatformKeys] key of what it shows.
 */
interface ReminderPlatform {

    /** Application notifications are allowed (runtime permission granted and not blocked in settings). */
    fun notificationsEnabled(): Boolean

    /** A dose reminder could be shown now (application and dose reminder channel allowed). */
    fun canPostDoseReminders(): Boolean

    /** A Low stock notification could be shown now (application and Low stock channel allowed). */
    fun canPostLowStock(): Boolean

    /** The Android 13+ notification runtime permission has not been granted yet, so the app may ask for it. */
    fun shouldRequestNotificationPermission(): Boolean

    /** Arms the one-shot reminder alarm of [doseId] / [planRevision]; re-arming the same identity replaces it. */
    fun armReminder(doseId: Long, planRevision: Long, dueAt: Instant)

    /** Cancels the reminder alarm with exactly this identity, if it is still armed. */
    fun cancelReminder(doseId: Long, planRevision: Long)

    fun postDoseReminder(content: DoseReminderContent)

    fun postLowStock(content: LowStockContent)

    /** Removes the posted notification whose tag is [key] (a dose or Low stock notification key). */
    fun cancelNotification(key: String)

    /**
     * Removes the summary of a notification group that has no child left. Cancelling a child already does this; the
     * coordinator also calls it at the start of every pass, so a summary missed because Android applies cancellations
     * asynchronously is removed by the next pass.
     */
    fun removeEmptyGroupSummaries()

    /** Arms (or moves) the inexact maintenance alarm that extends the rolling planning horizon. */
    fun armMaintenance(at: Instant)
}

/**
 * Platform used when no Android side is attached (the default of [com.dosely.app.AppContainer], so Room and UI tests
 * never arm real alarms in the app process). Everything is permitted and nothing is shown.
 */
object NoOpReminderPlatform : ReminderPlatform {
    override fun notificationsEnabled() = true
    override fun canPostDoseReminders() = true
    override fun canPostLowStock() = true
    override fun shouldRequestNotificationPermission() = false
    override fun armReminder(doseId: Long, planRevision: Long, dueAt: Instant) = Unit
    override fun cancelReminder(doseId: Long, planRevision: Long) = Unit
    override fun postDoseReminder(content: DoseReminderContent) = Unit
    override fun postLowStock(content: LowStockContent) = Unit
    override fun cancelNotification(key: String) = Unit
    override fun removeEmptyGroupSummaries() = Unit
    override fun armMaintenance(at: Instant) = Unit
}
