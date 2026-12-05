package com.dosely.app.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dosely.app.FakeTimeProvider
import com.dosely.app.domain.ItemCategory
import com.dosely.app.domain.ItemForm
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * A failed launch / resume reconciliation must not crash the app or change saved data, and must succeed when
 * retried after the cause is removed (DESIGN.md sections 8 and 11). The Room write failure is real: a trigger
 * aborts every insert into `doses`, as a full disk or a locked database would.
 */
@RunWith(AndroidJUnit4::class)
class ScheduleSyncTest {

    private val zone: ZoneId = ZoneId.of("Europe/Bratislava")
    private lateinit var db: DoselyDatabase
    private lateinit var clock: FakeTimeProvider
    private lateinit var repository: ItemRepository
    private lateinit var sync: ScheduleSync

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, DoselyDatabase::class.java).build()
        clock = FakeTimeProvider(LocalDateTime.parse("2026-11-20T10:00").atZone(zone).toInstant(), zone)
        val reconciler = ScheduleReconciler(db, clock)
        repository = ItemRepository(db, clock, reconciler)
        sync = ScheduleSync(reconciler)
    }

    @After
    fun tearDown() = db.close()

    private fun exec(sql: String) = db.openHelper.writableDatabase.execSQL(sql)

    private fun failDoseInserts() =
        exec("CREATE TRIGGER fail_dose_insert BEFORE INSERT ON doses BEGIN SELECT RAISE(ABORT, 'simulated write failure'); END")

    private fun removeFailure() = exec("DROP TRIGGER fail_dose_insert")

    private suspend fun snapshot() = Triple(
        repository.observeItems().first(),
        db.doseDao().getDoses(itemId),
        db.doseDao().getDoses(itemId).map { db.doseDao().getReminder(it.id) },
    )

    private var itemId = 0L

    private suspend fun createItemThenAdvanceTwoWeeks() {
        itemId = (repository.createItem(ItemForm(name = "Vitamin D", category = ItemCategory.SUPPLEMENT, dailyTimes = listOf(540, 1260))) as ItemSaveResult.Saved).id
        // Downtime: the next pass must fill yesterday, today and the new preview days, so it has rows to insert.
        clock.instant = LocalDateTime.parse("2026-12-04T12:00").atZone(zone).toInstant()
    }

    @Test
    fun failedPassReportsTheErrorAndLeavesSavedDataUnchanged() = runBlocking {
        createItemThenAdvanceTwoWeeks()
        val before = snapshot()
        failDoseInserts()

        // The pass fails inside its transaction; ScheduleSync reports it instead of throwing.
        assertFalse(sync.run())
        val firstFailure = sync.failure.value
        assertNotNull(firstFailure)
        assertEquals(before, snapshot())

        // A second failed attempt is reported again with a new value, so the UI shows the message again.
        assertFalse(sync.run())
        assertNotEquals(firstFailure, sync.failure.value)
        assertEquals(before, snapshot())
    }

    @Test
    fun retryAfterTheCauseIsRemovedSucceedsAndClearsTheError() = runBlocking {
        createItemThenAdvanceTwoWeeks()
        failDoseInserts()
        assertFalse(sync.run())
        assertNotNull(sync.failure.value)

        removeFailure()
        assertTrue(sync.run())
        assertNull(sync.failure.value)

        val doses = db.doseDao().getDoses(itemId)
        for (date in listOf("2026-12-03", "2026-12-04", "2026-12-09")) {
            assertEquals(listOf(540, 1260), doses.filter { it.originalDate == date }.map { it.minuteOfDay })
        }
        // The retried pass is complete and idempotent.
        assertTrue(sync.run())
        assertEquals(doses, db.doseDao().getDoses(itemId))
    }

    @Test
    fun aSuccessfulPassReportsNoError() = runBlocking {
        createItemThenAdvanceTwoWeeks()
        assertTrue(sync.run())
        assertNull(sync.failure.value)
    }
}
