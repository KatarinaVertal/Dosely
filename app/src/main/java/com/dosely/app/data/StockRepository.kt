package com.dosely.app.data

import androidx.room.withTransaction
import com.dosely.app.domain.StockRules
import com.dosely.app.domain.TimeProvider
import java.time.Instant

/** Outcome of the manual count command. Anything but [SAVED] writes nothing. */
enum class StockUpdateResult {
    SAVED,

    /** The item no longer exists (for example, it was deleted from another screen). */
    NOT_FOUND,

    /** Supply tracking is off for the item, so there is no editable count here (AC 4.1.2). */
    NOT_TRACKED,

    /** The count is not a nonnegative whole number. */
    INVALID,
}

/**
 * Supply tracking commands (DESIGN.md section 7).
 *
 * [updateRemainingCount] is the single stock update command shared by Item Details and Refills. The Add / Edit form
 * routes a count the user edited through the same [applyManualCount] step inside its own transaction, so every
 * committed manual count update advances `manual_count_revision`, also when the saved count equals the old one.
 *
 * Low stock (`trackingEnabled && hasSchedule && remainingCount <= lowStockThreshold`) is evaluated before and after
 * each whole write transaction by the item, schedule, count, tracking and dose commands. A false-to-true transition
 * persists one durable PENDING row in `stock_alert_events` inside that same transaction, so the notification intent
 * commits together with the change. After commit [platformSync] re-checks and posts it (or marks it BLOCKED).
 */
class StockRepository(
    private val database: DoselyDatabase,
    private val timeProvider: TimeProvider,
    private val platformSync: PlatformSyncHook? = null,
) {
    private val itemDao = database.itemDao()
    private val stockDao = database.stockDao()
    private val platformDao = database.platformDao()
    private val cancellations by lazy { PlatformCancellations(database) }

    /**
     * Saves a manually entered remaining count for a tracked item in one transaction: stores [count], advances the
     * manual count revision and records a Low stock event for a new qualification. The clock is read at execution.
     */
    suspend fun updateRemainingCount(itemId: Long, count: Int): StockUpdateResult {
        val result = updateInTransaction(itemId, count)
        platformSync?.afterCommit()
        return result
    }

    private suspend fun updateInTransaction(itemId: Long, count: Int): StockUpdateResult = database.withTransaction {
        if (count < 0) return@withTransaction StockUpdateResult.INVALID
        val item = itemDao.getItem(itemId) ?: return@withTransaction StockUpdateResult.NOT_FOUND
        if (!item.supplyTrackingEnabled) return@withTransaction StockUpdateResult.NOT_TRACKED
        val before = qualifiesAsLowStock(itemId)
        applyManualCount(itemId, count)
        recordLowStockTransition(itemId, before, timeProvider.now())
        StockUpdateResult.SAVED
    }

    /**
     * The manual count write itself. Callers must already be inside a Room transaction and evaluate Low stock around
     * their whole transaction.
     */
    internal suspend fun applyManualCount(itemId: Long, count: Int) {
        require(count >= 0) { "A remaining count cannot be negative" }
        stockDao.writeManualCount(itemId, count)
    }

    /** Whether the stored item qualifies as Low stock right now. A missing item does not. */
    internal suspend fun qualifiesAsLowStock(itemId: Long): Boolean {
        val item = itemDao.getItem(itemId) ?: return false
        return StockRules.isLowStock(
            trackingEnabled = item.supplyTrackingEnabled,
            hasSchedule = stockDao.hasSchedule(itemId),
            remainingCount = item.remainingCount,
            lowStockThreshold = item.lowStockThreshold,
        )
    }

    /**
     * Re-evaluates Low stock at the end of a transaction. A false-to-true change from [before] persists one PENDING
     * alert event; returns true when an event was recorded. A true-to-false change (Undo or any later change takes the
     * item out of Low stock) withdraws the alert in the same transaction (DESIGN.md section 7): the item's posted Low
     * stock notification is recorded as a pending platform cancellation, removed after commit, and a still pending
     * event is discarded so it is never posted. A new event is registered with [permissionWait] when the save is
     * followed by Dosely's own permission request, so only that event waits for the answer.
     */
    internal suspend fun recordLowStockTransition(
        itemId: Long,
        before: Boolean,
        now: Instant,
        permissionWait: LowStockPermissionWait? = null,
    ): Boolean {
        val after = qualifiesAsLowStock(itemId)
        if (before && !after) {
            withdrawLowStockAlert(itemId)
            return false
        }
        if (!StockRules.isNewLowStockTransition(before, after)) return false
        val eventId = stockDao.insertAlertEvent(
            StockAlertEventEntity(itemId = itemId, createdAt = now.toEpochMilli(), state = StockAlertState.PENDING),
        )
        permissionWait?.hold(eventId)
        return true
    }

    private suspend fun withdrawLowStockAlert(itemId: Long) {
        stockDao.getAlertEvents(itemId).filter { it.state == StockAlertState.PENDING }.forEach { platformDao.discardAlertEvent(it.id) }
        // Only the latest posted event can still be shown; older ones were withdrawn when their interval ended.
        platformDao.getPostedAlertEvents(itemId).maxByOrNull { it.id }?.let { cancellations.stockNotification(it.id) }
    }
}
