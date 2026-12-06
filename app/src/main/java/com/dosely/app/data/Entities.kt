package com.dosely.app.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.dosely.app.domain.ItemCategory

// Room entities for the logical v1 schema in DESIGN.md section 4.2. Enums are stored as TEXT by name,
// booleans as 0/1, instants as epoch milliseconds and local dates as ISO yyyy-MM-dd text. CHECK
// constraints that Room annotations cannot express are enforced by repository validation inside the
// write transaction.

@Entity(tableName = "items")
data class ItemEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id") val id: Long = 0,
    @ColumnInfo(name = "name") val name: String,
    @ColumnInfo(name = "category") val category: ItemCategory,
    @ColumnInfo(name = "notes") val notes: String?,
    @ColumnInfo(name = "reminders_enabled", defaultValue = "0") val remindersEnabled: Boolean = false,
    @ColumnInfo(name = "has_ever_had_schedule", defaultValue = "0") val hasEverHadSchedule: Boolean = false,
    @ColumnInfo(name = "supply_tracking_enabled", defaultValue = "0") val supplyTrackingEnabled: Boolean = false,
    @ColumnInfo(name = "remaining_count") val remainingCount: Int? = null,
    @ColumnInfo(name = "low_stock_threshold") val lowStockThreshold: Int? = null,
    @ColumnInfo(name = "manual_count_revision", defaultValue = "0") val manualCountRevision: Long = 0,
)

@Entity(
    tableName = "daily_dose_times",
    foreignKeys = [
        ForeignKey(
            entity = ItemEntity::class,
            parentColumns = ["id"],
            childColumns = ["item_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["item_id", "minute_of_day"], name = "ux_daily_dose_times_item_minute", unique = true)],
)
data class DailyDoseTimeEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id") val id: Long = 0,
    @ColumnInfo(name = "item_id") val itemId: Long,
    @ColumnInfo(name = "minute_of_day") val minuteOfDay: Int,
    /** Activation cutoff (epoch ms): no occurrence before this instant is generated for this time. */
    @ColumnInfo(name = "active_from") val activeFrom: Long,
)

enum class DoseStatus { PENDING, TAKEN, MISSED }

@Entity(
    tableName = "doses",
    foreignKeys = [
        ForeignKey(
            entity = ItemEntity::class,
            parentColumns = ["id"],
            childColumns = ["item_id"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = DailyDoseTimeEntity::class,
            parentColumns = ["id"],
            childColumns = ["daily_dose_time_id"],
            onDelete = ForeignKey.SET_NULL,
        ),
    ],
    indices = [
        Index(value = ["item_id", "original_date", "minute_of_day"], name = "ux_doses_item_date_minute", unique = true),
        Index(value = ["original_date", "scheduled_at"], name = "ix_doses_date_time"),
        Index(value = ["daily_dose_time_id"], name = "ix_doses_daily_time"),
    ],
)
data class DoseEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id") val id: Long = 0,
    @ColumnInfo(name = "item_id") val itemId: Long,
    @ColumnInfo(name = "daily_dose_time_id") val dailyDoseTimeId: Long?,
    @ColumnInfo(name = "original_date") val originalDate: String,
    @ColumnInfo(name = "minute_of_day") val minuteOfDay: Int,
    @ColumnInfo(name = "scheduled_at") val scheduledAt: Long,
    @ColumnInfo(name = "status", defaultValue = "'PENDING'") val status: DoseStatus = DoseStatus.PENDING,
    @ColumnInfo(name = "responded_at") val respondedAt: Long? = null,
    @ColumnInfo(name = "response_local_date") val responseLocalDate: String? = null,
    @ColumnInfo(name = "response_revision", defaultValue = "0") val responseRevision: Long = 0,
    @ColumnInfo(name = "stock_deducted", defaultValue = "0") val stockDeducted: Boolean = false,
    @ColumnInfo(name = "manual_count_revision_at_response") val manualCountRevisionAtResponse: Long? = null,
    /**
     * Schema v2 (DESIGN.md sections 4.2 and 4.4): 1 when a zone change moved this Pending dose, whose time had not yet
     * passed, into the past. Only such a dose can return to the future in a later zone change. Responses and Undo
     * leave it unchanged.
     */
    @ColumnInfo(name = "zone_displaced", defaultValue = "0") val zoneDisplaced: Boolean = false,
)

enum class ReminderKind { SCHEDULED, SNOOZED }

enum class ReminderState { PENDING, PROCESSED, CANCELLED }

@Entity(
    tableName = "dose_reminders",
    foreignKeys = [
        ForeignKey(
            entity = DoseEntity::class,
            parentColumns = ["id"],
            childColumns = ["dose_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["state", "due_at"], name = "ix_dose_reminders_state_due")],
)
data class DoseReminderEntity(
    @PrimaryKey
    @ColumnInfo(name = "dose_id") val doseId: Long,
    @ColumnInfo(name = "kind") val kind: ReminderKind,
    @ColumnInfo(name = "due_at") val dueAt: Long,
    @ColumnInfo(name = "plan_revision") val planRevision: Long,
    @ColumnInfo(name = "state") val state: ReminderState,
)

enum class StockAlertState { PENDING, POSTED, BLOCKED }

@Entity(
    tableName = "stock_alert_events",
    foreignKeys = [
        ForeignKey(
            entity = ItemEntity::class,
            parentColumns = ["id"],
            childColumns = ["item_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["item_id"], name = "ix_stock_alert_events_item"),
        Index(value = ["state", "id"], name = "ix_stock_alert_events_state"),
    ],
)
data class StockAlertEventEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id") val id: Long = 0,
    @ColumnInfo(name = "item_id") val itemId: Long,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "state") val state: StockAlertState,
)

enum class PlatformCancellationKind { ALARM, NOTIFICATION }

@Entity(
    tableName = "pending_platform_cancellations",
    indices = [Index(value = ["kind", "platform_key"], name = "ux_pending_platform_cancellations", unique = true)],
)
data class PendingPlatformCancellationEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id") val id: Long = 0,
    @ColumnInfo(name = "kind") val kind: PlatformCancellationKind,
    @ColumnInfo(name = "platform_key") val platformKey: String,
)
