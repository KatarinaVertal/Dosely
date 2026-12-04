package com.dosely.app.ui.today

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import com.dosely.app.ui.components.EmptyState
import com.dosely.app.ui.components.TabScreen
import com.dosely.app.ui.navigation.TopLevelDestination
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Today tab shell. The date strip, dose cards and Yesterday section arrive in step 4;
 * until then the screen shows the header and the empty state from WIREFRAMES.md.
 */
@Composable
fun TodayScreen(
    onGoToMyItems: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val dateLabel = remember {
        LocalDate.now().format(DateTimeFormatter.ofPattern("EEEE, d MMMM", Locale.ENGLISH))
    }
    TabScreen(
        title = TopLevelDestination.TODAY.label,
        subtitle = dateLabel,
        modifier = modifier.testTag(TopLevelDestination.TODAY.screenTestTag),
    ) {
        EmptyState(
            title = "No scheduled doses",
            message = "Add an item with a daily schedule to see your upcoming doses here.",
            actionLabel = "Go to My Items",
            onAction = onGoToMyItems,
        )
    }
}
