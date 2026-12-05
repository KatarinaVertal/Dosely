package com.dosely.app.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query

/** Stock facts and durable Low stock alert events (DESIGN.md sections 4.2 and 7). */
@Dao
interface StockDao {

    /**
     * The single manual count write (DESIGN.md section 7): stores [count] and advances the manual count revision,
     * also when the count is unchanged. Only [StockRepository] calls it, always inside a transaction.
     */
    @Query(
        "UPDATE items SET remaining_count = :count, manual_count_revision = manual_count_revision + 1 WHERE id = :id",
    )
    suspend fun writeManualCount(id: Long, count: Int): Int

    @Query("SELECT EXISTS (SELECT 1 FROM daily_dose_times WHERE item_id = :itemId)")
    suspend fun hasSchedule(itemId: Long): Boolean

    @Insert
    suspend fun insertAlertEvent(event: StockAlertEventEntity): Long

    @Query("SELECT * FROM stock_alert_events WHERE item_id = :itemId ORDER BY id")
    suspend fun getAlertEvents(itemId: Long): List<StockAlertEventEntity>

    /** Events the reminders adapter still has to re-check and post, mark blocked or discard, oldest first. */
    @Query("SELECT * FROM stock_alert_events WHERE state = 'PENDING' ORDER BY id")
    suspend fun getPendingAlertEvents(): List<StockAlertEventEntity>
}
