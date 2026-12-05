package com.dosely.app.domain

import java.time.Instant
import java.time.LocalDate

/**
 * Dose action eligibility (DESIGN.md sections 4.3 and 6) as pure functions of the stored dose facts, the current
 * instant and the current local date. The Today projection uses them to offer actions and the shared dose commands
 * use them again inside their transaction, with the clock read at execution, so a stale screen or notification
 * cannot extend an action's eligibility.
 */
object DoseRules {

    /** Undo window: `now < responded_at + 900000` (DESIGN.md section 4.3). */
    const val UNDO_WINDOW_MS = 900_000L

    /** Remind later delay: the snoozed plan is due 15 minutes after the action (DESIGN.md section 6). */
    const val SNOOZE_DELAY_MS = 900_000L

    /**
     * Taken and Skip: a Pending dose eligible in Today or Yesterday, i.e. its original date is the current local
     * date or the day before. Future (preview) dates and doses older than yesterday are not eligible.
     */
    fun canRespond(status: RecordedDoseStatus, originalDate: LocalDate, today: LocalDate): Boolean =
        status == RecordedDoseStatus.PENDING && (originalDate == today || originalDate == today.minusDays(1))

    /**
     * Remind later (snooze available): Pending, original date equals the current local date, now is at or after the
     * scheduled instant, the item has a schedule and its dose reminders are enabled.
     */
    fun canSnooze(
        status: RecordedDoseStatus,
        originalDate: LocalDate,
        scheduledAt: Instant,
        itemHasSchedule: Boolean,
        itemRemindersEnabled: Boolean,
        now: Instant,
        today: LocalDate,
    ): Boolean =
        status == RecordedDoseStatus.PENDING && originalDate == today &&
            DosePlanner.isElapsed(scheduledAt.toEpochMilli(), now) && itemHasSchedule && itemRemindersEnabled

    /**
     * Undo available: a recorded Taken or Missed response with `now < responded_at + 900000` whose original date is
     * not after the current local date. A dose that a zone change moved to a future day has no Undo, even inside its
     * original window (DESIGN.md section 4.4). Independent of the ordinary Today / Yesterday visibility window.
     */
    fun canUndo(
        status: RecordedDoseStatus,
        respondedAt: Instant?,
        originalDate: LocalDate,
        now: Instant,
        today: LocalDate,
    ): Boolean =
        status != RecordedDoseStatus.PENDING && respondedAt != null &&
            now.toEpochMilli() < respondedAt.toEpochMilli() + UNDO_WINDOW_MS &&
            !originalDate.isAfter(today)

    /** Due instant of a snoozed plan created at [now]. */
    fun snoozeDueAt(now: Instant): Instant = now.plusMillis(SNOOZE_DELAY_MS)
}
