package com.dosely.app.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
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
import com.dosely.app.ui.items.ItemFormTags
import com.dosely.app.ui.items.MyItemsTags
import com.dosely.app.ui.navigation.FormSection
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
 * AC 2.3.3 (DESIGN.md section 8): while Android blocks Dosely's notifications, Item Details and the Add / Edit form show
 * "Notifications are turned off" and "Open settings" below an enabled Dose reminders setting, keep it while both hold,
 * and re-read the permission state when the screen resumes (on return from settings).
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

    private fun openEditScheduleForm(id: Long) {
        openDetails(id)
        waitForTag(ItemDetailsTags.EDIT_SCHEDULE)
        composeRule.onNodeWithTag(ItemDetailsTags.EDIT_SCHEDULE).performScrollTo().performClick()
        waitForTag(ItemFormTags.REMINDERS)
    }

    @Test
    fun editFormShowsTheNoticeBelowTheEnabledSettingWhileNotificationsAreBlocked() {
        val id = seed("Iron", reminders = true)
        platform.enabled = false
        composeRule.setContent { DoselyTheme { DoselyApp(container = container) } }
        openEditScheduleForm(id)

        waitForTag(ItemFormTags.NOTIFICATIONS_OFF)
        composeRule.onNodeWithTag(ItemFormTags.REMINDERS).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Notifications are turned off").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(ItemFormTags.OPEN_SETTINGS).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Open settings").assertIsDisplayed()

        // The notice follows the switch: hidden while it is off, back when it is on again.
        composeRule.onNodeWithTag(ItemFormTags.REMINDERS).performScrollTo().performClick()
        waitForTag(ItemFormTags.NOTIFICATIONS_OFF, present = false)
        composeRule.onNodeWithTag(ItemFormTags.REMINDERS).performScrollTo().performClick()
        waitForTag(ItemFormTags.NOTIFICATIONS_OFF)

        // It persists while notifications stay blocked and goes once they are allowed again (return from settings).
        pauseAndResume()
        waitForTag(ItemFormTags.NOTIFICATIONS_OFF)
        platform.enabled = true
        pauseAndResume()
        waitForTag(ItemFormTags.NOTIFICATIONS_OFF, present = false)
        platform.enabled = false
        pauseAndResume()
        waitForTag(ItemFormTags.NOTIFICATIONS_OFF)
    }

    @Test
    fun editFormHasNoNoticeWhenNotificationsAreAllowedOrTheSettingIsOff() {
        val allowed = seed("Iron", reminders = true)
        val off = seed("Zinc", reminders = false)
        composeRule.setContent { DoselyTheme { DoselyApp(container = container) } }
        openEditScheduleForm(allowed)
        composeRule.onNodeWithTag(ItemFormTags.REMINDERS).performScrollTo().assertIsDisplayed()
        composeRule.waitForIdle()
        waitForTag(ItemFormTags.NOTIFICATIONS_OFF, present = false)

        // Blocked, but the setting is off for this item: still no notice.
        composeRule.onNodeWithTag(ItemFormTags.CANCEL).performScrollTo().performClick()
        waitForTag(ItemDetailsTags.SCREEN)
        composeRule.onNodeWithContentDescription("Back").performClick()
        platform.enabled = false
        openEditScheduleForm(off)
        composeRule.onNodeWithTag(ItemFormTags.REMINDERS).performScrollTo().assertIsDisplayed()
        composeRule.waitForIdle()
        waitForTag(ItemFormTags.NOTIFICATIONS_OFF, present = false)
    }

    @Test
    fun addFormShowsTheNoticeOnceTheFirstScheduleTurnsTheSettingOn() {
        platform.enabled = false
        composeRule.setContent { DoselyTheme { DoselyApp(container = container) } }
        composeRule.onNodeWithTag(TopLevelDestination.MY_ITEMS.tabTestTag).performClick()
        composeRule.waitUntil(5_000) { composeRule.onAllNodesWithText("Add your first item").fetchSemanticsNodes().isNotEmpty() }
        composeRule.onNodeWithText("Add your first item").performClick()
        waitForTag(ItemFormTags.section(FormSection.SCHEDULE))
        composeRule.onNodeWithTag(ItemFormTags.section(FormSection.SCHEDULE)).performScrollTo().performClick()
        waitForTag(ItemFormTags.ADD_TIME)
        // No dose times yet: no Dose reminders switch, so no notice.
        composeRule.onAllNodesWithTag(ItemFormTags.NOTIFICATIONS_OFF).assertCountEquals(0)

        composeRule.onNodeWithTag(ItemFormTags.ADD_TIME).performScrollTo().performClick()
        waitForTag(ItemFormTags.TIME_DIALOG)
        composeRule.onNodeWithTag(ItemFormTags.TIME_CONFIRM).performClick()
        waitForTag(ItemFormTags.REMINDERS)
        // The first schedule turns the setting on by default (AC 2.3.4), so the notice shows.
        waitForTag(ItemFormTags.NOTIFICATIONS_OFF)
        composeRule.onNodeWithText("Notifications are turned off").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(ItemFormTags.OPEN_SETTINGS).performScrollTo().assertIsDisplayed()
    }
}
