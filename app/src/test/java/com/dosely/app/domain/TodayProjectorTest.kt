package com.dosely.app.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Today projection with a fake clock and zone (DESIGN.md sections 4.3, 4.4, 5 and 9; AC 3.1.1-3.1.5 and the
 * display side of AC 3.2.7-3.2.8). The clock is a plain [Instant] that each test advances directly.
 */
class TodayProjectorTest {

    private val zone: ZoneId = ZoneId.of("Europe/Bratislava")
    private fun at(text: String, z: ZoneId = zone): Instant = LocalDateTime.parse(text).atZone(z).toInstant()
    private fun date(text: String): LocalDate = LocalDate.parse(text)

    private var nextId = 1L

    private fun dose(
        date: String,
        time: String,
        name: String = "Vitamin D",
        itemId: Long = 1,
        status: RecordedDoseStatus = RecordedDoseStatus.PENDING,
        respondedAt: String? = null,
        hasSchedule: Boolean = true,
        reminders: Boolean = true,
        tracking: Boolean = false,
        count: Int? = null,
        z: ZoneId = zone,
    ): SavedOccurrence {
        val (h, m) = time.split(":").map { it.toInt() }
        val responded = respondedAt?.let { at(it, z) }
        return SavedOccurrence(
            doseId = nextId++,
            itemId = itemId,
            itemName = name,
            originalDate = date(date),
            minuteOfDay = h * 60 + m,
            scheduledAt = at("${date}T$time", z),
            status = status,
            respondedAt = responded,
            responseLocalDate = responded?.let { LocalDate.ofInstant(it, z) },
            responseRevision = if (responded != null) 1 else 0,
            itemHasSchedule = hasSchedule,
            itemRemindersEnabled = reminders,
            supplyTrackingEnabled = tracking,
            remainingCount = count,
        )
    }

    private fun project(all: List<SavedOccurrence>, now: String, selected: String? = null, z: ZoneId = zone) =
        TodayProjector.project(all, at(now, z), z, selected?.let(::date))

    private fun TodayProjection.row(o: SavedOccurrence) = (rows + yesterdayRows).single { it.doseId == o.doseId }

    // ---- AC 3.1.1: current date, chronological order, reminders-off items included ----------------------------

    @Test
    fun opensOnTheCurrentDateWithRowsInScheduledTimeOrderIncludingRemindersOff() {
        val evening = dose("2026-12-04", "21:00", name = "Magnesium")
        val morning = dose("2026-12-04", "06:30", name = "Iron", reminders = false)
        val noon = dose("2026-12-04", "12:00", name = "Zinc", itemId = 2)
        val noonSameTime = dose("2026-12-04", "12:00", name = "Biotin", itemId = 3, reminders = false)
        val tomorrow = dose("2026-12-05", "06:00")

        val p = project(listOf(evening, tomorrow, noon, morning, noonSameTime), now = "2026-12-04T10:00")

        assertEquals(date("2026-12-04"), p.today)
        assertEquals(date("2026-12-04"), p.selectedDate)
        assertFalse(p.isPreview)
        assertEquals(listOf("Iron", "Biotin", "Zinc", "Magnesium"), p.rows.map { it.itemName })
        assertEquals(listOf(390, 720, 720, 1260), p.rows.map { it.minuteOfDay })
        assertTrue(p.yesterdayRows.isEmpty())
        assertTrue(p.hasAnyDoses)
    }

    @Test
    fun theDateStripIsTodayPlusFiveCalendarDays() {
        val p = project(emptyList(), now = "2026-12-30T23:59")
        assertEquals(
            listOf("2026-12-30", "2026-12-31", "2027-01-01", "2027-01-02", "2027-01-03", "2027-01-04").map(::date),
            p.dates,
        )
        assertFalse(p.hasAnyDoses)
        assertTrue(p.rows.isEmpty())
    }

    // ---- AC 3.1.2: five read-only previews ---------------------------------------------------------------------

    @Test
    fun eachPreviewDateShowsThatDaysScheduleWithoutActions() {
        val all = (0L..6L).flatMap { offset ->
            val d = date("2026-12-04").plusDays(offset).toString()
            listOf(dose(d, "20:00"), dose(d, "08:00", tracking = true, count = 0))
        }
        for (offset in 1L..5L) {
            val selected = date("2026-12-04").plusDays(offset)
            val p = project(all, now = "2026-12-04T10:00", selected = selected.toString())
            assertTrue(p.isPreview)
            assertEquals(selected, p.selectedDate)
            assertEquals(listOf(480, 1200), p.rows.map { it.minuteOfDay })
            assertTrue(p.rows.all { it.originalDate == selected })
            assertTrue(p.rows.all { it.actions.isEmpty() })
            assertTrue(p.rows.all { it.status == DoseDisplayStatus.PENDING })
            assertTrue(p.yesterdayRows.isEmpty())
        }
        // A date outside the strip falls back to the current day.
        val outside = project(all, now = "2026-12-04T10:00", selected = "2026-12-10")
        assertFalse(outside.isPreview)
    }

    @Test
    fun previewDoesNotShowYesterdayEvenWhenItHasRows() {
        val yesterday = dose("2026-12-03", "08:00")
        val tomorrow = dose("2026-12-05", "08:00")
        val p = project(listOf(yesterday, tomorrow), now = "2026-12-04T10:00", selected = "2026-12-05")
        assertTrue(p.yesterdayRows.isEmpty())
        assertEquals(listOf(tomorrow.doseId), p.rows.map { it.doseId })
    }

    // ---- AC 3.1.3: Overdue while the stored status stays Pending -----------------------------------------------

    @Test
    fun aPendingDoseBecomesOverdueAtItsScheduledInstant() {
        val o = dose("2026-12-04", "08:00")
        val before = project(listOf(o), now = "2026-12-04T07:59").row(o)
        assertEquals(DoseDisplayStatus.PENDING, before.status)
        assertEquals(listOf(DoseAction.TAKEN, DoseAction.SKIP), before.actions)

        val due = project(listOf(o), now = "2026-12-04T08:00").row(o)
        assertEquals(DoseDisplayStatus.OVERDUE, due.status)
        assertEquals(listOf(DoseAction.TAKEN, DoseAction.SKIP, DoseAction.REMIND_LATER), due.actions)
        assertEquals(RecordedDoseStatus.PENDING, o.status) // the projection never changes the stored status
    }

    @Test
    fun remindLaterNeedsAScheduleAndRemindersOn() {
        val off = dose("2026-12-04", "08:00", reminders = false)
        val unscheduled = dose("2026-12-04", "08:00", itemId = 2, hasSchedule = false)
        val p = project(listOf(off, unscheduled), now = "2026-12-04T09:00")
        assertEquals(listOf(DoseAction.TAKEN, DoseAction.SKIP), p.row(off).actions)
        assertEquals(listOf(DoseAction.TAKEN, DoseAction.SKIP), p.row(unscheduled).actions)
        assertEquals(DoseDisplayStatus.OVERDUE, p.row(unscheduled).status)
    }

    // ---- AC 3.1.4: Yesterday -----------------------------------------------------------------------------------

    @Test
    fun unansweredDosesMoveToYesterdayAtMidnightWithTheirOriginalDateAndTime() {
        val a = dose("2026-12-04", "08:00")
        val b = dose("2026-12-04", "20:00")
        val today = dose("2026-12-05", "08:00")
        val p = project(listOf(b, a, today), now = "2026-12-05T00:00")

        assertEquals(listOf(today.doseId), p.rows.map { it.doseId })
        assertEquals(listOf(a.doseId, b.doseId), p.yesterdayRows.map { it.doseId })
        p.yesterdayRows.forEach {
            assertEquals(date("2026-12-04"), it.originalDate)
            assertEquals(DoseDisplayStatus.OVERDUE, it.status)
            assertEquals(listOf(DoseAction.TAKEN, DoseAction.SKIP), it.actions) // no Remind later for a previous day
        }
        assertEquals(listOf(480, 1200), p.yesterdayRows.map { it.minuteOfDay })
    }

    @Test
    fun aYesterdayDoseAnsweredTodayStaysThroughTheDayThenLeaves() {
        val answered = dose("2026-12-04", "08:00", status = RecordedDoseStatus.TAKEN, respondedAt = "2026-12-05T09:00")
        val missed = dose("2026-12-04", "20:00", status = RecordedDoseStatus.MISSED, respondedAt = "2026-12-05T09:05")

        val inWindow = project(listOf(answered, missed), now = "2026-12-05T09:10")
        assertEquals(listOf(DoseAction.UNDO), inWindow.row(answered).actions)
        assertEquals(at("2026-12-05T09:15"), inWindow.row(answered).undoUntil)

        val later = project(listOf(answered, missed), now = "2026-12-05T23:59")
        assertEquals(listOf(answered.doseId, missed.doseId), later.yesterdayRows.map { it.doseId })
        assertEquals(DoseDisplayStatus.TAKEN, later.row(answered).status)
        assertEquals(DoseDisplayStatus.MISSED, later.row(missed).status)
        assertTrue(later.yesterdayRows.all { it.actions.isEmpty() })
        assertNull(later.row(answered).undoUntil)

        val nextDay = project(listOf(answered, missed), now = "2026-12-06T00:00")
        assertTrue(nextDay.yesterdayRows.isEmpty())
    }

    @Test
    fun anUnansweredDoseDropsOffAtTheSecondMidnightWithoutAStatusChange() {
        val o = dose("2026-12-04", "08:00", tracking = true, count = 3)
        assertEquals(listOf(o.doseId), project(listOf(o), now = "2026-12-05T23:59").yesterdayRows.map { it.doseId })

        val p = project(listOf(o), now = "2026-12-06T00:00")
        assertTrue(p.rows.isEmpty())
        assertTrue(p.yesterdayRows.isEmpty())
        assertEquals(RecordedDoseStatus.PENDING, o.status)
        assertEquals(3, o.remainingCount)
    }

    @Test
    fun aDoseAnsweredBeforeMidnightIsShownUnderYesterdayOnlyForUndo() {
        val o = dose("2026-12-04", "23:00", status = RecordedDoseStatus.TAKEN, respondedAt = "2026-12-04T23:55")

        val sameDay = project(listOf(o), now = "2026-12-04T23:58")
        assertEquals(listOf(DoseAction.UNDO), sameDay.row(o).actions)
        assertTrue(sameDay.yesterdayRows.isEmpty())

        val afterMidnight = project(listOf(o), now = "2026-12-05T00:05")
        assertEquals(listOf(o.doseId), afterMidnight.yesterdayRows.map { it.doseId })
        assertEquals(listOf(DoseAction.UNDO), afterMidnight.row(o).actions)
        assertEquals(at("2026-12-05T00:10"), afterMidnight.nextRefreshAt)

        val expired = project(listOf(o), now = "2026-12-05T00:10")
        assertTrue(expired.yesterdayRows.isEmpty())
    }

    @Test
    fun undoKeepsAnOtherwiseHiddenRowVisibleAcrossTheSecondMidnight() {
        // Answered from the Yesterday section at 23:58 on the day after its original date.
        val o = dose("2026-12-04", "08:00", status = RecordedDoseStatus.MISSED, respondedAt = "2026-12-05T23:58")

        val beforeMidnight = project(listOf(o), now = "2026-12-05T23:59")
        assertEquals(listOf(o.doseId), beforeMidnight.yesterdayRows.map { it.doseId })

        val afterMidnight = project(listOf(o), now = "2026-12-06T00:05")
        assertEquals(listOf(o.doseId), afterMidnight.yesterdayRows.map { it.doseId })
        assertEquals(date("2026-12-04"), afterMidnight.row(o).originalDate)
        assertEquals(listOf(DoseAction.UNDO), afterMidnight.row(o).actions)
        assertEquals(at("2026-12-06T00:13"), afterMidnight.nextRefreshAt)

        assertTrue(project(listOf(o), now = "2026-12-06T00:13").yesterdayRows.isEmpty())
    }

    @Test
    fun undoOnACurrentDayRowEndsAfterFifteenMinutesButTheRowStays() {
        val o = dose("2026-12-04", "08:00", status = RecordedDoseStatus.TAKEN, respondedAt = "2026-12-04T08:02")
        assertEquals(listOf(DoseAction.UNDO), project(listOf(o), now = "2026-12-04T08:16:59").row(o).actions)
        val expired = project(listOf(o), now = "2026-12-04T08:17").row(o)
        assertTrue(expired.actions.isEmpty())
        assertEquals(DoseDisplayStatus.TAKEN, expired.status)
    }

    @Test
    fun anOlderPendingDoseIsNeverShown() {
        val o = dose("2026-12-02", "08:00")
        val p = project(listOf(o), now = "2026-12-04T10:00")
        assertTrue(p.rows.isEmpty() && p.yesterdayRows.isEmpty())
        assertFalse(p.hasAnyDoses)
    }

    // ---- Next refresh ------------------------------------------------------------------------------------------

    @Test
    fun nextRefreshIsTheEarliestOverdueUndoOrMidnightInstant() {
        val due = dose("2026-12-04", "11:00")
        val answered = dose("2026-12-04", "09:00", status = RecordedDoseStatus.TAKEN, respondedAt = "2026-12-04T10:50")
        val all = listOf(due, answered)

        assertEquals(at("2026-12-04T11:00"), project(all, now = "2026-12-04T10:55").nextRefreshAt)
        assertEquals(at("2026-12-04T11:05"), project(all, now = "2026-12-04T11:00").nextRefreshAt) // Undo expiry
        assertEquals(at("2026-12-05T00:00"), project(all, now = "2026-12-04T11:05").nextRefreshAt) // midnight
        assertEquals(at("2026-12-05T00:00"), project(emptyList(), now = "2026-12-04T11:05").nextRefreshAt)
    }

    @Test
    fun nextRefreshIgnoresPreviewDosesAndIsAlwaysInTheFuture() {
        val tomorrow = dose("2026-12-05", "06:00")
        val p = project(listOf(tomorrow), now = "2026-12-04T23:00", selected = "2026-12-05")
        assertEquals(at("2026-12-05T00:00"), p.nextRefreshAt)
        assertTrue(p.nextRefreshAt.isAfter(at("2026-12-04T23:00")))
    }

    @Test
    fun aSelectedPreviewDateBecomesTheLiveCurrentDayAtMidnight() {
        val tomorrow = dose("2026-12-05", "08:00")
        val before = project(listOf(tomorrow), now = "2026-12-04T23:59", selected = "2026-12-05")
        assertTrue(before.isPreview)
        val after = project(listOf(tomorrow), now = "2026-12-05T00:00", selected = "2026-12-05")
        assertFalse(after.isPreview)
        assertEquals(listOf(DoseAction.TAKEN, DoseAction.SKIP), after.row(tomorrow).actions)
    }

    // ---- Zone change -------------------------------------------------------------------------------------------

    @Test
    fun aZoneChangeRecomputesTheCalendarWindows() {
        // 00:30 in Bratislava on 12-05 is still 23:30 on 12-04 in London.
        val a = dose("2026-12-04", "20:00")
        val b = dose("2026-12-05", "08:00")
        val now = at("2026-12-05T00:30")
        val london = ZoneId.of("Europe/London")

        val inBratislava = TodayProjector.project(listOf(a, b), now, zone, null)
        assertEquals(date("2026-12-05"), inBratislava.today)
        assertEquals(listOf(a.doseId), inBratislava.yesterdayRows.map { it.doseId })
        assertEquals(listOf(b.doseId), inBratislava.rows.map { it.doseId })

        val inLondon = TodayProjector.project(listOf(a, b), now, london, null)
        assertEquals(date("2026-12-04"), inLondon.today)
        assertEquals(listOf(a.doseId), inLondon.rows.map { it.doseId })
        assertTrue(inLondon.yesterdayRows.isEmpty())
        assertEquals(LocalDateTime.parse("2026-12-05T00:00").atZone(london).toInstant(), inLondon.nextRefreshAt)
        assertEquals(TodayQueryWindow(date("2026-12-01"), LocalDateTime.parse("2026-12-03T00:00").atZone(london).toInstant()),
            TodayProjector.queryWindow(now, london))
    }

    @Test
    fun undoDeadlinesStayAbsoluteAcrossAZoneChange() {
        val o = dose("2026-12-04", "08:00", status = RecordedDoseStatus.TAKEN, respondedAt = "2026-12-04T10:00")
        val tokyo = ZoneId.of("Asia/Tokyo")
        val p = TodayProjector.project(listOf(o), at("2026-12-04T10:10"), tokyo, null)
        // 18:10 in Tokyo, same calendar date: the row is a current-day row with Undo until the same instant.
        assertEquals(at("2026-12-04T10:15"), p.row(o).undoUntil)
        assertEquals(at("2026-12-04T10:15"), p.nextRefreshAt)
    }

    @Test
    fun aWestwardZoneChangeThatMovesAnAnsweredDoseToTomorrowEndsItsUndo() {
        // 00:15 on 12-05 in Bratislava, answered at 00:20. At 00:30 London is still 23:30 on 12-04.
        val o = dose("2026-12-05", "00:15", status = RecordedDoseStatus.TAKEN, respondedAt = "2026-12-05T00:20")
        val now = at("2026-12-05T00:30")
        val london = ZoneId.of("Europe/London")

        val before = TodayProjector.project(listOf(o), now, zone, null)
        assertEquals(listOf(DoseAction.UNDO), before.row(o).actions)

        val today = TodayProjector.project(listOf(o), now, london, null)
        assertEquals(date("2026-12-04"), today.today)
        assertTrue(today.rows.isEmpty() && today.yesterdayRows.isEmpty()) // gone from the main view, no extra section
        assertFalse(TodayProjector.undoAvailable(o, now, today.today))
        assertEquals(LocalDateTime.parse("2026-12-05T00:00").atZone(london).toInstant(), today.nextRefreshAt)

        val preview = TodayProjector.project(listOf(o), now, london, date("2026-12-05"))
        val row = preview.rows.single()
        assertEquals(DoseDisplayStatus.TAKEN, row.status)
        assertTrue(row.actions.isEmpty())
        assertNull(row.undoUntil)
    }

    @Test
    fun anUndonePreviousDayDoseIsOverdueUnderYesterdayWithTakenAndSkip() {
        // Yesterday exception: Undo after midnight of a dose answered before midnight returns it to Pending.
        val undone = dose("2026-12-04", "20:00")
        val p = project(listOf(undone), now = "2026-12-05T00:05")
        assertEquals(listOf(undone.doseId), p.yesterdayRows.map { it.doseId })
        assertEquals(DoseDisplayStatus.OVERDUE, p.row(undone).status)
        assertEquals(listOf(DoseAction.TAKEN, DoseAction.SKIP), p.row(undone).actions)
    }

    // ---- AC 3.1.5: Out of stock --------------------------------------------------------------------------------

    @Test
    fun outOfStockNeedsTrackingAScheduleAndAZeroCount() {
        val zero = dose("2026-12-04", "08:00", itemId = 1, tracking = true, count = 0)
        val one = dose("2026-12-04", "09:00", itemId = 2, tracking = true, count = 1)
        val untracked = dose("2026-12-04", "10:00", itemId = 3, tracking = false, count = 0)
        val unscheduled = dose("2026-12-04", "11:00", itemId = 4, tracking = true, count = 0, hasSchedule = false)
        val p = project(listOf(zero, one, untracked, unscheduled), now = "2026-12-04T09:30")

        assertTrue(p.row(zero).outOfStock)
        assertFalse(p.row(one).outOfStock)
        assertFalse(p.row(untracked).outOfStock)
        assertFalse(p.row(unscheduled).outOfStock)
        // The out-of-stock dose stays visible with its ordinary actions, including Remind later.
        assertEquals(listOf(DoseAction.TAKEN, DoseAction.SKIP, DoseAction.REMIND_LATER), p.row(zero).actions)
        assertTrue(StockRules.isOutOfStock(trackingEnabled = true, hasSchedule = true, remainingCount = 0))
        assertFalse(StockRules.isOutOfStock(trackingEnabled = true, hasSchedule = true, remainingCount = null))
    }
}
