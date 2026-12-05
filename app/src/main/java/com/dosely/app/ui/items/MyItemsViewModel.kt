package com.dosely.app.ui.items

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.dosely.app.AppContainer
import com.dosely.app.data.ItemRepository
import com.dosely.app.domain.CategoryFilter
import com.dosely.app.domain.Item
import com.dosely.app.domain.ItemSearch
import com.dosely.app.domain.NextScheduledTime
import com.dosely.app.domain.TimeProvider
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/** Reminder icon state on an item row (AC 1.2.5). No icon without a schedule. */
enum class ReminderIcon { NONE, ON, OFF }

/** Next dose, relative to the current local date. */
data class NextDose(val minuteOfDay: Int, val daysFromToday: Long)

data class ItemRowUi(
    val id: Long,
    val name: String,
    val categoryLabel: String,
    /** Null means the item has no schedule. */
    val nextDose: NextDose?,
    val hasNotes: Boolean,
    val reminderIcon: ReminderIcon,
    /** Shown only when supply tracking is enabled. */
    val remainingCount: Int?,
)

/**
 * Derived list state. The search text itself is not part of it: the search field reads and edits
 * [MyItemsViewModel.searchState] directly, and [rows] are derived from that text separately.
 */
data class MyItemsUiState(
    val loading: Boolean = true,
    val filter: CategoryFilter = CategoryFilter.ALL,
    /** True when no item exists at all (not just no matches). */
    val cabinetEmpty: Boolean = false,
    val rows: List<ItemRowUi> = emptyList(),
)

class MyItemsViewModel(
    repository: ItemRepository,
    private val timeProvider: TimeProvider,
) : ViewModel() {

    /**
     * Search text, owned here and edited synchronously by the search field. The field never waits for the
     * asynchronous row pipeline below, so fast typing cannot be reset to stale text.
     */
    val searchState = TextFieldState()

    private val filter = MutableStateFlow(CategoryFilter.ALL)

    val uiState: StateFlow<MyItemsUiState> = combine(
        repository.observeItems(),
        snapshotFlow { searchState.text.toString() },
        filter,
        minuteTicks(),
    ) { items, query, filter, _ ->
        val visible = ItemSearch.filter(items, query, filter).sortedWith(ItemSearch.cabinetOrder)
        MyItemsUiState(
            loading = false,
            filter = filter,
            cabinetEmpty = items.isEmpty(),
            rows = visible.map { it.toRow() },
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), MyItemsUiState())

    /** Clearing the search keeps the selected category (AC 1.2.4). */
    fun onClearQuery() = searchState.clearText()

    fun onFilterSelect(filter: CategoryFilter) = this.filter.update { filter }

    private fun Item.toRow(): ItemRowUi {
        val now = timeProvider.now()
        val zone = timeProvider.zone()
        val next = NextScheduledTime.resolve(dailyTimes, now, zone)?.let { occurrence ->
            val today = LocalDate.ofInstant(now, zone)
            NextDose(
                minuteOfDay = occurrence.hour * 60 + occurrence.minute,
                daysFromToday = ChronoUnit.DAYS.between(today, occurrence.toLocalDate()),
            )
        }
        return ItemRowUi(
            id = id,
            name = name,
            categoryLabel = category.label,
            nextDose = next,
            hasNotes = hasNotes,
            reminderIcon = when {
                !hasSchedule -> ReminderIcon.NONE
                remindersEnabled -> ReminderIcon.ON
                else -> ReminderIcon.OFF
            },
            remainingCount = if (supplyTrackingEnabled) remainingCount else null,
        )
    }

    /** Re-evaluates the next dose time at each minute boundary. */
    private fun minuteTicks(): Flow<Unit> = flow {
        while (true) {
            emit(Unit)
            val millis = timeProvider.now().toEpochMilli()
            delay(60_000 - millis % 60_000)
        }
    }

    companion object {
        fun factory(container: AppContainer): ViewModelProvider.Factory = viewModelFactory {
            initializer { MyItemsViewModel(container.itemRepository, container.timeProvider) }
        }
    }
}
