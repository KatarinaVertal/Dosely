package com.dosely.app.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Dose action eligibility with explicit time and zone inputs (DESIGN.md sections 4.3, 4.4, 6 and 9; AC 3.2.2,
 * 3.2.3, 3.2.7, 3.2.8). Covers both 15-minute windows at their boundaries.
 */
class DoseRulesTest {

    private val zone: ZoneId = ZoneId.of("Europe/Bratislava")
    private fun at(text: String, z: ZoneId = zone): Instant = LocalDateTime.parse(text).atZone(z).toInstant()
    private fun date(text: String): LocalDate = LocalDate.parse(text)
    private val today = date("2026-12-04")

    private val pending = RecordedDoseStatus.PENDING
    private val taken = RecordedDoseStatus.TAKEN
    private val missed = RecordedDoseStatus.MISSED

    @Test
    fun takenAndSkipNeedAPendingDoseOfTodayOrYesterday() {
        assertTrue(DoseRules.canRespond(pending, today, today))
        assertTrue(DoseRules.canRespond(pending, today.minusDays(1), today))
        assertFalse(DoseRules.canRespond(pending, today.minusDays(2), today))
        assertFalse(DoseRules.canRespond(pending, today.plusDays(1), today)) // preview date
        assertFalse(DoseRules.canRespond(taken, today, today))
        assertFalse(DoseRules.canRespond(missed, today.minusDays(1), today))
    }

    @Test
    fun remindLaterStartsAtTheScheduledInstantOnTheCurrentDateWithScheduleAndReminders() {
        val scheduled = at("2026-12-04T08:00")
        fun snooze(now: String, status: RecordedDoseStatus = pending, original: LocalDate = today, schedule: Boolean = true, reminders: Boolean = true) =
            DoseRules.canSnooze(status, original, scheduled, schedule, reminders, at(now), DosePlanner.today(at(now), zone))

        assertFalse(snooze("2026-12-04T07:59:59.999"))
        assertTrue(snooze("2026-12-04T08:00"))
        assertTrue(snooze("2026-12-04T23:59"))
        assertFalse(snooze("2026-12-04T09:00", schedule = false))
        assertFalse(snooze("2026-12-04T09:00", reminders = false))
        assertFalse(snooze("2026-12-04T09:00", status = taken))
        // A previous-day dose offers only Taken and Skip (AC 3.2.3).
        assertFalse(snooze("2026-12-05T00:05"))
    }

    @Test
    fun aSnoozedPlanIsDueFifteenMinutesAfterTheAction() {
        assertEquals(at("2026-12-05T00:05"), DoseRules.snoozeDueAt(at("2026-12-04T23:50")))
        assertEquals(900_000L, DoseRules.SNOOZE_DELAY_MS)
    }

    @Test
    fun undoLastsFifteenMinutesFromTheResponse() {
        val responded = at("2026-12-04T08:02")
        assertTrue(DoseRules.canUndo(taken, responded, today, at("2026-12-04T08:16:59.999"), today))
        assertFalse(DoseRules.canUndo(taken, responded, today, at("2026-12-04T08:17"), today))
        assertTrue(DoseRules.canUndo(missed, responded, today, at("2026-12-04T08:10"), today))
        assertFalse(DoseRules.canUndo(pending, null, today, at("2026-12-04T08:10"), today))
    }

    @Test
    fun undoIgnoresTheVisibilityWindowButNotAFutureOriginalDate() {
        // Answered 23:58 on the day after the original date: still undoable after the second midnight.
        val old = date("2026-12-02")
        assertTrue(DoseRules.canUndo(taken, at("2026-12-03T23:58"), old, at("2026-12-04T00:05"), today))
        // A westward zone change moved the original date to tomorrow: no Undo, even inside the window.
        assertFalse(DoseRules.canUndo(taken, at("2026-12-04T08:00"), today.plusDays(1), at("2026-12-04T08:05"), today))
    }
}
