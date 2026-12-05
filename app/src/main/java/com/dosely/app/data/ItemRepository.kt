package com.dosely.app.data

import androidx.room.withTransaction
import com.dosely.app.domain.Item
import com.dosely.app.domain.ItemForm
import com.dosely.app.domain.ItemFormErrors
import com.dosely.app.domain.ItemFormValidator
import com.dosely.app.domain.ItemValidation
import com.dosely.app.domain.TimeProvider
import com.dosely.app.domain.ValidItem
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

sealed interface ItemSaveResult {
    data class Saved(val id: Long) : ItemSaveResult
    data class Invalid(val errors: ItemFormErrors) : ItemSaveResult
    data object NotFound : ItemSaveResult

    /** Nothing was saved: an existing item already has this [name] (trimmed) and the caller asked to confirm first. */
    data class DuplicateName(val name: String) : ItemSaveResult
}

/** Item names match when they are equal ignoring letter case and leading and trailing whitespace (AC 1.1.4). */
fun sameItemName(a: String, b: String): Boolean = a.trim().equals(b.trim(), ignoreCase = true)

/**
 * Application-scoped item commands and queries (DESIGN.md section 5, "Item commands"). Every write
 * validates the form and changes the item, its daily times, its dose occurrences and their persisted
 * reminder plans in one Room transaction with one captured time (DESIGN.md section 4.4). The clock is
 * read at command execution.
 *
 * A count the user edited in the form is saved through [StockRepository.applyManualCount], the same manual count
 * step as Item Details and Refills, and every create and update evaluates Low stock before and after the whole
 * transaction (DESIGN.md section 7).
 */
class ItemRepository(
    private val database: DoselyDatabase,
    private val timeProvider: TimeProvider,
    private val reconciler: ScheduleReconciler = ScheduleReconciler(database, timeProvider),
    private val stock: StockRepository = StockRepository(database, timeProvider),
    private val platformSync: PlatformSyncHook? = null,
) {
    private val dao = database.itemDao()
    private val cancellations = PlatformCancellations(database)

    fun observeItems(): Flow<List<Item>> =
        dao.observeItemsWithTimes().map { rows -> rows.map { it.toDomain() } }

    fun observeItem(id: Long): Flow<Item?> =
        dao.observeItemWithTimes(id).map { it?.toDomain() }

    /**
     * Creates an item from form data. Returns the new ID or the field errors. With [requireUniqueName] the
     * item is not saved when another item has the same name; [ItemSaveResult.DuplicateName] lets the caller
     * ask the user and retry without the check ("Add anyway", AC 1.1.4). The check runs in the same
     * transaction as the insert.
     */
    suspend fun createItem(
        form: ItemForm,
        requireUniqueName: Boolean = false,
        permissionWait: LowStockPermissionWait? = null,
    ): ItemSaveResult = afterCommit(createInTransaction(form, requireUniqueName, permissionWait))

    private suspend fun createInTransaction(
        form: ItemForm,
        requireUniqueName: Boolean,
        permissionWait: LowStockPermissionWait?,
    ): ItemSaveResult = database.withTransaction {
        val valid = when (val result = ItemFormValidator.validate(form)) {
            is ItemValidation.Invalid -> return@withTransaction ItemSaveResult.Invalid(result.errors)
            is ItemValidation.Valid -> result.item
        }
        if (requireUniqueName && dao.getItemNames().any { sameItemName(it, valid.name) }) {
            return@withTransaction ItemSaveResult.DuplicateName(valid.name)
        }
        val instant = timeProvider.now()
        val zone = timeProvider.zone()
        val now = instant.toEpochMilli()
        val hasSchedule = valid.dailyTimes.isNotEmpty()
        val id = dao.insertItem(
            ItemEntity(
                name = valid.name,
                category = valid.category,
                notes = valid.notes,
                // Dose reminders default on with the first schedule; the form carries that default.
                remindersEnabled = hasSchedule && valid.remindersEnabled,
                hasEverHadSchedule = hasSchedule,
                supplyTrackingEnabled = valid.supplyTrackingEnabled,
                remainingCount = valid.remainingCount,
                lowStockThreshold = valid.lowStockThreshold,
                manualCountRevision = 0,
            ),
        )
        dao.insertDailyTimes(valid.dailyTimes.map { DailyDoseTimeEntity(itemId = id, minuteOfDay = it, activeFrom = now) })
        // Occurrences from the save instant on (no retroactive doses, AC 2.1.3) and their reminder plans.
        reconciler.reconcileInTransaction(id, instant, zone)
        // A new item is initially ineligible, so a tracked, scheduled item created at or below its threshold is a
        // new Low stock qualification (DESIGN.md section 7).
        stock.recordLowStockTransition(id, before = false, now = instant, permissionWait = permissionWait)
        ItemSaveResult.Saved(id)
    }

    /** Commits the whole edit form for [id]. Returns the same ID, the field errors, or NotFound. */
    suspend fun updateItem(id: Long, form: ItemForm, permissionWait: LowStockPermissionWait? = null): ItemSaveResult =
        afterCommit(updateInTransaction(id, form, permissionWait))

    private suspend fun updateInTransaction(id: Long, form: ItemForm, permissionWait: LowStockPermissionWait?): ItemSaveResult = database.withTransaction {
        val valid = when (val result = ItemFormValidator.validate(form)) {
            is ItemValidation.Invalid -> return@withTransaction ItemSaveResult.Invalid(result.errors)
            is ItemValidation.Valid -> result.item
        }
        val existing = dao.getItem(id) ?: return@withTransaction ItemSaveResult.NotFound
        val instant = timeProvider.now()
        val zone = timeProvider.zone()
        val now = instant.toEpochMilli()
        val oldMinutes = dao.getDailyTimes(id).map { it.minuteOfDay }.toSet()
        val lowStockBefore = stock.qualifiesAsLowStock(id)

        // DESIGN.md section 4.4: reconcile elapsed occurrences of the saved schedule first, so removing a time
        // preserves them, then drop the future pending occurrences of removed times (a changed time is a removal
        // plus an addition) and plan the new schedule at the same captured instant.
        reconciler.reconcileInTransaction(id, instant, zone)
        reconciler.removeFutureOccurrences(id, oldMinutes - valid.dailyTimes.toSet(), instant)
        replaceDailyTimes(id, valid.dailyTimes, now)
        val merged = merge(existing, valid)
        dao.updateItem(merged)
        // A count the user edited is a committed manual count update: the shared stock step stores it and advances
        // the revision, also for an unchanged value. Toggling tracking or editing other fields does not.
        if (valid.supplyTrackingEnabled && valid.remainingCountEdited) {
            stock.applyManualCount(id, valid.remainingCount!!)
        }
        val remindersWereActive = existing.remindersEnabled && oldMinutes.isNotEmpty()
        val remindersActive = merged.remindersEnabled && valid.dailyTimes.isNotEmpty()
        if (remindersActive && !remindersWereActive) reconciler.rearmFuturePlans(id, instant)
        // Adds valid future occurrences and their plans. With an empty schedule or reminders off it cancels every
        // pending scheduled and snoozed plan (AC 2.2.2).
        reconciler.reconcileInTransaction(id, instant, zone)
        // Schedule, count, threshold and tracking changes can each create a new Low stock qualification.
        stock.recordLowStockTransition(id, lowStockBefore, instant, permissionWait)
        ItemSaveResult.Saved(id)
    }

    /**
     * Deletes the item; its daily times, doses, reminder plans and stock events cascade with it. Every Android alarm
     * and notification tied to the item is recorded as a pending platform cancellation in the same transaction,
     * before the cascade removes the rows that identify them, and cancelled after commit (DESIGN.md sections 4.2 and
     * 8, AC 1.4.1).
     */
    suspend fun deleteItem(id: Long): Boolean = afterCommit(
        database.withTransaction {
            if (dao.getItem(id) == null) return@withTransaction false
            cancellations.everythingOfItem(id)
            dao.deleteItem(id) > 0
        },
    )

    /** Runs the Android work that follows a committed change (DESIGN.md section 7) and passes [result] through. */
    private suspend fun <T> afterCommit(result: T): T {
        platformSync?.afterCommit()
        return result
    }

    /** Keeps unchanged time rows (and their activation cutoff), removes dropped times and adds new ones. */
    private suspend fun replaceDailyTimes(itemId: Long, newTimes: List<Int>, now: Long) {
        val oldMinutes = dao.getDailyTimes(itemId).map { it.minuteOfDay }.toSet()
        val newMinutes = newTimes.toSet()
        val removed = (oldMinutes - newMinutes).toList()
        if (removed.isNotEmpty()) dao.deleteDailyTimes(itemId, removed)
        val added = (newMinutes - oldMinutes).sorted()
        if (added.isNotEmpty()) {
            dao.insertDailyTimes(added.map { DailyDoseTimeEntity(itemId = itemId, minuteOfDay = it, activeFrom = now) })
        }
    }

    private fun merge(existing: ItemEntity, valid: ValidItem): ItemEntity {
        val hasSchedule = valid.dailyTimes.isNotEmpty()
        // Supply tracking off preserves the last saved count and threshold (DESIGN.md section 7).
        val tracking = valid.supplyTrackingEnabled
        // [existing] is the row re-read inside this transaction. The form captured its count and threshold when
        // it opened, so an unedited field keeps the current stored value instead of rolling back a newer change.
        // The form value is used only when the user edited the field or nothing is stored yet (first enabling).
        // The manual count revision is never changed here: an edited count is re-applied right after this row is
        // written through StockRepository.applyManualCount, which advances it.
        val remainingCount = when {
            !tracking -> existing.remainingCount
            valid.remainingCountEdited || existing.remainingCount == null -> valid.remainingCount
            else -> existing.remainingCount
        }
        val lowStockThreshold = when {
            !tracking -> existing.lowStockThreshold
            valid.lowStockThresholdEdited || existing.lowStockThreshold == null -> valid.lowStockThreshold
            else -> existing.lowStockThreshold
        }
        return existing.copy(
            name = valid.name,
            category = valid.category,
            notes = valid.notes,
            // With an empty schedule the stored toggle is kept so a later schedule preserves it.
            remindersEnabled = if (hasSchedule) valid.remindersEnabled else existing.remindersEnabled,
            hasEverHadSchedule = existing.hasEverHadSchedule || hasSchedule,
            supplyTrackingEnabled = tracking,
            remainingCount = remainingCount,
            lowStockThreshold = lowStockThreshold,
        )
    }
}

internal fun ItemWithTimes.toDomain(): Item = Item(
    id = item.id,
    name = item.name,
    category = item.category,
    notes = item.notes,
    remindersEnabled = item.remindersEnabled,
    hasEverHadSchedule = item.hasEverHadSchedule,
    supplyTrackingEnabled = item.supplyTrackingEnabled,
    remainingCount = item.remainingCount,
    lowStockThreshold = item.lowStockThreshold,
    manualCountRevision = item.manualCountRevision,
    dailyTimes = dailyTimes.map { it.minuteOfDay }.sorted(),
)
