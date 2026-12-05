package com.dosely.app

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dosely.app.ui.navigation.TopLevelDestination
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Step 1 check: the app launches into Today and each main tab opens from the bottom navigation. */
@RunWith(AndroidJUnit4::class)
class MainNavigationTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    private fun assertOnlyTabSelected(selected: TopLevelDestination) {
        TopLevelDestination.entries.forEach { destination ->
            val node = composeRule.onNodeWithTag(destination.tabTestTag)
            node.assertIsDisplayed()
            if (destination == selected) node.assertIsSelected() else node.assertIsNotSelected()
        }
        composeRule.onNodeWithTag(selected.screenTestTag).assertIsDisplayed()
    }

    /** Today reads Room asynchronously; wait for the empty state from WIREFRAMES.md (fresh app data). */
    private fun waitForTodayEmptyState() {
        composeRule.waitUntil(5_000) { composeRule.onAllNodesWithText("No scheduled doses").fetchSemanticsNodes().isNotEmpty() }
        composeRule.onNodeWithText("No scheduled doses").assertIsDisplayed()
    }

    @Test
    fun appLaunchesIntoToday() {
        assertOnlyTabSelected(TopLevelDestination.TODAY)
        waitForTodayEmptyState()
    }

    @Test
    fun eachMainTabOpens() {
        composeRule.onNodeWithTag(TopLevelDestination.MY_ITEMS.tabTestTag).performClick()
        assertOnlyTabSelected(TopLevelDestination.MY_ITEMS)
        composeRule.onNodeWithText("Your personal medicine cabinet").assertIsDisplayed()

        composeRule.onNodeWithTag(TopLevelDestination.REFILLS.tabTestTag).performClick()
        assertOnlyTabSelected(TopLevelDestination.REFILLS)
        // Refills reads Room asynchronously since step 6; wait for its empty state.
        composeRule.waitUntil(5_000) { composeRule.onAllNodesWithText("No supplies tracked").fetchSemanticsNodes().isNotEmpty() }
        composeRule.onNodeWithText("No supplies tracked").assertIsDisplayed()

        composeRule.onNodeWithTag(TopLevelDestination.TODAY.tabTestTag).performClick()
        assertOnlyTabSelected(TopLevelDestination.TODAY)
        waitForTodayEmptyState()
    }

    @Test
    fun goToMyItemsFromEmptyTodayOpensMyItems() {
        waitForTodayEmptyState()
        composeRule.onNodeWithText("Go to My Items").performClick()
        assertOnlyTabSelected(TopLevelDestination.MY_ITEMS)
    }
}
