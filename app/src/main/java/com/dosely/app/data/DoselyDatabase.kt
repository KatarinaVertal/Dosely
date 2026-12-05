package com.dosely.app.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

/**
 * Schema v1 (DESIGN.md section 4.2). The schema is exported to app/schemas; later versions must add
 * explicit migrations. Room enables foreign-key enforcement because the entities declare foreign keys.
 */
@Database(
    entities = [
        ItemEntity::class,
        DailyDoseTimeEntity::class,
        DoseEntity::class,
        DoseReminderEntity::class,
        StockAlertEventEntity::class,
        PendingPlatformCancellationEntity::class,
    ],
    version = 1,
    exportSchema = true,
)
abstract class DoselyDatabase : RoomDatabase() {

    abstract fun itemDao(): ItemDao

    abstract fun doseDao(): DoseDao

    abstract fun stockDao(): StockDao

    abstract fun platformDao(): PlatformDao

    companion object {
        const val NAME = "dosely.db"

        fun build(context: Context, name: String = NAME): DoselyDatabase =
            Room.databaseBuilder(context.applicationContext, DoselyDatabase::class.java, name).build()
    }
}
