package com.dosely.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp

/**
 * Light-only, static Ocean Blue color scheme. Dynamic color and dark mode are intentionally not used.
 * Every role is set explicitly so nothing falls back to the Material baseline (purple) palette.
 */
val OceanBlueLightColors = lightColorScheme(
    primary = OceanPrimary,
    onPrimary = OceanOnPrimary,
    primaryContainer = OceanPrimaryContainer,
    onPrimaryContainer = OceanOnPrimaryContainer,
    inversePrimary = OceanInversePrimary,
    secondary = OceanSecondary,
    onSecondary = OceanOnSecondary,
    secondaryContainer = OceanPrimaryContainer,
    onSecondaryContainer = OceanOnPrimaryContainer,
    tertiary = OceanTertiary,
    onTertiary = OceanOnTertiary,
    tertiaryContainer = OceanTertiaryContainer,
    onTertiaryContainer = OceanOnTertiaryContainer,
    background = OceanBackground,
    onBackground = OceanOnSurface,
    surface = OceanSurface,
    onSurface = OceanOnSurface,
    surfaceVariant = OceanSurfaceVariant,
    onSurfaceVariant = OceanSecondaryText,
    surfaceTint = OceanPrimary,
    inverseSurface = OceanInverseSurface,
    inverseOnSurface = OceanInverseOnSurface,
    error = OceanError,
    onError = OceanOnError,
    errorContainer = OceanErrorContainer,
    onErrorContainer = OceanOnErrorContainer,
    outline = OceanOutline,
    outlineVariant = OceanOutlineVariant,
    scrim = OceanScrim,
    surfaceBright = OceanSurfaceBright,
    surfaceContainer = OceanSurfaceContainer,
    surfaceContainerHigh = OceanSurfaceContainerHigh,
    surfaceContainerHighest = OceanSurfaceContainerHighest,
    surfaceContainerLow = OceanSurfaceContainerLow,
    surfaceContainerLowest = OceanSurfaceContainerLowest,
    surfaceDim = OceanSurfaceDim,
    primaryFixed = OceanPrimaryFixed,
    primaryFixedDim = OceanPrimaryFixedDim,
    onPrimaryFixed = OceanOnPrimaryFixed,
    onPrimaryFixedVariant = OceanOnPrimaryFixedVariant,
    secondaryFixed = OceanSecondaryFixed,
    secondaryFixedDim = OceanSecondaryFixedDim,
    onSecondaryFixed = OceanOnSecondaryFixed,
    onSecondaryFixedVariant = OceanOnSecondaryFixedVariant,
    tertiaryFixed = OceanTertiaryFixed,
    tertiaryFixedDim = OceanTertiaryFixedDim,
    onTertiaryFixed = OceanOnTertiaryFixed,
    onTertiaryFixedVariant = OceanOnTertiaryFixedVariant,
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
