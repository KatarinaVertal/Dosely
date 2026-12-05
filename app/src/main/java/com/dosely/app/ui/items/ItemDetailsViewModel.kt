package com.dosely.app.ui.items

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.dosely.app.AppContainer
import com.dosely.app.data.ItemRepository
import com.dosely.app.data.StockRepository
import com.dosely.app.domain.Item
import com.dosely.app.reminders.ReminderPlatform
import com.dosely.app.ui.components.CountEditorController
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

sealed interface ItemDetailsUiState {
    data object Loading : ItemDetailsUiState
    data class Loaded(val item: Item) : ItemDetailsUiState
    /** The item does not exist (for example, it was deleted). */
    data object Missing : ItemDetailsUiState
}

class ItemDetailsViewModel(
    private val itemId: Long,
    private val repository: ItemRepository,
    stock: StockRepository,
    private val platform: ReminderPlatform,
) : ViewModel() {

    private val _notificationsEnabled = MutableStateFlow(platform.notificationsEnabled())

    /** Whether Android allows Dosely's notifications; re-read on every resume, e.g. on return from settings. */
    val notificationsEnabled: StateFlow<Boolean> = _notificationsEnabled.asStateFlow()

    fun refreshNotificationAccess() {
        _notificationsEnabled.value = platform.notificationsEnabled()
    }

    val uiState: StateFlow<ItemDetailsUiState> = repository.observeItem(itemId)
        .map { item -> if (item == null) ItemDetailsUiState.Missing else ItemDetailsUiState.Loaded(item) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ItemDetailsUiState.Loading)

    /** Manual count update from Item Details, through the same stock command as Refills (DESIGN.md section 3.1). */
    val countEditor = CountEditorController(viewModelScope, stock)

    fun onEditCount(item: Item) {
        val count = item.remainingCount ?: return
        if (item.supplyTrackingEnabled) countEditor.open(item.id, item.name, count)
    }

    /** Deletes the item after the user confirmed, then calls [onDeleted]. */
    fun delete(onDeleted: () -> Unit) {
        viewModelScope.launch {
            repository.deleteItem(itemId)
            onDeleted()
        }
    }

    companion object {
        fun factory(container: AppContainer, itemId: Long): ViewModelProvider.Factory = viewModelFactory {
            initializer { ItemDetailsViewModel(itemId, container.itemRepository, container.stockRepository, container.reminderPlatform) }
        }
    }
}
