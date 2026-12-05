package com.dosely.app.domain

import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * "Next scheduled time" from DESIGN.md section 4.3: the earliest upcoming occurrence of the saved
 * daily wall-clock times, resolved in [zone]. A time in a daylight-saving gap is shifted forward by
 * the gap and an overlap resolves to its earlier offset ([ZonedDateTime.of] semantics, section 4.4).
 * Display-only: this does not create or store doses.
 */
object NextScheduledTime {

    fun resolve(dailyTimes: Collection<Int>, now: Instant, zone: ZoneId): ZonedDateTime? {
        if (dailyTimes.isEmpty()) return null
        val today = LocalDate.ofInstant(now, zone)
        // Two days always contain the next occurrence; a third covers a gap that swallows a late time.
        for (offset in 0L..2L) {
            val date = today.plusDays(offset)
            val next = dailyTimes
                .map { ZonedDateTime.of(date, LocalTime.ofSecondOfDay(it * 60L), zone) }
                .filter { !it.toInstant().isBefore(now) }
                .minByOrNull { it.toInstant() }
            if (next != null) return next
        }
        return null
    }
}
