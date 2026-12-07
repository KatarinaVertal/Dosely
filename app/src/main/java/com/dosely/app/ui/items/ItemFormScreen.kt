package com.dosely.app.ui.items

import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimeInput
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dosely.app.R
import com.dosely.app.domain.ItemCategory
import com.dosely.app.domain.ItemForm
import com.dosely.app.domain.ItemFormError
import com.dosely.app.domain.ItemFormErrors
import com.dosely.app.reminders.AndroidReminderPlatform
import com.dosely.app.ui.components.ChildTopBar
import com.dosely.app.ui.components.formatMinuteOfDay
import com.dosely.app.ui.components.is24HourClock
import com.dosely.app.ui.navigation.FormSection
import com.dosely.app.ui.theme.DoselyDimens

object ItemFormTags {
    const val SCREEN = "screen_item_form"
    const val NAME = "item_form_name"
    const val NOTES = "item_form_notes"
    const val ADD_TIME = "item_form_add_time"
    const val REMINDERS = "item_form_reminders"
    const val NOTIFICATIONS_OFF = "item_form_notifications_off"
    const val OPEN_SETTINGS = "item_form_open_notification_settings"
    const val TRACKING = "item_form_tracking"
    const val REMAINING = "item_form_remaining"
    const val THRESHOLD = "item_form_threshold"
    const val SAVE = "item_form_save"
    const val CANCEL = "item_form_cancel"
    const val TIME_DIALOG = "item_form_time_dialog"
    const val TIME_CONFIRM = "item_form_time_confirm"
    const val DUPLICATE_DIALOG = "item_form_duplicate_dialog"
    const val DUPLICATE_CANCEL = "item_form_duplicate_cancel"
    const val DUPLICATE_ADD_ANYWAY = "item_form_duplicate_add_anyway"
    fun category(category: ItemCategory) = "item_form_category_${category.name}"
    fun section(section: FormSection) = "item_form_section_${section.name}"
    fun timeRow(index: Int) = "item_form_time_$index"
}

@Composable
fun ItemFormRoute(
    viewModel: ItemFormViewModel,
    onClose: () -> Unit,
    onSaved: (Long) -> Unit,
    onRequestNotificationPermission: () -> Unit = {},
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val notificationsEnabled by viewModel.notificationsEnabled.collectAsStateWithLifecycle()
    // Refresh the permission state on return from Android settings (DESIGN.md section 8).
    LifecycleResumeEffect(viewModel) {
        viewModel.refreshNotificationAccess()
        onPauseOrDispose { }
    }
    val context = LocalContext.current
    LaunchedEffect(state.savedItemId) {
        val id = state.savedItemId ?: return@LaunchedEffect
        // The ViewModel decided before saving whether this save asks for the notification permission (DESIGN.md
        // section 8); the request itself is launched by the activity-scoped launcher in DoselyApp, whose answer ends the
        // wait handed off here. Leaving before this point ends the wait in the ViewModel and blocks its event.
        if (state.requestNotificationPermission && viewModel.onPermissionRequestLaunching()) onRequestNotificationPermission()
        onSaved(id)
    }
    LaunchedEffect(state.missing) { if (state.missing) onClose() }
    ItemFormScreen(
        state = state,
        onClose = onClose,
        onSave = viewModel::onSave,
        onToggleSection = viewModel::onToggleSection,
        onNameChange = viewModel::onNameChange,
        onCategorySelect = viewModel::onCategorySelect,
        onNotesChange = viewModel::onNotesChange,
        onAddTime = viewModel::onAddTime,
        onRemoveTime = viewModel::onRemoveTime,
        onRemindersChange = viewModel::onRemindersChange,
        onTrackingChange = viewModel::onTrackingChange,
        onRemainingCountChange = viewModel::onRemainingCountChange,
        onThresholdChange = viewModel::onThresholdChange,
        onConfirmDuplicateName = viewModel::onConfirmDuplicateName,
        onDismissDuplicateName = viewModel::onDismissDuplicateName,
        notificationsBlocked = !notificationsEnabled,
        onOpenNotificationSettings = { context.startActivity(AndroidReminderPlatform.notificationSettingsIntent(context)) },
    )
}

/** Add Item / Edit Item (WIREFRAMES.md): one scrollable form with three expandable sections. */
@Composable
fun ItemFormScreen(
    state: ItemFormUiState,
    onClose: () -> Unit,
    onSave: () -> Unit,
    onToggleSection: (FormSection) -> Unit,
    onNameChange: (String) -> Unit,
    onCategorySelect: (ItemCategory) -> Unit,
    onNotesChange: (String) -> Unit,
    onAddTime: (Int) -> Unit,
    onRemoveTime: (Int) -> Unit,
    onRemindersChange: (Boolean) -> Unit,
    onTrackingChange: (Boolean) -> Unit,
    onRemainingCountChange: (String) -> Unit,
    onThresholdChange: (String) -> Unit,
    onConfirmDuplicateName: () -> Unit = {},
    onDismissDuplicateName: () -> Unit = {},
    notificationsBlocked: Boolean = false,
    onOpenNotificationSettings: () -> Unit = {},
) {
    state.duplicateNamePrompt?.let { name ->
        DuplicateNameDialog(name = name, onAddAnyway = onConfirmDuplicateName, onCancel = onDismissDuplicateName)
    }
    Scaffold(
        topBar = { ChildTopBar(title = if (state.isEdit) "Edit Item" else "Add Item", onBack = onClose) },
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        modifier = Modifier.testTag(ItemFormTags.SCREEN),
    ) { padding ->
        if (state.loading) return@Scaffold
        val sectionRequesters = remember { FormSection.entries.associateWith { BringIntoViewRequester() } }
        // DESIGN.md 3.1: open with the relevant section in focus. Scroll it into view once per form entry
        // (saved, so returning from a configuration change keeps the user's scroll position).
        var focusApplied by rememberSaveable { mutableStateOf(false) }
        LaunchedEffect(state.focusSection) {
            val target = state.focusSection
            if (target != null && !focusApplied) {
                withFrameNanos { } // wait for the first layout so the section has coordinates
                sectionRequesters.getValue(target).bringIntoView()
                focusApplied = true
            }
        }
        Column(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(DoselyDimens.ScreenGutter),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            FormSectionCard(
                section = FormSection.BASIC,
                title = "Basic information",
                expanded = FormSection.BASIC in state.expanded,
                hasError = state.errors.hasBasicErrors,
                onToggle = onToggleSection,
                bringIntoViewRequester = sectionRequesters.getValue(FormSection.BASIC),
            ) {
                BasicInformation(state.form, state.errors, onNameChange, onCategorySelect, onNotesChange)
            }
            FormSectionCard(
                section = FormSection.SCHEDULE,
                title = "Daily schedule",
                expanded = FormSection.SCHEDULE in state.expanded,
                hasError = state.errors.hasScheduleErrors,
                onToggle = onToggleSection,
                bringIntoViewRequester = sectionRequesters.getValue(FormSection.SCHEDULE),
            ) {
                DailySchedule(
                    state.form, state.errors, onAddTime, onRemoveTime, onRemindersChange, notificationsBlocked, onOpenNotificationSettings,
                )
            }
            FormSectionCard(
                section = FormSection.SUPPLY,
                title = "Supply tracking",
                expanded = FormSection.SUPPLY in state.expanded,
                hasError = state.errors.hasSupplyErrors,
                onToggle = onToggleSection,
                bringIntoViewRequester = sectionRequesters.getValue(FormSection.SUPPLY),
            ) {
                SupplyTracking(state.form, state.errors, onTrackingChange, onRemainingCountChange, onThresholdChange)
            }
            FormActions(isEdit = state.isEdit, saving = state.saving, onCancel = onClose, onSave = onSave)
        }
    }
}

/** WIREFRAMES.md "Duplicate name dialog (Add Item)". Cancel keeps the filled form; Add anyway saves a separate item. */
@Composable
private fun DuplicateNameDialog(name: String, onAddAnyway: () -> Unit, onCancel: () -> Unit) {
    AlertDialog(
        onDismissRequest = onCancel,
        text = { Text(duplicateNameMessage(name)) },
        confirmButton = {
            TextButton(onClick = onAddAnyway, modifier = Modifier.testTag(ItemFormTags.DUPLICATE_ADD_ANYWAY)) {
                Text("Add anyway")
            }
        },
        dismissButton = {
            TextButton(onClick = onCancel, modifier = Modifier.testTag(ItemFormTags.DUPLICATE_CANCEL)) {
                Text("Cancel")
            }
        },
        modifier = Modifier.testTag(ItemFormTags.DUPLICATE_DIALOG),
    )
}

fun duplicateNameMessage(name: String): String = "You already have an item named ‘$name’. Add another one?"

@Composable
private fun FormSectionCard(
    section: FormSection,
    title: String,
    expanded: Boolean,
    hasError: Boolean,
    onToggle: (FormSection) -> Unit,
    bringIntoViewRequester: BringIntoViewRequester,
    content: @Composable ColumnScope.() -> Unit,
) {
    OutlinedCard(
        modifier = Modifier
            .fillMaxWidth()
            .bringIntoViewRequester(bringIntoViewRequester),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = DoselyDimens.MinTouchTarget)
                .clickable(role = Role.Button, onClickLabel = if (expanded) "Collapse" else "Expand") { onToggle(section) }
                .semantics { stateDescription = if (expanded) "Expanded" else "Collapsed" }
                .testTag(ItemFormTags.section(section))
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = if (hasError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .weight(1f)
                    .semantics { heading() },
            )
            Icon(
                painter = painterResource(if (expanded) R.drawable.ic_expand_less else R.drawable.ic_expand_more),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (expanded) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                content = content,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BasicInformation(
    form: ItemForm,
    errors: ItemFormErrors,
    onNameChange: (String) -> Unit,
    onCategorySelect: (ItemCategory) -> Unit,
    onNotesChange: (String) -> Unit,
) {
    OutlinedTextField(
        value = form.name,
        onValueChange = onNameChange,
        label = { Text("Name") },
        singleLine = true,
        isError = errors.name != null,
        supportingText = errors.name?.let { error -> { Text(errorMessage(error)) } },
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
        modifier = Modifier
            .fillMaxWidth()
            .testTag(ItemFormTags.NAME),
    )
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = "Category",
            style = MaterialTheme.typography.labelLarge,
            color = if (errors.category != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .fillMaxWidth()
                .selectableGroup(),
        ) {
            ItemCategory.entries.forEach { category ->
                FilterChip(
                    selected = form.category == category,
                    onClick = { onCategorySelect(category) },
                    label = { Text(category.label) },
                    modifier = Modifier
                        .heightIn(min = DoselyDimens.MinTouchTarget)
                        .semantics { role = Role.RadioButton }
                        .testTag(ItemFormTags.category(category)),
                )
            }
        }
        errors.category?.let { error ->
            Text(
                text = errorMessage(error),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.semantics { error(errorMessage(error)) },
            )
        }
    }
    OutlinedTextField(
        value = form.notes,
        onValueChange = onNotesChange,
        label = { Text("Notes (optional)") },
        minLines = 3,
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
        modifier = Modifier
            .fillMaxWidth()
            .testTag(ItemFormTags.NOTES),
    )
}

@Composable
private fun DailySchedule(
    form: ItemForm,
    errors: ItemFormErrors,
    onAddTime: (Int) -> Unit,
    onRemoveTime: (Int) -> Unit,
    onRemindersChange: (Boolean) -> Unit,
    notificationsBlocked: Boolean,
    onOpenNotificationSettings: () -> Unit,
) {
    val is24Hour = is24HourClock()
    var showPicker by rememberSaveable { mutableStateOf(false) }

    if (form.dailyTimes.isEmpty()) {
        Text("No dose times yet. The item is saved without a schedule.", style = MaterialTheme.typography.bodyMedium)
    }
    form.dailyTimes.forEachIndexed { index, minute ->
        val label = formatMinuteOfDay(minute, is24Hour)
        val error = errors.timeRows[index]
        Column(modifier = Modifier.testTag(ItemFormTags.timeRow(index))) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.titleMedium,
                    color = if (error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = { onRemoveTime(index) }) {
                    Icon(painterResource(R.drawable.ic_close), contentDescription = "Remove $label")
                }
            }
            if (error != null) {
                Text(
                    text = errorMessage(error),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.semantics { error(errorMessage(error)) },
                )
            }
        }
    }
    TextButton(
        onClick = { showPicker = true },
        modifier = Modifier
            .heightIn(min = DoselyDimens.MinTouchTarget)
            .testTag(ItemFormTags.ADD_TIME),
    ) {
        Icon(painterResource(R.drawable.ic_add), contentDescription = null)
        Spacer(Modifier.size(8.dp))
        Text("Add time")
    }
    if (form.dailyTimes.isNotEmpty()) {
        SwitchRow(
            label = "Dose reminders",
            checked = form.remindersEnabled,
            onCheckedChange = onRemindersChange,
            testTag = ItemFormTags.REMINDERS,
        )
        // AC 2.3.3: the same notice as Item Details, below the setting while it is on and Android blocks notifications.
        if (form.remindersEnabled && notificationsBlocked) {
            NotificationsOffNotice(
                onOpenSettings = onOpenNotificationSettings,
                noticeTag = ItemFormTags.NOTIFICATIONS_OFF,
                buttonTag = ItemFormTags.OPEN_SETTINGS,
            )
        }
    }
    if (showPicker) {
        DoseTimePickerDialog(
            initialMinute = suggestedTime(form.dailyTimes),
            is24Hour = is24Hour,
            onConfirm = { minute ->
                showPicker = false
                onAddTime(minute)
            },
            onDismiss = { showPicker = false },
        )
    }
}

/** First time defaults to 08:00; later rows start one hour after the latest draft time. */
private fun suggestedTime(times: List<Int>): Int =
    if (times.isEmpty()) 8 * 60 else (times.max() + 60) % (24 * 60)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DoseTimePickerDialog(
    initialMinute: Int,
    is24Hour: Boolean,
    onConfirm: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val pickerState = rememberTimePickerState(
        initialHour = initialMinute / 60,
        initialMinute = initialMinute % 60,
        is24Hour = is24Hour,
    )
    var keyboardInput by rememberSaveable { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Select time") },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                if (keyboardInput) TimeInput(state = pickerState) else TimePicker(state = pickerState)
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(pickerState.hour * 60 + pickerState.minute) },
                modifier = Modifier.testTag(ItemFormTags.TIME_CONFIRM),
            ) { Text("OK") }
        },
        dismissButton = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = { keyboardInput = !keyboardInput },
                    modifier = Modifier.semantics {
                        contentDescription = if (keyboardInput) "Switch to clock input" else "Switch to text input"
                    },
                ) {
                    Icon(
                        painter = painterResource(if (keyboardInput) R.drawable.ic_schedule else R.drawable.ic_keyboard),
                        contentDescription = null,
                    )
                }
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        },
        modifier = Modifier.testTag(ItemFormTags.TIME_DIALOG),
    )
}

@Composable
private fun SupplyTracking(
    form: ItemForm,
    errors: ItemFormErrors,
    onTrackingChange: (Boolean) -> Unit,
    onRemainingCountChange: (String) -> Unit,
    onThresholdChange: (String) -> Unit,
) {
    SwitchRow(
        label = "Track supply",
        checked = form.supplyTrackingEnabled,
        onCheckedChange = onTrackingChange,
        testTag = ItemFormTags.TRACKING,
    )
    if (form.supplyTrackingEnabled) {
        NumberField(
            label = "Remaining doses",
            value = form.remainingCount,
            error = errors.remainingCount,
            onValueChange = onRemainingCountChange,
            testTag = ItemFormTags.REMAINING,
        )
        NumberField(
            label = "Low stock threshold",
            value = form.lowStockThreshold,
            error = errors.lowStockThreshold,
            onValueChange = onThresholdChange,
            testTag = ItemFormTags.THRESHOLD,
        )
    }
}

@Composable
private fun NumberField(
    label: String,
    value: String,
    error: ItemFormError?,
    onValueChange: (String) -> Unit,
    testTag: String,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        singleLine = true,
        isError = error != null,
        supportingText = error?.let { { Text(errorMessage(it)) } },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = Modifier
            .fillMaxWidth()
            .testTag(testTag),
    )
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit, testTag: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = DoselyDimens.MinTouchTarget)
            .clickable(role = Role.Switch) { onCheckedChange(!checked) }
            .testTag(testTag),
    ) {
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = null)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FormActions(isEdit: Boolean, saving: Boolean, onCancel: () -> Unit, onSave: () -> Unit) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        OutlinedButton(
            onClick = onCancel,
            modifier = Modifier
                .heightIn(min = DoselyDimens.MinTouchTarget)
                .testTag(ItemFormTags.CANCEL),
        ) { Text("Cancel") }
        Button(
            onClick = onSave,
            enabled = !saving,
            modifier = Modifier
                .heightIn(min = DoselyDimens.MinTouchTarget)
                .testTag(ItemFormTags.SAVE),
        ) { Text(if (isEdit) "Save changes" else "Save item") }
    }
}

fun errorMessage(error: ItemFormError): String = when (error) {
    ItemFormError.NAME_BLANK -> "Enter a name"
    ItemFormError.CATEGORY_MISSING -> "Choose a category"
    ItemFormError.TIME_DUPLICATE -> "This time is already in the schedule"
    ItemFormError.TIME_OUT_OF_RANGE -> "Choose a valid time"
    ItemFormError.NUMBER_MISSING -> "Enter a number"
    ItemFormError.NUMBER_NOT_WHOLE -> "Enter a whole number"
    ItemFormError.NUMBER_NEGATIVE -> "Enter 0 or more"
    ItemFormError.NUMBER_TOO_LARGE -> "Enter a number up to ${Int.MAX_VALUE}"
}
