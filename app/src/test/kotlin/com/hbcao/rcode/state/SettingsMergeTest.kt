package com.hbcao.rcode.state

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * the layer merge is a pure function.
 *
 * The cases pin the order (default → global → session), the normalization
 * (font size, tab width, font family) and the rule that projecting onto
 * [EditorViewSettings] must keep the runtime-only visual-index fields intact.
 */
class SettingsMergeTest {
    @Test
    fun `defaults are used when no layer defines a key`() {
        val merged = SettingsMerge.merge(defaults = PersistedSettings())

        assertEquals(PersistedSettings(), merged)
        assertEquals(PersistedSettings.DEFAULT_TEXT_SIZE_SP, merged.textSizeSp)
        assertTrue(merged.lineNumbers)
        assertFalse(merged.softWrap)
        assertEquals("monospace", merged.fontFamily)
        assertEquals(4, merged.tabWidth)
        assertTrue(merged.softTabs)
        assertTrue(merged.showWhitespace)
        assertEquals(ThemeMode.SYSTEM, merged.themeMode)
    }

    @Test
    fun `global values win over the defaults`() {
        val global =
            PersistedSettings(
                textSizeSp = 20,
                lineNumbers = false,
                softWrap = true,
                fontFamily = "monospace",
                tabWidth = 6,
                softTabs = false,
                showWhitespace = false,
                themeMode = ThemeMode.DARK,
            )

        val merged = SettingsMerge.merge(defaults = PersistedSettings(), global = global)

        assertEquals(global, merged)
        assertFalse(merged.showWhitespace)
    }

    @Test
    fun `session overrides win over global values`() {
        val global =
            PersistedSettings(
                textSizeSp = 20,
                lineNumbers = false,
                softWrap = true,
                tabWidth = 6,
                softTabs = false,
                showWhitespace = false,
            )
        val overrides = SettingsOverrides(textSizeSp = 11, lineNumbers = true, softWrap = false, tabWidth = 2, softTabs = true)

        val merged = SettingsMerge.merge(defaults = PersistedSettings(), global = global, overrides = overrides)

        assertEquals(11, merged.textSizeSp)
        assertTrue(merged.lineNumbers)
        assertFalse(merged.softWrap)
        assertEquals(2, merged.tabWidth)
        assertTrue(merged.softTabs)
        // Keys without a session value still come from the global layer.
        assertEquals(global.fontFamily, merged.fontFamily)
        assertEquals(global.themeMode, merged.themeMode)
        assertFalse(merged.showWhitespace)
    }

    @Test
    fun `an empty override set is exactly the global layer`() {
        val global = PersistedSettings(textSizeSp = 9, lineNumbers = false, softWrap = true, tabWidth = 8, softTabs = false)

        val merged = SettingsMerge.merge(defaults = PersistedSettings(), global = global, overrides = SettingsOverrides())

        assertEquals(global, merged)
    }

    @Test
    fun `out-of-range values fall back to the persisted bounds`() {
        val tooLarge = SettingsMerge.merge(global = PersistedSettings(textSizeSp = 99, tabWidth = 99))
        assertEquals(EditorViewSettings.MAX_TEXT_SIZE_SP, tooLarge.textSizeSp)
        assertEquals(EditorViewSettings.MAX_TAB_WIDTH, tooLarge.tabWidth)

        val tooSmall = SettingsMerge.merge(global = PersistedSettings(textSizeSp = 0, tabWidth = 0))
        assertEquals(EditorViewSettings.MIN_TEXT_SIZE_SP, tooSmall.textSizeSp)
        assertEquals(EditorViewSettings.MIN_TAB_WIDTH, tooSmall.tabWidth)

        // Session values are normalized too, so a bad override cannot leak to the editor.
        val overridden =
            SettingsMerge.merge(
                global = PersistedSettings(),
                overrides = SettingsOverrides(textSizeSp = 200, tabWidth = 0),
            )
        assertEquals(EditorViewSettings.MAX_TEXT_SIZE_SP, overridden.textSizeSp)
        assertEquals(EditorViewSettings.MIN_TAB_WIDTH, overridden.tabWidth)
    }

    @Test
    fun `an unknown font family degrades to monospace`() {
        val merged = SettingsMerge.merge(global = PersistedSettings(fontFamily = "Fira Code"))

        assertEquals(PersistedSettings.DEFAULT_FONT_FAMILY, merged.fontFamily)
    }

    @Test
    fun `projecting onto the editor settings keeps the runtime fields`() {
        val current =
            EditorViewSettings(
                textSizeSp = 14,
                lineNumbers = false,
                softWrap = true,
                wrapColumns = 75,
                wrapBuilding = true,
                tabWidth = 4,
                softTabs = true,
                showWhitespace = false,
                installedTabWidth = 6,
            )
        val merged =
            PersistedSettings(
                textSizeSp = 18,
                lineNumbers = true,
                softWrap = false,
                tabWidth = 3,
                softTabs = false,
                showWhitespace = true,
            )

        val projected = SettingsMerge.applyTo(current, merged)

        assertEquals(18, projected.textSizeSp)
        assertTrue(projected.lineNumbers)
        assertFalse(projected.softWrap)
        assertEquals(3, projected.tabWidth)
        assertFalse(projected.softTabs)
        assertTrue(projected.showWhitespace)
        // Runtime visual-index state belongs to the tab, not to a settings layer.
        assertEquals(75, projected.wrapColumns)
        assertTrue(projected.wrapBuilding)
        assertEquals(6, projected.installedTabWidth)
    }

    @Test
    fun `the projection is idempotent`() {
        val merged = PersistedSettings(textSizeSp = 16, tabWidth = 8)
        val once = SettingsMerge.applyTo(EditorViewSettings(), merged)

        assertEquals(once, SettingsMerge.applyTo(once, merged))
    }
}
