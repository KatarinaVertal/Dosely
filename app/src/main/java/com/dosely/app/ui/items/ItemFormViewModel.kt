package com.dosely.app.ui.items

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.dosely.app.AppContainer
import com.dosely.app.data.ItemRepository
import com.dosely.app.data.ItemSaveResult
import com.dosely.app.data.LowStockPermissionWait
import com.dosely.app.domain.Item
import com.dosely.app.domain.ItemCategory
import com.dosely.app.domain.ItemForm
import com.dosely.app.domain.ItemFormErrors
import com.dosely.app.reminders.NotificationPermissionGate
import com.dosely.app.reminders.ReminderPlatform
import com.dosely.app.ui.navigation.FormSection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ItemFormUiState(
    /** Null in Add mode. */
    val itemId: Long?,
    val loading: Boolean,
    val form: ItemForm = ItemForm(),
    val errors: ItemFormErrors = ItemFormErrors(),
    val expanded: Set<FormSection> = setOf(FormSection.BASIC),
    /** Section opened by the entry point (Add / Edit schedule, Edit supply); scrolled into view once loaded. */
    val focusSection: FormSection? = null,
    val saving: Boolean = false,
    /** Set once the item was saved; the screen then navigates back. */
    val savedItemId: Long? = null,
    /** The edited item no longer exists. */
    val missing: Boolean = false,
    /** Add mode: the trimmed name that matches an existing item; the confirmation dialog is shown while set. */
    val duplicateNamePrompt: String? = null,
    /** The save succeeded and the Android notification permission should now be requested (DESIGN.md section 8). */
    val requestNotificationPermission: Boolean = false,
) {
    val isEdit: Boolean get() = itemId != null
}

/**
 * One draft for the whole Add / Edit form (DESIGN.md section 3.1). Opening or closing a section never
 * changes draft values; Save commits the entire form through [ItemRepository].
 */
class ItemFormViewModel(
    private val itemId: Long?,
    initialSection: FormSection,
    private val repository: ItemRepository,
    private val notificationPermission: NotificationPermissionGate? = null,
    private val platform: ReminderPlatform? = null,
) : ViewModel() {

    private val _notificationsEnabled = MutableStateFlow(platform?.notificationsEnabled() ?: true)

    /** Whether Android allows Dosely's notifications; re-read on every resume, e.g. on return from settings (AC 2.3.3). */
    val notificationsEnabled: StateFlow<Boolean> = _notificationsEnabled.asStateFlow()

    fun refreshNotificationAccess() {
        _notificationsEnabled.value = platform?.notificationsEnabled() ?: true
    }

    private val _uiState = MutableStateFlow(
        ItemFormUiState(
            itemId = itemId,
            loading = itemId != null,
            expanded = setOf(FormSection.BASIC, initialSection),
            focusSection = initialSection.takeIf { it != FormSection.BASIC },
        ),
    )
    val uiState: StateFlow<ItemFormUiState> = _uiState.asStateFlow()

    /** The wait opened by the last save that asks for the notification permission, until handed off or ended. */
    @Volatile private var permissionWait: LowStockPermissionWait? = null

    init {
        if (itemId != null) {
            viewModelScope.launch {
                val item = repository.observeItem(itemId).first()
                _uiState.update {
                    if (item == null) it.copy(loading = false, missing = true)
                    else it.copy(loading = false, form = item.toForm())
                }
            }
        }
    }

    fun onToggleSection(section: FormSection) = _uiState.update {
        it.copy(expanded = if (section in it.expanded) it.expanded - section else it.expanded + section)
    }

    fun onNameChange(name: String) = _uiState.update {
        it.copy(form = it.form.copy(name = name), errors = it.errors.copy(name = null))
    }

    fun onCategorySelect(category: ItemCategory) = _uiState.update {
        it.copy(form = it.form.copy(category = category), errors = it.errors.copy(category = null))
    }

    fun onNotesChange(notes: String) = _uiState.update { it.copy(form = it.form.copy(notes = notes)) }

    fun onAddTime(minuteOfDay: Int) = _uiState.update {
        it.copy(form = it.form.copy(dailyTimes = it.form.dailyTimes + minuteOfDay), errors = it.errors.copy(timeRows = emptyMap()))
    }

    fun onRemoveTime(index: Int) = _uiState.update {
        val times = it.form.dailyTimes.toMutableList().apply { removeAt(index) }
        it.copy(form = it.form.copy(dailyTimes = times), errors = it.errors.copy(timeRows = emptyMap()))
    }

    fun onRemindersChange(enabled: Boolean) = _uiState.update {
        it.copy(form = it.form.copy(remindersEnabled = enabled))
    }

    fun onTrackingChange(enabled: Boolean) = _uiState.update {
        it.copy(
            form = it.form.copy(supplyTrackingEnabled = enabled),
            errors = it.errors.copy(remainingCount = null, lowStockThreshold = null),
        )
    }

    fun onRemainingCountChange(text: String) = _uiState.update {
        it.copy(
            form = it.form.copy(remainingCount = text, remainingCountEdited = true),
            errors = it.errors.copy(remainingCount = null),
        )
    }

    fun onThresholdChange(text: String) = _uiState.update {
        it.copy(
            form = it.form.copy(lowStockThreshold = text, lowStockThresholdEdited = true),
            errors = it.errors.copy(lowStockThreshold = null),
        )
    }

    /** Save item / Save changes. In Add mode a duplicate name first asks for confirmation (AC 1.1.4). */
    fun onSave() = save(requireUniqueName = true)

    /** "Add anyway" in the duplicate name dialog: saves a new, separate item. */
    fun onConfirmDuplicateName() {
        if (_uiState.value.duplicateNamePrompt == null) return
        _uiState.update { it.copy(duplicateNamePrompt = null) }
        save(requireUniqueName = false)
    }

    /** "Cancel" in the duplicate name dialog: closes it and keeps the draft. */
    fun onDismissDuplicateName() = _uiState.update { it.copy(duplicateNamePrompt = null) }

    /**
     * The screen is launching the permission request for this save. The wait is handed to the request, whose answer
     * ends it. Returns false when there is nothing to hand off (no wait, or it already ended).
     */
    fun onPermissionRequestLaunching(): Boolean {
        val wait = permissionWait ?: return false
        permissionWait = null
        notificationPermission?.handOff(wait)
        return true
    }

    /** A wait that was never handed to a request (save failed or cancelled, screen left) blocks its events. */
    private fun abandonPermissionWait() {
        val wait = permissionWait ?: return
        permissionWait = null
        notificationPermission?.abandonWait(wait)
    }

    override fun onCleared() {
        abandonPermissionWait()
    }

    private fun save(requireUniqueName: Boolean) {
        val current = _uiState.value
        if (current.saving || current.loading || current.savedItemId != null || current.duplicateNamePrompt != null) return
        // A saved item that can notify (dose reminders on a schedule, or tracked supply for Low stock) asks for the
        // notification permission if it was never granted. The save opens a wait first, so only the Low stock event this
        // save creates waits for the answer instead of being blocked (DESIGN.md section 7).
        val form = current.form
        val canNotify = (form.dailyTimes.isNotEmpty() && form.remindersEnabled) || form.supplyTrackingEnabled
        val askPermission = canNotify && notificationPermission?.shouldRequestPermission() == true
        val wait = if (askPermission) notificationPermission?.openWait() else null
        permissionWait = wait
        _uiState.update { it.copy(saving = true) }
        viewModelScope.launch {
            val result = try {
                if (itemId == null) {
                    repository.createItem(current.form, requireUniqueName = requireUniqueName, permissionWait = wait)
                } else {
                    repository.updateItem(itemId, current.form, permissionWait = wait)
                }
            } catch (e: CancellationException) {
                // Back while saving: the save may have committed, but no request follows, so its event is blocked.
                abandonPermissionWait()
                throw e
            }
            if (result !is ItemSaveResult.Saved) abandonPermissionWait()
            _uiState.update { state ->
                when (result) {
                    is ItemSaveResult.Saved ->
                        state.copy(saving = false, savedItemId = result.id, requestNotificationPermission = askPermission)
                    // Keep the draft and reveal every section that holds an error.
                    is ItemSaveResult.Invalid -> state.copy(
                        saving = false,
                        errors = result.errors,
                        expanded = state.expanded + result.errors.sections(),
                    )
                    ItemSaveResult.NotFound -> state.copy(saving = false, missing = true)
                    is ItemSaveResult.DuplicateName -> state.copy(
                        saving = false,
                        errors = ItemFormErrors(),
                        duplicateNamePrompt = result.name,
                    )
                }
            }
        }
    }

    companion object {
        fun factory(container: AppContainer, itemId: Long?, initialSection: FormSection): ViewModelProvider.Factory =
            viewModelFactory {
                initializer { ItemFormViewModel(itemId, initialSection, container.itemRepository, container.reminderCoordinator, container.reminderPlatform) }
            }
    }
}

private fun ItemFormErrors.sections(): Set<FormSection> = buildSet {
    if (hasBasicErrors) add(FormSection.BASIC)
    if (hasScheduleErrors) add(FormSection.SCHEDULE)
    if (hasSupplyErrors) add(FormSection.SUPPLY)
}

/**
 * Edit-mode prefill. The reminder toggle shows the saved value once the item has had a schedule;
 * before the first schedule it defaults on (AC 2.3.4). Preserved count and threshold are prefilled
 * even while tracking is off, so turning tracking back on reveals them (AC 4.1.4).
 */
internal fun Item.toForm(): ItemForm = ItemForm(
    name = name,
    category = category,
    notes = notes.orEmpty(),
    dailyTimes = dailyTimes,
    remindersEnabled = if (hasEverHadSchedule) remindersEnabled else true,
    supplyTrackingEnabled = supplyTrackingEnabled,
    remainingCount = remainingCount?.toString().orEmpty(),
    lowStockThreshold = lowStockThreshold?.toString().orEmpty(),
    remainingCountEdited = false,
    lowStockThresholdEdited = false,
)
