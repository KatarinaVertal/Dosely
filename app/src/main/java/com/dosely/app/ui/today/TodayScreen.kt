package com.dosely.app.ui.today

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dosely.app.domain.DoseAction
import com.dosely.app.domain.DoseDisplayStatus
import com.dosely.app.domain.TodayProjection
import com.dosely.app.domain.TodayRow
import com.dosely.app.ui.components.EmptyState
import com.dosely.app.ui.components.TabScreen
import com.dosely.app.ui.components.formatMinuteOfDay
import com.dosely.app.ui.components.is24HourClock
import com.dosely.app.ui.navigation.TopLevelDestination
import com.dosely.app.ui.theme.DoselyDimens
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

object TodayTags {
    const val DATE_STRIP = "today_date_strip"
    const val LIST = "today_list"
    const val EMPTY = "today_empty"
    const val NO_DOSES_ON_DAY = "today_no_doses_on_day"
    const val YESTERDAY_SECTION = "today_yesterday_section"

    /** Strip position 0 is Today, 1..5 the preview dates. */
    fun date(index: Int) = "today_date_$index"
    fun row(doseId: Long) = "today_row_$doseId"
    fun status(doseId: Long) = "today_row_status_$doseId"
    fun outOfStock(doseId: Long) = "today_row_out_of_stock_$doseId"
    fun action(doseId: Long, action: DoseAction) = "today_row_action_${doseId}_${action.name}"
}

private val headerDateFormat = DateTimeFormatter.ofPattern("EEEE, d MMMM", Locale.ENGLISH)
private val chipWeekdayFormat = DateTimeFormatter.ofPattern("EEE", Locale.ENGLISH)
private val originalDateFormat = DateTimeFormatter.ofPattern("EEE, d MMM", Locale.ENGLISH)

fun todayHeaderDate(date: LocalDate): String = date.format(headerDateFormat)

/** Brief message after a dose action's write actually failed (DESIGN.md section 6). */
const val DOSE_ACTION_SAVE_ERROR = "Your change wasn't saved. Try again."

/** One-time notice after a detected time zone change (DESIGN.md section 4.4, SPEC AC 2.3.5). */
const val ZONE_CHANGE_NOTICE = "Your time zone changed. Your dose schedule may have shifted."

@Composable
fun TodayRoute(
    viewModel: TodayViewModel,
    onGoToMyItems: () -> Unit,
    modifier: Modifier = Modifier,
    snackbarHostState: SnackbarHostState? = null,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    // A failed action write shows a short, non-blocking message once; the dose stays as it was. Collecting (rather
    // than keying an effect on the value) keeps marking the failure as shown from cancelling the snackbar itself.
    LaunchedEffect(viewModel, snackbarHostState) {
        if (snackbarHostState == null) return@LaunchedEffect
        viewModel.actionFailure.filterNotNull().collect {
            viewModel.onActionFailureShown()
            snackbarHostState.showSnackbar(DOSE_ACTION_SAVE_ERROR, duration = SnackbarDuration.Short)
        }
    }
    // The time zone change notice: a short snackbar, shown once, the next time Today is shown. It is only queued while
    // the screen is at least STARTED, and the stored flag is cleared only once the host really displays it (not while
    // it waits behind another snackbar, and not while the app is in the background). Leaving earlier cancels the
    // queued request and keeps the flag, so the notice comes back the next time Today is shown. It has no action and
    // does not block the screen.
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(viewModel, snackbarHostState, lifecycleOwner) {
        if (snackbarHostState == null) return@LaunchedEffect
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            viewModel.zoneChangeNoticePending.filter { it }.collect {
                coroutineScope {
                    val markWhenDisplayed = launch {
                        snapshotFlow { snackbarHostState.currentSnackbarData?.visuals?.message }
                            .first { it == ZONE_CHANGE_NOTICE }
                        viewModel.onZoneChangeNoticeShown()
                    }
                    snackbarHostState.showSnackbar(ZONE_CHANGE_NOTICE, duration = SnackbarDuration.Short)
                    markWhenDisplayed.cancel()
                }
            }
        }
    }
    // Re-evaluate the calendar windows on resume and immediately after a device time or zone change
    // (DESIGN.md section 4.4).
    LifecycleResumeEffect(viewModel) {
        viewModel.refresh()
        onPauseOrDispose { }
    }
    TimeChangeEffect(onChange = viewModel::refresh)
    TodayScreen(
        state = state,
        onSelectToday = viewModel::onSelectToday,
        onSelectDate = viewModel::onSelectDate,
        onGoToMyItems = onGoToMyItems,
        onAction = viewModel::onAction,
        modifier = modifier,
    )
}

/** Calls [onChange] while composed whenever the device date, time or time zone changes. */
@Composable
private fun TimeChangeEffect(onChange: () -> Unit) {
    val context = LocalContext.current
    val currentOnChange by rememberUpdatedState(onChange)
    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) = currentOnChange()
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
            addAction(Intent.ACTION_DATE_CHANGED)
        }
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        onDispose { context.unregisterReceiver(receiver) }
    }
}

/**
 * Today tab (WIREFRAMES.md, Today): header with the selected date, the date strip (Today plus five preview dates),
 * chronological dose cards and the Yesterday section. A preview date is read-only. [onAction] receives each card
 * action for the shared dose command; null renders the valid actions disabled.
 */
@Composable
fun TodayScreen(
    state: TodayUiState,
    onSelectToday: () -> Unit,
    onSelectDate: (LocalDate) -> Unit,
    onGoToMyItems: () -> Unit,
    modifier: Modifier = Modifier,
    onAction: ((TodayRow, DoseAction) -> Unit)? = null,
) {
    val projection = state.projection
    TabScreen(
        title = TopLevelDestination.TODAY.label,
        subtitle = projection?.let { todayHeaderDate(it.selectedDate) },
        modifier = modifier.testTag(TopLevelDestination.TODAY.screenTestTag),
    ) {
        if (projection == null) return@TabScreen
        // The mini calendar is always shown, Today selected on entry (WIREFRAMES.md), also without any dose. The empty
        // state sits below it while Today is selected; another day shows that day's own "no doses" text.
        DateStrip(projection = projection, onSelectToday = onSelectToday, onSelectDate = onSelectDate)
        if (!projection.hasAnyDoses && !projection.isPreview) {
            EmptyState(
                title = "No scheduled doses",
                message = "Add an item with a daily schedule to see your upcoming doses here.",
                actionLabel = "Go to My Items",
                onAction = onGoToMyItems,
                modifier = Modifier.testTag(TodayTags.EMPTY),
            )
        } else {
            DoseList(projection = projection, onAction = onAction)
        }
    }
}

@Composable
private fun DateStrip(
    projection: TodayProjection,
    onSelectToday: () -> Unit,
    onSelectDate: (LocalDate) -> Unit,
) {
    LazyRow(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 12.dp)
            .testTag(TodayTags.DATE_STRIP),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(projection.dates.size, key = { projection.dates[it].toString() }) { index ->
            val date = projection.dates[index]
            val label = if (index == 0) "Today" else "${date.format(chipWeekdayFormat)} ${date.dayOfMonth}"
            FilterChip(
                selected = date == projection.selectedDate,
                onClick = { if (index == 0) onSelectToday() else onSelectDate(date) },
                label = { Text(label) },
                modifier = Modifier
                    .heightIn(min = DoselyDimens.MinTouchTarget)
                    .semantics { contentDescription = "$label, ${todayHeaderDate(date)}" }
                    .testTag(TodayTags.date(index)),
            )
        }
    }
}

@Composable
private fun DoseList(projection: TodayProjection, onAction: ((TodayRow, DoseAction) -> Unit)?) {
    LazyColumn(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(TodayTags.LIST),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (projection.rows.isEmpty()) {
            item(key = "no_doses") {
                Text(
                    text = if (projection.isPreview) "No doses scheduled for this day." else "No doses scheduled for today.",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .padding(vertical = 16.dp)
                        .testTag(TodayTags.NO_DOSES_ON_DAY),
                )
            }
        }
        items(projection.rows, key = { "dose_${it.doseId}" }) { row ->
            DoseCard(row = row, showOriginalDate = false, onAction = onAction)
        }
        if (projection.yesterdayRows.isNotEmpty()) {
            item(key = "yesterday_header") {
                Text(
                    text = "Yesterday",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier
                        .padding(top = 16.dp, bottom = 4.dp)
                        .semantics { heading() }
                        .testTag(TodayTags.YESTERDAY_SECTION),
                )
            }
            items(projection.yesterdayRows, key = { "yesterday_${it.doseId}" }) { row ->
                DoseCard(row = row, showOriginalDate = true, onAction = onAction)
            }
        }
    }
}

@Composable
private fun DoseCard(row: TodayRow, showOriginalDate: Boolean, onAction: ((TodayRow, DoseAction) -> Unit)?) {
    val time = formatMinuteOfDay(row.minuteOfDay, is24HourClock())
    OutlinedCard(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(TodayTags.row(row.doseId)),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Column(modifier = Modifier.widthIn(min = 56.dp)) {
                    Text(
                        text = time,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    if (showOriginalDate) {
                        Text(
                            text = row.originalDate.format(originalDateFormat),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = row.itemName,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(
                            text = row.status.label,
                            style = MaterialTheme.typography.labelLarge,
                            color = statusColor(row.status),
                            modifier = Modifier.testTag(TodayTags.status(row.doseId)),
                        )
                        if (row.outOfStock) {
                            Text(
                                text = "Out of stock",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.testTag(TodayTags.outOfStock(row.doseId)),
                            )
                        }
                    }
                }
            }
            if (row.actions.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    row.actions.forEach { action ->
                        OutlinedButton(
                            onClick = { onAction?.invoke(row, action) },
                            enabled = onAction != null,
                            modifier = Modifier
                                .heightIn(min = DoselyDimens.MinTouchTarget)
                                .testTag(TodayTags.action(row.doseId, action)),
                        ) {
                            Text(action.label)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun statusColor(status: DoseDisplayStatus): Color = when (status) {
    DoseDisplayStatus.OVERDUE -> MaterialTheme.colorScheme.error
    DoseDisplayStatus.TAKEN -> MaterialTheme.colorScheme.primary
    DoseDisplayStatus.PENDING, DoseDisplayStatus.MISSED -> MaterialTheme.colorScheme.onSurfaceVariant
}
