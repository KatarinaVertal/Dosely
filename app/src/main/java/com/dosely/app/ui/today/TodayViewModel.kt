package com.dosely.app.ui.today

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.dosely.app.AppContainer
import com.dosely.app.data.DoseRepository
import com.dosely.app.data.ScheduleSync
import com.dosely.app.data.ZoneChangeNotice
import com.dosely.app.domain.DoseAction
import com.dosely.app.domain.DosePlanner
import com.dosely.app.domain.SavedOccurrence
import com.dosely.app.domain.TimeProvider
import com.dosely.app.domain.TodayProjection
import com.dosely.app.domain.TodayProjector
import com.dosely.app.domain.TodayQueryWindow
import com.dosely.app.domain.TodayRow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.ZoneId

/** Null [projection] means the first Room read has not arrived yet. */
data class TodayUiState(val projection: TodayProjection? = null)

/**
 * Today screen state (DESIGN.md sections 3.1, 4.4 and 5). Streams the saved occurrences from Room and re-projects
 * them with the injected clock and zone:
 * - whenever Room emits (a save, a deletion, a reconciliation),
 * - whenever the selected date changes,
 * - at the projection's [TodayProjection.nextRefreshAt] (Overdue, Undo expiry, local midnight),
 * - on [refresh] (resume, or a system time or zone change).
 *
 * When the projected current date advances while the screen is open, the launch/resume reconciliation runs once
 * so yesterday's recovery fill and the new fifth preview day exist (DESIGN.md section 4.4). It also runs once when
 * the zone changes while the local date stays the same, so future occurrences and scheduled reminder plans follow
 * the new zone while the app stays open (step 8).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TodayViewModel(
    private val doses: DoseRepository,
    private val timeProvider: TimeProvider,
    private val scheduleSync: ScheduleSync?,
    private val zoneChangeNotice: ZoneChangeNotice? = null,
) : ViewModel() {

    /** True while a detected time zone change has not been announced on Today yet (DESIGN.md section 4.4, step 10). */
    val zoneChangeNoticePending: StateFlow<Boolean> = zoneChangeNotice?.pending ?: MutableStateFlow(false).asStateFlow()

    /** The notice was handed to the screen; clears the stored flag so it is not shown again. */
    fun onZoneChangeNoticeShown() {
        // The stored flag is written with commit(); keep that disk write off the main thread.
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) { zoneChangeNotice?.markShown() }
    }

    /** Null follows the current date, including across midnight. A preview date is kept as an absolute date. */
    private val selectedDate = MutableStateFlow<LocalDate?>(null)
    private val refreshRequests = MutableStateFlow(0L)
    private var lastProjectedToday: LocalDate? = null
    private var lastProjectedZone: ZoneId? = null
    private var actionFailures = 0L
    private val _actionFailure = MutableStateFlow<Long?>(null)

    /**
     * A new value each time a dose action's write actually fails, so Today can show a brief message once
     * (DESIGN.md section 6). Stale or no longer eligible requests are not failures. Null once the message was shown.
     */
    val actionFailure: StateFlow<Long?> = _actionFailure.asStateFlow()

    fun onActionFailureShown() {
        _actionFailure.value = null
    }

    val uiState: StateFlow<TodayUiState> = refreshRequests
        .flatMapLatest { queryWindows() }
        .flatMapLatest { window -> doses.observeTodayOccurrences(window) }
        .combine(selectedDate) { occurrences, selected -> occurrences to selected }
        .transformLatest { (occurrences, selected) ->
            while (true) {
                val projection = project(occurrences, selected)
                emit(TodayUiState(projection))
                timeProvider.awaitInstant(projection.nextRefreshAt)
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), TodayUiState())

    /** Selects one of the five preview dates; selecting the current date returns to the live current-day view. */
    fun onSelectDate(date: LocalDate) {
        val today = DosePlanner.today(timeProvider.now(), timeProvider.zone())
        selectedDate.value = if (date == today) null else date
    }

    fun onSelectToday() {
        selectedDate.value = null
    }

    /** Re-reads the clock and zone and re-runs the query (resume, ACTION_TIME_CHANGED, ACTION_TIMEZONE_CHANGED). */
    fun refresh() = refreshRequests.update { it + 1 }

    /**
     * Sends a card action to the shared dose command (DESIGN.md section 6) with the response revision the card was
     * projected from. The command re-validates eligibility with the clock read at execution; a stale or no longer
     * eligible request writes nothing. A committed change re-emits from Room, so the row (or its removal, after an
     * Undo that ends its visibility) shows immediately.
     */
    fun onAction(row: TodayRow, action: DoseAction) {
        viewModelScope.launch {
            try {
                doses.perform(row.doseId, action, row.responseRevision)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The transaction rolled back; the saved dose and stock are unchanged and the row stays as it was.
                Log.w(TAG, "Dose action $action failed for dose ${row.doseId}", e)
                _actionFailure.value = ++actionFailures
            }
        }
    }

    private fun project(occurrences: List<SavedOccurrence>, selected: LocalDate?): TodayProjection {
        val zone = timeProvider.zone()
        val projection = TodayProjector.project(occurrences, timeProvider.now(), zone, selected)
        val previous = lastProjectedToday
        val previousZone = lastProjectedZone
        lastProjectedToday = projection.today
        lastProjectedZone = zone
        // A new local date, or a zone change even on the same date (DESIGN.md section 4.4, finding for step 8):
        // re-projecting alone is not enough, future occurrences and scheduled reminder plans must follow the new zone.
        val dateChanged = previous != null && previous != projection.today
        val zoneChanged = previousZone != null && previousZone != zone
        if ((dateChanged || zoneChanged) && scheduleSync != null) {
            viewModelScope.launch { scheduleSync.run() }
        }
        return projection
    }

    /** The Room query bounds for the current local date, re-emitted when the date (or zone) changes. */
    private fun queryWindows(): Flow<TodayQueryWindow> = flow {
        while (true) {
            val now = timeProvider.now()
            val zone = timeProvider.zone()
            emit(TodayProjector.queryWindow(now, zone))
            timeProvider.awaitInstant(DosePlanner.nextHorizonRefresh(now, zone))
        }
    }.distinctUntilChanged()

    companion object {
        private const val TAG = "TodayViewModel"

        fun factory(container: AppContainer): ViewModelProvider.Factory = viewModelFactory {
            initializer { TodayViewModel(container.doseRepository, container.timeProvider, container.scheduleSync, container.zoneChangeNotice) }
        }
    }
}
