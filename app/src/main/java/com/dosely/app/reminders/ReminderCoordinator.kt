package com.dosely.app.reminders

import android.util.Log
import androidx.room.withTransaction
import com.dosely.app.data.DoseEntity
import com.dosely.app.data.DoseReminderEntity
import com.dosely.app.data.DoselyDatabase
import com.dosely.app.data.ItemEntity
import com.dosely.app.data.LowStockPermissionWait
import com.dosely.app.data.PlatformCancellationKind
import com.dosely.app.data.PlatformCancellations
import com.dosely.app.data.PlatformKeys
import com.dosely.app.data.PlatformSyncHook
import com.dosely.app.data.ReminderState
import com.dosely.app.data.StockAlertState
import com.dosely.app.data.StockRepository
import com.dosely.app.data.toDomain
import com.dosely.app.domain.DoseAction
import com.dosely.app.domain.DosePlanner
import com.dosely.app.domain.DoseRules
import com.dosely.app.domain.TimeProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.util.concurrent.ConcurrentHashMap

/** Outcome of one reminder alarm callback. */
enum class ReminderDelivery {
    /** The notification was posted and the plan marked processed. */
    POSTED,

    /** Notifications are blocked: the plan was processed without posting and is not replayed. */
    BLOCKED,

    /** The plan was current but its dose is no longer eligible for a reminder; processed without posting. */
    SKIPPED,

    /** The callback arrived well before the plan's due time (the clock moved back); the alarm is armed again. */
    NOT_DUE,

    /**
     * The callback arrived more than [ReminderCoordinator.GRACE_PERIOD_MS] after the plan's due time (for example right
     * after the device time was moved forward): the plan was processed without posting (DESIGN.md section 8).
     */
    EXPIRED,

    /** The plan was replaced, cancelled, already processed or deleted: exit without a write. */
    STALE,
}

/** Outcome of re-checking one pending Low stock event (DESIGN.md section 7). */
enum class StockAlertOutcome {
    POSTED,
    BLOCKED,
    DISCARDED,

    /** Held by an open wait of Dosely's own notification permission request (section 7 exception). */
    WAITING,
}

/**
 * Reminder reconciliation (DESIGN.md sections 5, 7 and 8): compares the persisted plans, pending platform
 * cancellations and pending Low stock events with Android, and delivers reminder alarms.
 *
 * [sync] runs after every committed command and on each launch / resume / maintenance / time or zone change pass. It
 * 0. closes every PENDING plan (scheduled or snoozed) more than [GRACE_PERIOD_MS] past its due time as PROCESSED,
 *    without a notification, and records the cancellation of its alarm (DESIGN.md section 8, step 9). A plan within
 *    the grace period stays PENDING and its armed alarm is left alone, so a delayed Android callback still posts;
 * 1. performs every recorded cancellation (obsolete alarm revisions, dismissed dose notifications, a deleted item's
 *    notifications) and clears each record once its Android operation succeeded, so interrupted work is retried;
 * 2. arms the one-shot alarm of every PENDING plan due within [ARM_WINDOW_MS]. Re-arming the same dose and revision
 *    replaces the alarm, so an already armed current alarm stays valid; plans whose time has passed are never armed
 *    again, so nothing is delivered late by a reconciliation pass. Cancelled plans are never armed, so a reminder
 *    cancelled by Taken or Skip stays off after Undo and after reminders are turned off and on (section 6);
 * 3. re-checks and posts pending Low stock events (or marks them BLOCKED, or discards them);
 * 4. arms the maintenance alarm for the next horizon refresh, so the rolling horizon is extended without activity.
 *
 * Every step is guarded: a platform or Room failure is logged and retried by the next pass, never thrown.
 */
class ReminderCoordinator(
    private val database: DoselyDatabase,
    private val timeProvider: TimeProvider,
    private val platform: ReminderPlatform,
    /** Runs the pass that blocks the events of an abandoned permission wait; without it the next pass does. */
    private val scope: CoroutineScope? = null,
) : PlatformSyncHook, NotificationPermissionGate {

    private val mutex = Mutex()

    /** Waits of saves whose permission request has not been launched yet (DESIGN.md section 7 exception). */
    private val openWaits: MutableSet<LowStockPermissionWait> = ConcurrentHashMap.newKeySet()

    /** Waits whose request was launched and is not answered yet. */
    private val launchedWaits: MutableSet<LowStockPermissionWait> = ConcurrentHashMap.newKeySet()

    /**
     * Events of waits that ended by denial or interruption. The next pass marks them BLOCKED whatever the permission
     * is by then, so a later grant in Settings never posts them.
     */
    private val endedWithoutGrant: MutableSet<Long> = ConcurrentHashMap.newKeySet()
    private val platformDao = database.platformDao()
    private val doseDao = database.doseDao()
    private val itemDao = database.itemDao()
    private val stockDao = database.stockDao()
    private val stock = StockRepository(database, timeProvider)
    private val cancellations = PlatformCancellations(database)

    override suspend fun afterCommit() = sync()

    suspend fun sync() {
        try {
            mutex.withLock {
                withContext(Dispatchers.IO) {
                    guarded("group summaries") { platform.removeEmptyGroupSummaries() }
                    guarded("grace period") { closePlansPastGracePeriod() }
                    guarded("cancellations") { performCancellations() }
                    guarded("alarms") { armCurrentPlans() }
                    guarded("low stock") { postPendingStockAlerts() }
                    guarded("maintenance") {
                        platform.armMaintenance(DosePlanner.nextHorizonRefresh(timeProvider.now(), timeProvider.zone()))
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Reminder sync failed", e)
        }
    }

    private suspend fun guarded(step: String, block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Reminder sync step '$step' failed; the next pass retries it", e)
        }
    }

    /**
     * The 60-minute grace period for past PENDING plans (DESIGN.md section 8): in one Room transaction, every PENDING
     * plan, scheduled or snoozed, due more than [GRACE_PERIOD_MS] before now is marked PROCESSED with its current
     * revision and the cancellation of its alarm is recorded; [performCancellations] then removes the alarm. Nothing
     * is posted and the dose stays Pending (Overdue in Today). A plan exactly [GRACE_PERIOD_MS] past its due time is
     * still within the period. Returns the number of plans closed.
     */
    internal suspend fun closePlansPastGracePeriod(): Int =
        closePendingPlansDueBefore(timeProvider.now().toEpochMilli() - GRACE_PERIOD_MS)

    /**
     * Restart after downtime (DESIGN.md sections 4.4 and 8, AC 2.3.7): every Android alarm is gone after a restart, so a
     * PENDING plan, scheduled or snoozed, due at or before now was never delivered. It expires at once, without the
     * 60-minute grace period: in one Room transaction it is marked PROCESSED with its current revision and the
     * cancellation of its alarm is recorded (harmless when no alarm exists; [sync] performs it). Nothing is posted and
     * the dose stays Pending, shown as Overdue under the Today rules. Plans due later stay PENDING and [sync] arms them.
     * Running it again finds nothing to close. Returns the number of plans closed.
     */
    internal suspend fun expirePlansDueDuringDowntime(): Int = withContext(Dispatchers.IO) {
        closePendingPlansDueBefore(timeProvider.now().toEpochMilli() + 1)
    }

    /** Closes every PENDING plan due strictly before [before] as PROCESSED and records its alarm cancellation. */
    private suspend fun closePendingPlansDueBefore(before: Long): Int = database.withTransaction {
        var closed = 0
        for (plan in platformDao.getPendingPlansDueBefore(before)) {
            cancellations.alarm(plan.doseId, plan.planRevision)
            closed += platformDao.markPlanProcessed(plan.doseId, plan.planRevision)
        }
        closed
    }

    /**
     * Performs each recorded cancellation in its own Room transaction: re-read the record, call Android, delete the
     * record. Room serializes write transactions, so a command cannot record the same key between the Android call
     * and the delete (its record would otherwise be dropped as a duplicate and its cancellation lost), and a post that
     * consumed the record first (see [consumeStaleDoseCancellation]) is respected.
     */
    private suspend fun performCancellations() {
        for (record in platformDao.getCancellations()) {
            try {
                database.withTransaction {
                    val current = platformDao.getCancellation(record.id) ?: return@withTransaction
                    when (current.kind) {
                        PlatformCancellationKind.ALARM ->
                            PlatformKeys.parseAlarm(current.platformKey)?.let { (doseId, revision) -> platform.cancelReminder(doseId, revision) }
                        PlatformCancellationKind.NOTIFICATION -> platform.cancelNotification(current.platformKey)
                    }
                    platformDao.deleteCancellation(current.id)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Cancelling ${record.platformKey} failed; kept for retry", e)
            }
        }
    }

    /**
     * A new notification for the dose is posted in the current transaction and replaces whatever the dose showed, so a
     * pending cancellation recorded for the older notification is obsolete. Dropping it keeps a late retry from
     * removing the newer notification.
     */
    private suspend fun consumeStaleDoseCancellation(doseId: Long) {
        platformDao.deleteNotificationCancellation(PlatformKeys.doseNotification(doseId))
    }

    private suspend fun armCurrentPlans() {
        val now = timeProvider.now().toEpochMilli()
        for (plan in platformDao.getArmablePlans(now, now + ARM_WINDOW_MS)) {
            platform.armReminder(plan.doseId, plan.planRevision, Instant.ofEpochMilli(plan.dueAt))
        }
    }

    /**
     * Posts each pending Low stock event once (DESIGN.md section 7). In one transaction per event it re-checks that
     * the event is still pending, that no later transition of the same item superseded it (a later event means the
     * item left Low stock in between) and that the item still exists and qualifies as Low stock; otherwise the event
     * is discarded without posting. An event that cannot be shown because notifications are blocked is marked
     * BLOCKED and is never replayed, unless a wait of Dosely's own permission request holds it: then it stays pending
     * until that request is answered. An event whose wait ended by denial or interruption is blocked for good. The
     * notification ID is stable per event, so a retry after an interruption replaces rather than duplicates it.
     */
    internal suspend fun postPendingStockAlerts(): Map<Long, StockAlertOutcome> {
        val outcomes = LinkedHashMap<Long, StockAlertOutcome>()
        for (event in stockDao.getPendingAlertEvents()) {
            val outcome = database.withTransaction {
                val current = platformDao.getAlertEvent(event.id)
                if (current == null || current.state != StockAlertState.PENDING) return@withTransaction null
                if (current.id in endedWithoutGrant) {
                    platformDao.markAlertBlocked(current.id)
                    return@withTransaction StockAlertOutcome.BLOCKED
                }
                val item = itemDao.getItem(current.itemId)
                if (item == null || platformDao.hasNewerAlertEvent(current.itemId, current.id) ||
                    !stock.qualifiesAsLowStock(current.itemId)
                ) {
                    platformDao.discardAlertEvent(current.id)
                    return@withTransaction StockAlertOutcome.DISCARDED
                }
                if (!platform.canPostLowStock()) {
                    // Only an event created by the save whose permission request is still open waits (section 7 exception).
                    if (isHeld(current.id)) return@withTransaction StockAlertOutcome.WAITING
                    platformDao.markAlertBlocked(current.id)
                    return@withTransaction StockAlertOutcome.BLOCKED
                }
                platform.postLowStock(LowStockContent(current.id, item.id, item.name, item.remainingCount ?: 0))
                platformDao.markAlertPosted(current.id)
                StockAlertOutcome.POSTED
            }
            if (outcome != null) outcomes[event.id] = outcome
            if (outcome != StockAlertOutcome.WAITING) endedWithoutGrant.remove(event.id)
        }
        return outcomes
    }

    /**
     * Alarm callback for [doseId] / [planRevision] (DESIGN.md section 8). In one transaction: the persisted plan must
     * still be PENDING with this exact revision (otherwise the callback is stale and exits without a write); the plan
     * is then processed once. A callback more than [GRACE_PERIOD_MS] after the due time posts nothing
     * ([ReminderDelivery.EXPIRED]); exactly [GRACE_PERIOD_MS] late still posts. The notification is posted only while
     * the dose is still an eligible Pending dose of today or yesterday, the item still has a schedule with dose
     * reminders on, and Android permits posting.
     */
    suspend fun deliverReminder(doseId: Long, planRevision: Long): ReminderDelivery {
        val result = withContext(Dispatchers.IO) {
            database.withTransaction { deliverInTransaction(doseId, planRevision) }
        }
        if (result == ReminderDelivery.NOT_DUE) sync()
        return result
    }

    private suspend fun deliverInTransaction(doseId: Long, planRevision: Long): ReminderDelivery {
        val plan = doseDao.getReminder(doseId) ?: return ReminderDelivery.STALE
        if (plan.planRevision != planRevision || plan.state != ReminderState.PENDING) return ReminderDelivery.STALE
        val now = timeProvider.now()
        if (now.toEpochMilli() < plan.dueAt - EARLY_TOLERANCE_MS) return ReminderDelivery.NOT_DUE
        if (now.toEpochMilli() - plan.dueAt > GRACE_PERIOD_MS) {
            // Later than the grace period (also a callback Android fires at once after the time moved forward):
            // close the plan without posting (DESIGN.md section 8). The one-shot alarm has already fired.
            platformDao.markPlanProcessed(doseId, planRevision)
            return ReminderDelivery.EXPIRED
        }
        val dose = doseDao.getDose(doseId) ?: return ReminderDelivery.STALE
        val item = itemDao.getItem(dose.itemId) ?: return ReminderDelivery.STALE
        platformDao.markPlanProcessed(doseId, planRevision)
        val content = notificationContent(dose, item, plan, now, forNewReminder = true) ?: return ReminderDelivery.SKIPPED
        if (!platform.canPostDoseReminders()) return ReminderDelivery.BLOCKED
        consumeStaleDoseCancellation(doseId)
        platform.postDoseReminder(content)
        return ReminderDelivery.POSTED
    }

    /**
     * A notification action was rejected (stale, no longer eligible, or Remind later after the original date or after
     * reminders were turned off or the schedule removed). While the notification still belongs to the current
     * processed plan, re-post it with the actions that are valid now: Taken and Skip while the dose can still be
     * answered, plus Remind later only while snoozing is eligible. The notification is removed only when no action is
     * valid any more. A newer plan owns the notification otherwise, so nothing is changed. No alarm is armed here.
     */
    suspend fun refreshDoseNotification(doseId: Long, planRevision: Long) {
        try {
            withContext(Dispatchers.IO) {
                database.withTransaction {
                    val plan = doseDao.getReminder(doseId)
                    if (plan == null) {
                        platform.cancelNotification(PlatformKeys.doseNotification(doseId))
                        return@withTransaction
                    }
                    if (plan.planRevision != planRevision || plan.state != ReminderState.PROCESSED) return@withTransaction
                    val dose = doseDao.getDose(doseId)
                    val item = dose?.let { itemDao.getItem(it.itemId) }
                    val content = if (dose != null && item != null) {
                        notificationContent(dose, item, plan, timeProvider.now(), forNewReminder = false)
                    } else {
                        null
                    }
                    when {
                        content == null -> platform.cancelNotification(PlatformKeys.doseNotification(doseId))
                        platform.canPostDoseReminders() -> {
                            consumeStaleDoseCancellation(doseId)
                            platform.postDoseReminder(content)
                        }
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Refreshing the notification of dose $doseId failed", e)
        }
    }

    /**
     * The notification for a Pending dose with its currently valid actions, or null when no action is valid. A new
     * reminder ([forNewReminder]) also needs a schedule with dose reminders on; refreshing an already shown
     * notification keeps Taken and Skip for as long as the dose can still be answered.
     */
    private suspend fun notificationContent(
        dose: DoseEntity,
        item: ItemEntity,
        plan: DoseReminderEntity,
        now: Instant,
        forNewReminder: Boolean,
    ): DoseReminderContent? {
        val today = DosePlanner.today(now, timeProvider.zone())
        val originalDate = LocalDate.parse(dose.originalDate)
        val hasSchedule = itemDao.getDailyTimes(item.id).isNotEmpty()
        if (!DoseRules.canRespond(dose.status.toDomain(), originalDate, today)) return null
        if (forNewReminder && !(item.remindersEnabled && hasSchedule)) return null
        val canSnooze = DoseRules.canSnooze(
            dose.status.toDomain(), originalDate, Instant.ofEpochMilli(dose.scheduledAt), hasSchedule, item.remindersEnabled,
            now, today,
        )
        return DoseReminderContent(
            doseId = dose.id,
            itemName = item.name,
            originalDate = originalDate,
            minuteOfDay = dose.minuteOfDay,
            previousDay = originalDate.isBefore(today),
            // A snoozed reminder delivered after midnight offers only Taken and Skip (AC 3.2.3).
            actions = if (canSnooze) listOf(DoseAction.TAKEN, DoseAction.SKIP, DoseAction.REMIND_LATER) else listOf(DoseAction.TAKEN, DoseAction.SKIP),
            responseRevision = dose.responseRevision,
            planRevision = plan.planRevision,
        )
    }

    // ---- Dosely's own notification permission request (DESIGN.md section 7 exception) -------------------------

    override fun shouldRequestPermission(): Boolean = platform.shouldRequestNotificationPermission()

    override fun openWait(): LowStockPermissionWait = LowStockPermissionWait().also { openWaits += it }

    override fun handOff(wait: LowStockPermissionWait) {
        // Added before it is removed, so a concurrent pass always sees the wait as open.
        launchedWaits += wait
        openWaits -= wait
    }

    override fun abandonWait(wait: LowStockPermissionWait) {
        endWithoutGrant(wait)
        scope?.launch { sync() }
    }

    /**
     * The user answered the launched request(s). Granted: the held events are re-checked against the item's current
     * state and each posts at most once. Denied: they are marked BLOCKED and never posted.
     */
    override suspend fun requestAnswered(granted: Boolean) {
        val answered = launchedWaits.toList()
        if (granted) launchedWaits -= answered.toSet() else answered.forEach(::endWithoutGrant)
        sync()
    }

    /** Recorded before the wait is dropped, so a concurrent pass never treats a held event as unheld. */
    private fun endWithoutGrant(wait: LowStockPermissionWait) {
        endedWithoutGrant += wait.heldEventIds
        openWaits -= wait
        launchedWaits -= wait
    }

    private fun isHeld(eventId: Long): Boolean =
        openWaits.any { it.holds(eventId) } || launchedWaits.any { it.holds(eventId) }

    companion object {
        private const val TAG = "ReminderCoordinator"

        /**
         * Plans are armed this far ahead. The maintenance alarm runs every local midnight and arms the next ones, which
         * keeps the app well below Android's per-app alarm limit while the horizon covers five preview days.
         */
        const val ARM_WINDOW_MS = 48L * 60 * 60 * 1000

        /** A callback this much before the due time is treated as not yet due (the device clock moved back). */
        const val EARLY_TOLERANCE_MS = 60_000L

        /**
         * Grace period for past PENDING plans (DESIGN.md section 8): Android may deliver an armed alarm, especially an
         * inexact one, up to an hour late. Up to and including this long after its due time a plan stays PENDING and
         * a callback still posts; later, a reconciliation pass or a callback closes it as PROCESSED without posting.
         */
        const val GRACE_PERIOD_MS = 60L * 60 * 1000
    }
}
