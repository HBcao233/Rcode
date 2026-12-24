package com.hbcao.rcode.state

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** Pure-model tests for the persisted settings defaults and clamping. */
class PersistedSettingsTest {
    @Test
    fun defaultsMatchTheCurrentEditorBehaviour() {
        val settings = PersistedSettings()

        assertEquals(EditorViewSettings.DEFAULT_TEXT_SIZE_SP, settings.textSizeSp)
        // The session default and `DEFAULT_LINE_NUMBERS` must not drift apart.
        assertEquals(EditorViewSettings().lineNumbers, settings.lineNumbers)
        assertEquals(true, settings.lineNumbers)
        assertEquals(false, settings.softWrap)
        assertEquals("monospace", settings.fontFamily)
        assertEquals(4, settings.tabWidth)
        assertEquals(true, settings.softTabs)
        assertFalse(settings.showWhitespace)
        assertEquals(ThemeMode.SYSTEM, settings.themeMode)
        assertEquals(1, settings.settingsVersion)
    }

    @Test
    fun textSizeRoundsAndClampsToTheEditorRange() {
        val defaults = PersistedSettings()

        assertEquals(13, defaults.withTextSize(12.6f).textSizeSp)
        assertEquals(12, defaults.withTextSize(12.4f).textSizeSp)
        assertEquals(EditorViewSettings.MIN_TEXT_SIZE_SP, defaults.withTextSize(0f).textSizeSp)
        assertEquals(EditorViewSettings.MIN_TEXT_SIZE_SP, defaults.withTextSize(-100f).textSizeSp)
        assertEquals(EditorViewSettings.MAX_TEXT_SIZE_SP, defaults.withTextSize(100f).textSizeSp)
        assertEquals(EditorViewSettings.DEFAULT_TEXT_SIZE_SP, defaults.withTextSize(Float.NaN).textSizeSp)
    }

    @Test
    fun textSizeChangesKeepTheSameInstanceWhenUnchanged() {
        val settings = PersistedSettings(textSizeSp = 16)

        assertEquals(settings, settings.withTextSize(16.2f))
    }

    @Test
    fun tabWidthIsClampedToTheSupportedRange() {
        val defaults = PersistedSettings()

        assertEquals(PersistedSettings.MIN_TAB_WIDTH, defaults.withTabWidth(0).tabWidth)
        assertEquals(PersistedSettings.MIN_TAB_WIDTH, defaults.withTabWidth(-3).tabWidth)
        assertEquals(PersistedSettings.MAX_TAB_WIDTH, defaults.withTabWidth(9).tabWidth)
        assertEquals(PersistedSettings.MAX_TAB_WIDTH, defaults.withTabWidth(99).tabWidth)
        assertEquals(6, defaults.withTabWidth(6).tabWidth)
    }

    @Test
    fun unknownFontFamiliesFallBackToMonospace() {
        val defaults = PersistedSettings()

        assertEquals("monospace", defaults.withFontFamily("monospace").fontFamily)
        assertEquals("monospace", defaults.withFontFamily("serif").fontFamily)
        assertEquals("monospace", defaults.withFontFamily("").fontFamily)
        assertEquals("monospace", defaults.withFontFamily(null).fontFamily)
    }

    @Test
    fun themeModeMapsKnownWireValuesAndFallsBackForUnknownOnes() {
        assertEquals(ThemeMode.SYSTEM, ThemeMode.fromWire("system"))
        assertEquals(ThemeMode.LIGHT, ThemeMode.fromWire("light"))
        assertEquals(ThemeMode.DARK, ThemeMode.fromWire("dark"))
        assertEquals(ThemeMode.SYSTEM, ThemeMode.fromWire("solarized"))
        assertEquals(ThemeMode.SYSTEM, ThemeMode.fromWire(""))
        assertEquals(ThemeMode.SYSTEM, ThemeMode.fromWire(null))
    }

    @Test
    fun themeWireValuesAreStable() {
        assertEquals(listOf("system", "light", "dark"), ThemeMode.entries.map { it.wireValue })
    }

    @Test
    fun settingsVersionIsReservedAndDefaultsToOne() {
        assertEquals(1, PersistedSettings.SETTINGS_VERSION)
        assertEquals(PersistedSettings.SETTINGS_VERSION, PersistedSettings().settingsVersion)
    }
}
