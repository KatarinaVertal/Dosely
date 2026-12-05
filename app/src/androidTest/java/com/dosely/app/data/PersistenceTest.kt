package com.dosely.app.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dosely.app.FakeTimeProvider
import com.dosely.app.domain.DoseAction
import com.dosely.app.domain.DoseDisplayStatus
import com.dosely.app.domain.ItemCategory
import com.dosely.app.domain.ItemForm
import com.dosely.app.domain.TodayProjector
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

/** File-backed database: saved values survive closing and reopening (AC 1.1.2, 1.3.1, 1.4.1, 3.2.1, 3.2.7). */
@RunWith(AndroidJUnit4::class)
class PersistenceTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val dbName = "persistence-test.db"
    private val clock = FakeTimeProvider(Instant.parse("2026-12-04T09:00:00Z"))

    @Before
    fun deleteOldFile() {
        context.deleteDatabase(dbName)
    }

    @After
    fun cleanUp() {
        context.deleteDatabase(dbName)
    }

    private fun <T> withDatabase(block: suspend (ItemRepository) -> T): T {
        val db = DoselyDatabase.build(context, dbName)
        try {
            return runBlocking { block(ItemRepository(db, clock)) }
        } finally {
            db.close()
        }
    }

    private fun <T> withDoses(block: suspend (ItemRepository, DoseRepository) -> T): T {
        val db = DoselyDatabase.build(context, dbName)
        try {
            return runBlocking { block(ItemRepository(db, clock), DoseRepository(db, clock)) }
        } finally {
            db.close()
        }
    }

    private suspend fun DoseRepository.project() =
        TodayProjector.project(observeTodayOccurrences(TodayProjector.queryWindow(clock.now(), clock.zone())).first(), clock.now(), clock.zone(), null)

    /** AC 3.2.1 and 3.2.7: a recorded response and its Undo window survive closing and reopening the app. */
    @Test
    fun aResponseAndItsUndoWindowSurviveCloseAndReopen() {
        val zone = ZoneId.of("Europe/Bratislava")
        clock.zoneId = zone
        clock.instant = LocalDateTime.parse("2026-12-04T05:00").atZone(zone).toInstant()
        val (takenId, missedId) = withDoses { items, doses ->
            items.createItem(ItemForm(name = "Iron", category = ItemCategory.MEDICATION, dailyTimes = listOf(480, 540)))
            clock.instant = LocalDateTime.parse("2026-12-04T09:00").atZone(zone).toInstant()
            val rows = doses.project().rows
            val taken = rows.single { it.minuteOfDay == 480 }
            val missed = rows.single { it.minuteOfDay == 540 }
            assertEquals(DoseCommandResult.APPLIED, doses.perform(taken.doseId, DoseAction.TAKEN, taken.responseRevision))
            assertEquals(DoseCommandResult.APPLIED, doses.perform(missed.doseId, DoseAction.SKIP, missed.responseRevision))
            taken.doseId to missed.doseId
        }

        // Reopened 10 minutes later: statuses persist and Undo is still offered until 09:15.
        clock.instant = LocalDateTime.parse("2026-12-04T09:10").atZone(zone).toInstant()
        withDoses { _, doses ->
            val p = doses.project()
            val taken = p.rows.single { it.doseId == takenId }
            val missed = p.rows.single { it.doseId == missedId }
            assertEquals(DoseDisplayStatus.TAKEN, taken.status)
            assertEquals(DoseDisplayStatus.MISSED, missed.status)
            assertEquals(listOf(DoseAction.UNDO), taken.actions)
            assertEquals(listOf(DoseAction.UNDO), missed.actions)
            assertEquals(DoseCommandResult.APPLIED, doses.perform(takenId, DoseAction.UNDO, taken.responseRevision))
        }

        // Reopened after the window: the Missed response is final and Undo is gone.
        clock.instant = LocalDateTime.parse("2026-12-04T09:15").atZone(zone).toInstant()
        withDoses { _, doses ->
            val p = doses.project()
            assertEquals(DoseDisplayStatus.OVERDUE, p.rows.single { it.doseId == takenId }.status)
            val missed = p.rows.single { it.doseId == missedId }
            assertEquals(DoseDisplayStatus.MISSED, missed.status)
            assertTrue(missed.actions.isEmpty())
            assertEquals(DoseCommandResult.UNAVAILABLE, doses.perform(missedId, DoseAction.UNDO, missed.responseRevision))
        }
    }

    @Test
    fun savedItemsSurviveCloseAndReopen() {
        val notes = "Ráno nalačno.\nSecond line"
        val id = withDatabase { repo ->
            (
                repo.createItem(
                    ItemForm(
                        name = "Levothyroxín",
                        category = ItemCategory.MEDICATION,
                        notes = notes,
                        dailyTimes = listOf(1320, 360),
                        remindersEnabled = false,
                        supplyTrackingEnabled = true,
                        remainingCount = "28",
                        lowStockThreshold = "7",
                    ),
                ) as ItemSaveResult.Saved
                ).id
        }

        withDatabase { repo ->
            val item = repo.observeItem(id).first()!!
            assertEquals("Levothyroxín", item.name)
            assertEquals(ItemCategory.MEDICATION, item.category)
            assertEquals(notes, item.notes)
            assertEquals(listOf(360, 1320), item.dailyTimes)
            assertEquals(false, item.remindersEnabled)
            assertEquals(true, item.supplyTrackingEnabled)
            assertEquals(28, item.remainingCount)
            assertEquals(7, item.lowStockThreshold)

            // Edit and clear the note, then reopen again.
            repo.updateItem(
                id,
                ItemForm(
                    name = "Levothyroxine",
                    category = ItemCategory.MEDICATION,
                    notes = "",
                    dailyTimes = listOf(360),
                    remindersEnabled = true,
                    supplyTrackingEnabled = false,
                ),
            )
        }

        withDatabase { repo ->
            val item = repo.observeItem(id).first()!!
            assertEquals("Levothyroxine", item.name)
            assertNull(item.notes)
            assertEquals(listOf(360), item.dailyTimes)
            assertEquals(true, item.remindersEnabled)
            assertEquals(false, item.supplyTrackingEnabled)
            assertEquals(28, item.remainingCount)
            assertEquals(7, item.lowStockThreshold)

            assertTrue(repo.deleteItem(id))
        }

        withDatabase { repo ->
            assertTrue(repo.observeItems().first().isEmpty())
        }
    }

    /** AC 4.2.3: a manual count update and its Low stock event survive closing and reopening the app. */
    @Test
    fun aManualCountUpdateAndItsLowStockEventSurviveCloseAndReopen() {
        val id = withStock { items, stock ->
            val created = items.createItem(
                ItemForm(
                    name = "Iron", category = ItemCategory.MEDICATION, dailyTimes = listOf(1200),
                    supplyTrackingEnabled = true, remainingCount = "10", lowStockThreshold = "3",
                ),
            ) as ItemSaveResult.Saved
            assertEquals(StockUpdateResult.SAVED, stock.updateRemainingCount(created.id, 2))
            created.id
        }
        withStock { items, _ ->
            val saved = items.observeItem(id).first()!!
            assertEquals(2, saved.remainingCount)
            assertEquals(1L, saved.manualCountRevision)
        }
        val db = DoselyDatabase.build(context, dbName)
        try {
            val event = runBlocking { db.stockDao().getAlertEvents(id) }.single()
            assertEquals(StockAlertState.PENDING, event.state)
        } finally {
            db.close()
        }
    }

    private fun <T> withStock(block: suspend (ItemRepository, StockRepository) -> T): T {
        val db = DoselyDatabase.build(context, dbName)
        try {
            val stock = StockRepository(db, clock)
            return runBlocking { block(ItemRepository(db, clock, ScheduleReconciler(db, clock), stock), stock) }
        } finally {
            db.close()
        }
    }
}
