package com.dosely.app.domain

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** The stored status of a dose (DESIGN.md section 4.2). Overdue is never stored. */
enum class RecordedDoseStatus { PENDING, TAKEN, MISSED }

/**
 * One saved dose occurrence together with the facts about its item that Today needs. Built from Room by the data
 * layer; the projection never reads the database or the clock itself.
 */
data class SavedOccurrence(
    val doseId: Long,
    val itemId: Long,
    val itemName: String,
    val originalDate: LocalDate,
    val minuteOfDay: Int,
    val scheduledAt: Instant,
    val status: RecordedDoseStatus,
    val respondedAt: Instant? = null,
    val responseLocalDate: LocalDate? = null,
    val responseRevision: Long = 0,
    val itemHasSchedule: Boolean = true,
    val itemRemindersEnabled: Boolean = true,
    val supplyTrackingEnabled: Boolean = false,
    val remainingCount: Int? = null,
)

/** The status label a card shows (WIREFRAMES.md, Today). Overdue is a display state of a stored Pending dose. */
enum class DoseDisplayStatus(val label: String) {
    PENDING("Pending"),
    OVERDUE("Overdue"),
    TAKEN("Taken"),
    MISSED("Missed"),
}

/** Dose actions in card order (DESIGN.md section 6). The shared commands live in the data layer (DoseRepository). */
enum class DoseAction(val label: String) {
    TAKEN("Taken"),
    SKIP("Skip"),
    REMIND_LATER("Remind later"),
    UNDO("Undo"),
}

/** One projected card. [actions] is empty for preview rows and for answered rows whose Undo window has ended. */
data class TodayRow(
    val doseId: Long,
    val itemId: Long,
    val itemName: String,
    val originalDate: LocalDate,
    val minuteOfDay: Int,
    val scheduledAt: Instant,
    val status: DoseDisplayStatus,
    val outOfStock: Boolean,
    val actions: List<DoseAction>,
    /** The response revision a dose command must send as its expected revision. */
    val responseRevision: Long,
    /** End of the Undo window while Undo is available, otherwise null. */
    val undoUntil: Instant?,
)

/**
 * Result of the Today projection (DESIGN.md section 5, "Today projection").
 *
 * [rows] are the cards of [selectedDate]: the current day with actions, or a read-only preview. [yesterdayRows] is
 * the Yesterday section and is filled only on the current-day view. [nextRefreshAt] is the next instant at which a
 * visible row changes without any data change: a Pending row turning Overdue (and gaining Remind later), an Undo
 * window ending, or the next local midnight.
 */
data class TodayProjection(
    val today: LocalDate,
    val selectedDate: LocalDate,
    /** Today followed by the next five calendar days, in strip order. */
    val dates: List<LocalDate>,
    val rows: List<TodayRow>,
    val yesterdayRows: List<TodayRow>,
    /** True when today, Yesterday or any preview date has at least one dose (drives the empty state). */
    val hasAnyDoses: Boolean,
    val nextRefreshAt: Instant,
) {
    val isPreview: Boolean get() = selectedDate != today
}

/** Bounds of the Room query that feeds the projection for one local date. */
data class TodayQueryWindow(val fromDate: LocalDate, val respondedSince: Instant)

/**
 * Today, Yesterday and preview rules from DESIGN.md sections 4.3 and 4.4 as pure functions of the saved occurrences,
 * the current instant, the zone and the selected date. Called again whenever any of them changes, so midnight and a
 * zone change re-evaluate every window immediately.
 */
object TodayProjector {

    /** Undo window: `now < responded_at + 900000` (DESIGN.md section 4.3). */
    const val UNDO_WINDOW_MS = DoseRules.UNDO_WINDOW_MS

    fun stripDates(today: LocalDate): List<LocalDate> =
        (0L..DosePlanner.PREVIEW_DAYS.toLong()).map { today.plusDays(it) }

    /**
     * Rows that can be visible today all have an original date of at least today - 2 (a response is only accepted on
     * the original date or the day after, and Undo lasts 15 minutes). One extra day covers a zone change. Answered
     * rows from the last day are always included, so an Undo window is never cut off by the date bound.
     */
    fun queryWindow(now: Instant, zone: ZoneId): TodayQueryWindow {
        val today = DosePlanner.today(now, zone)
        return TodayQueryWindow(
            fromDate = today.minusDays(3),
            respondedSince = today.minusDays(1).atStartOfDay(zone).toInstant(),
        )
    }

    /**
     * Undo available (DESIGN.md section 4.3): a recorded response inside its 15-minute window whose original date is
     * not after [today]. A dose that a zone change moved to a future day has no Undo (DESIGN.md section 4.4).
     */
    fun undoAvailable(o: SavedOccurrence, now: Instant, today: LocalDate): Boolean =
        DoseRules.canUndo(o.status, o.respondedAt, o.originalDate, now, today)

    /** Overdue: a Pending dose whose scheduled instant has passed (at or after it, as in [DosePlanner.isElapsed]). */
    fun isOverdue(o: SavedOccurrence, now: Instant): Boolean =
        o.status == RecordedDoseStatus.PENDING && DosePlanner.isElapsed(o.scheduledAt.toEpochMilli(), now)

    fun isOutOfStock(o: SavedOccurrence): Boolean =
        StockRules.isOutOfStock(o.supplyTrackingEnabled, o.itemHasSchedule, o.remainingCount)

    /**
     * Yesterday section (DESIGN.md section 4.4, AC 3.1.4, AC 3.2.7):
     * - a previous-day dose that is still Pending (it was pending when the day rolled over);
     * - a previous-day dose answered today, i.e. while it was shown under Yesterday: it stays through the day;
     * - any earlier answered dose while its Undo window is still open, including across a second midnight.
     * A previous-day dose answered before midnight is shown only for Undo and leaves on expiry. An unanswered dose
     * older than yesterday is not shown; nothing is written for it.
     */
    fun isYesterdayRow(o: SavedOccurrence, today: LocalDate, now: Instant): Boolean {
        if (!o.originalDate.isBefore(today)) return false
        if (undoAvailable(o, now, today)) return true
        if (o.originalDate != today.minusDays(1)) return false
        return when (o.status) {
            RecordedDoseStatus.PENDING -> true
            RecordedDoseStatus.TAKEN, RecordedDoseStatus.MISSED -> o.responseLocalDate == today
        }
    }

    /** Valid actions of a row in the current-day view or the Yesterday section (DESIGN.md section 6). */
    fun actionsFor(o: SavedOccurrence, today: LocalDate, now: Instant): List<DoseAction> = when (o.status) {
        RecordedDoseStatus.PENDING -> buildList {
            // Taken and Skip: a Pending dose of today or yesterday (the only Pending rows Today shows).
            if (DoseRules.canRespond(o.status, o.originalDate, today)) {
                add(DoseAction.TAKEN)
                add(DoseAction.SKIP)
            }
            // Remind later: current local date, at or after the scheduled instant, schedule exists, reminders on.
            if (DoseRules.canSnooze(o.status, o.originalDate, o.scheduledAt, o.itemHasSchedule, o.itemRemindersEnabled, now, today)) {
                add(DoseAction.REMIND_LATER)
            }
        }
        RecordedDoseStatus.TAKEN, RecordedDoseStatus.MISSED ->
            if (undoAvailable(o, now, today)) listOf(DoseAction.UNDO) else emptyList()
    }

    /**
     * Projects [occurrences] at [now] in [zone]. [selectedDate] null (or today, or a date outside the strip) shows the
     * current day; one of the five following dates shows its read-only preview.
     */
    fun project(
        occurrences: List<SavedOccurrence>,
        now: Instant,
        zone: ZoneId,
        selectedDate: LocalDate?,
    ): TodayProjection {
        val today = DosePlanner.today(now, zone)
        val dates = stripDates(today)
        val selected = selectedDate?.takeIf { it in dates } ?: today
        val preview = selected != today

        val todayOccurrences = occurrences.filter { it.originalDate == today }
        val yesterdayOccurrences = occurrences.filter { isYesterdayRow(it, today, now) }
        val previewOccurrences = occurrences.filter { it.originalDate.isAfter(today) && it.originalDate in dates }

        val rows = if (preview) {
            occurrences.filter { it.originalDate == selected }.sortedWith(dayOrder).map { it.toRow(now, today, emptyList()) }
        } else {
            todayOccurrences.sortedWith(dayOrder).map { it.toRow(now, today, actionsFor(it, today, now)) }
        }
        val yesterdayRows = if (preview) {
            emptyList()
        } else {
            yesterdayOccurrences.sortedWith(carriedOrder).map { it.toRow(now, today, actionsFor(it, today, now)) }
        }

        // Next change of a visible row: Pending -> Overdue, an Undo window ending, or local midnight.
        val midnight = DosePlanner.nextHorizonRefresh(now, zone)
        val nowMs = now.toEpochMilli()
        val deadlines = (todayOccurrences + yesterdayOccurrences).flatMap { o ->
            listOfNotNull(
                o.scheduledAt.takeIf { o.status == RecordedDoseStatus.PENDING && it.toEpochMilli() > nowMs },
                o.respondedAt?.plusMillis(UNDO_WINDOW_MS)?.takeIf { undoAvailable(o, now, today) },
            )
        }
        val next = (deadlines + midnight).filter { it.toEpochMilli() > nowMs }.minOrNull() ?: midnight

        return TodayProjection(
            today = today,
            selectedDate = selected,
            dates = dates,
            rows = rows,
            yesterdayRows = yesterdayRows,
            hasAnyDoses = todayOccurrences.isNotEmpty() || yesterdayOccurrences.isNotEmpty() || previewOccurrences.isNotEmpty(),
            nextRefreshAt = next,
        )
    }

    /**
     * Chronological order within a day: the saved wall-clock time shown on the card, then the scheduled instant,
     * then name and the stable dose ID so equal times never swap places.
     */
    private val dayOrder: Comparator<SavedOccurrence> =
        compareBy<SavedOccurrence> { it.minuteOfDay }
            .thenBy { it.scheduledAt }
            .thenBy(String.CASE_INSENSITIVE_ORDER) { it.itemName }
            .thenBy { it.doseId }

    /** Yesterday and carried rows: original date first, then the same order as a day. */
    private val carriedOrder: Comparator<SavedOccurrence> =
        compareBy<SavedOccurrence> { it.originalDate }.then(dayOrder)

    private fun SavedOccurrence.toRow(now: Instant, today: LocalDate, actions: List<DoseAction>) = TodayRow(
        doseId = doseId,
        itemId = itemId,
        itemName = itemName,
        originalDate = originalDate,
        minuteOfDay = minuteOfDay,
        scheduledAt = scheduledAt,
        status = when (status) {
            RecordedDoseStatus.PENDING -> if (isOverdue(this, now)) DoseDisplayStatus.OVERDUE else DoseDisplayStatus.PENDING
            RecordedDoseStatus.TAKEN -> DoseDisplayStatus.TAKEN
            RecordedDoseStatus.MISSED -> DoseDisplayStatus.MISSED
        },
        outOfStock = isOutOfStock(this),
        actions = actions,
        responseRevision = responseRevision,
        undoUntil = respondedAt?.plusMillis(UNDO_WINDOW_MS)?.takeIf { undoAvailable(this, now, today) },
    )
}
