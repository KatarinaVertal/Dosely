package com.dosely.app.data

import com.dosely.app.domain.RecordedDoseStatus
import com.dosely.app.domain.SavedOccurrence
import com.dosely.app.domain.TodayQueryWindow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.time.Instant
import java.time.LocalDate

/**
 * Application-scoped dose queries (DESIGN.md section 5). Step 4 only streams saved occurrences for Today; the shared
 * dose commands (Taken, Skip, Remind later, Undo) are added here in step 5.
 */
class DoseRepository(database: DoselyDatabase) {

    private val doseDao = database.doseDao()

    /** Saved occurrences inside [window], re-emitted after every change to doses, items or daily times. */
    fun observeTodayOccurrences(window: TodayQueryWindow): Flow<List<SavedOccurrence>> =
        doseDao.observeTodayOccurrences(window.fromDate.toString(), window.respondedSince.toEpochMilli())
            .map { rows -> rows.map { it.toDomain() } }
}

internal fun TodayOccurrenceRow.toDomain() = SavedOccurrence(
    doseId = doseId,
    itemId = itemId,
    itemName = itemName,
    originalDate = LocalDate.parse(originalDate),
    minuteOfDay = minuteOfDay,
    scheduledAt = Instant.ofEpochMilli(scheduledAt),
    status = when (status) {
        DoseStatus.PENDING -> RecordedDoseStatus.PENDING
        DoseStatus.TAKEN -> RecordedDoseStatus.TAKEN
        DoseStatus.MISSED -> RecordedDoseStatus.MISSED
    },
    respondedAt = respondedAt?.let(Instant::ofEpochMilli),
    responseLocalDate = responseLocalDate?.let(LocalDate::parse),
    responseRevision = responseRevision,
    itemHasSchedule = hasSchedule,
    itemRemindersEnabled = remindersEnabled,
    supplyTrackingEnabled = supplyTrackingEnabled,
    remainingCount = remainingCount,
)
