package com.dosely.app.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset

/** Occurrence planning with an explicit fake clock and zone (DESIGN.md sections 4.4 and 9). */
class DosePlannerTest {

    private val zone = ZoneId.of("Europe/Bratislava")

    /** Fake clock + zone provider: tests set the instant and zone directly. */
    private class FakeClock(var now: Instant, var zone: ZoneId) : TimeProvider {
        override fun now(): Instant = now
        override fun zone(): ZoneId = zone
    }

    private fun at(text: String, z: ZoneId = zone): Instant = LocalDateTime.parse(text).atZone(z).toInstant()

    private fun rule(id: Long, hh: Int, mm: Int, activeFrom: Instant) = DailyTimeRule(id, hh * 60 + mm, activeFrom.toEpochMilli())

    private fun List<PlannedOccurrence>.on(date: String) = filter { it.originalDate == LocalDate.parse(date) }.map { it.minuteOfDay }

    // AC 2.1.1: two saved times give two independent occurrences per day, across today and the five preview days.
    @Test
    fun eachSavedTimeYieldsOneOccurrencePerDayThroughTheHorizon() {
        val clock = FakeClock(at("2026-12-04T05:00"), zone)
        val created = clock.now()
        val plan = DosePlanner.plan(listOf(rule(1, 6, 0, created), rule(2, 22, 0, created)), clock.now(), clock.zone())

        val dates = (0L..5L).map { LocalDate.parse("2026-12-04").plusDays(it) }
        for (date in dates) assertEquals(listOf(360, 1320), plan.on(date.toString()))
        assertEquals(12, plan.size)
        assertEquals(LocalDate.parse("2026-12-09"), DosePlanner.horizonEnd(clock.now(), clock.zone()))
        assertEquals(12, plan.map { it.originalDate to it.minuteOfDay }.toSet().size)
        assertEquals(at("2026-12-04T06:00"), plan.first().scheduledAt)
    }

    @Test
    fun planningDatesAreYesterdayTodayAndFivePreviewDays() {
        val dates = DosePlanner.planningDates(at("2026-12-04T23:59"), zone)
        assertEquals((-1L..5L).map { LocalDate.parse("2026-12-04").plusDays(it) }, dates)
        assertEquals(at("2026-12-05T00:00"), DosePlanner.nextHorizonRefresh(at("2026-12-04T23:59"), zone))
    }

    // The horizon rolls with the clock: advancing a day adds the new fifth preview day.
    @Test
    fun horizonRollsForwardWithTheClock() {
        val clock = FakeClock(at("2026-12-04T05:00"), zone)
        val rules = listOf(rule(1, 8, 0, clock.now()))
        assertTrue(DosePlanner.plan(rules, clock.now(), zone).on("2026-12-10").isEmpty())
        clock.now = at("2026-12-05T00:00")
        assertEquals(listOf(480), DosePlanner.plan(rules, clock.now(), zone).on("2026-12-10"))
    }

    // AC 2.1.3: saving 08:00 and 20:00 at 14:00 creates only 20:00 today; both from tomorrow; nothing yesterday.
    @Test
    fun activationCutoffPreventsRetroactiveDoses() {
        val savedAt = at("2026-12-04T14:00")
        val plan = DosePlanner.plan(listOf(rule(1, 8, 0, savedAt), rule(2, 20, 0, savedAt)), savedAt, zone)
        assertTrue(plan.on("2026-12-03").isEmpty())
        assertEquals(listOf(1200), plan.on("2026-12-04"))
        assertEquals(listOf(480, 1200), plan.on("2026-12-05"))
    }

    // A time saved exactly at its own instant is not retroactive.
    @Test
    fun timeSavedAtItsExactInstantIsIncluded() {
        val savedAt = at("2026-12-04T08:00")
        assertEquals(listOf(480), DosePlanner.plan(listOf(rule(1, 8, 0, savedAt)), savedAt, zone).on("2026-12-04"))
    }

    // Downtime recovery: the cutoff is the original one, so after a long downtime yesterday and today are refilled.
    @Test
    fun recoveryFillsYesterdayAndTodayAfterDowntime() {
        val savedAt = at("2026-11-20T10:00")
        val now = at("2026-12-04T12:00")
        val plan = DosePlanner.plan(listOf(rule(1, 9, 0, savedAt), rule(2, 21, 0, savedAt)), now, zone)
        assertEquals(listOf(540, 1260), plan.on("2026-12-03"))
        assertEquals(listOf(540, 1260), plan.on("2026-12-04"))
        assertTrue(plan.on("2026-12-02").isEmpty())
    }

    // DST gap (2027-03-28, 02:00 -> 03:00 in Bratislava): 02:30 moves forward by the gap to 03:30, one occurrence.
    @Test
    fun gapTimeShiftsForwardByTheGap() {
        val savedAt = at("2027-03-26T12:00")
        val plan = DosePlanner.plan(listOf(rule(1, 2, 30, savedAt)), savedAt, zone)
        val gapDay = plan.single { it.originalDate == LocalDate.parse("2027-03-28") }
        assertEquals(Instant.parse("2027-03-28T01:30:00Z"), gapDay.scheduledAt) // 03:30 CEST
        assertEquals(150, gapDay.minuteOfDay)
        assertEquals(Instant.parse("2027-03-27T01:30:00Z"), DosePlanner.resolve(LocalDate.parse("2027-03-27"), 150, zone))
    }

    // DST overlap (2027-10-31, 03:00 -> 02:00): 02:30 happens twice; one occurrence at the earlier offset.
    @Test
    fun overlapTimeResolvesToOneOccurrenceAtTheEarlierOffset() {
        val savedAt = at("2027-10-29T12:00")
        val plan = DosePlanner.plan(listOf(rule(1, 2, 30, savedAt)), savedAt, zone)
        val overlapDay = plan.filter { it.originalDate == LocalDate.parse("2027-10-31") }
        assertEquals(1, overlapDay.size)
        assertEquals(Instant.parse("2027-10-31T00:30:00Z"), overlapDay.single().scheduledAt) // 02:30 CEST (+02:00)
    }

    // Zone change: future pending occurrences follow the saved wall-clock time in the new zone.
    @Test
    fun zoneChangeReResolvesFuturePendingOccurrences() {
        val clock = FakeClock(at("2026-12-04T10:00"), zone)
        val stored = DosePlanner.resolve(LocalDate.parse("2026-12-04"), 1200, zone).toEpochMilli() // 20:00 CET
        clock.zone = ZoneId.of("America/New_York")
        val moved = DosePlanner.reResolve(LocalDate.parse("2026-12-04"), 1200, stored, false, clock.now(), clock.zone())
        assertEquals(ZoneResolution(at("2026-12-04T20:00", ZoneId.of("America/New_York")), zoneDisplaced = false), moved)
    }

    @Test
    fun zoneChangeLeavesElapsedOccurrencesAndUnchangedOnesAlone() {
        val now = at("2026-12-04T10:00")
        val elapsed = DosePlanner.resolve(LocalDate.parse("2026-12-04"), 480, zone).toEpochMilli()
        assertNull(DosePlanner.reResolve(LocalDate.parse("2026-12-04"), 480, elapsed, false, now, ZoneOffset.UTC))
        val future = DosePlanner.resolve(LocalDate.parse("2026-12-04"), 1200, zone).toEpochMilli()
        assertNull(DosePlanner.reResolve(LocalDate.parse("2026-12-04"), 1200, future, false, now, zone))
    }

    // ---- Step 8: zone_displaced (DESIGN.md section 4.4) ---------------------------------------------------------

    private val date = LocalDate.parse("2026-12-04")
    private val moscow = ZoneId.of("Europe/Moscow")
    private val dubai = ZoneId.of("Asia/Dubai")
    private val london = ZoneId.of("Europe/London")

    @Test
    fun aZoneChangeThatMovesAFutureOccurrenceIntoThePastDisplacesItAndTheReturnClearsTheFlag() {
        val now = at("2026-12-04T08:05") // 07:05 UTC
        val stored = DosePlanner.resolve(date, 600, zone).toEpochMilli() // 10:00 CET = 09:00 UTC, future

        // Eastward: 10:00 Moscow is 07:00 UTC, already past. It follows its wall-clock time and is displaced.
        val east = DosePlanner.reResolve(date, 600, stored, false, now, moscow)!!
        assertEquals(ZoneResolution(at("2026-12-04T10:00", moscow), zoneDisplaced = true), east)

        // Back home: the displaced occurrence returns to its original time and the flag is cleared.
        assertEquals(
            ZoneResolution(at("2026-12-04T10:00"), zoneDisplaced = false),
            DosePlanner.reResolve(date, 600, east.scheduledAt.toEpochMilli(), true, now, zone),
        )
    }

    @Test
    fun aDisplacedOccurrenceStaysInThePastUntilAZoneMovesItIntoTheFuture() {
        val now = at("2026-12-04T08:05")
        val stored = DosePlanner.resolve(date, 600, zone).toEpochMilli()
        val inB = DosePlanner.reResolve(date, 600, stored, false, now, moscow)!!
        assertTrue(inB.zoneDisplaced)
        val bMs = inB.scheduledAt.toEpochMilli()

        // A -> B -> C -> A: still past in Dubai (10:00 there is 06:00 UTC): instant and flag stay; returns in A.
        assertNull(DosePlanner.reResolve(date, 600, bMs, true, now, dubai))
        assertEquals(ZoneResolution(at("2026-12-04T10:00"), false), DosePlanner.reResolve(date, 600, bMs, true, now, zone))

        // A -> B -> C: London puts 10:00 at 10:00 UTC, in the future, so it returns already in C.
        assertEquals(ZoneResolution(at("2026-12-04T10:00", london), false), DosePlanner.reResolve(date, 600, bMs, true, now, london))
    }

    @Test
    fun anOccurrenceOverdueBeforeTheZoneChangeIsNeverMovedIntoTheFuture() {
        val now = at("2026-12-04T10:00")
        val overdue = DosePlanner.resolve(date, 480, zone).toEpochMilli() // 08:00 CET, already past
        // Not displaced: it keeps its stored instant in every zone, even where 08:00 local is still in the future.
        for (z in listOf(moscow, london, ZoneId.of("America/New_York"), zone)) {
            assertNull(DosePlanner.reResolve(date, 480, overdue, false, now, z))
        }
    }

    // After a zone change the planning dates follow the new zone's calendar.
    @Test
    fun planningDatesFollowTheZoneAtUseTime() {
        val now = Instant.parse("2026-12-04T23:30:00Z")
        assertEquals(LocalDate.parse("2026-12-05"), DosePlanner.today(now, zone))
        assertEquals(LocalDate.parse("2026-12-04"), DosePlanner.today(now, ZoneId.of("America/New_York")))
    }
}
