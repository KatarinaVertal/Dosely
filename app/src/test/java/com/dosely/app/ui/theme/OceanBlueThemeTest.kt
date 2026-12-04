package com.dosely.app.ui.theme

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Test

/** Checks the light color scheme against the Ocean Blue tokens in DESIGN.md section 3.2. */
class OceanBlueThemeTest {

    private val colors = OceanBlueLightColors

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
}
