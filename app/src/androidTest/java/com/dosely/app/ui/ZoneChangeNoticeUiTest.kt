package com.dosely.app.ui

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import com.dosely.app.ui.today.TodayRoute
import com.dosely.app.ui.today.TodayViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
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
import com.dosely.app.data.InMemoryZoneNoticeStore
import com.dosely.app.data.ItemSaveResult
import com.dosely.app.domain.ItemCategory
import com.dosely.app.domain.ItemForm
import com.dosely.app.ui.navigation.TopLevelDestination
import com.dosely.app.ui.theme.DoselyTheme
import com.dosely.app.ui.today.ZONE_CHANGE_NOTICE
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * The one-time time zone change notice on Today (DESIGN.md section 4.4, step 10; SPEC AC 2.3.5; WIREFRAMES.md). The
 * zone is stored outside Room by [InMemoryZoneNoticeStore]; `scheduleSync.run()` stands in for the launch, resume and
 * `ACTION_TIMEZONE_CHANGED` entry points that observe the zone.
 */
@RunWith(AndroidJUnit4::class)
class ZoneChangeNoticeUiTest {

    @get:Rule(order = 0)
    val databaseRule = InMemoryDatabaseRule()

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    private val budapest = ZoneId.of("Europe/Budapest")
    private val tokyo = ZoneId.of("Asia/Tokyo")
    private val clock = FakeTimeProvider(LocalDateTime.parse("2026-12-04T10:00").atZone(budapest).toInstant(), budapest)
    private val store = InMemoryZoneNoticeStore()
    private lateinit var container: AppContainer

    @Before
    fun setUp() {
        container = AppContainer(databaseRule.db, clock, zoneNoticeStore = store)
        runBlocking {
            container.itemRepository.createItem(
                ItemForm(name = "Vitamin D", category = ItemCategory.SUPPLEMENT, dailyTimes = listOf(1200)),
            ) as ItemSaveResult.Saved
        }
    }

    private fun launch() = composeRule.setContent { DoselyTheme { DoselyApp(container = container) } }

    private fun syncEntryPoint() = runBlocking { container.scheduleSync.run() }

    private fun noticeShown() = composeRule.onAllNodesWithText(ZONE_CHANGE_NOTICE).fetchSemanticsNodes().isNotEmpty()

    private fun waitForNotice() = composeRule.waitUntil(5_000) { noticeShown() }

    private fun waitForNoticeToDisappear() = composeRule.waitUntil(15_000) { !noticeShown() }

    @Test
    fun doesNotAppearOnFirstLaunchWhenNoZoneIsStoredYet() {
        syncEntryPoint() // the first launch: only stores the zone
        assertEquals(budapest.id, store.lastZoneId())
        assertFalse(store.noticePending())
        launch()
        composeRule.onNodeWithTag(TopLevelDestination.TODAY.screenTestTag).assertIsDisplayed()
        composeRule.waitForIdle()
        assertFalse(noticeShown())
        syncEntryPoint() // a later resume in the same zone
        composeRule.waitForIdle()
        assertFalse(noticeShown())
    }

    @Test
    fun showsOnceAfterAZoneChangeWhileTodayIsOpenAndDisappearsOnItsOwn() {
        syncEntryPoint()
        launch()
        composeRule.onNodeWithTag(TopLevelDestination.TODAY.screenTestTag).assertIsDisplayed()
        assertFalse(noticeShown())

        clock.zoneId = tokyo // the open Today sees the zone change and reconciles
        waitForNotice()
        composeRule.onNodeWithText(ZONE_CHANGE_NOTICE).assertIsDisplayed()
        composeRule.waitUntil(5_000) { !store.noticePending() } // cleared off the main thread once displayed

        waitForNoticeToDisappear() // no action, no dismissal by the user

        // Not repeated: a resume in the same zone, and leaving and returning to Today.
        syncEntryPoint()
        composeRule.onNodeWithTag(TopLevelDestination.MY_ITEMS.tabTestTag).performClick()
        composeRule.onNodeWithTag(TopLevelDestination.TODAY.tabTestTag).performClick()
        composeRule.onNodeWithTag(TopLevelDestination.TODAY.screenTestTag).assertIsDisplayed()
        composeRule.waitForIdle()
        assertFalse(noticeShown())
    }

    @Test
    fun doesNotBlockTheAppAndSitsAboveTheBottomNavigation() {
        syncEntryPoint()
        launch()
        clock.zoneId = tokyo
        waitForNotice()

        val noticeBottom = composeRule.onNodeWithText(ZONE_CHANGE_NOTICE).fetchSemanticsNode().boundsInRoot.bottom
        val barTop = composeRule.onNodeWithTag(TopLevelDestination.TODAY.tabTestTag).fetchSemanticsNode().boundsInRoot.top
        assertTrue("notice bottom $noticeBottom must not overlap the navigation top $barTop", noticeBottom <= barTop)

        // While it is visible the user can still navigate.
        composeRule.onNodeWithTag(TopLevelDestination.MY_ITEMS.tabTestTag).performClick()
        composeRule.onNodeWithText("Vitamin D").assertIsDisplayed()
    }

    @Test
    fun aZoneChangeDetectedWhileTheAppWasClosedShowsOnTheNextTodayOnly() {
        syncEntryPoint()
        clock.zoneId = tokyo
        syncEntryPoint() // the ACTION_TIMEZONE_CHANGED receiver ran while no screen existed
        assertTrue(store.noticePending())

        launch()
        waitForNotice()
        composeRule.waitUntil(5_000) { !store.noticePending() }
        waitForNoticeToDisappear()
        syncEntryPoint()
        composeRule.waitForIdle()
        assertFalse(noticeShown())
    }

    @Test
    fun aZoneChangeSeenAwayFromTodayShowsTheNextTimeTodayIsShown() {
        syncEntryPoint()
        launch()
        composeRule.onNodeWithTag(TopLevelDestination.MY_ITEMS.tabTestTag).performClick()
        composeRule.onNodeWithText("Vitamin D").assertIsDisplayed()

        clock.zoneId = tokyo
        syncEntryPoint()
        composeRule.waitForIdle()
        assertFalse(noticeShown())
        assertTrue(store.noticePending())

        composeRule.onNodeWithTag(TopLevelDestination.TODAY.tabTestTag).performClick()
        waitForNotice()
        waitForNoticeToDisappear()
    }

    private lateinit var lifecycle: LifecycleRegistry
    private lateinit var hostState: SnackbarHostState

    /** Today alone (no navigation), on a lifecycle the test drives, with a snackbar host the test can also use. */
    private fun launchTodayOnTestLifecycle(initial: Lifecycle.State) {
        hostState = SnackbarHostState()
        val owner = object : LifecycleOwner {
            override val lifecycle: Lifecycle get() = this@ZoneChangeNoticeUiTest.lifecycle
        }
        composeRule.runOnUiThread { lifecycle = LifecycleRegistry.createUnsafe(owner).also { it.currentState = initial } }
        composeRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                DoselyTheme {
                    Scaffold(snackbarHost = { SnackbarHost(hostState) }) { padding ->
                        TodayRoute(
                            viewModel = viewModel(factory = TodayViewModel.factory(container)),
                            onGoToMyItems = {},
                            modifier = Modifier.padding(padding),
                            snackbarHostState = hostState,
                        )
                    }
                }
            }
        }
    }

    private fun setLifecycle(state: Lifecycle.State) = composeRule.runOnUiThread { lifecycle.currentState = state }

    @Test
    fun aZoneChangeWhileTodayIsComposedButNotStartedKeepsTheFlagAndShowsOnceOnReturn() {
        syncEntryPoint()
        launchTodayOnTestLifecycle(Lifecycle.State.CREATED) // composed, but not visible (stopped / in the background)

        clock.zoneId = tokyo
        syncEntryPoint() // the zone change is detected while the screen is not started
        assertTrue(store.noticePending())
        Thread.sleep(1_500)
        composeRule.waitForIdle()
        assertFalse("nothing is shown while not started", noticeShown())
        assertTrue("the flag is not consumed while not started", store.noticePending())

        setLifecycle(Lifecycle.State.RESUMED) // the user comes back
        waitForNotice()
        composeRule.waitUntil(5_000) { !store.noticePending() }
        waitForNoticeToDisappear()

        // Once only: stopping and starting again does not repeat it.
        setLifecycle(Lifecycle.State.CREATED)
        setLifecycle(Lifecycle.State.RESUMED)
        Thread.sleep(1_000)
        composeRule.waitForIdle()
        assertFalse(noticeShown())
    }

    @Test
    fun aNoticeQueuedBehindAnotherSnackbarIsKeptUntilItIsDisplayed() {
        syncEntryPoint()
        launchTodayOnTestLifecycle(Lifecycle.State.RESUMED)
        val other = "Another message"
        val scope = CoroutineScope(Dispatchers.Main)
        val blocker = scope.launch { hostState.showSnackbar(other, duration = SnackbarDuration.Indefinite) }
        composeRule.waitUntil(5_000) { composeRule.onAllNodesWithText(other).fetchSemanticsNodes().isNotEmpty() }

        clock.zoneId = tokyo
        syncEntryPoint()
        Thread.sleep(1_500)
        composeRule.waitForIdle()
        assertFalse("still waiting behind the other message", noticeShown())
        assertTrue("queued, not yet displayed: the flag stays", store.noticePending())

        blocker.cancel() // the other message goes away; Today stayed open
        waitForNotice()
        composeRule.waitUntil(5_000) { !store.noticePending() }
        waitForNoticeToDisappear()
    }

    @Test
    fun aNoticeQueuedBehindAnotherSnackbarSurvivesLeavingTodayBeforeItIsDisplayed() {
        syncEntryPoint()
        launchTodayOnTestLifecycle(Lifecycle.State.RESUMED)
        val scope = CoroutineScope(Dispatchers.Main)
        val blocker = scope.launch { hostState.showSnackbar("Another message", duration = SnackbarDuration.Indefinite) }
        composeRule.waitUntil(5_000) { composeRule.onAllNodesWithText("Another message").fetchSemanticsNodes().isNotEmpty() }
        clock.zoneId = tokyo
        syncEntryPoint()
        Thread.sleep(1_000)

        setLifecycle(Lifecycle.State.CREATED) // leaves Today while the notice is only queued
        composeRule.waitForIdle()
        assertTrue(store.noticePending())
        blocker.cancel()
        composeRule.waitForIdle()
        assertFalse(noticeShown())

        setLifecycle(Lifecycle.State.RESUMED) // Today is shown again
        waitForNotice()
    }
}
