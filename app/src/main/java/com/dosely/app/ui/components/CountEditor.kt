package com.dosely.app.ui.components

import android.util.Log
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.dosely.app.R
import com.dosely.app.data.StockRepository
import com.dosely.app.data.StockUpdateResult
import com.dosely.app.domain.ItemFormError
import com.dosely.app.domain.ItemFormValidator
import com.dosely.app.domain.WholeNumberParse
import com.dosely.app.ui.items.errorMessage
import com.dosely.app.ui.theme.DoselyDimens
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** An open quick count editor for one item. */
data class CountEditorUi(
    val itemId: Long,
    val itemName: String,
    /** The saved count when the editor opened; the draft starts here. */
    val initialCount: Int,
    val saving: Boolean = false,
    /** The last save attempt failed to write; the editor stays open with the draft. */
    val writeFailed: Boolean = false,
)

/**
 * The quick count editor's state, shared by Item Details and Refills so both save through the one
 * [StockRepository.updateRemainingCount] command (DESIGN.md sections 3.1 and 7).
 */
class CountEditorController(
    private val scope: CoroutineScope,
    private val stock: StockRepository,
) {
    private val _editor = MutableStateFlow<CountEditorUi?>(null)
    val editor: StateFlow<CountEditorUi?> = _editor.asStateFlow()

    fun open(itemId: Long, itemName: String, currentCount: Int) {
        _editor.value = CountEditorUi(itemId, itemName, currentCount)
    }

    fun dismiss() {
        if (_editor.value?.saving != true) _editor.value = null
    }

    fun save(count: Int) {
        val current = _editor.value ?: return
        if (current.saving) return
        _editor.value = current.copy(saving = true, writeFailed = false)
        scope.launch {
            val result = try {
                stock.updateRemainingCount(current.itemId, count)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The transaction rolled back; the saved count is unchanged.
                Log.w(TAG, "Count update failed for item ${current.itemId}", e)
                null
            }
            _editor.update { editor ->
                when (result) {
                    null -> editor?.copy(saving = false, writeFailed = true)
                    // Saved, or the item was deleted or stopped tracking meanwhile: nothing left to edit here.
                    StockUpdateResult.SAVED, StockUpdateResult.NOT_FOUND, StockUpdateResult.NOT_TRACKED -> null
                    // The dialog validates first, so this is only a defensive fallback.
                    StockUpdateResult.INVALID -> editor?.copy(saving = false)
                }
            }
        }
    }

    private companion object {
        const val TAG = "CountEditor"
    }
}

object CountEditorTags {
    const val DIALOG = "count_editor_dialog"
    const val FIELD = "count_editor_field"
    const val DECREASE = "count_editor_decrease"
    const val INCREASE = "count_editor_increase"
    const val SAVE = "count_editor_save"
    const val CANCEL = "count_editor_cancel"
    const val WRITE_ERROR = "count_editor_write_error"
}

const val COUNT_WRITE_FAILED = "Your change wasn't saved. Try again."

/**
 * Quick count editor (WIREFRAMES.md Refills): direct entry, − and +, and Save. Validates a nonnegative whole number
 * within the storage range before calling [onSave] (AC 4.1.1).
 */
@Composable
fun CountEditorDialog(
    editor: CountEditorUi,
    onSave: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    var text by rememberSaveable(editor.itemId) { mutableStateOf(editor.initialCount.toString()) }
    var error by rememberSaveable(editor.itemId) { mutableStateOf<ItemFormError?>(null) }
    val parsed = (ItemFormValidator.parseWholeNumber(text) as? WholeNumberParse.Value)?.value

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Update remaining doses") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(editor.itemName, style = MaterialTheme.typography.titleMedium)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    IconButton(
                        onClick = {
                            text = (parsed!! - 1).toString()
                            error = null
                        },
                        enabled = parsed != null && parsed > 0 && !editor.saving,
                        modifier = Modifier.testTag(CountEditorTags.DECREASE),
                    ) { Icon(painterResource(R.drawable.ic_remove), contentDescription = "Decrease") }
                    OutlinedTextField(
                        value = text,
                        onValueChange = {
                            text = it
                            error = null
                        },
                        label = { Text("Remaining doses") },
                        singleLine = true,
                        isError = error != null,
                        supportingText = error?.let { { Text(errorMessage(it)) } },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier
                            .weight(1f)
                            .testTag(CountEditorTags.FIELD),
                    )
                    IconButton(
                        onClick = {
                            text = (parsed!! + 1).toString()
                            error = null
                        },
                        enabled = parsed != null && parsed < ItemFormValidator.MAX_WHOLE_NUMBER && !editor.saving,
                        modifier = Modifier.testTag(CountEditorTags.INCREASE),
                    ) { Icon(painterResource(R.drawable.ic_add), contentDescription = "Increase") }
                }
                if (editor.writeFailed) {
                    Text(
                        text = COUNT_WRITE_FAILED,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier
                            .semantics { liveRegion = LiveRegionMode.Polite }
                            .testTag(CountEditorTags.WRITE_ERROR),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    when (val result = ItemFormValidator.parseWholeNumber(text)) {
                        is WholeNumberParse.Value -> onSave(result.value)
                        is WholeNumberParse.Error -> error = result.error
                    }
                },
                enabled = !editor.saving,
                modifier = Modifier
                    .heightIn(min = DoselyDimens.MinTouchTarget)
                    .testTag(CountEditorTags.SAVE),
            ) { Text("Save") }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier
                    .heightIn(min = DoselyDimens.MinTouchTarget)
                    .testTag(CountEditorTags.CANCEL),
            ) { Text("Cancel") }
        },
        modifier = Modifier.testTag(CountEditorTags.DIALOG),
    )
}
