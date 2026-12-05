package com.dosely.app.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dosely.app.FakeTimeProvider
import com.dosely.app.domain.ItemCategory
import com.dosely.app.domain.ItemForm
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

/** File-backed database: saved values survive closing and reopening (AC 1.1.2, 1.3.1, 1.4.1). */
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
}
