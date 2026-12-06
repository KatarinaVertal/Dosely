package com.dosely.app.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

/**
 * Room side of the Android reminder and notification work (DESIGN.md sections 4.2, 7 and 8): pending platform
 * cancellations, armable reminder plans, once-only plan processing, closing plans past their grace period and the
 * completion of Low stock alert events.
 */
@Dao
interface PlatformDao {

    /** Records one Android alarm or notification to cancel after commit. A key already recorded is kept once. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertCancellation(cancellation: PendingPlatformCancellationEntity): Long

    @Query("SELECT * FROM pending_platform_cancellations ORDER BY id")
    suspend fun getCancellations(): List<PendingPlatformCancellationEntity>

    @Query("SELECT * FROM pending_platform_cancellations WHERE id = :id")
    suspend fun getCancellation(id: Long): PendingPlatformCancellationEntity?

    @Query("DELETE FROM pending_platform_cancellations WHERE id = :id")
    suspend fun deleteCancellation(id: Long)

    /**
     * Drops a pending cancellation of the dose notification [key] because a newer notification for the same dose is
     * being posted in the same transaction; a late retry must not remove that newer notification.
     */
    @Query("DELETE FROM pending_platform_cancellations WHERE kind = 'NOTIFICATION' AND platform_key = :key")
    suspend fun deleteNotificationCancellation(key: String)

    /** Clears cancellation records once their Android operation succeeded. */
    @Query("DELETE FROM pending_platform_cancellations WHERE id IN (:ids)")
    suspend fun deleteCancellations(ids: List<Long>)

    /** Pending plans due after [from] and at or before [until], soonest first. */
    @Query("SELECT * FROM dose_reminders WHERE state = 'PENDING' AND due_at > :from AND due_at <= :until ORDER BY due_at")
    suspend fun getArmablePlans(from: Long, until: Long): List<DoseReminderEntity>

    /**
     * PENDING plans (scheduled or snoozed) due strictly before [before]. With `before = now - grace` these are the plans
     * whose 60-minute grace period has ended (DESIGN.md section 8).
     */
    @Query("SELECT * FROM dose_reminders WHERE state = 'PENDING' AND due_at < :before ORDER BY due_at")
    suspend fun getPendingPlansDueBefore(before: Long): List<DoseReminderEntity>

    /** Marks the plan with exactly this revision processed; 0 when it is no longer the current pending plan. */
    @Query(
        "UPDATE dose_reminders SET state = 'PROCESSED' " +
            "WHERE dose_id = :doseId AND plan_revision = :planRevision AND state = 'PENDING'",
    )
    suspend fun markPlanProcessed(doseId: Long, planRevision: Long): Int

    @Query("SELECT * FROM stock_alert_events WHERE id = :id")
    suspend fun getAlertEvent(id: Long): StockAlertEventEntity?

    @Query("SELECT * FROM stock_alert_events WHERE item_id = :itemId AND state = 'POSTED'")
    suspend fun getPostedAlertEvents(itemId: Long): List<StockAlertEventEntity>

    /** True once the item recorded a later transition, which means the interval of event [id] has ended. */
    @Query("SELECT EXISTS (SELECT 1 FROM stock_alert_events WHERE item_id = :itemId AND id > :id)")
    suspend fun hasNewerAlertEvent(itemId: Long, id: Long): Boolean

    @Query("UPDATE stock_alert_events SET state = 'POSTED' WHERE id = :id AND state = 'PENDING'")
    suspend fun markAlertPosted(id: Long): Int

    @Query("UPDATE stock_alert_events SET state = 'BLOCKED' WHERE id = :id AND state = 'PENDING'")
    suspend fun markAlertBlocked(id: Long): Int

    /** Discards a pending event that no longer applies (DESIGN.md section 7); it is never posted. */
    @Query("DELETE FROM stock_alert_events WHERE id = :id AND state = 'PENDING'")
    suspend fun discardAlertEvent(id: Long): Int
}
