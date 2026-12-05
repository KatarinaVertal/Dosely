package com.dosely.app.ui.components

import android.text.format.DateFormat
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale

private val formatter24 = DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH)
private val formatter12 = DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH)

/** Follows the device 12/24-hour setting. */
@Composable
fun is24HourClock(): Boolean = DateFormat.is24HourFormat(LocalContext.current)

/** Formats a local wall-clock time stored as minutes after midnight. */
fun formatMinuteOfDay(minuteOfDay: Int, is24Hour: Boolean): String =
    LocalTime.of(minuteOfDay / 60, minuteOfDay % 60).format(if (is24Hour) formatter24 else formatter12)
