package com.dosely.app.data

import androidx.room.withTransaction
import com.dosely.app.domain.DoseAction
import com.dosely.app.domain.DosePlanner
import com.dosely.app.domain.DoseRules
import com.dosely.app.domain.RecordedDoseStatus
import com.dosely.app.domain.SavedOccurrence
import com.dosely.app.domain.TimeProvider
import com.dosely.app.domain.TodayQueryWindow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.time.Instant
import java.time.LocalDate

/** Outcome of a dose command (DESIGN.md section 5, "Dose command"). Stale and unavailable requests write nothing. */
enum class DoseCommandResult {
    /** The change was committed. */
    APPLIED,

    /** The caller's expected response or plan revision no longer matches: a repeated or outdated request. */
    STALE,

    /** The dose no longer exists or the action is not eligible now. */
    UNAVAILABLE,
}

/**
 * Application-scoped dose queries and the shared dose commands (DESIGN.md sections 5 and 6). Today and the
 * notification action receiver call the same [perform] command.
 *
 * Each command runs in one Room transaction that re-reads the dose, its reminder plan and its item, reads the clock
 * and zone again at execution, compares the caller's expected revisions, validates eligibility with [DoseRules] and
 * then writes the dose, its plan and the item's count together. When Taken, Skip or Remind later replaces or cancels
 * a plan, the obsolete Android alarm and the dose's notification are recorded as pending platform cancellations in
 * the same transaction (DESIGN.md section 4.2); after commit [platformSync] performs them and arms the current plan.
 *
 * Low stock is evaluated before and after each applied command; a new qualification caused by a Taken deduction (or
 * any other change in the same transaction) persists one durable alert event with the response (DESIGN.md section 7).
 */
class DoseRepository(
    private val database: DoselyDatabase,
    private val timeProvider: TimeProvider,
    private val stock: StockRepository = StockRepository(database, timeProvider),
    private val platformSync: PlatformSyncHook? = null,
) {

    private val doseDao = database.doseDao()
    private val itemDao = database.itemDao()
    private val cancellations = PlatformCancellations(database)

    /** Saved occurrences inside [window], re-emitted after every change to doses, items or daily times. */
    fun observeTodayOccurrences(window: TodayQueryWindow): Flow<List<SavedOccurrence>> =
        doseDao.observeTodayOccurrences(window.fromDate.toString(), window.respondedSince.toEpochMilli())
            .map { rows -> rows.map { it.toDomain() } }

    /**
     * Applies [action] to dose [doseId].
     *
     * @param expectedResponseRevision the dose's response revision the caller saw (TodayRow.responseRevision). Any
     *   response or Undo in between advanced it, so the request is [DoseCommandResult.STALE].
     * @param expectedPlanRevision for actions coming from a notification: the plan revision the notification carries.
     *   A replaced or cancelled plan advanced it, so the action is [DoseCommandResult.STALE]. Null for in-app requests,
     *   so a fresh in-app Remind later can replace a pending snooze.
     */
    suspend fun perform(
        doseId: Long,
        action: DoseAction,
        expectedResponseRevision: Long,
        expectedPlanRevision: Long? = null,
    ): DoseCommandResult {
        val result = performInTransaction(doseId, action, expectedResponseRevision, expectedPlanRevision)
        // Android operations run after commit, from stored state (DESIGN.md section 7).
        platformSync?.afterCommit()
        return result
    }

    private suspend fun performInTransaction(
        doseId: Long,
        action: DoseAction,
        expectedResponseRevision: Long,
        expectedPlanRevision: Long?,
    ): DoseCommandResult = database.withTransaction {
        val now = timeProvider.now()
        val today = DosePlanner.today(now, timeProvider.zone())
        val dose = doseDao.getDose(doseId) ?: return@withTransaction DoseCommandResult.UNAVAILABLE
        if (dose.responseRevision != expectedResponseRevision) return@withTransaction DoseCommandResult.STALE
        if (expectedPlanRevision != null && doseDao.getReminder(doseId)?.planRevision != expectedPlanRevision) {
            return@withTransaction DoseCommandResult.STALE
        }
        val item = itemDao.getItem(dose.itemId) ?: return@withTransaction DoseCommandResult.UNAVAILABLE
        val lowStockBefore = stock.qualifiesAsLowStock(item.id)
        val applied = when (action) {
            DoseAction.TAKEN -> respond(dose, item, DoseStatus.TAKEN, now, today)
            DoseAction.SKIP -> respond(dose, item, DoseStatus.MISSED, now, today)
            DoseAction.REMIND_LATER -> remindLater(dose, item, now, today)
            DoseAction.UNDO -> undo(dose, item, now, today)
        }
        if (!applied) return@withTransaction DoseCommandResult.UNAVAILABLE
        // Taken can move the item into Low stock; Undo can only move it out, so a later Taken can alert again.
        stock.recordLowStockTransition(item.id, lowStockBefore, now)
        DoseCommandResult.APPLIED
    }

    /**
     * Taken / Skip: an eligible Pending dose of today or yesterday. Saves the status, the response instant, its local
     * date and a new response revision. Taken with supply tracking on and a positive count deducts exactly one and
     * snapshots the item's manual count revision on the same response. Cancels the dose's reminder plan.
     */
    private suspend fun respond(
        dose: DoseEntity,
        item: ItemEntity,
        status: DoseStatus,
        now: Instant,
        today: LocalDate,
    ): Boolean {
        if (!DoseRules.canRespond(dose.status.toDomain(), LocalDate.parse(dose.originalDate), today)) return false
        val count = item.remainingCount
        val deduct = status == DoseStatus.TAKEN && item.supplyTrackingEnabled && count != null && count > 0
        if (deduct) itemDao.updateRemainingCount(item.id, count!! - 1)
        doseDao.updateDose(
            dose.copy(
                status = status,
                respondedAt = now.toEpochMilli(),
                responseLocalDate = today.toString(),
                responseRevision = dose.responseRevision + 1,
                stockDeducted = deduct,
                manualCountRevisionAtResponse = if (deduct) item.manualCountRevision else null,
            ),
        )
        // Cancel the armed alarm and dismiss the posted notification of this dose only (DESIGN.md sections 6 and 8).
        cancellations.forDosePlan(dose.id, includeNotification = true)
        doseDao.cancelReminder(dose.id)
        return true
    }

    /**
     * Remind later: Pending, original date is today, now is at or after the scheduled instant, the item has a
     * schedule and dose reminders on. Replaces the dose's plan with a SNOOZED plan due 15 minutes after the action
     * (a new plan starts at revision 1). The response revision and the stock stay unchanged.
     */
    private suspend fun remindLater(dose: DoseEntity, item: ItemEntity, now: Instant, today: LocalDate): Boolean {
        val hasSchedule = itemDao.getDailyTimes(item.id).isNotEmpty()
        val eligible = DoseRules.canSnooze(
            dose.status.toDomain(), LocalDate.parse(dose.originalDate), Instant.ofEpochMilli(dose.scheduledAt),
            hasSchedule, item.remindersEnabled, now, today,
        )
        if (!eligible) return false
        val dueAt = DoseRules.snoozeDueAt(now).toEpochMilli()
        // Replace the previous plan's alarm and dismiss any notification for the occurrence (DESIGN.md section 6).
        cancellations.forDosePlan(dose.id, includeNotification = true)
        if (doseDao.snoozeReminder(dose.id, dueAt) == 0) {
            doseDao.insertReminder(
                DoseReminderEntity(
                    doseId = dose.id,
                    kind = ReminderKind.SNOOZED,
                    dueAt = dueAt,
                    planRevision = 1,
                    state = ReminderState.PENDING,
                ),
            )
        }
        return true
    }

    /**
     * Undo: a recorded response inside its 15-minute window whose original date is not after today (independent of
     * the ordinary visibility window). Restores Pending, clears the response metadata and advances the response
     * revision. Restores exactly one dose only when this response deducted one and the item's manual count revision
     * still matches the snapshot, whether or not supply tracking is on now. The reminder plan stays cancelled.
     */
    private suspend fun undo(dose: DoseEntity, item: ItemEntity, now: Instant, today: LocalDate): Boolean {
        val eligible = DoseRules.canUndo(
            dose.status.toDomain(), dose.respondedAt?.let(Instant::ofEpochMilli), LocalDate.parse(dose.originalDate),
            now, today,
        )
        if (!eligible) return false
        val count = item.remainingCount
        if (dose.stockDeducted && dose.manualCountRevisionAtResponse == item.manualCountRevision && count != null) {
            itemDao.updateRemainingCount(item.id, count + 1)
        }
        doseDao.updateDose(
            dose.copy(
                status = DoseStatus.PENDING,
                respondedAt = null,
                responseLocalDate = null,
                responseRevision = dose.responseRevision + 1,
                stockDeducted = false,
                manualCountRevisionAtResponse = null,
            ),
        )
        return true
    }
}

internal fun DoseStatus.toDomain(): RecordedDoseStatus = when (this) {
    DoseStatus.PENDING -> RecordedDoseStatus.PENDING
    DoseStatus.TAKEN -> RecordedDoseStatus.TAKEN
    DoseStatus.MISSED -> RecordedDoseStatus.MISSED
}

internal fun TodayOccurrenceRow.toDomain() = SavedOccurrence(
    doseId = doseId,
    itemId = itemId,
    itemName = itemName,
    originalDate = LocalDate.parse(originalDate),
    minuteOfDay = minuteOfDay,
    scheduledAt = Instant.ofEpochMilli(scheduledAt),
    status = status.toDomain(),
    respondedAt = respondedAt?.let(Instant::ofEpochMilli),
    responseLocalDate = responseLocalDate?.let(LocalDate::parse),
    responseRevision = responseRevision,
    itemHasSchedule = hasSchedule,
    itemRemindersEnabled = remindersEnabled,
    supplyTrackingEnabled = supplyTrackingEnabled,
    remainingCount = remainingCount,
)
