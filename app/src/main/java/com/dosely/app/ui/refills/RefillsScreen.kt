package com.dosely.app.ui.refills

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import com.dosely.app.ui.components.EmptyState
import com.dosely.app.ui.components.TabScreen
import com.dosely.app.ui.navigation.TopLevelDestination

/**
 * Refills tab shell. Low stock / In use / No schedule groups and the count editor arrive in step 6;
 * until then the screen shows the header and the empty state from WIREFRAMES.md.
 */
@Composable
fun RefillsScreen(
    onGoToMyItems: () -> Unit,
    modifier: Modifier = Modifier,
) {
    TabScreen(
        title = TopLevelDestination.REFILLS.label,
        modifier = modifier.testTag(TopLevelDestination.REFILLS.screenTestTag),
    ) {
        EmptyState(
            title = "No supplies tracked",
            message = "Enable supply tracking for an item to keep track of your remaining doses.",
            actionLabel = "Go to My Items",
            onAction = onGoToMyItems,
        )
    }
}
