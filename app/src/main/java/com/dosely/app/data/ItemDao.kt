package com.dosely.app.data

import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Relation
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

/** An item row with its daily dose time rows. */
data class ItemWithTimes(
    @Embedded val item: ItemEntity,
    @Relation(parentColumn = "id", entityColumn = "item_id")
    val dailyTimes: List<DailyDoseTimeEntity>,
)

@Dao
interface ItemDao {

    @Transaction
    @Query("SELECT * FROM items")
    fun observeItemsWithTimes(): Flow<List<ItemWithTimes>>

    @Transaction
    @Query("SELECT * FROM items WHERE id = :id")
    fun observeItemWithTimes(id: Long): Flow<ItemWithTimes?>

    @Query("SELECT * FROM items WHERE id = :id")
    suspend fun getItem(id: Long): ItemEntity?

    @Query("SELECT name FROM items")
    suspend fun getItemNames(): List<String>

    @Insert
    suspend fun insertItem(item: ItemEntity): Long

    @Update
    suspend fun updateItem(item: ItemEntity): Int

    /**
     * Dose-response stock effect (Taken deduction, Undo restoration; DESIGN.md sections 6 and 7). Changes only the
     * count: the manual count revision stays, because this is not a manual update.
     */
    @Query("UPDATE items SET remaining_count = :count WHERE id = :id")
    suspend fun updateRemainingCount(id: Long, count: Int): Int

    @Query("DELETE FROM items WHERE id = :id")
    suspend fun deleteItem(id: Long): Int

    @Query("SELECT * FROM daily_dose_times WHERE item_id = :itemId ORDER BY minute_of_day")
    suspend fun getDailyTimes(itemId: Long): List<DailyDoseTimeEntity>

    @Insert
    suspend fun insertDailyTimes(times: List<DailyDoseTimeEntity>)

    @Query("DELETE FROM daily_dose_times WHERE item_id = :itemId AND minute_of_day IN (:minutes)")
    suspend fun deleteDailyTimes(itemId: Long, minutes: List<Int>)
}
