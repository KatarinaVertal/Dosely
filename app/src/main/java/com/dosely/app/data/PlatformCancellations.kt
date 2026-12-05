package com.dosely.app.data

/**
 * Stable Android identities stored in `pending_platform_cancellations.platform_key` (DESIGN.md section 4.2). The
 * reminders adapter derives the matching PendingIntent and notification tag from the same keys, so a recorded
 * cancellation always targets the identity that was armed or posted.
 */
object PlatformKeys {
    private const val ALARM_PREFIX = "alarm:dose:"
    private const val DOSE_NOTIFICATION_PREFIX = "dose:"
    private const val STOCK_NOTIFICATION_PREFIX = "stock:"

    /** One-shot reminder alarm of one dose and plan revision. */
    fun alarm(doseId: Long, planRevision: Long): String = "$ALARM_PREFIX$doseId:rev:$planRevision"

    /** Dose reminder notification (one per dose); also its notification tag. */
    fun doseNotification(doseId: Long): String = "$DOSE_NOTIFICATION_PREFIX$doseId"

    /** Low stock notification of one alert event (a stable ID per transition); also its notification tag. */
    fun stockNotification(eventId: Long): String = "$STOCK_NOTIFICATION_PREFIX$eventId"

    /** Dose ID and plan revision of an [alarm] key, or null for any other text. */
    fun parseAlarm(key: String): Pair<Long, Long>? {
        if (!key.startsWith(ALARM_PREFIX)) return null
        val parts = key.removePrefix(ALARM_PREFIX).split(":rev:")
        if (parts.size != 2) return null
        val doseId = parts[0].toLongOrNull() ?: return null
        val revision = parts[1].toLongOrNull() ?: return null
        return doseId to revision
    }
}

/**
 * Records the Android work a Room change makes obsolete, inside the caller's write transaction and before the rows
 * that identify it are changed or deleted (DESIGN.md section 4.2). The reminders adapter performs the cancellations
 * after commit and clears the records once they succeeded, so an interrupted operation is retried from stored state.
 */
internal class PlatformCancellations(database: DoselyDatabase) {
    private val platformDao = database.platformDao()
    private val doseDao = database.doseDao()

    suspend fun alarm(doseId: Long, planRevision: Long) {
        platformDao.insertCancellation(
            PendingPlatformCancellationEntity(kind = PlatformCancellationKind.ALARM, platformKey = PlatformKeys.alarm(doseId, planRevision)),
        )
    }

    suspend fun doseNotification(doseId: Long) {
        platformDao.insertCancellation(
            PendingPlatformCancellationEntity(
                kind = PlatformCancellationKind.NOTIFICATION,
                platformKey = PlatformKeys.doseNotification(doseId),
            ),
        )
    }

    suspend fun stockNotification(eventId: Long) {
        platformDao.insertCancellation(
            PendingPlatformCancellationEntity(
                kind = PlatformCancellationKind.NOTIFICATION,
                platformKey = PlatformKeys.stockNotification(eventId),
            ),
        )
    }

    /**
     * The dose's current plan is about to be replaced, cancelled or deleted: records its armed alarm (a PENDING plan)
     * and, with [includeNotification], the dose's notification (any plan that was ever delivered or replaced).
     */
    suspend fun forDosePlan(doseId: Long, includeNotification: Boolean) {
        val plan = doseDao.getReminder(doseId) ?: return
        if (plan.state == ReminderState.PENDING) alarm(doseId, plan.planRevision)
        if (includeNotification) doseNotification(doseId)
    }

    /** Every pending alarm of the item's plans (reminders turned off or the last time removed). */
    suspend fun pendingAlarmsOfItem(itemId: Long) {
        doseDao.getReminders(itemId).filter { it.state == ReminderState.PENDING }.forEach { alarm(it.doseId, it.planRevision) }
    }

    /** Item deletion: every alarm and notification tied to the item, before the cascade removes the rows. */
    suspend fun everythingOfItem(itemId: Long) {
        for (plan in doseDao.getReminders(itemId)) {
            if (plan.state == ReminderState.PENDING) alarm(plan.doseId, plan.planRevision)
            doseNotification(plan.doseId)
        }
        platformDao.getPostedAlertEvents(itemId).forEach { stockNotification(it.id) }
    }
}

/**
 * Android work that must follow a committed Room change: perform recorded cancellations, arm current plans and post
 * pending Low stock events (DESIGN.md sections 7 and 8). Implemented by the reminders package. It must never throw,
 * so a platform failure cannot make a committed command look failed.
 */
fun interface PlatformSyncHook {
    suspend fun afterCommit()
}

/**
 * The Low stock events created by one item save that is followed by Dosely's own notification permission request
 * (DESIGN.md section 7 exception). The save registers each event it creates inside its transaction, so the event is
 * held before any after-commit pass can see it. Only these events wait for the answer; every other event follows the
 * normal rule.
 */
class LowStockPermissionWait {
    private val ids: MutableSet<Long> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    fun hold(eventId: Long) {
        ids += eventId
    }

    val heldEventIds: Set<Long> get() = ids.toSet()

    fun holds(eventId: Long): Boolean = eventId in ids
}
