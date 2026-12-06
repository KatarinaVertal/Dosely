package com.dosely.app.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Schema v2 (DESIGN.md section 4.2): v1 plus `doses.zone_displaced` (section 4.4, step 8). The schema is exported to
 * app/schemas; every version change uses an explicit migration and no destructive fallback. Room enables
 * foreign-key enforcement because the entities declare foreign keys.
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
    version = 2,
    exportSchema = true,
)
abstract class DoselyDatabase : RoomDatabase() {

    abstract fun itemDao(): ItemDao

    abstract fun doseDao(): DoseDao

    abstract fun stockDao(): StockDao

    abstract fun platformDao(): PlatformDao

    companion object {
        const val NAME = "dosely.db"

        /**
         * v1 to v2: adds `doses.zone_displaced`. Every existing row of every table stays unchanged and every existing
         * dose gets `zone_displaced = 0` (DESIGN.md section 4.2).
         */
        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE doses ADD COLUMN zone_displaced INTEGER NOT NULL DEFAULT 0")
            }
        }

        fun build(context: Context, name: String = NAME): DoselyDatabase =
            Room.databaseBuilder(context.applicationContext, DoselyDatabase::class.java, name)
                .addMigrations(MIGRATION_1_2)
                .build()
    }
}
