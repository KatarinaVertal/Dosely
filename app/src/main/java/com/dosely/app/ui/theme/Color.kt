package com.dosely.app.ui.theme

import androidx.compose.ui.graphics.Color

// Ocean Blue light tokens (DESIGN.md section 3.2).
val OceanPrimary = Color(0xFF075985)
val OceanOnPrimary = Color(0xFFFFFFFF)
val OceanPrimaryContainer = Color(0xFFD9F0FF)
val OceanOnPrimaryContainer = Color(0xFF0B3650)
val OceanBackground = Color(0xFFF5F9FC)
val OceanSurface = Color(0xFFFFFFFF)
val OceanOnSurface = Color(0xFF142B3A)
val OceanSecondaryText = Color(0xFF465D6B)
val OceanError = Color(0xFFB42318)

// Derived Ocean Blue roles. They replace the Material baseline (purple) defaults so that borders,
// cards, chips, text fields and dialogs stay in the same blue / blue-grey family as the tokens above.

// Secondary: a desaturated ocean blue-grey for less prominent accents.
val OceanSecondary = Color(0xFF3F6177)
val OceanOnSecondary = Color(0xFFFFFFFF)

// Tertiary: a deep teal that sits next to the ocean blue on the color wheel.
val OceanTertiary = Color(0xFF0F766E)
val OceanOnTertiary = Color(0xFFFFFFFF)
val OceanTertiaryContainer = Color(0xFFCCF5EE)
val OceanOnTertiaryContainer = Color(0xFF063F3A)

// Neutral-variant surfaces and outlines (blue-tinted greys).
val OceanSurfaceVariant = Color(0xFFE1EBF2)
val OceanOutline = Color(0xFF6F8796)
val OceanOutlineVariant = Color(0xFFC3D3DE)

// Surface container ladder from lightest to darkest. Lowest is white, Low equals the background.
val OceanSurfaceContainerLowest = Color(0xFFFFFFFF)
val OceanSurfaceContainerLow = Color(0xFFF5F9FC)
val OceanSurfaceContainer = Color(0xFFEEF4F8)
val OceanSurfaceContainerHigh = Color(0xFFE8F0F5)
val OceanSurfaceContainerHighest = Color(0xFFE1EBF2)
val OceanSurfaceDim = Color(0xFFD5E0E8)
val OceanSurfaceBright = Color(0xFFFFFFFF)

// Inverse roles (snackbars and similar).
val OceanInverseSurface = Color(0xFF29404F)
val OceanInverseOnSurface = Color(0xFFEAF2F7)
val OceanInversePrimary = Color(0xFF8DCDFF)

// Error family derived from the error token.
val OceanOnError = Color(0xFFFFFFFF)
val OceanErrorContainer = Color(0xFFFEE4E2)
val OceanOnErrorContainer = Color(0xFF7A271A)

val OceanScrim = Color(0xFF000000)

// Fixed accent roles (same in light and dark; this app is light-only). Tone 90 / 80 fills with
// tone 10 / 30 content colors from the primary, secondary and tertiary Ocean Blue families.
val OceanPrimaryFixed = Color(0xFFD9F0FF)
val OceanPrimaryFixedDim = Color(0xFF8DCDFF)
val OceanOnPrimaryFixed = Color(0xFF001E30)
val OceanOnPrimaryFixedVariant = Color(0xFF0A4A6E)

val OceanSecondaryFixed = Color(0xFFD3E5F2)
val OceanSecondaryFixedDim = Color(0xFFB7C9D6)
val OceanOnSecondaryFixed = Color(0xFF0B1D29)
val OceanOnSecondaryFixedVariant = Color(0xFF2F4A5C)

val OceanTertiaryFixed = Color(0xFFCCF5EE)
val OceanTertiaryFixedDim = Color(0xFF8FD9CC)
val OceanOnTertiaryFixed = Color(0xFF00201C)
val OceanOnTertiaryFixedVariant = Color(0xFF0A524C)
