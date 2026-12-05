package com.dosely.app.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dosely.app.AppContainer
import com.dosely.app.FakeTimeProvider
import com.dosely.app.InMemoryDatabaseRule
import com.dosely.app.data.ItemSaveResult
import com.dosely.app.domain.ItemCategory
import com.dosely.app.domain.ItemForm
import com.dosely.app.ui.navigation.TopLevelDestination
import com.dosely.app.ui.theme.DoselyTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDateTime
import java.time.ZoneId

/** A failed reconciliation shows a brief error with Retry; the app stays usable and Retry succeeds once fixed. */
@RunWith(AndroidJUnit4::class)
class ScheduleSyncErrorUiTest {

    @get:Rule(order = 0)
    val databaseRule = InMemoryDatabaseRule()

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    private val zone = ZoneId.of("Europe/Bratislava")
    private val clock = FakeTimeProvider(LocalDateTime.parse("2026-11-20T10:00").atZone(zone).toInstant(), zone)
    private lateinit var container: AppContainer

    @Before
    fun setUp() {
        container = AppContainer(databaseRule.db, clock)
    }

    private fun exec(sql: String) = databaseRule.db.openHelper.writableDatabase.execSQL(sql)

    @Test
    fun failedReconciliationShowsErrorAndRetrySucceedsAfterTheCauseIsRemoved() {
        val id = runBlocking {
            (container.itemRepository.createItem(ItemForm(name = "Vitamin D", category = ItemCategory.SUPPLEMENT, dailyTimes = listOf(540))) as ItemSaveResult.Saved).id
        }
        clock.instant = LocalDateTime.parse("2026-12-04T12:00").atZone(zone).toInstant()
        val dosesBefore = runBlocking { databaseRule.db.doseDao().getDoses(id) }
        exec("CREATE TRIGGER fail_dose_insert BEFORE INSERT ON doses BEGIN SELECT RAISE(ABORT, 'simulated write failure'); END")
        assertFalse(runBlocking { container.scheduleSync.run() })

        composeRule.setContent { DoselyTheme { DoselyApp(container = container) } }

        // Brief error with Retry; the app stays open and navigable, and saved data is unchanged.
        composeRule.waitUntil(5_000) { composeRule.onAllNodesWithText(SCHEDULE_SYNC_ERROR).fetchSemanticsNodes().isNotEmpty() }
        composeRule.onNodeWithText(SCHEDULE_SYNC_ERROR).assertIsDisplayed()
        composeRule.onNodeWithText(SCHEDULE_SYNC_RETRY).assertIsDisplayed()
        composeRule.onNodeWithTag(TopLevelDestination.TODAY.screenTestTag).assertIsDisplayed()
        composeRule.onNodeWithTag(TopLevelDestination.MY_ITEMS.tabTestTag).performClick()
        composeRule.onNodeWithText("Vitamin D").assertIsDisplayed()
        assertEquals(dosesBefore, runBlocking { databaseRule.db.doseDao().getDoses(id) })

        // Retry while the cause persists: still failing, the message comes back.
        composeRule.onNodeWithText(SCHEDULE_SYNC_RETRY).performClick()
        composeRule.waitUntil(5_000) { composeRule.onAllNodesWithText(SCHEDULE_SYNC_ERROR).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(dosesBefore, runBlocking { databaseRule.db.doseDao().getDoses(id) })

        // Remove the cause and retry: the pass succeeds, the message goes away and the missing doses are filled.
        exec("DROP TRIGGER fail_dose_insert")
        composeRule.onNodeWithText(SCHEDULE_SYNC_RETRY).performClick()
        composeRule.waitUntil(5_000) { composeRule.onAllNodesWithText(SCHEDULE_SYNC_ERROR).fetchSemanticsNodes().isEmpty() }
        assertNull(container.scheduleSync.failure.value)
        val dates = runBlocking { databaseRule.db.doseDao().getDoses(id).map { it.originalDate }.toSet() }
        assertEquals(true, "2026-12-03" in dates && "2026-12-04" in dates && "2026-12-09" in dates)
        composeRule.onNodeWithText("Vitamin D").assertIsDisplayed()
    }
}
