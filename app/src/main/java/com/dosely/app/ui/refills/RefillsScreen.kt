package com.dosely.app.ui.refills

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
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dosely.app.R
import com.dosely.app.domain.RefillGroup
import com.dosely.app.domain.RefillRow
import com.dosely.app.domain.RefillSection
import com.dosely.app.ui.components.CountEditorDialog
import com.dosely.app.ui.components.CountEditorUi
import com.dosely.app.ui.components.EmptyState
import com.dosely.app.ui.components.TabScreen
import com.dosely.app.ui.items.remainingDosesText
import com.dosely.app.ui.navigation.TopLevelDestination
import com.dosely.app.ui.theme.DoselyDimens

object RefillsTags {
    const val EMPTY = "refills_empty"
    const val LIST = "refills_list"
    fun section(group: RefillGroup) = "refills_section_${group.name}"
    fun row(itemId: Long) = "refills_row_$itemId"
    fun count(itemId: Long) = "refills_count_$itemId"
    fun outOfStock(itemId: Long) = "refills_out_of_stock_$itemId"
    fun edit(itemId: Long) = "refills_edit_$itemId"
}

@Composable
fun RefillsRoute(
    viewModel: RefillsViewModel,
    onOpenItem: (Long) -> Unit,
    onGoToMyItems: () -> Unit,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val editor by viewModel.countEditor.editor.collectAsStateWithLifecycle()
    RefillsScreen(
        state = state,
        editor = editor,
        onOpenItem = onOpenItem,
        onEditCount = viewModel::onEditCount,
        onSaveCount = viewModel.countEditor::save,
        onDismissEditor = viewModel.countEditor::dismiss,
        onGoToMyItems = onGoToMyItems,
    )
}

/**
 * Refills (WIREFRAMES.md): nonempty Low stock, In use and No schedule groups with name and remaining count. Low stock
 * counts are highlighted and a zero count there shows **Out of stock**. A row opens Item Details; the pencil opens the
 * quick count editor.
 */
@Composable
fun RefillsScreen(
    state: RefillsUiState,
    editor: CountEditorUi?,
    onOpenItem: (Long) -> Unit,
    onEditCount: (RefillRow) -> Unit,
    onSaveCount: (Int) -> Unit,
    onDismissEditor: () -> Unit,
    onGoToMyItems: () -> Unit,
    modifier: Modifier = Modifier,
) {
    TabScreen(
        title = TopLevelDestination.REFILLS.label,
        modifier = modifier.testTag(TopLevelDestination.REFILLS.screenTestTag),
    ) {
        when {
            state.loading -> Unit
            state.sections.isEmpty() -> EmptyState(
                title = "No supplies tracked",
                message = "Enable supply tracking for an item to keep track of your remaining doses.",
                actionLabel = "Go to My Items",
                onAction = onGoToMyItems,
                modifier = Modifier.testTag(RefillsTags.EMPTY),
            )
            else -> {
                Spacer(Modifier.size(12.dp))
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .weight(1f)
                        .testTag(RefillsTags.LIST),
                ) {
                    state.sections.forEach { section ->
                        item(key = "header_${section.group.name}") { SectionHeader(section) }
                        items(section.rows, key = { it.itemId }) { row ->
                            RefillCard(row = row, onOpen = { onOpenItem(row.itemId) }, onEdit = { onEditCount(row) })
                        }
                    }
                }
            }
        }
    }
    if (editor != null) {
        CountEditorDialog(editor = editor, onSave = onSaveCount, onDismiss = onDismissEditor)
    }
}

@Composable
private fun SectionHeader(section: RefillSection) {
    Text(
        text = section.group.label,
        style = MaterialTheme.typography.titleMedium,
        color = if (section.group == RefillGroup.LOW_STOCK) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
        modifier = Modifier
            .padding(top = 8.dp)
            .semantics { heading() }
            .testTag(RefillsTags.section(section.group)),
    )
}

@Composable
private fun RefillCard(row: RefillRow, onOpen: () -> Unit, onEdit: () -> Unit) {
    val low = row.group == RefillGroup.LOW_STOCK
    OutlinedCard(
        onClick = onOpen,
        modifier = Modifier
            .fillMaxWidth()
            .testTag(RefillsTags.row(row.itemId)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = DoselyDimens.MinTouchTarget)
                .padding(start = 16.dp, top = 12.dp, bottom = 12.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = row.name,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                // In Low stock the highlighted count and the group heading communicate low stock together.
                Text(
                    text = remainingDosesText(row.remainingCount),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (low) FontWeight.Bold else null,
                    color = if (low) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.testTag(RefillsTags.count(row.itemId)),
                )
                if (row.outOfStock) {
                    Text(
                        text = "Out of stock",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.testTag(RefillsTags.outOfStock(row.itemId)),
                    )
                }
            }
            IconButton(onClick = onEdit, modifier = Modifier.testTag(RefillsTags.edit(row.itemId))) {
                Icon(painterResource(R.drawable.ic_edit), contentDescription = "Edit count for ${row.name}")
            }
        }
    }
}
