package com.dosely.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp

/** Light-only, static Ocean Blue color scheme. Dynamic color and dark mode are intentionally not used. */
val OceanBlueLightColors = lightColorScheme(
    primary = OceanPrimary,
    onPrimary = OceanOnPrimary,
    primaryContainer = OceanPrimaryContainer,
    onPrimaryContainer = OceanOnPrimaryContainer,
    secondaryContainer = OceanPrimaryContainer,
    onSecondaryContainer = OceanOnPrimaryContainer,
    background = OceanBackground,
    onBackground = OceanOnSurface,
    surface = OceanSurface,
    onSurface = OceanOnSurface,
    onSurfaceVariant = OceanSecondaryText,
    error = OceanError,
)

/** Layout constants from DESIGN.md section 3.2. */
object DoselyDimens {
    val ScreenGutter = 16.dp
    val MinTouchTarget = 48.dp
}

@Composable
fun DoselyTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = OceanBlueLightColors,
        typography = Typography(),
        content = content,
    )
}
