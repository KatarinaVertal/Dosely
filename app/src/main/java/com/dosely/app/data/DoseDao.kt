package com.dosely.app.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query

/** Occurrence and reminder-plan access for schedule reconciliation (DESIGN.md section 4.4). */
@Dao
interface DoseDao {

    @Query("SELECT id FROM items")
    suspend fun getItemIds(): List<Long>

    @Query("SELECT * FROM doses WHERE item_id = :itemId ORDER BY original_date, minute_of_day")
    suspend fun getDoses(itemId: Long): List<DoseEntity>

    @Query("SELECT * FROM doses WHERE id = :id")
    suspend fun getDose(id: Long): DoseEntity?

    @Insert
    suspend fun insertDose(dose: DoseEntity): Long

    @Query("UPDATE doses SET daily_dose_time_id = :dailyTimeId WHERE id = :doseId")
    suspend fun relinkDose(doseId: Long, dailyTimeId: Long)

    @Query("UPDATE doses SET scheduled_at = :scheduledAt WHERE id = :doseId")
    suspend fun updateScheduledAt(doseId: Long, scheduledAt: Long)

    /**
     * Removes the item's future pending occurrences of the given wall-clock times. Elapsed (scheduled_at <= now)
     * and answered occurrences stay. Their reminder plans cascade with them.
     */
    @Query(
        "DELETE FROM doses WHERE item_id = :itemId AND status = 'PENDING' AND scheduled_at > :now " +
            "AND minute_of_day IN (:minutes)",
    )
    suspend fun deleteFuturePending(itemId: Long, minutes: List<Int>, now: Long): Int

    @Query("SELECT * FROM dose_reminders WHERE dose_id = :doseId")
    suspend fun getReminder(doseId: Long): DoseReminderEntity?

    @Query("SELECT r.* FROM dose_reminders r JOIN doses d ON d.id = r.dose_id WHERE d.item_id = :itemId")
    suspend fun getReminders(itemId: Long): List<DoseReminderEntity>

    @Insert
    suspend fun insertReminder(reminder: DoseReminderEntity)

    /** Re-arms a plan as a SCHEDULED plan due at [dueAt], advancing its revision. */
    @Query(
        "UPDATE dose_reminders SET kind = 'SCHEDULED', state = 'PENDING', due_at = :dueAt, " +
            "plan_revision = plan_revision + 1 WHERE dose_id = :doseId",
    )
    suspend fun rescheduleReminder(doseId: Long, dueAt: Long)

    /** Cancels every pending scheduled and snoozed plan of the item, advancing each revision. */
    @Query(
        "UPDATE dose_reminders SET state = 'CANCELLED', plan_revision = plan_revision + 1 " +
            "WHERE state = 'PENDING' AND dose_id IN (SELECT id FROM doses WHERE item_id = :itemId)",
    )
    suspend fun cancelPendingReminders(itemId: Long): Int
}
