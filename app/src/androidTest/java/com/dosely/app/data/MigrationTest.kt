package com.dosely.app.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dosely.app.domain.ItemCategory
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Schema v1 to v2 (DESIGN.md section 4.2, step 8). A version 1 database file is created exactly as an installed app
 * has it: the create statements, indexes and identity hash of app/schemas/com.dosely.app.data.DoselyDatabase/1.json
 * and `user_version = 1`. Opening it with the app's own [DoselyDatabase.build] runs [DoselyDatabase.MIGRATION_1_2]
 * and Room's schema validation (a mismatch throws "Migration didn't properly handle ..."). Every row stays unchanged
 * and every existing dose gets `zone_displaced = 0`.
 */
@RunWith(AndroidJUnit4::class)
class MigrationTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val dbName = "migration-test.db"

    @Before
    fun deleteOldFile() {
        context.deleteDatabase(dbName)
    }

    @After
    fun cleanUp() {
        context.deleteDatabase(dbName)
    }

    private companion object {
        /** identityHash of 1.json. */
        const val V1_IDENTITY_HASH = "e01172887a4b6e19a6f88684d6cb201d"

        /** createSql of every v1 entity and index in 1.json, with `${TABLE_NAME}` filled in. */
        val V1_SCHEMA = listOf(
            "CREATE TABLE IF NOT EXISTS `items` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `name` TEXT NOT NULL, `category` TEXT NOT NULL, `notes` TEXT, `reminders_enabled` INTEGER NOT NULL DEFAULT 0, `has_ever_had_schedule` INTEGER NOT NULL DEFAULT 0, `supply_tracking_enabled` INTEGER NOT NULL DEFAULT 0, `remaining_count` INTEGER, `low_stock_threshold` INTEGER, `manual_count_revision` INTEGER NOT NULL DEFAULT 0)",
            "CREATE TABLE IF NOT EXISTS `daily_dose_times` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `item_id` INTEGER NOT NULL, `minute_of_day` INTEGER NOT NULL, `active_from` INTEGER NOT NULL, FOREIGN KEY(`item_id`) REFERENCES `items`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            "CREATE UNIQUE INDEX IF NOT EXISTS `ux_daily_dose_times_item_minute` ON `daily_dose_times` (`item_id`, `minute_of_day`)",
            "CREATE TABLE IF NOT EXISTS `doses` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `item_id` INTEGER NOT NULL, `daily_dose_time_id` INTEGER, `original_date` TEXT NOT NULL, `minute_of_day` INTEGER NOT NULL, `scheduled_at` INTEGER NOT NULL, `status` TEXT NOT NULL DEFAULT 'PENDING', `responded_at` INTEGER, `response_local_date` TEXT, `response_revision` INTEGER NOT NULL DEFAULT 0, `stock_deducted` INTEGER NOT NULL DEFAULT 0, `manual_count_revision_at_response` INTEGER, FOREIGN KEY(`item_id`) REFERENCES `items`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE , FOREIGN KEY(`daily_dose_time_id`) REFERENCES `daily_dose_times`(`id`) ON UPDATE NO ACTION ON DELETE SET NULL )",
            "CREATE UNIQUE INDEX IF NOT EXISTS `ux_doses_item_date_minute` ON `doses` (`item_id`, `original_date`, `minute_of_day`)",
            "CREATE INDEX IF NOT EXISTS `ix_doses_date_time` ON `doses` (`original_date`, `scheduled_at`)",
            "CREATE INDEX IF NOT EXISTS `ix_doses_daily_time` ON `doses` (`daily_dose_time_id`)",
            "CREATE TABLE IF NOT EXISTS `dose_reminders` (`dose_id` INTEGER NOT NULL, `kind` TEXT NOT NULL, `due_at` INTEGER NOT NULL, `plan_revision` INTEGER NOT NULL, `state` TEXT NOT NULL, PRIMARY KEY(`dose_id`), FOREIGN KEY(`dose_id`) REFERENCES `doses`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            "CREATE INDEX IF NOT EXISTS `ix_dose_reminders_state_due` ON `dose_reminders` (`state`, `due_at`)",
            "CREATE TABLE IF NOT EXISTS `stock_alert_events` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `item_id` INTEGER NOT NULL, `created_at` INTEGER NOT NULL, `state` TEXT NOT NULL, FOREIGN KEY(`item_id`) REFERENCES `items`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            "CREATE INDEX IF NOT EXISTS `ix_stock_alert_events_item` ON `stock_alert_events` (`item_id`)",
            "CREATE INDEX IF NOT EXISTS `ix_stock_alert_events_state` ON `stock_alert_events` (`state`, `id`)",
            "CREATE TABLE IF NOT EXISTS `pending_platform_cancellations` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `kind` TEXT NOT NULL, `platform_key` TEXT NOT NULL)",
            "CREATE UNIQUE INDEX IF NOT EXISTS `ux_pending_platform_cancellations` ON `pending_platform_cancellations` (`kind`, `platform_key`)",
            // setupQueries of 1.json
            "CREATE TABLE IF NOT EXISTS room_master_table (id INTEGER PRIMARY KEY,identity_hash TEXT)",
            "INSERT OR REPLACE INTO room_master_table (id,identity_hash) VALUES(42, '$V1_IDENTITY_HASH')",
        )
    }

    /** Writes a version 1 file with one tracked item, its schedule, three doses, a plan, an event and a cancellation. */
    private fun createVersion1File() {
        val file = context.getDatabasePath(dbName)
        file.parentFile?.mkdirs()
        val db = SQLiteDatabase.openOrCreateDatabase(file, null)
        try {
            db.beginTransaction()
            V1_SCHEMA.forEach(db::execSQL)
            db.execSQL(
                "INSERT INTO items (id, name, category, notes, reminders_enabled, has_ever_had_schedule, " +
                    "supply_tracking_enabled, remaining_count, low_stock_threshold, manual_count_revision) " +
                    "VALUES (7, 'Vitamín D', 'SUPPLEMENT', 'After breakfast', 1, 1, 1, 4, 3, 2)",
            )
            db.execSQL("INSERT INTO daily_dose_times (id, item_id, minute_of_day, active_from) VALUES (11, 7, 480, 1764800000000)")
            db.execSQL("INSERT INTO daily_dose_times (id, item_id, minute_of_day, active_from) VALUES (12, 7, 1200, 1764800000000)")
            // Pending, Taken with a stock deduction, and Missed.
            db.execSQL(
                "INSERT INTO doses (id, item_id, daily_dose_time_id, original_date, minute_of_day, scheduled_at) " +
                    "VALUES (21, 7, 12, '2026-12-04', 1200, 1764874800000)",
            )
            db.execSQL(
                "INSERT INTO doses (id, item_id, daily_dose_time_id, original_date, minute_of_day, scheduled_at, status, " +
                    "responded_at, response_local_date, response_revision, stock_deducted, manual_count_revision_at_response) " +
                    "VALUES (22, 7, 11, '2026-12-04', 480, 1764831600000, 'TAKEN', 1764831900000, '2026-12-04', 3, 1, 2)",
            )
            db.execSQL(
                "INSERT INTO doses (id, item_id, daily_dose_time_id, original_date, minute_of_day, scheduled_at, status, " +
                    "responded_at, response_local_date, response_revision) " +
                    "VALUES (23, 7, 11, '2026-12-03', 480, 1764745200000, 'MISSED', 1764746000000, '2026-12-03', 1)",
            )
            db.execSQL("INSERT INTO dose_reminders (dose_id, kind, due_at, plan_revision, state) VALUES (21, 'SCHEDULED', 1764874800000, 4, 'PENDING')")
            db.execSQL("INSERT INTO dose_reminders (dose_id, kind, due_at, plan_revision, state) VALUES (22, 'SNOOZED', 1764832500000, 3, 'CANCELLED')")
            db.execSQL("INSERT INTO stock_alert_events (id, item_id, created_at, state) VALUES (31, 7, 1764831900000, 'POSTED')")
            db.execSQL("INSERT INTO pending_platform_cancellations (id, kind, platform_key) VALUES (41, 'ALARM', 'alarm:dose:22:rev:2')")
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        db.version = 1
        db.close()
    }

    @Test
    fun aVersion1FileMigratesToVersion2WithEveryRowUnchangedAndNoDoseDisplaced() = runBlocking {
        createVersion1File()

        val db = DoselyDatabase.build(context, dbName)
        try {
            // The first access opens the file: migration 1 -> 2 and Room's schema validation run here.
            val item = db.itemDao().getItem(7)
            assertEquals(
                ItemEntity(
                    id = 7,
                    name = "Vitamín D",
                    category = ItemCategory.SUPPLEMENT,
                    notes = "After breakfast",
                    remindersEnabled = true,
                    hasEverHadSchedule = true,
                    supplyTrackingEnabled = true,
                    remainingCount = 4,
                    lowStockThreshold = 3,
                    manualCountRevision = 2,
                ),
                item,
            )
            assertEquals(
                listOf(DailyDoseTimeEntity(11, 7, 480, 1764800000000), DailyDoseTimeEntity(12, 7, 1200, 1764800000000)),
                db.itemDao().getDailyTimes(7).sortedBy { it.id },
            )
            assertEquals(
                listOf(
                    DoseEntity(
                        id = 23, itemId = 7, dailyDoseTimeId = 11, originalDate = "2026-12-03", minuteOfDay = 480,
                        scheduledAt = 1764745200000, status = DoseStatus.MISSED, respondedAt = 1764746000000,
                        responseLocalDate = "2026-12-03", responseRevision = 1,
                    ),
                    DoseEntity(
                        id = 22, itemId = 7, dailyDoseTimeId = 11, originalDate = "2026-12-04", minuteOfDay = 480,
                        scheduledAt = 1764831600000, status = DoseStatus.TAKEN, respondedAt = 1764831900000,
                        responseLocalDate = "2026-12-04", responseRevision = 3, stockDeducted = true,
                        manualCountRevisionAtResponse = 2,
                    ),
                    DoseEntity(
                        id = 21, itemId = 7, dailyDoseTimeId = 12, originalDate = "2026-12-04", minuteOfDay = 1200,
                        scheduledAt = 1764874800000,
                    ),
                ),
                db.doseDao().getDoses(7),
            )
            assertTrue(db.doseDao().getDoses(7).none { it.zoneDisplaced })
            assertEquals(
                DoseReminderEntity(21, ReminderKind.SCHEDULED, 1764874800000, 4, ReminderState.PENDING),
                db.doseDao().getReminder(21),
            )
            assertEquals(
                DoseReminderEntity(22, ReminderKind.SNOOZED, 1764832500000, 3, ReminderState.CANCELLED),
                db.doseDao().getReminder(22),
            )
            assertEquals(listOf(StockAlertEventEntity(31, 7, 1764831900000, StockAlertState.POSTED)), db.stockDao().getAlertEvents(7))
            assertEquals(
                listOf(PendingPlatformCancellationEntity(41, PlatformCancellationKind.ALARM, "alarm:dose:22:rev:2")),
                db.platformDao().getCancellations(),
            )

            // The file is now version 2 with the new column defaulting to 0 for every existing dose.
            val raw = db.openHelper.readableDatabase
            raw.query("PRAGMA user_version").use { assertTrue(it.moveToFirst()); assertEquals(2, it.getInt(0)) }
            raw.query("SELECT COUNT(*) FROM doses WHERE zone_displaced = 0").use { assertTrue(it.moveToFirst()); assertEquals(3, it.getInt(0)) }
            raw.query("SELECT `dflt_value`, `notnull` FROM pragma_table_info('doses') WHERE name = 'zone_displaced'").use {
                assertTrue(it.moveToFirst())
                assertEquals("0", it.getString(0))
                assertEquals(1, it.getInt(1))
            }
        } finally {
            db.close()
        }
    }
}
