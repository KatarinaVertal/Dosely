package com.dosely.app.ui.refills

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.dosely.app.AppContainer
import com.dosely.app.data.ItemRepository
import com.dosely.app.data.StockRepository
import com.dosely.app.domain.RefillRow
import com.dosely.app.domain.RefillSection
import com.dosely.app.domain.RefillsGrouping
import com.dosely.app.ui.components.CountEditorController
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

data class RefillsUiState(
    val loading: Boolean = true,
    /** Nonempty Low stock, In use and No schedule groups, in that order. Empty when nothing is tracked. */
    val sections: List<RefillSection> = emptyList(),
)

/**
 * Refills (DESIGN.md section 3.1): tracked items grouped and sorted from the saved items, re-emitted after every
 * write, so a count change, a Taken deduction, a tracking toggle or a deletion updates the groups at once.
 */
class RefillsViewModel(
    items: ItemRepository,
    stock: StockRepository,
) : ViewModel() {

    val uiState: StateFlow<RefillsUiState> = items.observeItems()
        .map { RefillsUiState(loading = false, sections = RefillsGrouping.sections(it)) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), RefillsUiState())

    /** The pencil's quick count editor; saves through the shared stock update command. */
    val countEditor = CountEditorController(viewModelScope, stock)

    fun onEditCount(row: RefillRow) = countEditor.open(row.itemId, row.name, row.remainingCount)

    companion object {
        fun factory(container: AppContainer): ViewModelProvider.Factory = viewModelFactory {
            initializer { RefillsViewModel(container.itemRepository, container.stockRepository) }
        }
    }
}
