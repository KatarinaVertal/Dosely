package com.dosely.app.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZonedDateTime

/** Next scheduled time for the My Items row (DESIGN.md section 4.3, AC 1.2.5). */
class NextScheduledTimeTest {

    private val zone = ZoneId.of("Europe/Bratislava")

    private fun at(text: String) = LocalDateTime.parse(text).atZone(zone).toInstant()

    @Test
    fun noTimesMeansNoSchedule() {
        assertNull(NextScheduledTime.resolve(emptyList(), at("2026-12-04T10:00"), zone))
    }

    @Test
    fun picksTheEarliestUpcomingTimeToday() {
        val next = NextScheduledTime.resolve(listOf(1320, 360, 480), at("2026-12-04T07:15"), zone)
        assertEquals(ZonedDateTime.of(LocalDateTime.parse("2026-12-04T08:00"), zone), next)
    }

    @Test
    fun aTimeAtExactlyNowIsStillUpcoming() {
        val next = NextScheduledTime.resolve(listOf(480), at("2026-12-04T08:00"), zone)
        assertEquals(LocalDateTime.parse("2026-12-04T08:00"), next!!.toLocalDateTime())
    }

    @Test
    fun rollsOverToTomorrowAfterTheLastTime() {
        val next = NextScheduledTime.resolve(listOf(360, 1320), at("2026-12-04T22:30"), zone)
        assertEquals(LocalDateTime.parse("2026-12-05T06:00"), next!!.toLocalDateTime())
    }

    @Test
    fun timeInSpringForwardGapShiftsForward() {
        // 2026-03-29 02:00 -> 03:00 in Europe/Bratislava.
        val next = NextScheduledTime.resolve(listOf(150), at("2026-03-29T01:00"), zone)
        assertEquals(LocalDateTime.parse("2026-03-29T03:30"), next!!.toLocalDateTime())
    }

    @Test
    fun timeInFallBackOverlapUsesTheEarlierOffset() {
        // 2026-10-25 03:00 -> 02:00; 02:30 happens twice.
        val next = NextScheduledTime.resolve(listOf(150), at("2026-10-25T00:00"), zone)!!
        assertEquals(LocalDateTime.parse("2026-10-25T02:30"), next.toLocalDateTime())
        assertEquals(java.time.ZoneOffset.ofHours(2), next.offset)
    }

    @Test
    fun followsTheZoneAtUseTime() {
        val now = at("2026-12-04T07:15")
        val tokyo = ZoneId.of("Asia/Tokyo") // 15:15 local in Tokyo
        val next = NextScheduledTime.resolve(listOf(480, 1200), now, tokyo)
        assertEquals(LocalDateTime.parse("2026-12-04T20:00"), next!!.toLocalDateTime())
    }
}
