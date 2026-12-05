package com.dosely.app.ui.items

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dosely.app.R
import com.dosely.app.domain.CategoryFilter
import com.dosely.app.ui.components.EmptyState
import com.dosely.app.ui.components.TabScreen
import com.dosely.app.ui.components.formatMinuteOfDay
import com.dosely.app.ui.components.is24HourClock
import com.dosely.app.ui.navigation.TopLevelDestination
import com.dosely.app.ui.theme.DoselyDimens

object MyItemsTags {
    const val SEARCH = "my_items_search"
    const val CLEAR_SEARCH = "my_items_clear_search"
    const val ADD_ITEM = "my_items_add_item"
    const val ADD_FIRST_ITEM = "my_items_add_first_item"
    const val NO_MATCHES = "my_items_no_matches"
    fun filter(filter: CategoryFilter) = "my_items_filter_${filter.name}"
    fun row(id: Long) = "my_items_row_$id"
}

@Composable
fun MyItemsRoute(
    viewModel: MyItemsViewModel,
    onOpenItem: (Long) -> Unit,
    onAddItem: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    MyItemsScreen(
        state = state,
        searchState = viewModel.searchState,
        onClearQuery = viewModel::onClearQuery,
        onFilterSelect = viewModel::onFilterSelect,
        onOpenItem = onOpenItem,
        onAddItem = onAddItem,
        modifier = modifier,
    )
}

/**
 * My Items tab (WIREFRAMES.md): search, category filters, item cards and the Add item action. The search field
 * reads and edits [searchState] directly; [state] carries only the rows derived from it.
 */
@Composable
fun MyItemsScreen(
    state: MyItemsUiState,
    searchState: TextFieldState,
    onClearQuery: () -> Unit,
    onFilterSelect: (CategoryFilter) -> Unit,
    onOpenItem: (Long) -> Unit,
    onAddItem: () -> Unit,
    modifier: Modifier = Modifier,
) {
    TabScreen(
        title = TopLevelDestination.MY_ITEMS.label,
        subtitle = "Your personal medicine cabinet",
        modifier = modifier.testTag(TopLevelDestination.MY_ITEMS.screenTestTag),
    ) {
        when {
            state.loading -> Unit
            state.cabinetEmpty -> EmptyState(
                title = "Your cabinet is empty",
                message = "Add your medications, supplements or other items to get started.",
                actionLabel = "Add your first item",
                onAction = onAddItem,
                modifier = Modifier.testTag(MyItemsTags.ADD_FIRST_ITEM),
            )
            else -> {
                Spacer(Modifier.size(12.dp))
                SearchField(searchState = searchState, onClear = onClearQuery)
                CategoryFilters(selected = state.filter, onSelect = onFilterSelect)
                if (state.rows.isEmpty()) {
                    Text(
                        text = "No matching items",
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .padding(vertical = 24.dp)
                            .testTag(MyItemsTags.NO_MATCHES),
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(state.rows, key = { it.id }) { row ->
                            ItemCard(row = row, onClick = { onOpenItem(row.id) })
                        }
                    }
                }
                Button(
                    onClick = onAddItem,
                    modifier = Modifier
                        .padding(top = 12.dp)
                        .fillMaxWidth()
                        .heightIn(min = DoselyDimens.MinTouchTarget)
                        .testTag(MyItemsTags.ADD_ITEM),
                ) {
                    Icon(painterResource(R.drawable.ic_add), contentDescription = null)
                    Spacer(Modifier.size(8.dp))
                    Text("Add item")
                }
            }
        }
    }
}

@Composable
private fun SearchField(searchState: TextFieldState, onClear: () -> Unit) {
    OutlinedTextField(
        state = searchState,
        label = { Text("Search items") },
        lineLimits = TextFieldLineLimits.SingleLine,
        leadingIcon = { Icon(painterResource(R.drawable.ic_search), contentDescription = null) },
        trailingIcon = if (searchState.text.isNotEmpty()) {
            {
                IconButton(onClick = onClear, modifier = Modifier.testTag(MyItemsTags.CLEAR_SEARCH)) {
                    Icon(painterResource(R.drawable.ic_close), contentDescription = "Clear search")
                }
            }
        } else {
            null
        },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        modifier = Modifier
            .fillMaxWidth()
            .testTag(MyItemsTags.SEARCH),
    )
}

@Composable
private fun CategoryFilters(selected: CategoryFilter, onSelect: (CategoryFilter) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        CategoryFilter.entries.forEach { filter ->
            FilterChip(
                selected = filter == selected,
                onClick = { onSelect(filter) },
                label = { Text(filter.label) },
                modifier = Modifier
                    .heightIn(min = DoselyDimens.MinTouchTarget)
                    .testTag(MyItemsTags.filter(filter)),
            )
        }
    }
}

@Composable
private fun ItemCard(row: ItemRowUi, onClick: () -> Unit) {
    val is24Hour = is24HourClock()
    val scheduleText = scheduleSummary(row.nextDose, is24Hour)
    OutlinedCard(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .testTag(MyItemsTags.row(row.id)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = DoselyDimens.MinTouchTarget)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = row.name,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = row.categoryLabel,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = scheduleText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                if (row.remainingCount != null) {
                    Text(
                        text = remainingDosesText(row.remainingCount),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (row.hasNotes) {
                    Icon(
                        painter = painterResource(R.drawable.ic_notes),
                        contentDescription = "Has notes",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                when (row.reminderIcon) {
                    ReminderIcon.NONE -> Unit
                    ReminderIcon.ON -> Icon(
                        painter = painterResource(R.drawable.ic_bell),
                        contentDescription = "Dose reminders on",
                        tint = MaterialTheme.colorScheme.primary,
                    )
                    ReminderIcon.OFF -> Icon(
                        painter = painterResource(R.drawable.ic_bell_off),
                        contentDescription = "Dose reminders off",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

fun scheduleSummary(nextDose: NextDose?, is24Hour: Boolean): String {
    if (nextDose == null) return "No schedule"
    val time = formatMinuteOfDay(nextDose.minuteOfDay, is24Hour)
    return when (nextDose.daysFromToday) {
        0L -> "Next dose today at $time"
        1L -> "Next dose tomorrow at $time"
        else -> "Next dose at $time"
    }
}

fun remainingDosesText(count: Int): String = if (count == 1) "1 dose left" else "$count doses left"
