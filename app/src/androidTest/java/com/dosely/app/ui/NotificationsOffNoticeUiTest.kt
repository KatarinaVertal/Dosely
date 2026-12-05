package com.dosely.app.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dosely.app.AppContainer
import com.dosely.app.FakeTimeProvider
import com.dosely.app.InMemoryDatabaseRule
import com.dosely.app.RecordingReminderPlatform
import com.dosely.app.data.ItemSaveResult
import com.dosely.app.domain.ItemCategory
import com.dosely.app.domain.ItemForm
import com.dosely.app.ui.items.ItemDetailsTags
import com.dosely.app.ui.items.MyItemsTags
import com.dosely.app.ui.navigation.TopLevelDestination
import com.dosely.app.ui.theme.DoselyTheme
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * AC 2.3.3 (DESIGN.md section 8): while Android blocks Dosely's notifications, Item Details shows "Notifications are
 * turned off" and "Open settings" below an enabled Dose reminders setting, keeps it while both hold, and re-reads the
 * permission state when the screen resumes (on return from settings).
 */
@RunWith(AndroidJUnit4::class)
class NotificationsOffNoticeUiTest {

    @get:Rule(order = 0)
    val databaseRule = InMemoryDatabaseRule()

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val zone = ZoneId.of("Europe/Bratislava")
    private val clock = FakeTimeProvider(LocalDateTime.parse("2026-12-04T07:00").atZone(zone).toInstant(), zone)
    private val platform = RecordingReminderPlatform()
    private lateinit var container: AppContainer

    @Before
    fun setUp() {
        container = AppContainer(databaseRule.db, clock, platform)
    }

    private fun seed(name: String, reminders: Boolean): Long = runBlocking {
        val form = ItemForm(name = name, category = ItemCategory.MEDICATION, dailyTimes = listOf(480), remindersEnabled = reminders)
        (container.itemRepository.createItem(form) as ItemSaveResult.Saved).id
    }

    private fun waitForTag(tag: String, present: Boolean = true) = composeRule.waitUntil(5_000) {
        composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() == present
    }

    private fun openDetails(id: Long) {
        composeRule.onNodeWithTag(TopLevelDestination.MY_ITEMS.tabTestTag).performClick()
        waitForTag(MyItemsTags.row(id))
        composeRule.onNodeWithTag(MyItemsTags.row(id)).performClick()
        waitForTag(ItemDetailsTags.SCREEN)
    }

    private fun pauseAndResume() {
        composeRule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        composeRule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        composeRule.waitForIdle()
    }

    @Test
    fun noticeShowsWhileNotificationsAreBlockedAndRemindersAreOn() {
        val on = seed("Iron", reminders = true)
        platform.enabled = false
        composeRule.setContent { DoselyTheme { DoselyApp(container = container) } }
        openDetails(on)

        waitForTag(ItemDetailsTags.NOTIFICATIONS_OFF)
        composeRule.onNodeWithText("Notifications are turned off").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(ItemDetailsTags.OPEN_SETTINGS).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Open settings").assertIsDisplayed()

        // The notice persists while notifications stay blocked.
        pauseAndResume()
        waitForTag(ItemDetailsTags.NOTIFICATIONS_OFF)

        // Returning from settings with notifications allowed hides it.
        platform.enabled = true
        pauseAndResume()
        waitForTag(ItemDetailsTags.NOTIFICATIONS_OFF, present = false)

        platform.enabled = false
        pauseAndResume()
        waitForTag(ItemDetailsTags.NOTIFICATIONS_OFF)
    }

    @Test
    fun noNoticeWhenTheItemsRemindersAreOff() {
        val off = seed("Zinc", reminders = false)
        platform.enabled = false
        composeRule.setContent { DoselyTheme { DoselyApp(container = container) } }
        openDetails(off)
        composeRule.onNodeWithText("Dose reminders").assertIsDisplayed()
        composeRule.waitForIdle()
        waitForTag(ItemDetailsTags.NOTIFICATIONS_OFF, present = false)
    }
}
