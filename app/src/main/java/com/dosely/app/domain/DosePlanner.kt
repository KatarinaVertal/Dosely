package com.dosely.app.domain

import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/** One saved daily wall-clock time of an item with its activation cutoff (epoch ms). */
data class DailyTimeRule(
    val dailyTimeId: Long,
    val minuteOfDay: Int,
    val activeFrom: Long,
)

/**
 * One occurrence the schedule asks for. Its identity is item + [originalDate] + [minuteOfDay]; [scheduledAt]
 * is the instant resolved in the zone that was current at planning time.
 */
data class PlannedOccurrence(
    val dailyTimeId: Long,
    val originalDate: LocalDate,
    val minuteOfDay: Int,
    val scheduledAt: Instant,
)

/** Result of [DosePlanner.reResolve]: the occurrence's new instant and its new `zone_displaced` flag. */
data class ZoneResolution(
    val scheduledAt: Instant,
    val zoneDisplaced: Boolean,
)

/**
 * Occurrence planning rules from DESIGN.md section 4.4. Pure functions with explicit time and zone inputs, so
 * they can be tested with a fake clock and zone provider. Reconstructs occurrences only; reminder delivery is
 * handled elsewhere.
 */
object DosePlanner {

    /** Number of read-only preview dates after today (DESIGN.md section 3.1). */
    const val PREVIEW_DAYS = 5

    /** Days before today that downtime recovery fills (Yesterday). */
    const val RECOVERY_DAYS = 1

    /**
     * Resolves a local wall-clock occurrence in [zone]. A time in a daylight-saving gap moves forward by the gap
     * length and a time in an overlap uses the earlier offset, so it yields exactly one instant
     * ([ZonedDateTime.of] semantics).
     */
    fun resolve(date: LocalDate, minuteOfDay: Int, zone: ZoneId): Instant {
        require(minuteOfDay in 0..1439) { "minuteOfDay out of range: $minuteOfDay" }
        return ZonedDateTime.of(date, LocalTime.of(minuteOfDay / 60, minuteOfDay % 60), zone).toInstant()
    }

    /** The current local date in [zone]. */
    fun today(now: Instant, zone: ZoneId): LocalDate = LocalDate.ofInstant(now, zone)

    /** Yesterday (recovery), today and the five preview dates, in order. */
    fun planningDates(now: Instant, zone: ZoneId): List<LocalDate> {
        val today = today(now, zone)
        return (-RECOVERY_DAYS.toLong()..PREVIEW_DAYS.toLong()).map { today.plusDays(it) }
    }

    /** Last local date covered by the rolling horizon. */
    fun horizonEnd(now: Instant, zone: ZoneId): LocalDate = today(now, zone).plusDays(PREVIEW_DAYS.toLong())

    /**
     * The instant by which the horizon must be extended again so the five preview dates stay planned: the start
     * of the next local day. Step 7 can arm its maintenance callback for this instant.
     */
    fun nextHorizonRefresh(now: Instant, zone: ZoneId): Instant =
        today(now, zone).plusDays(1).atStartOfDay(zone).toInstant()

    /**
     * Every occurrence the saved [times] produce from yesterday through the end of the horizon. An occurrence
     * resolving before its time's activation cutoff is never produced, so a newly saved time creates no past dose
     * (AC 2.1.3, AC 2.2.1). Yesterday and elapsed occurrences of today after the cutoff are included: they are the
     * recovery fill after downtime.
     */
    fun plan(times: Collection<DailyTimeRule>, now: Instant, zone: ZoneId): List<PlannedOccurrence> =
        planningDates(now, zone).flatMap { date ->
            times.sortedBy { it.minuteOfDay }.mapNotNull { rule ->
                val at = resolve(date, rule.minuteOfDay, zone)
                if (at.toEpochMilli() < rule.activeFrom) {
                    null
                } else {
                    PlannedOccurrence(rule.dailyTimeId, date, rule.minuteOfDay, at)
                }
            }
        }

    /** An occurrence is elapsed once its scheduled instant is at or before [now]. */
    fun isElapsed(scheduledAt: Long, now: Instant): Boolean = scheduledAt <= now.toEpochMilli()

    /**
     * Re-resolution of a Pending occurrence after a zone change (DESIGN.md section 4.4, decision on `zone_displaced`).
     * Returns the new instant and displacement flag, or null when the stored instant and flag stay.
     *
     * - Not yet elapsed: follows its wall-clock time in [zone]. If the new instant has already passed, the zone change
     *   displaced it into the past and the result is flagged [ZoneResolution.zoneDisplaced].
     * - Elapsed and not displaced ([zoneDisplaced] false): keeps its stored instant, so a dose that was Overdue before a
     *   zone change stays Overdue after any number of zone changes.
     * - Elapsed and displaced: returns to its re-resolved time once that is in the future again (flag cleared);
     *   while the re-resolved time is still past it keeps its stored instant and its flag.
     */
    fun reResolve(
        originalDate: LocalDate,
        minuteOfDay: Int,
        storedScheduledAt: Long,
        zoneDisplaced: Boolean,
        now: Instant,
        zone: ZoneId,
    ): ZoneResolution? {
        val resolved = resolve(originalDate, minuteOfDay, zone)
        val resolvedMs = resolved.toEpochMilli()
        if (!isElapsed(storedScheduledAt, now)) {
            if (resolvedMs == storedScheduledAt) return null
            return ZoneResolution(resolved, zoneDisplaced = isElapsed(resolvedMs, now))
        }
        if (!zoneDisplaced || isElapsed(resolvedMs, now)) return null
        return ZoneResolution(resolved, zoneDisplaced = false)
    }
}
