package com.dosely.app.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dosely.app.FakeTimeProvider
import com.dosely.app.domain.ItemCategory
import com.dosely.app.domain.ItemForm
import com.dosely.app.domain.RecordedDoseStatus
import com.dosely.app.domain.TodayProjector
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * The Room stream behind Today on a fresh in-memory database (DESIGN.md sections 4.4 and 5): the joined item facts,
 * the query window, and AC 1.4.1 (a deleted item's doses leave the stream). Responses are written with SQL because the
 * dose commands arrive in step 5.
 */
@RunWith(AndroidJUnit4::class)
class TodayOccurrencesQueryTest {

    private val zone: ZoneId = ZoneId.of("Europe/Bratislava")
    private lateinit var db: DoselyDatabase
    private lateinit var clock: FakeTimeProvider
    private lateinit var items: ItemRepository
    private lateinit var doses: DoseRepository

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, DoselyDatabase::class.java).build()
        clock = FakeTimeProvider(local("2026-12-03T05:00"), zone)
        items = ItemRepository(db, clock)
        doses = DoseRepository(db, clock)
    }

    @After
    fun tearDown() = db.close()

    private fun local(text: String): Instant = LocalDateTime.parse(text).atZone(zone).toInstant()

    private fun exec(sql: String) = db.openHelper.writableDatabase.execSQL(sql)

    private suspend fun create(form: ItemForm) = (items.createItem(form) as ItemSaveResult.Saved).id

    private suspend fun current() = doses.observeTodayOccurrences(TodayProjector.queryWindow(clock.now(), zone)).first()

    @Test
    fun joinsTheItemFactsTodayNeeds() = runBlocking {
        val id = create(
            ItemForm(
                name = "Iron", category = ItemCategory.MEDICATION, dailyTimes = listOf(480), remindersEnabled = false,
                supplyTrackingEnabled = true, remainingCount = "0", lowStockThreshold = "2",
            ),
        )
        val dose = db.doseDao().getDoses(id).first { it.originalDate == "2026-12-03" }
        exec(
            "UPDATE doses SET status = 'TAKEN', responded_at = ${local("2026-12-03T08:05").toEpochMilli()}, " +
                "response_local_date = '2026-12-03', response_revision = 4 WHERE id = ${dose.id}",
        )

        val row = current().single { it.doseId == dose.id }
        assertEquals("Iron", row.itemName)
        assertEquals(id, row.itemId)
        assertEquals(LocalDate.parse("2026-12-03"), row.originalDate)
        assertEquals(480, row.minuteOfDay)
        assertEquals(local("2026-12-03T08:00"), row.scheduledAt)
        assertEquals(RecordedDoseStatus.TAKEN, row.status)
        assertEquals(local("2026-12-03T08:05"), row.respondedAt)
        assertEquals(LocalDate.parse("2026-12-03"), row.responseLocalDate)
        assertEquals(4L, row.responseRevision)
        assertTrue(row.itemHasSchedule)
        assertFalse(row.itemRemindersEnabled)
        assertTrue(row.supplyTrackingEnabled)
        assertEquals(0, row.remainingCount)

        // Removing the schedule keeps the elapsed dose and reports the item as unscheduled.
        clock.instant = local("2026-12-03T09:00")
        items.updateItem(id, ItemForm(name = "Iron", category = ItemCategory.MEDICATION, supplyTrackingEnabled = true, remainingCount = "0", lowStockThreshold = "2"))
        val kept = current().single { it.doseId == dose.id }
        assertFalse(kept.itemHasSchedule)
        assertEquals(1, current().size) // the future occurrences went with the removed time
    }

    @Test
    fun theWindowStartsThreeDaysBackAndKeepsRecentResponses() = runBlocking {
        val id = create(ItemForm(name = "Zinc", category = ItemCategory.SUPPLEMENT, dailyTimes = listOf(600)))
        clock.instant = local("2026-12-07T12:00")
        ScheduleReconciler(db, clock).reconcileAll() // today, yesterday and the new horizon
        val dates = current().map { it.originalDate.toString() }.toSet()
        assertFalse("2026-12-03" in dates) // older than today - 3
        assertTrue("2026-12-04" in dates)
        assertTrue("2026-12-12" in dates)

        // A response recorded since the start of yesterday is always included, whatever its original date.
        val old = db.doseDao().getDoses(id).single { it.originalDate == "2026-12-03" }
        exec(
            "UPDATE doses SET status = 'MISSED', responded_at = ${local("2026-12-07T11:55").toEpochMilli()}, " +
                "response_local_date = '2026-12-07', response_revision = 1 WHERE id = ${old.id}",
        )
        assertTrue(current().any { it.doseId == old.id })
    }

    // AC 1.4.1, Today part: deleting an item removes its doses from the stream Today observes.
    @Test
    fun deletingAnItemRemovesItsDosesFromTheTodayStream() = runBlocking {
        val gone = create(ItemForm(name = "Old syrup", category = ItemCategory.MEDICATION, dailyTimes = listOf(480, 1200)))
        val kept = create(ItemForm(name = "Vitamin D", category = ItemCategory.SUPPLEMENT, dailyTimes = listOf(540)))
        clock.instant = local("2026-12-04T07:00")
        ScheduleReconciler(db, clock).reconcileAll()
        assertTrue(current().any { it.itemId == gone })

        assertTrue(items.deleteItem(gone))
        val after = current()
        assertTrue(after.none { it.itemId == gone })
        assertEquals(db.doseDao().getDoses(kept).map { it.id }.toSet(), after.map { it.doseId }.toSet())
    }
}
