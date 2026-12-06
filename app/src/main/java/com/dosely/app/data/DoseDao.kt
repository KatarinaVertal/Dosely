package com.dosely.app.data

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

/** One dose joined with the item facts the Today projection needs. */
data class TodayOccurrenceRow(
    @ColumnInfo(name = "dose_id") val doseId: Long,
    @ColumnInfo(name = "item_id") val itemId: Long,
    @ColumnInfo(name = "item_name") val itemName: String,
    @ColumnInfo(name = "original_date") val originalDate: String,
    @ColumnInfo(name = "minute_of_day") val minuteOfDay: Int,
    @ColumnInfo(name = "scheduled_at") val scheduledAt: Long,
    @ColumnInfo(name = "status") val status: DoseStatus,
    @ColumnInfo(name = "responded_at") val respondedAt: Long?,
    @ColumnInfo(name = "response_local_date") val responseLocalDate: String?,
    @ColumnInfo(name = "response_revision") val responseRevision: Long,
    @ColumnInfo(name = "reminders_enabled") val remindersEnabled: Boolean,
    @ColumnInfo(name = "supply_tracking_enabled") val supplyTrackingEnabled: Boolean,
    @ColumnInfo(name = "remaining_count") val remainingCount: Int?,
    @ColumnInfo(name = "has_schedule") val hasSchedule: Boolean,
)

/** Occurrence and reminder-plan access for schedule reconciliation (DESIGN.md section 4.4) and the Today stream. */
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

    /** Zone change re-resolution: the new instant and `zone_displaced` flag, written together (DESIGN.md 4.4). */
    @Query("UPDATE doses SET scheduled_at = :scheduledAt, zone_displaced = :zoneDisplaced WHERE id = :doseId")
    suspend fun updateZoneResolution(doseId: Long, scheduledAt: Long, zoneDisplaced: Boolean)

    /**
     * Removes the item's future pending occurrences of the given wall-clock times. Elapsed (scheduled_at <= now)
     * and answered occurrences stay. Their reminder plans cascade with them.
     */
    @Query(
        "DELETE FROM doses WHERE item_id = :itemId AND status = 'PENDING' AND scheduled_at > :now " +
            "AND minute_of_day IN (:minutes)",
    )
    suspend fun deleteFuturePending(itemId: Long, minutes: List<Int>, now: Long): Int

    /** The doses [deleteFuturePending] would delete, so their Android work can be recorded first. */
    @Query(
        "SELECT id FROM doses WHERE item_id = :itemId AND status = 'PENDING' AND scheduled_at > :now " +
            "AND minute_of_day IN (:minutes)",
    )
    suspend fun getFuturePendingIds(itemId: Long, minutes: List<Int>, now: Long): List<Long>

    /**
     * Streams the occurrences Today can show (DESIGN.md section 4.4): every dose from [fromDate] on, plus every
     * answered dose recorded since [respondedSince], each with its item's name, reminder, schedule and stock facts.
     * Re-emits on any change to doses, items or daily times, so a deleted item's rows disappear (AC 1.4.1).
     */
    @Query(
        "SELECT d.id AS dose_id, d.item_id AS item_id, i.name AS item_name, d.original_date AS original_date, " +
            "d.minute_of_day AS minute_of_day, d.scheduled_at AS scheduled_at, d.status AS status, " +
            "d.responded_at AS responded_at, d.response_local_date AS response_local_date, " +
            "d.response_revision AS response_revision, i.reminders_enabled AS reminders_enabled, " +
            "i.supply_tracking_enabled AS supply_tracking_enabled, i.remaining_count AS remaining_count, " +
            "EXISTS (SELECT 1 FROM daily_dose_times t WHERE t.item_id = d.item_id) AS has_schedule " +
            "FROM doses d JOIN items i ON i.id = d.item_id " +
            "WHERE d.original_date >= :fromDate OR (d.responded_at IS NOT NULL AND d.responded_at >= :respondedSince)",
    )
    fun observeTodayOccurrences(fromDate: String, respondedSince: Long): Flow<List<TodayOccurrenceRow>>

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

    /**
     * Zone change: a pending SCHEDULED plan whose re-resolved time [dueAt] has already passed expires without being
     * delivered (DESIGN.md section 4.4). Like a delivery blocked by Android it becomes PROCESSED with its revision
     * unchanged, so a late callback of its alarm is stale. The schema has no separate expired state.
     */
    @Query(
        "UPDATE dose_reminders SET state = 'PROCESSED', due_at = :dueAt " +
            "WHERE dose_id = :doseId AND kind = 'SCHEDULED' AND state = 'PENDING'",
    )
    suspend fun expireScheduledReminder(doseId: Long, dueAt: Long): Int

    /** Writes a dose response or its Undo (DESIGN.md section 6); runs inside the dose command transaction. */
    @Update
    suspend fun updateDose(dose: DoseEntity): Int

    /**
     * Taken / Skip: cancels the dose's plan (pending or already processed) and advances its revision, so an older
     * notification action carrying the previous revision is stale. A plan that is already cancelled is unchanged.
     */
    @Query(
        "UPDATE dose_reminders SET state = 'CANCELLED', plan_revision = plan_revision + 1 " +
            "WHERE dose_id = :doseId AND state != 'CANCELLED'",
    )
    suspend fun cancelReminder(doseId: Long): Int

    /** Remind later: replaces the dose's plan with a SNOOZED plan due at [dueAt], advancing its revision. */
    @Query(
        "UPDATE dose_reminders SET kind = 'SNOOZED', state = 'PENDING', due_at = :dueAt, " +
            "plan_revision = plan_revision + 1 WHERE dose_id = :doseId",
    )
    suspend fun snoozeReminder(doseId: Long, dueAt: Long): Int

    /** Cancels every pending scheduled and snoozed plan of the item, advancing each revision. */
    @Query(
        "UPDATE dose_reminders SET state = 'CANCELLED', plan_revision = plan_revision + 1 " +
            "WHERE state = 'PENDING' AND dose_id IN (SELECT id FROM doses WHERE item_id = :itemId)",
    )
    suspend fun cancelPendingReminders(itemId: Long): Int
}
