package com.dosely.app.ui.items

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import com.dosely.app.ui.components.EmptyState
import com.dosely.app.ui.components.TabScreen
import com.dosely.app.ui.navigation.TopLevelDestination

/**
 * My Items tab shell. Search, category filters, item cards and the Add item form arrive in step 2;
 * until then the screen shows the header and the empty-cabinet copy from WIREFRAMES.md.
 */
@Composable
fun MyItemsScreen(modifier: Modifier = Modifier) {
    TabScreen(
        title = TopLevelDestination.MY_ITEMS.label,
        subtitle = "Your personal medicine cabinet",
        modifier = modifier.testTag(TopLevelDestination.MY_ITEMS.screenTestTag),
    ) {
        EmptyState(
            title = "Your cabinet is empty",
            message = "Add your medications, supplements or other items to get started.",
        )
    }
}
