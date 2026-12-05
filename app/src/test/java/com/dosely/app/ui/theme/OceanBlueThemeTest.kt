package com.dosely.app.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/** Checks the light color scheme against the Ocean Blue tokens in DESIGN.md section 3.2. */
class OceanBlueThemeTest {

    private val colors = OceanBlueLightColors
    private val baseline = lightColorScheme()

    @Test
    fun primaryTokens() {
        assertEquals(Color(0xFF075985), colors.primary)
        assertEquals(Color(0xFFFFFFFF), colors.onPrimary)
        assertEquals(Color(0xFFD9F0FF), colors.primaryContainer)
        assertEquals(Color(0xFF0B3650), colors.onPrimaryContainer)
    }

    @Test
    fun surfaceAndTextTokens() {
        assertEquals(Color(0xFFF5F9FC), colors.background)
        assertEquals(Color(0xFFFFFFFF), colors.surface)
        assertEquals(Color(0xFF142B3A), colors.onSurface)
        assertEquals(Color(0xFF465D6B), colors.onSurfaceVariant)
    }

    @Test
    fun errorToken() {
        assertEquals(Color(0xFFB42318), colors.error)
    }

    /** Roles that must not fall back to the baseline purple palette. White/black "on" roles may coincide. */
    private val derivedRoles: Map<String, (ColorScheme) -> Color> = mapOf(
        "secondary" to { it.secondary },
        "secondaryContainer" to { it.secondaryContainer },
        "onSecondaryContainer" to { it.onSecondaryContainer },
        "tertiary" to { it.tertiary },
        "tertiaryContainer" to { it.tertiaryContainer },
        "onTertiaryContainer" to { it.onTertiaryContainer },
        "surfaceVariant" to { it.surfaceVariant },
        "onSurfaceVariant" to { it.onSurfaceVariant },
        "surfaceTint" to { it.surfaceTint },
        "inversePrimary" to { it.inversePrimary },
        "inverseSurface" to { it.inverseSurface },
        "inverseOnSurface" to { it.inverseOnSurface },
        "errorContainer" to { it.errorContainer },
        "onErrorContainer" to { it.onErrorContainer },
        "outline" to { it.outline },
        "outlineVariant" to { it.outlineVariant },
        "surfaceBright" to { it.surfaceBright },
        "surfaceDim" to { it.surfaceDim },
        "surfaceContainer" to { it.surfaceContainer },
        "surfaceContainerHigh" to { it.surfaceContainerHigh },
        "surfaceContainerHighest" to { it.surfaceContainerHighest },
        "surfaceContainerLow" to { it.surfaceContainerLow },
        "primaryFixed" to { it.primaryFixed },
        "primaryFixedDim" to { it.primaryFixedDim },
        "onPrimaryFixed" to { it.onPrimaryFixed },
        "onPrimaryFixedVariant" to { it.onPrimaryFixedVariant },
        "secondaryFixed" to { it.secondaryFixed },
        "secondaryFixedDim" to { it.secondaryFixedDim },
        "onSecondaryFixed" to { it.onSecondaryFixed },
        "onSecondaryFixedVariant" to { it.onSecondaryFixedVariant },
        "tertiaryFixed" to { it.tertiaryFixed },
        "tertiaryFixedDim" to { it.tertiaryFixedDim },
        "onTertiaryFixed" to { it.onTertiaryFixed },
        "onTertiaryFixedVariant" to { it.onTertiaryFixedVariant },
    )

    @Test
    fun derivedRolesDoNotFallBackToBaselinePalette() {
        derivedRoles.forEach { (name, role) ->
            assertNotEquals("$name still uses the baseline value", role(baseline), role(colors))
        }
    }

    /**
     * Every color role exposed by ColorScheme, discovered by reflection (Color is an inline class, so each
     * role compiles to a no-arg getter returning the packed `long`, e.g. `getPrimaryFixed-0d7_KjU`).
     * A role added by a future Material 3 version is picked up automatically.
     */
    private fun allColorRoles(scheme: ColorScheme): Map<String, Long> =
        ColorScheme::class.java.methods
            .filter {
                it.parameterCount == 0 &&
                    it.returnType == java.lang.Long.TYPE &&
                    it.name.startsWith("get") &&
                    java.lang.reflect.Modifier.isPublic(it.modifiers) &&
                    !java.lang.reflect.Modifier.isStatic(it.modifiers)
            }
            .associate { method ->
                val role = method.name.removePrefix("get").substringBefore('-').replaceFirstChar { it.lowercase() }
                role to method.invoke(scheme) as Long
            }

    @Test
    fun everyColorRoleDiffersFromBaselineUnlessPureNeutral() {
        val ours = allColorRoles(colors)
        val base = allColorRoles(baseline)
        // material3 1.4.0 exposes 48 roles, including the 12 fixed-accent roles.
        assertTrue("reflection found only ${ours.size} roles: ${ours.keys}", ours.size >= 48)
        assertTrue(ours.keys.containsAll(listOf("primaryFixed", "onTertiaryFixedVariant", "surfaceContainerLowest")))
        // Pure white or black "on"/scrim roles carry no hue, so they may legitimately match the baseline.
        val neutrals = setOf(Color.White.value.toLong(), Color.Black.value.toLong())
        val fallbacks = ours.filter { (role, value) -> value == base.getValue(role) && value !in neutrals }
        assertTrue("roles still using the baseline palette: ${fallbacks.keys}", fallbacks.isEmpty())
    }

    @Test
    fun fixedAccentRoleValuesAndContrast() {
        assertEquals(Color(0xFFD9F0FF), colors.primaryFixed)
        assertEquals(Color(0xFF8DCDFF), colors.primaryFixedDim)
        listOf(
            Triple("primary", listOf(colors.primaryFixed, colors.primaryFixedDim), listOf(colors.onPrimaryFixed, colors.onPrimaryFixedVariant)),
            Triple("secondary", listOf(colors.secondaryFixed, colors.secondaryFixedDim), listOf(colors.onSecondaryFixed, colors.onSecondaryFixedVariant)),
            Triple("tertiary", listOf(colors.tertiaryFixed, colors.tertiaryFixedDim), listOf(colors.onTertiaryFixed, colors.onTertiaryFixedVariant)),
        ).forEach { (family, fills, contents) ->
            fills.forEach { fill ->
                contents.forEach { content ->
                    val ratio = contrast(content, fill)
                    assertTrue("$family fixed $content on $fill contrast $ratio < 4.5", ratio >= 4.5)
                }
            }
            assertTrue(luminance(fills[0]) > luminance(fills[1]))
        }
        listOf(
            colors.primaryFixed, colors.primaryFixedDim, colors.onPrimaryFixed, colors.onPrimaryFixedVariant,
            colors.secondaryFixed, colors.secondaryFixedDim, colors.onSecondaryFixed, colors.onSecondaryFixedVariant,
        ).forEach { color ->
            assertTrue("$color is not blue-tinted", color.blue >= color.red && color.green >= color.red)
        }
    }

    @Test
    fun derivedRoleValues() {
        assertEquals(Color(0xFF3F6177), colors.secondary)
        assertEquals(Color(0xFFFFFFFF), colors.onSecondary)
        assertEquals(Color(0xFF0F766E), colors.tertiary)
        assertEquals(Color(0xFFFFFFFF), colors.onTertiary)
        assertEquals(Color(0xFFE1EBF2), colors.surfaceVariant)
        assertEquals(Color(0xFF6F8796), colors.outline)
        assertEquals(Color(0xFFC3D3DE), colors.outlineVariant)
        assertEquals(Color(0xFFFFFFFF), colors.surfaceContainerLowest)
        assertEquals(colors.background, colors.surfaceContainerLow)
        assertEquals(Color(0xFFFEE4E2), colors.errorContainer)
        assertEquals(Color(0xFF7A271A), colors.onErrorContainer)
        assertEquals(Color(0xFFFFFFFF), colors.onError)
    }

    @Test
    fun surfaceContainerLadderDarkensMonotonically() {
        val ladder = listOf(
            colors.surfaceContainerLowest,
            colors.surfaceContainerLow,
            colors.surfaceContainer,
            colors.surfaceContainerHigh,
            colors.surfaceContainerHighest,
        ).map(::luminance)
        ladder.zipWithNext().forEach { (lighter, darker) -> assertTrue(lighter > darker) }
        assertTrue(luminance(colors.surfaceDim) < luminance(colors.surfaceContainerHighest))
    }

    @Test
    fun surfacesStayInTheBlueFamily() {
        // Blue channel at least as strong as red for every tinted neutral: no purple or warm cast.
        listOf(
            colors.surfaceVariant, colors.outline, colors.outlineVariant, colors.surfaceContainer,
            colors.surfaceContainerHigh, colors.surfaceContainerHighest, colors.surfaceDim,
            colors.secondary, colors.inverseSurface,
        ).forEach { color ->
            assertTrue("$color is not blue-tinted", color.blue >= color.red && color.green >= color.red)
        }
    }

    @Test
    fun textOnRoleContrastMeetsWcagAa() {
        val pairs = listOf(
            "onPrimary/primary" to (colors.onPrimary to colors.primary),
            "onPrimaryContainer/primaryContainer" to (colors.onPrimaryContainer to colors.primaryContainer),
            "onSecondary/secondary" to (colors.onSecondary to colors.secondary),
            "onSecondaryContainer/secondaryContainer" to (colors.onSecondaryContainer to colors.secondaryContainer),
            "onTertiary/tertiary" to (colors.onTertiary to colors.tertiary),
            "onTertiaryContainer/tertiaryContainer" to (colors.onTertiaryContainer to colors.tertiaryContainer),
            "onSurface/surface" to (colors.onSurface to colors.surface),
            "onBackground/background" to (colors.onBackground to colors.background),
            "onSurfaceVariant/surface" to (colors.onSurfaceVariant to colors.surface),
            // Chips, cards and text fields on the darkest container, and dialogs on surfaceContainerHigh.
            "onSurfaceVariant/surfaceContainerHighest" to (colors.onSurfaceVariant to colors.surfaceContainerHighest),
            "onSurface/surfaceContainerHigh" to (colors.onSurface to colors.surfaceContainerHigh),
            "onSurfaceVariant/surfaceContainerHigh" to (colors.onSurfaceVariant to colors.surfaceContainerHigh),
            "primary/surfaceContainerHigh" to (colors.primary to colors.surfaceContainerHigh),
            "onError/error" to (colors.onError to colors.error),
            "onErrorContainer/errorContainer" to (colors.onErrorContainer to colors.errorContainer),
            "error/surface" to (colors.error to colors.surface),
            "error/background" to (colors.error to colors.background),
            "inverseOnSurface/inverseSurface" to (colors.inverseOnSurface to colors.inverseSurface),
            "inversePrimary/inverseSurface" to (colors.inversePrimary to colors.inverseSurface),
        )
        pairs.forEach { (name, pair) ->
            val ratio = contrast(pair.first, pair.second)
            assertTrue("$name contrast $ratio < 4.5", ratio >= 4.5)
        }
    }

    @Test
    fun borderContrastMeetsNonTextMinimum() {
        // OutlinedTextField and unselected FilterChip borders use outline: 3:1 against the surfaces they sit on.
        listOf(colors.surface, colors.background, colors.surfaceContainerHigh).forEach { bg ->
            val ratio = contrast(colors.outline, bg)
            assertTrue("outline contrast $ratio < 3.0 on $bg", ratio >= 3.0)
        }
        // outlineVariant is decorative (card borders, dividers): visible but lighter than outline.
        assertTrue(luminance(colors.outlineVariant) < luminance(colors.surface))
        assertTrue(luminance(colors.outlineVariant) > luminance(colors.outline))
    }

    private fun channel(c: Float): Double =
        if (c <= 0.03928f) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)

    private fun luminance(color: Color): Double =
        0.2126 * channel(color.red) + 0.7152 * channel(color.green) + 0.0722 * channel(color.blue)

    private fun contrast(a: Color, b: Color): Double {
        val la = luminance(a)
        val lb = luminance(b)
        return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
    }
}
