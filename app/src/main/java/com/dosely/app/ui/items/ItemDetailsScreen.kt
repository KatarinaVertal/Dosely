package com.dosely.app.ui.items

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dosely.app.R
import com.dosely.app.domain.Item
import com.dosely.app.domain.StockRules
import com.dosely.app.reminders.AndroidReminderPlatform
import com.dosely.app.ui.components.ChildTopBar
import com.dosely.app.ui.components.CountEditorDialog
import com.dosely.app.ui.components.CountEditorUi
import com.dosely.app.ui.components.formatMinuteOfDay
import com.dosely.app.ui.components.is24HourClock
import com.dosely.app.ui.navigation.FormSection
import com.dosely.app.ui.theme.DoselyDimens

object ItemDetailsTags {
    const val SCREEN = "screen_item_details"
    const val DELETE = "item_details_delete"
    const val DELETE_DIALOG = "item_details_delete_dialog"
    const val CONFIRM_DELETE = "item_details_confirm_delete"
    const val CANCEL_DELETE = "item_details_cancel_delete"
    const val EDIT_ITEM = "item_details_edit_item"
    const val EDIT_SCHEDULE = "item_details_edit_schedule"
    const val EDIT_SUPPLY = "item_details_edit_supply"
    const val UPDATE_COUNT = "item_details_update_count"
    const val REMAINING = "item_details_remaining"
    const val STOCK_STATUS = "item_details_stock_status"
    const val NOTIFICATIONS_OFF = "item_details_notifications_off"
    const val OPEN_SETTINGS = "item_details_open_notification_settings"
}

@Composable
fun ItemDetailsRoute(
    viewModel: ItemDetailsViewModel,
    onBack: () -> Unit,
    onEdit: (FormSection) -> Unit,
    onDeleted: () -> Unit,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val editor by viewModel.countEditor.editor.collectAsStateWithLifecycle()
    val notificationsEnabled by viewModel.notificationsEnabled.collectAsStateWithLifecycle()
    // Refresh the permission state on return from Android settings (DESIGN.md section 8).
    LifecycleResumeEffect(viewModel) {
        viewModel.refreshNotificationAccess()
        onPauseOrDispose { }
    }
    val context = LocalContext.current
    ItemDetailsScreen(
        state = state,
        editor = editor,
        onEditCount = viewModel::onEditCount,
        onSaveCount = viewModel.countEditor::save,
        onDismissEditor = viewModel.countEditor::dismiss,
        onBack = onBack,
        onEdit = onEdit,
        onConfirmDelete = { viewModel.delete(onDeleted) },
        notificationsBlocked = !notificationsEnabled,
        onOpenNotificationSettings = { context.startActivity(AndroidReminderPlatform.notificationSettingsIntent(context)) },
    )
}

/** Item Details (WIREFRAMES.md): saved values, edit actions and Delete item with confirmation. */
@Composable
fun ItemDetailsScreen(
    state: ItemDetailsUiState,
    editor: CountEditorUi?,
    onEditCount: (Item) -> Unit,
    onSaveCount: (Int) -> Unit,
    onDismissEditor: () -> Unit,
    onBack: () -> Unit,
    onEdit: (FormSection) -> Unit,
    onConfirmDelete: () -> Unit,
    notificationsBlocked: Boolean = false,
    onOpenNotificationSettings: () -> Unit = {},
) {
    val item = (state as? ItemDetailsUiState.Loaded)?.item
    if (state is ItemDetailsUiState.Missing) {
        // Deleted elsewhere or a stale link: return to the list it was opened from.
        LaunchedEffect(Unit) { onBack() }
    }
    Scaffold(
        topBar = { ChildTopBar(title = item?.name ?: "", onBack = onBack) },
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        modifier = Modifier.testTag(ItemDetailsTags.SCREEN),
    ) { padding ->
        if (item != null) {
            ItemDetailsContent(
                item = item,
                onEdit = onEdit,
                onEditCount = { onEditCount(item) },
                onConfirmDelete = onConfirmDelete,
                notificationsBlocked = notificationsBlocked,
                onOpenNotificationSettings = onOpenNotificationSettings,
                modifier = Modifier.padding(padding),
            )
        }
    }
    if (editor != null && item != null) {
        CountEditorDialog(editor = editor, onSave = onSaveCount, onDismiss = onDismissEditor)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ItemDetailsContent(
    item: Item,
    onEdit: (FormSection) -> Unit,
    onEditCount: () -> Unit,
    onConfirmDelete: () -> Unit,
    notificationsBlocked: Boolean,
    onOpenNotificationSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var confirmDelete by rememberSaveable { mutableStateOf(false) }
    val is24Hour = is24HourClock()
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(DoselyDimens.ScreenGutter),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        DetailsSection("Basic information") {
            LabeledValue("Category", item.category.label)
            LabeledValue("Notes", item.notes ?: "No notes")
        }
        DetailsSection("Daily schedule") {
            if (item.hasSchedule) {
                LabeledValue("Dose times", item.dailyTimes.joinToString(", ") { formatMinuteOfDay(it, is24Hour) })
                LabeledValue("Dose reminders", if (item.remindersEnabled) "On" else "Off")
                if (item.remindersEnabled && notificationsBlocked) {
                    NotificationsOffNotice(onOpenNotificationSettings)
                }
            } else {
                Text("No schedule", style = MaterialTheme.typography.bodyLarge)
            }
        }
        DetailsSection("Supply tracking") {
            if (item.supplyTrackingEnabled) {
                LabeledValue(
                    "Remaining doses",
                    item.remainingCount?.toString() ?: "",
                    valueModifier = Modifier.testTag(ItemDetailsTags.REMAINING),
                )
                LabeledValue("Low stock threshold", item.lowStockThreshold?.toString() ?: "")
                // Applicable stock status (WIREFRAMES.md Item Details), in text as well as color.
                val status = when {
                    StockRules.isOutOfStock(item.supplyTrackingEnabled, item.hasSchedule, item.remainingCount) -> "Out of stock"
                    StockRules.isLowStock(item) -> "Low stock"
                    else -> null
                }
                if (status != null) {
                    Text(
                        text = status,
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.testTag(ItemDetailsTags.STOCK_STATUS),
                    )
                }
                // Manual count update with the same save command as Refills (DESIGN.md section 3.1).
                OutlinedButton(
                    onClick = onEditCount,
                    modifier = Modifier
                        .heightIn(min = DoselyDimens.MinTouchTarget)
                        .testTag(ItemDetailsTags.UPDATE_COUNT),
                ) { Text("Update count") }
            } else {
                Text("Supply tracking is off", style = MaterialTheme.typography.bodyLarge)
            }
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            OutlinedButton(
                onClick = { onEdit(FormSection.BASIC) },
                modifier = Modifier
                    .heightIn(min = DoselyDimens.MinTouchTarget)
                    .testTag(ItemDetailsTags.EDIT_ITEM),
            ) { Text("Edit item") }
            OutlinedButton(
                onClick = { onEdit(FormSection.SCHEDULE) },
                modifier = Modifier
                    .heightIn(min = DoselyDimens.MinTouchTarget)
                    .testTag(ItemDetailsTags.EDIT_SCHEDULE),
            ) { Text(if (item.hasSchedule) "Edit schedule" else "Add schedule") }
            OutlinedButton(
                onClick = { onEdit(FormSection.SUPPLY) },
                modifier = Modifier
                    .heightIn(min = DoselyDimens.MinTouchTarget)
                    .testTag(ItemDetailsTags.EDIT_SUPPLY),
            ) { Text("Edit supply") }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        TextButton(
            onClick = { confirmDelete = true },
            colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
            modifier = Modifier
                .heightIn(min = DoselyDimens.MinTouchTarget)
                .testTag(ItemDetailsTags.DELETE),
        ) {
            Icon(painterResource(R.drawable.ic_delete), contentDescription = null)
            Spacer(Modifier.size(8.dp))
            Text("Delete item")
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete item?") },
            text = { Text("${item.name} and its schedule, dose records and supply will be removed.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmDelete = false
                        onConfirmDelete()
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier.testTag(ItemDetailsTags.CONFIRM_DELETE),
                ) { Text("Delete") }
            },
            dismissButton = {
                TextButton(
                    onClick = { confirmDelete = false },
                    modifier = Modifier.testTag(ItemDetailsTags.CANCEL_DELETE),
                ) { Text("Cancel") }
            },
            modifier = Modifier.testTag(ItemDetailsTags.DELETE_DIALOG),
        )
    }
}

/**
 * AC 2.3.3: Android blocks Dosely's notifications while this item's dose reminders are on. Shown below the setting,
 * on Item Details and in the Add / Edit form (the tags differ per screen), for as long as both hold; the schedule,
 * statuses and in-app actions are unaffected.
 */
@Composable
internal fun NotificationsOffNotice(
    onOpenSettings: () -> Unit,
    noticeTag: String = ItemDetailsTags.NOTIFICATIONS_OFF,
    buttonTag: String = ItemDetailsTags.OPEN_SETTINGS,
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier.testTag(noticeTag),
    ) {
        Text(
            text = "Notifications are turned off",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.error,
        )
        TextButton(
            onClick = onOpenSettings,
            modifier = Modifier
                .heightIn(min = DoselyDimens.MinTouchTarget)
                .testTag(buttonTag),
        ) { Text("Open settings") }
    }
}

@Composable
private fun DetailsSection(title: String, content: @Composable ColumnScope.() -> Unit) {
    OutlinedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.semantics { heading() },
            )
            content()
        }
    }
}

@Composable
private fun LabeledValue(label: String, value: String, valueModifier: Modifier = Modifier) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface, modifier = valueModifier)
    }
}
