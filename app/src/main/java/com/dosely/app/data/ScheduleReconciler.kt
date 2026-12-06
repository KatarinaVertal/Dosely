package com.dosely.app.data

import androidx.room.withTransaction
import com.dosely.app.domain.DailyTimeRule
import com.dosely.app.domain.DosePlanner
import com.dosely.app.domain.TimeProvider
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** What one reconciliation pass changed, and when the rolling horizon must be extended again. */
data class ReconcileResult(
    val insertedDoses: Int = 0,
    val relinkedDoses: Int = 0,
    val reResolvedDoses: Int = 0,
    val createdPlans: Int = 0,
    val cancelledPlans: Int = 0,
    /** Scheduled plans a zone change moved into the past: PROCESSED without a notification (DESIGN.md section 4.4). */
    val expiredPlans: Int = 0,
    /**
     * Existing PROCESSED or CANCELLED plans planned again in this pass because a later zone change moved their
     * never-answered, displaced dose back into the future while its item has a schedule and reminders on. A returning
     * dose without a plan row is counted in [createdPlans]; re-arming when reminders are turned on
     * ([ScheduleReconciler.rearmFuturePlans]) is not counted here.
     */
    val replannedPlans: Int = 0,
    val nextHorizonRefresh: Instant? = null,
) {
    operator fun plus(other: ReconcileResult) = ReconcileResult(
        insertedDoses = insertedDoses + other.insertedDoses,
        relinkedDoses = relinkedDoses + other.relinkedDoses,
        reResolvedDoses = reResolvedDoses + other.reResolvedDoses,
        createdPlans = createdPlans + other.createdPlans,
        cancelledPlans = cancelledPlans + other.cancelledPlans,
        expiredPlans = expiredPlans + other.expiredPlans,
        replannedPlans = replannedPlans + other.replannedPlans,
        nextHorizonRefresh = nextHorizonRefresh ?: other.nextHorizonRefresh,
    )
}

/**
 * Rebuilds dose occurrences and their persisted reminder plans from the saved schedule (DESIGN.md section 4.4).
 *
 * Occurrences: fills yesterday and today (downtime recovery) and the five preview days, never before a time's
 * activation cutoff; reuses an existing row in the same item/date/time slot; re-resolves future pending
 * occurrences in the current zone (and an elapsed one only when it is `zone_displaced` and moves back into the future);
 * never deletes elapsed or answered rows and never rewrites answered ones.
 *
 * Reminder plans (Room side; obsolete alarms are recorded as pending platform cancellations and the reminders
 * package arms and cancels the Android work after commit):
 * while the item has a schedule and dose reminders on, every future pending occurrence without a plan that never had
 * a recorded response gets a SCHEDULED/PENDING plan due at its scheduled instant (revision 1); an undone dose gets
 * no new reminder (DESIGN.md section 6). A re-resolved occurrence moves its pending
 * SCHEDULED plan and advances the revision, or expires it (PROCESSED) when the new time has already passed; a
 * PROCESSED or CANCELLED plan of a never-answered displaced dose that returns to the future is planned again while
 * reminders are active (step 8 zone change rules).
 * Without a schedule or with reminders off, every PENDING plan (scheduled and snoozed) is CANCELLED with an
 * advanced revision.
 *
 * Callers run on app launch/resume ([reconcileAll]) and inside each schedule save ([reconcileInTransaction]).
 */
class ScheduleReconciler(
    private val database: DoselyDatabase,
    private val timeProvider: TimeProvider,
) {
    private val itemDao = database.itemDao()
    private val doseDao = database.doseDao()
    private val cancellations = PlatformCancellations(database)

    /** Reconciles every item in one transaction with one captured time and zone. */
    suspend fun reconcileAll(): ReconcileResult = database.withTransaction {
        val now = timeProvider.now()
        val zone = timeProvider.zone()
        doseDao.getItemIds().fold(ReconcileResult(nextHorizonRefresh = DosePlanner.nextHorizonRefresh(now, zone))) { acc, id ->
            acc + reconcileInTransaction(id, now, zone)
        }
    }

    /** Reconciles one item in its own transaction. */
    suspend fun reconcileItem(itemId: Long): ReconcileResult = database.withTransaction {
        val now = timeProvider.now()
        val zone = timeProvider.zone()
        reconcileInTransaction(itemId, now, zone).copy(nextHorizonRefresh = DosePlanner.nextHorizonRefresh(now, zone))
    }

    /** Must run inside a Room transaction; [now] and [zone] are the caller's captured values. */
    internal suspend fun reconcileInTransaction(itemId: Long, now: Instant, zone: ZoneId): ReconcileResult {
        val item = itemDao.getItem(itemId) ?: return ReconcileResult()
        val times = itemDao.getDailyTimes(itemId)
        val nowMs = now.toEpochMilli()

        // 1. Zone change (DESIGN.md section 4.4): Pending occurrences are re-resolved by DosePlanner.reResolve and its
        //    `zone_displaced` rule. Runs on every pass, so a zone change without a date change is handled too.
        //    - A dose whose time has not passed follows the new zone. If the new time has already passed, the dose is
        //      marked zone_displaced = 1 in this transaction and its pending SCHEDULED plan expires (PROCESSED, no
        //      notification, never delivered late); otherwise the plan moves with an advanced revision.
        //    - A dose whose time has passed keeps its instant unless it is displaced and the new zone puts its time
        //      in the future again: it returns there with zone_displaced = 0. Its reminder is planned again only while
        //      it is still eligible (Pending, never answered, schedule with reminders on): its PROCESSED or CANCELLED
        //      row is reused with an advanced revision and a dose without a row gets one in step 3. An answered dose
        //      is never planned again, so a plan cancelled by Taken or Skip stays cancelled after Undo (DESIGN.md
        //      section 6).
        //    - A SNOOZED plan keeps its absolute instant.
        //    Other past PENDING plans are left to the 60-minute grace period of the reminder reconciliation pass
        //    (ReminderCoordinator, DESIGN.md section 8).
        val remindersActive = item.remindersEnabled && times.isNotEmpty()
        var reResolved = 0
        var expired = 0
        var replanned = 0
        val slots = HashMap<Pair<String, Int>, DoseEntity>()
        for (dose in doseDao.getDoses(itemId)) {
            var current = dose
            // An orphan (the dose of a removed time, also when the last time was removed) stays where it is, displaced
            // or not: it keeps its stored instant and flag and is not re-resolved, so a zone change neither moves it
            // nor returns it to the future, and it gets no plan and no alarm (DESIGN.md section 4.4, orphan rule). A
            // Pending orphan that was never displaced arises from Taken -> time removed -> Undo. It is re-resolved
            // again once a re-added time re-links it (step 2).
            if (dose.status == DoseStatus.PENDING && !dose.isOrphan()) {
                val resolution = DosePlanner.reResolve(
                    LocalDate.parse(dose.originalDate), dose.minuteOfDay, dose.scheduledAt, dose.zoneDisplaced, now, zone,
                )
                if (resolution != null) {
                    val movedMs = resolution.scheduledAt.toEpochMilli()
                    val inFuture = movedMs > nowMs
                    val returned = dose.zoneDisplaced && !resolution.zoneDisplaced && inFuture
                    doseDao.updateZoneResolution(dose.id, movedMs, resolution.zoneDisplaced)
                    val plan = doseDao.getReminder(dose.id)
                    if (plan != null && plan.kind == ReminderKind.SCHEDULED && plan.state == ReminderState.PENDING) {
                        // The armed alarm of the old revision becomes obsolete (DESIGN.md section 4.2).
                        cancellations.alarm(dose.id, plan.planRevision)
                        if (inFuture) {
                            doseDao.rescheduleReminder(dose.id, movedMs)
                        } else {
                            doseDao.expireScheduledReminder(dose.id, movedMs)
                            expired++
                        }
                    } else if (returned && plan != null && plan.state != ReminderState.PENDING &&
                        remindersActive && dose.neverAnswered() && !dose.isOrphan()
                    ) {
                        // (A displaced orphan never gets here: it is not re-resolved at all.)
                        // Same dose_reminders row, SCHEDULED/PENDING with an advanced revision: callbacks and
                        // notification actions of the earlier plan are stale. The new notification uses the dose's
                        // notification identity, so it replaces an earlier one that is still shown. A never-answered
                        // dose's CANCELLED plan was cancelled only because reminders were off or the schedule was
                        // removed, so it is planned again like a PROCESSED one (DESIGN.md sections 4.4 and 6); a plan
                        // cancelled by Taken or Skip belongs to an answered dose and stays cancelled after Undo.
                        doseDao.rescheduleReminder(dose.id, movedMs)
                        replanned++
                    }
                    current = dose.copy(scheduledAt = movedMs, zoneDisplaced = resolution.zoneDisplaced)
                    reResolved++
                }
            }
            slots[current.originalDate to current.minuteOfDay] = current
        }

        // 2. Missing occurrences for yesterday, today and the horizon, respecting each activation cutoff.
        var inserted = 0
        var relinked = 0
        val rules = times.map { DailyTimeRule(it.id, it.minuteOfDay, it.activeFrom) }
        for (planned in DosePlanner.plan(rules, now, zone)) {
            val key = planned.originalDate.toString() to planned.minuteOfDay
            val existing = slots[key]
            if (existing == null) {
                val dose = DoseEntity(
                    itemId = itemId,
                    dailyDoseTimeId = planned.dailyTimeId,
                    originalDate = key.first,
                    minuteOfDay = planned.minuteOfDay,
                    scheduledAt = planned.scheduledAt.toEpochMilli(),
                )
                slots[key] = dose.copy(id = doseDao.insertDose(dose))
                inserted++
            } else if (existing.dailyDoseTimeId != planned.dailyTimeId) {
                // Reuse the occurrence already in this slot (e.g. an answered dose of a time that was re-added).
                doseDao.relinkDose(existing.id, planned.dailyTimeId)
                var linked = existing.copy(dailyDoseTimeId = planned.dailyTimeId)
                relinked++
                // Once re-linked, the dose is an ordinary dose of a kept time (DESIGN.md section 4.4): apply the
                // normal rules right here, whichever path re-links it (a save with a re-added time, reminders turned
                // on in the same save, a pass at launch). A displaced Pending dose is re-resolved now: it returns to
                // its future time with zone_displaced = 0 when the zone puts it there. Then an existing PROCESSED or
                // CANCELLED plan of a never-answered future Pending dose is reused with an advanced revision; a
                // missing row is created by step 3; an answered dose keeps its cancelled plan (Undo precedence).
                if (existing.isOrphan() && existing.status == DoseStatus.PENDING) {
                    val resolution = DosePlanner.reResolve(
                        LocalDate.parse(existing.originalDate), existing.minuteOfDay, existing.scheduledAt,
                        existing.zoneDisplaced, now, zone,
                    )
                    if (resolution != null) {
                        val movedMs = resolution.scheduledAt.toEpochMilli()
                        doseDao.updateZoneResolution(existing.id, movedMs, resolution.zoneDisplaced)
                        linked = linked.copy(scheduledAt = movedMs, zoneDisplaced = resolution.zoneDisplaced)
                        reResolved++
                    }
                }
                slots[key] = linked
                if (remindersActive && existing.isOrphan() && linked.neverAnswered() && linked.status == DoseStatus.PENDING &&
                    linked.scheduledAt > nowMs
                ) {
                    val plan = doseDao.getReminder(linked.id)
                    if (plan != null && plan.state != ReminderState.PENDING) {
                        doseDao.rescheduleReminder(linked.id, linked.scheduledAt)
                        replanned++
                    }
                }
            }
        }

        // 3. Persisted reminder plans.
        var created = 0
        var cancelled = 0
        if (remindersActive) {
            val planned = doseDao.getReminders(itemId).mapTo(HashSet()) { it.doseId }
            for (dose in slots.values) {
                if (dose.neverAnswered() && !dose.isOrphan() && dose.status == DoseStatus.PENDING &&
                    dose.scheduledAt > nowMs && dose.id !in planned
                ) {
                    doseDao.insertReminder(
                        DoseReminderEntity(
                            doseId = dose.id,
                            kind = ReminderKind.SCHEDULED,
                            dueAt = dose.scheduledAt,
                            planRevision = 1,
                            state = ReminderState.PENDING,
                        ),
                    )
                    created++
                }
            }
        } else {
            cancellations.pendingAlarmsOfItem(itemId)
            cancelled = doseDao.cancelPendingReminders(itemId)
        }
        return ReconcileResult(
            insertedDoses = inserted,
            relinkedDoses = relinked,
            reResolvedDoses = reResolved,
            createdPlans = created,
            cancelledPlans = cancelled,
            expiredPlans = expired,
            replannedPlans = replanned,
        )
    }

    /**
     * Schedule edit, removal side: deletes the future pending occurrences of [removedMinutes] (their plans cascade)
     * after recording their Android alarms and notifications as pending platform cancellations. Elapsed and answered
     * occurrences stay. Must run inside the save transaction after the elapsed occurrences of the old schedule were
     * reconciled.
     */
    internal suspend fun removeFutureOccurrences(itemId: Long, removedMinutes: Collection<Int>, now: Instant): Int {
        if (removedMinutes.isEmpty()) return 0
        val minutes = removedMinutes.toList()
        val nowMs = now.toEpochMilli()
        // Record the Android alarm and notification of each dose before the delete cascades its plan (section 4.2).
        for (doseId in doseDao.getFuturePendingIds(itemId, minutes, nowMs)) {
            cancellations.forDosePlan(doseId, includeNotification = true)
        }
        return doseDao.deleteFuturePending(itemId, minutes, nowMs)
    }

    /**
     * Dose reminders became effective again (turned on, or a schedule added to an item with the toggle on):
     * re-arms the cancelled plans of future pending occurrences that never had a recorded response, as SCHEDULED
     * plans with an advanced revision. A PROCESSED plan is re-armed too when its dose has since moved to a new
     * future time (a displaced dose that returned while reminders were off, DESIGN.md section 4.4); a plan processed
     * at the dose's current time is left alone, so a delivered reminder is not repeated. A plan cancelled by Taken or
     * Skip stays cancelled after Undo ("Undo takes precedence over re-enabling reminders", DESIGN.md section 6).
     * Occurrences without a plan get one from the following reconciliation, under the same never-answered rule.
     */
    internal suspend fun rearmFuturePlans(itemId: Long, now: Instant): Int {
        val nowMs = now.toEpochMilli()
        val plans = doseDao.getReminders(itemId).associateBy { it.doseId }
        var rearmed = 0
        for (dose in doseDao.getDoses(itemId)) {
            val plan = plans[dose.id] ?: continue
            val inactive = plan.state == ReminderState.CANCELLED ||
                (plan.state == ReminderState.PROCESSED && plan.dueAt != dose.scheduledAt)
            if (dose.neverAnswered() && !dose.isOrphan() && dose.status == DoseStatus.PENDING &&
                dose.scheduledAt > nowMs && inactive
            ) {
                doseDao.rescheduleReminder(dose.id, dose.scheduledAt)
                rearmed++
            }
        }
        return rearmed
    }
}

/**
 * True when the dose never had a recorded response. Every response and every Undo advances `response_revision`, and
 * Undo clears the other response metadata, so a revision above zero is the lasting mark of a past response.
 */
internal fun DoseEntity.neverAnswered(): Boolean = responseRevision == 0L

/**
 * True when the dose's schedule time was removed: `daily_dose_time_id` is NULL (ON DELETE SET NULL, DESIGN.md section
 * 4.2) because the only way to lose the link is deleting the time row. Re-adding the minute later creates a new time
 * row and relinks only occurrences of the planning window that still fit its activation cutoff.
 */
internal fun DoseEntity.isOrphan(): Boolean = dailyDoseTimeId == null
