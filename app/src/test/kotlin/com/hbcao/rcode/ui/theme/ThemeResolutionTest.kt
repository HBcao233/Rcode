package com.hbcao.rcode.ui.theme

import com.hbcao.rcode.state.ThemeMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T-0050 V3: `ThemeMode` resolution (Q28/Q-T48-7).
 *
 * `SYSTEM` follows the `uiMode` configuration, `LIGHT`/`DARK` force a palette, and an
 * unknown stored value falls back to `SYSTEM` before it ever reaches this function.
 */
class ThemeResolutionTest {
    @Test
    fun `system mode follows the system setting`() {
        assertTrue(resolveDarkTheme(ThemeMode.SYSTEM, systemInDarkTheme = true))
        assertFalse(resolveDarkTheme(ThemeMode.SYSTEM, systemInDarkTheme = false))
    }

    @Test
    fun `light mode ignores a dark system`() {
        assertFalse(resolveDarkTheme(ThemeMode.LIGHT, systemInDarkTheme = true))
        assertFalse(resolveDarkTheme(ThemeMode.LIGHT, systemInDarkTheme = false))
    }

    @Test
    fun `dark mode ignores a light system`() {
        assertTrue(resolveDarkTheme(ThemeMode.DARK, systemInDarkTheme = true))
        assertTrue(resolveDarkTheme(ThemeMode.DARK, systemInDarkTheme = false))
    }

    @Test
    fun `an unknown stored value resolves through the system default`() {
        val fallback = ThemeMode.fromWire("sepia")
        assertEquals(ThemeMode.SYSTEM, fallback)
        assertEquals(resolveDarkTheme(ThemeMode.SYSTEM, true), resolveDarkTheme(fallback, true))
    }
}
