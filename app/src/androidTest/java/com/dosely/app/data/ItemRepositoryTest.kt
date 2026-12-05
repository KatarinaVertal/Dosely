package com.dosely.app.data

import android.content.Context
import android.database.sqlite.SQLiteConstraintException
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dosely.app.FakeTimeProvider
import com.dosely.app.domain.ItemCategory
import com.dosely.app.domain.ItemForm
import com.dosely.app.domain.ItemFormError
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.time.ZoneOffset

/** Room integration tests with a fresh in-memory database per test (DESIGN.md section 9). */
@RunWith(AndroidJUnit4::class)
class ItemRepositoryTest {

    private lateinit var db: DoselyDatabase
    private lateinit var clock: FakeTimeProvider
    private lateinit var repository: ItemRepository

    private val t0 = Instant.parse("2026-12-04T09:00:00Z")

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, DoselyDatabase::class.java).build()
        clock = FakeTimeProvider(t0, ZoneOffset.UTC)
        repository = ItemRepository(db, clock)
    }

    @After
    fun tearDown() = db.close()

    private suspend fun create(form: ItemForm): Long =
        (repository.createItem(form) as ItemSaveResult.Saved).id

    private suspend fun item(id: Long) = repository.observeItem(id).first()!!

    private fun count(sql: String): Long =
        db.openHelper.readableDatabase.query(sql).use { cursor -> cursor.moveToFirst(); cursor.getLong(0) }

    private fun exec(sql: String) = db.openHelper.writableDatabase.execSQL(sql)

    // AC 1.1.1
    @Test
    fun createWithNameAndCategoryOnly() = runBlocking {
        val id = create(ItemForm(name = "Ibuprofen", category = ItemCategory.MEDICATION))
        val saved = item(id)
        assertEquals("Ibuprofen", saved.name)
        assertEquals(ItemCategory.MEDICATION, saved.category)
        assertNull(saved.notes)
        assertFalse(saved.hasSchedule)
        assertFalse(saved.remindersEnabled)
        assertFalse(saved.supplyTrackingEnabled)
        assertNull(saved.remainingCount)
        assertEquals(listOf(id), repository.observeItems().first().map { it.id })
    }

    // AC 1.1.2
    @Test
    fun multilineUnicodeNotesPersistWithoutAffectingScheduleOrSupply() = runBlocking {
        val notes = "Po jedle.\nDruhý riadok – 💊\n\n  odsadené"
        val id = create(ItemForm(name = "Horčík", category = ItemCategory.SUPPLEMENT, notes = notes))
        val saved = item(id)
        assertEquals(notes, saved.notes)
        assertEquals("Horčík", saved.name)
        assertTrue(saved.dailyTimes.isEmpty())
        assertFalse(saved.supplyTrackingEnabled)
        assertEquals(0L, saved.manualCountRevision)
        assertEquals(0L, count("SELECT COUNT(*) FROM doses"))
    }

    // AC 1.1.3 (Add and Edit)
    @Test
    fun blankNameIsRejectedOnCreateAndUpdate() = runBlocking {
        val createResult = repository.createItem(ItemForm(name = "  \t ", category = ItemCategory.OTHER))
        assertEquals(ItemFormError.NAME_BLANK, (createResult as ItemSaveResult.Invalid).errors.name)
        assertEquals(0L, count("SELECT COUNT(*) FROM items"))

        val id = create(ItemForm(name = "Plasters", category = ItemCategory.OTHER))
        val updateResult = repository.updateItem(id, item(id).let { ItemForm(name = "   ", category = it.category) })
        assertEquals(ItemFormError.NAME_BLANK, (updateResult as ItemSaveResult.Invalid).errors.name)
        assertEquals("Plasters", item(id).name)
    }

    @Test
    fun nameIsStoredTrimmed() = runBlocking {
        val id = create(ItemForm(name = "  Zinc  ", category = ItemCategory.SUPPLEMENT))
        assertEquals("Zinc", item(id).name)
    }

    // AC 1.1.4
    @Test
    fun duplicateNamesAreIndependentItems() = runBlocking {
        val first = create(ItemForm(name = "Aspirin", category = ItemCategory.MEDICATION))
        val second = create(ItemForm(name = "Aspirin", category = ItemCategory.MEDICATION, notes = "Old box"))
        assertNotEquals(first, second)

        repository.updateItem(second, ItemForm(name = "Aspirin", category = ItemCategory.OTHER, notes = "New box"))
        assertEquals(ItemCategory.MEDICATION, item(first).category)
        assertNull(item(first).notes)
        assertEquals(ItemCategory.OTHER, item(second).category)
        assertEquals("New box", item(second).notes)

        repository.deleteItem(first)
        assertEquals(listOf(second), repository.observeItems().first().map { it.id })
    }

    // AC 1.1.4: with requireUniqueName, a match ignoring case and surrounding whitespace saves nothing.
    @Test
    fun requireUniqueNameReportsAMatchIgnoringCaseAndWhitespaceAndSavesNothing() = runBlocking {
        val existing = create(ItemForm(name = "Aspirin", category = ItemCategory.MEDICATION))
        for (typed in listOf("Aspirin", "aspirin", "  ASPIRIN ", "\taSpIrIn\n")) {
            val result = repository.createItem(ItemForm(name = typed, category = ItemCategory.OTHER), requireUniqueName = true)
            assertEquals(ItemSaveResult.DuplicateName(typed.trim()), result)
        }
        assertEquals(listOf(existing), repository.observeItems().first().map { it.id })
        assertEquals(1L, count("SELECT COUNT(*) FROM items"))
    }

    // AC 1.1.4: confirming ("Add anyway") creates a new, separate item.
    @Test
    fun createWithoutTheUniqueCheckAfterConfirmationAddsASeparateItem() = runBlocking {
        val existing = create(ItemForm(name = "Aspirin", category = ItemCategory.MEDICATION, notes = "Original"))
        val form = ItemForm(name = " aspirin ", category = ItemCategory.SUPPLEMENT, notes = "Second")
        assertTrue(repository.createItem(form, requireUniqueName = true) is ItemSaveResult.DuplicateName)

        val added = (repository.createItem(form, requireUniqueName = false) as ItemSaveResult.Saved).id
        assertNotEquals(existing, added)
        assertEquals("aspirin", item(added).name)
        assertEquals(ItemCategory.SUPPLEMENT, item(added).category)
        assertEquals("Second", item(added).notes)
        assertEquals("Aspirin", item(existing).name)
        assertEquals("Original", item(existing).notes)
    }

    // AC 1.1.4: names that are only similar are unique and save immediately.
    @Test
    fun requireUniqueNameSavesANameWithoutAMatch() = runBlocking {
        create(ItemForm(name = "Aspirin", category = ItemCategory.MEDICATION))
        for (typed in listOf("Aspirin Plus", "Aspiri", "As pirin")) {
            val result = repository.createItem(ItemForm(name = typed, category = ItemCategory.MEDICATION), requireUniqueName = true)
            assertTrue("$typed should save", result is ItemSaveResult.Saved)
        }
        // An empty cabinet has nothing to match.
        exec("DELETE FROM items")
        assertTrue(repository.createItem(ItemForm(name = "Aspirin", category = ItemCategory.MEDICATION), requireUniqueName = true) is ItemSaveResult.Saved)
    }

    // Field validation still comes first: a blank name is Invalid, not DuplicateName.
    @Test
    fun requireUniqueNameStillValidatesFirst() = runBlocking {
        create(ItemForm(name = "Aspirin", category = ItemCategory.MEDICATION))
        val result = repository.createItem(ItemForm(name = "aspirin", category = null), requireUniqueName = true)
        assertTrue(result is ItemSaveResult.Invalid)
        assertEquals(1L, count("SELECT COUNT(*) FROM items"))
    }

    // AC 1.3.1
    @Test
    fun editUpdatesFieldsAndClearsNotes() = runBlocking {
        val id = create(ItemForm(name = "Vit D", category = ItemCategory.SUPPLEMENT, notes = "Morning"))
        val result = repository.updateItem(id, ItemForm(name = "Vitamin D3", category = ItemCategory.SUPPLEMENT, notes = ""))
        assertEquals(ItemSaveResult.Saved(id), result)
        val saved = item(id)
        assertEquals("Vitamin D3", saved.name)
        assertNull(saved.notes)
    }

    @Test
    fun updateOfMissingItemReturnsNotFound() = runBlocking {
        assertEquals(ItemSaveResult.NotFound, repository.updateItem(42, ItemForm(name = "X", category = ItemCategory.OTHER)))
    }

    @Test
    fun dailyTimesArePersistedSortedAndDuplicatesRejected() = runBlocking {
        val invalid = repository.createItem(ItemForm(name = "A", category = ItemCategory.MEDICATION, dailyTimes = listOf(360, 360)))
        assertEquals(mapOf(1 to ItemFormError.TIME_DUPLICATE), (invalid as ItemSaveResult.Invalid).errors.timeRows)
        assertEquals(0L, count("SELECT COUNT(*) FROM items"))

        val id = create(ItemForm(name = "A", category = ItemCategory.MEDICATION, dailyTimes = listOf(1320, 360)))
        assertEquals(listOf(360, 1320), item(id).dailyTimes)

        // The unique index also guards the table directly.
        try {
            exec("INSERT INTO daily_dose_times (item_id, minute_of_day, active_from) VALUES ($id, 360, 0)")
            fail("Duplicate daily time was stored")
        } catch (expected: SQLiteConstraintException) {
        }
    }

    @Test
    fun editKeepsUnchangedTimeRowsAndStampsNewOnes() = runBlocking {
        val id = create(ItemForm(name = "A", category = ItemCategory.MEDICATION, dailyTimes = listOf(360, 1320)))
        val before = db.itemDao().getDailyTimes(id).associateBy { it.minuteOfDay }
        assertEquals(t0.toEpochMilli(), before.getValue(360).activeFrom)

        clock.instant = t0.plusSeconds(3600)
        repository.updateItem(id, ItemForm(name = "A", category = ItemCategory.MEDICATION, dailyTimes = listOf(360, 720)))
        val after = db.itemDao().getDailyTimes(id).associateBy { it.minuteOfDay }
        assertEquals(setOf(360, 720), after.keys)
        assertEquals(before.getValue(360), after.getValue(360))
        assertEquals(clock.instant.toEpochMilli(), after.getValue(720).activeFrom)
    }

    // Reminder toggle storage that AC 2.3.4 builds on.
    @Test
    fun reminderToggleIsKeptWhenTheScheduleIsEmptied() = runBlocking {
        val id = create(ItemForm(name = "A", category = ItemCategory.MEDICATION, dailyTimes = listOf(480), remindersEnabled = true))
        assertTrue(item(id).remindersEnabled)
        assertTrue(item(id).hasEverHadSchedule)

        repository.updateItem(id, ItemForm(name = "A", category = ItemCategory.MEDICATION, dailyTimes = listOf(480), remindersEnabled = false))
        repository.updateItem(id, ItemForm(name = "A", category = ItemCategory.MEDICATION, dailyTimes = emptyList(), remindersEnabled = true))
        val cleared = item(id)
        assertFalse(cleared.hasSchedule)
        assertFalse(cleared.remindersEnabled)
        assertTrue(cleared.hasEverHadSchedule)

        val unscheduled = create(ItemForm(name = "B", category = ItemCategory.OTHER, remindersEnabled = true))
        assertFalse(item(unscheduled).remindersEnabled)
        assertFalse(item(unscheduled).hasEverHadSchedule)
    }

    // Supply fields stored by the form (AC 4.1.3 / 4.1.4 storage).
    @Test
    fun trackingOffPreservesCountAndThreshold() = runBlocking {
        val id = create(
            ItemForm(name = "A", category = ItemCategory.MEDICATION, supplyTrackingEnabled = true, remainingCount = "20", lowStockThreshold = "5"),
        )
        assertEquals(20, item(id).remainingCount)

        repository.updateItem(id, ItemForm(name = "A", category = ItemCategory.MEDICATION, supplyTrackingEnabled = false, remainingCount = "", lowStockThreshold = ""))
        val off = item(id)
        assertFalse(off.supplyTrackingEnabled)
        assertEquals(20, off.remainingCount)
        assertEquals(5, off.lowStockThreshold)

        val invalid = repository.createItem(
            ItemForm(name = "B", category = ItemCategory.OTHER, supplyTrackingEnabled = true, remainingCount = "-1", lowStockThreshold = "1.5"),
        )
        val errors = (invalid as ItemSaveResult.Invalid).errors
        assertEquals(ItemFormError.NUMBER_NEGATIVE, errors.remainingCount)
        assertEquals(ItemFormError.NUMBER_NOT_WHOLE, errors.lowStockThreshold)
    }

    @Test
    fun manualCountRevisionAdvancesOnlyForACommittedCountEdit() = runBlocking {
        val form = ItemForm(name = "A", category = ItemCategory.MEDICATION, supplyTrackingEnabled = true, remainingCount = "10", lowStockThreshold = "2")
        val id = create(form)
        assertEquals(0L, item(id).manualCountRevision)

        repository.updateItem(id, form.copy(notes = "unrelated"))
        assertEquals(0L, item(id).manualCountRevision)

        repository.updateItem(id, form.copy(remainingCountEdited = true)) // same value, explicitly saved
        assertEquals(1L, item(id).manualCountRevision)

        repository.updateItem(id, form.copy(supplyTrackingEnabled = false, remainingCountEdited = true))
        assertEquals(1L, item(id).manualCountRevision)
    }

    // An Edit form captures the count and threshold when it opens. These tests change the stored row after that
    // (as a later Taken deduction, Undo or another screen would) and then save the stale draft.
    private val trackedForm = ItemForm(
        name = "A", category = ItemCategory.MEDICATION, supplyTrackingEnabled = true, remainingCount = "10", lowStockThreshold = "2",
    )

    private fun revision(id: Long) = count("SELECT manual_count_revision FROM items WHERE id = $id")

    @Test
    fun staleFormSavingOnlyANewNameKeepsTheNewerCountAndRevision() = runBlocking {
        val id = create(trackedForm)
        val opened = trackedForm // what the Edit form shows: 10
        exec("UPDATE items SET remaining_count = 9 WHERE id = $id")
        val revisionBefore = revision(id)

        assertEquals(ItemSaveResult.Saved(id), repository.updateItem(id, opened.copy(name = "Renamed")))
        val saved = item(id)
        assertEquals("Renamed", saved.name)
        assertEquals(9, saved.remainingCount)
        assertEquals(2, saved.lowStockThreshold)
        assertEquals(revisionBefore, saved.manualCountRevision)
    }

    @Test
    fun explicitCountEditInAStaleFormIsSavedAndAdvancesTheRevision() = runBlocking {
        val id = create(trackedForm)
        exec("UPDATE items SET remaining_count = 9 WHERE id = $id")
        val revisionBefore = revision(id)

        repository.updateItem(id, trackedForm.copy(remainingCount = "15", remainingCountEdited = true))
        assertEquals(15, item(id).remainingCount)
        assertEquals(revisionBefore + 1, item(id).manualCountRevision)

        // Explicitly saving the value the form opened with still wins over the newer stored value.
        exec("UPDATE items SET remaining_count = 14 WHERE id = $id")
        repository.updateItem(id, trackedForm.copy(remainingCount = "15", remainingCountEdited = true))
        assertEquals(15, item(id).remainingCount)
        assertEquals(revisionBefore + 2, item(id).manualCountRevision)
    }

    @Test
    fun initialCountAndThresholdAreSavedWhenTrackingIsFirstEnabled() = runBlocking {
        val id = create(ItemForm(name = "A", category = ItemCategory.SUPPLEMENT))
        assertNull(item(id).remainingCount)

        repository.updateItem(
            id,
            ItemForm(
                name = "A", category = ItemCategory.SUPPLEMENT, supplyTrackingEnabled = true,
                remainingCount = "7", lowStockThreshold = "3", remainingCountEdited = true, lowStockThresholdEdited = true,
            ),
        )
        val tracked = item(id)
        assertTrue(tracked.supplyTrackingEnabled)
        assertEquals(7, tracked.remainingCount)
        assertEquals(3, tracked.lowStockThreshold)

        // Without stored values there is nothing newer to keep, so the entered values are saved even unflagged.
        val other = create(ItemForm(name = "B", category = ItemCategory.OTHER))
        repository.updateItem(
            other,
            ItemForm(name = "B", category = ItemCategory.OTHER, supplyTrackingEnabled = true, remainingCount = "4", lowStockThreshold = "1"),
        )
        assertEquals(4, item(other).remainingCount)
        assertEquals(1, item(other).lowStockThreshold)
        assertEquals(0L, item(other).manualCountRevision)
    }

    @Test
    fun staleFormKeepsTheNewerThresholdUnlessTheThresholdWasEdited() = runBlocking {
        val id = create(trackedForm)
        exec("UPDATE items SET low_stock_threshold = 4 WHERE id = $id")

        repository.updateItem(id, trackedForm.copy(notes = "unrelated"))
        assertEquals(4, item(id).lowStockThreshold)
        assertEquals(10, item(id).remainingCount)
        assertEquals(0L, item(id).manualCountRevision)

        repository.updateItem(id, trackedForm.copy(lowStockThreshold = "5", lowStockThresholdEdited = true))
        assertEquals(5, item(id).lowStockThreshold)
        assertEquals(10, item(id).remainingCount)
        // A threshold edit is not a manual count update.
        assertEquals(0L, item(id).manualCountRevision)
    }

    // DESIGN.md section 7: tracking off preserves both values, re-enabling preloads them, and a change to the
    // preserved count while tracking is off (Undo) is not rolled back by the preloaded draft.
    @Test
    fun reEnablingTrackingWithoutEditsKeepsTheCurrentPreservedValues() = runBlocking {
        val id = create(trackedForm)
        repository.updateItem(id, trackedForm.copy(supplyTrackingEnabled = false))
        assertFalse(item(id).supplyTrackingEnabled)
        assertEquals(10, item(id).remainingCount)

        exec("UPDATE items SET remaining_count = 11 WHERE id = $id")
        repository.updateItem(id, trackedForm.copy(supplyTrackingEnabled = true)) // preloaded "10", unedited
        val reEnabled = item(id)
        assertTrue(reEnabled.supplyTrackingEnabled)
        assertEquals(11, reEnabled.remainingCount)
        assertEquals(2, reEnabled.lowStockThreshold)
        assertEquals(0L, reEnabled.manualCountRevision)
    }

    // AC 1.4.1: dependent rows are removed with the item; other items are untouched.
    @Test
    fun deleteCascadesToDependentRows() = runBlocking {
        val doomed = create(ItemForm(name = "A", category = ItemCategory.MEDICATION, dailyTimes = listOf(480)))
        val kept = create(ItemForm(name = "B", category = ItemCategory.MEDICATION, dailyTimes = listOf(480)))
        listOf(doomed, kept).forEach { id ->
            // Today's 08:00 (UTC) had elapsed at creation, so the planner left the slot free for an elapsed row
            // with a snoozed plan; the generated future rows carry their own scheduled plans.
            exec(
                "INSERT INTO doses (item_id, daily_dose_time_id, original_date, minute_of_day, scheduled_at) " +
                    "SELECT $id, id, '2026-12-04', 480, 0 FROM daily_dose_times WHERE item_id = $id",
            )
            exec(
                "INSERT INTO dose_reminders (dose_id, kind, due_at, plan_revision, state) " +
                    "SELECT id, 'SNOOZED', 0, 1, 'PENDING' FROM doses WHERE item_id = $id AND original_date = '2026-12-04'",
            )
            exec("INSERT INTO stock_alert_events (item_id, created_at, state) VALUES ($id, 0, 'POSTED')")
        }
        val keptDoses = count("SELECT COUNT(*) FROM doses WHERE item_id = $kept")
        val keptPlans = count("SELECT COUNT(*) FROM dose_reminders r JOIN doses d ON d.id = r.dose_id WHERE d.item_id = $kept")
        assertTrue(keptDoses > 1)
        assertEquals(keptDoses, keptPlans)

        assertTrue(repository.deleteItem(doomed))

        assertEquals(listOf(kept), repository.observeItems().first().map { it.id })
        assertEquals(0L, count("SELECT COUNT(*) FROM daily_dose_times WHERE item_id = $doomed"))
        assertEquals(0L, count("SELECT COUNT(*) FROM doses WHERE item_id = $doomed"))
        assertEquals(keptDoses, count("SELECT COUNT(*) FROM doses"))
        assertEquals(keptPlans, count("SELECT COUNT(*) FROM dose_reminders"))
        assertEquals(1L, count("SELECT COUNT(*) FROM stock_alert_events"))
        assertEquals(1L, count("SELECT COUNT(*) FROM daily_dose_times"))
        assertFalse(repository.deleteItem(doomed))
    }

    @Test
    fun removingATimeKeepsItsDosesWithoutTheLink() = runBlocking {
        val id = create(ItemForm(name = "A", category = ItemCategory.MEDICATION, dailyTimes = listOf(480, 1200)))
        exec(
            "INSERT INTO doses (item_id, daily_dose_time_id, original_date, minute_of_day, scheduled_at) " +
                "SELECT $id, id, '2026-12-04', minute_of_day, 0 FROM daily_dose_times WHERE item_id = $id AND minute_of_day = 480",
        )
        repository.updateItem(id, ItemForm(name = "A", category = ItemCategory.MEDICATION, dailyTimes = listOf(1200)))
        assertEquals(1L, count("SELECT COUNT(*) FROM doses WHERE item_id = $id AND daily_dose_time_id IS NULL"))
    }

    @Test
    fun foreignKeysAreEnforced() {
        try {
            exec("INSERT INTO daily_dose_times (item_id, minute_of_day, active_from) VALUES (999, 60, 0)")
            fail("Orphan daily time was stored")
        } catch (expected: SQLiteConstraintException) {
        }
    }

    @Test
    fun observeItemsEmitsAfterEachWrite() = runBlocking {
        assertTrue(repository.observeItems().first().isEmpty())
        val id = create(ItemForm(name = "A", category = ItemCategory.OTHER))
        assertEquals(1, repository.observeItems().first().size)
        repository.updateItem(id, ItemForm(name = "B", category = ItemCategory.OTHER))
        assertEquals("B", repository.observeItems().first().single().name)
        repository.deleteItem(id)
        assertTrue(repository.observeItems().first().isEmpty())
        assertNull(repository.observeItem(id).first())
    }
}
