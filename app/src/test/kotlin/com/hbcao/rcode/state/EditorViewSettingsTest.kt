package com.hbcao.rcode.state

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Clamping and the one-point step of the session settings.
 *
 * The settings never touch the document, so everything here is pure state arithmetic.
 */
class EditorViewSettingsTest {
    @Test
    fun `defaults are 14 sp with line numbers on`() {
        val settings = EditorViewSettings()

        assertEquals(14, settings.textSizeSp)
        // 0337fb6 changed the default to on; soft wrap stays off (Q7).
        assertTrue(settings.lineNumbers)
        assertFalse(settings.softWrap)
        assertEquals(0, settings.wrapColumns)
        assertFalse(settings.wrapBuilding)
        assertEquals(EditorViewSettings.DEFAULT_TAB_WIDTH, settings.tabWidth)
        assertEquals(EditorViewSettings.DEFAULT_TAB_WIDTH, settings.installedTabWidth)
        assertEquals(EditorViewSettings.DEFAULT_SOFT_TABS, settings.softTabs)
        assertTrue(settings.showWhitespace)
        assertTrue(settings.canDecreaseTextSize)
        assertTrue(settings.canIncreaseTextSize)
    }

    @Test
    fun `text size is clamped to the supported range`() {
        assertEquals(8, EditorViewSettings().withTextSize(7f).textSizeSp)
        assertEquals(8, EditorViewSettings().withTextSize(-100f).textSizeSp)
        assertEquals(32, EditorViewSettings().withTextSize(33f).textSizeSp)
        assertEquals(32, EditorViewSettings().withTextSize(1000f).textSizeSp)
        assertEquals(14, EditorViewSettings().withTextSize(14f).textSizeSp)
    }

    @Test
    fun `fractional sizes round to the nearest point`() {
        assertEquals(14, EditorViewSettings().withTextSize(14.4f).textSizeSp)
        assertEquals(15, EditorViewSettings().withTextSize(14.6f).textSizeSp)
        assertEquals(9, EditorViewSettings().withTextSize(8.5f).textSizeSp)
    }

    @Test
    fun `stepping changes exactly one point`() {
        val settings = EditorViewSettings(textSizeSp = 14)

        val smaller = settings.decreasedTextSize()
        val larger = settings.increasedTextSize()

        assertEquals(13, smaller.textSizeSp)
        assertEquals(15, larger.textSizeSp)
        assertEquals(14, settings.textSizeSp)
    }

    @Test
    fun `stepping stops at the bounds`() {
        val smallest = EditorViewSettings(textSizeSp = EditorViewSettings.MIN_TEXT_SIZE_SP)
        val largest = EditorViewSettings(textSizeSp = EditorViewSettings.MAX_TEXT_SIZE_SP)

        assertEquals(EditorViewSettings.MIN_TEXT_SIZE_SP, smallest.decreasedTextSize().textSizeSp)
        assertEquals(EditorViewSettings.MAX_TEXT_SIZE_SP, largest.increasedTextSize().textSizeSp)
        assertFalse(smallest.canDecreaseTextSize)
        assertFalse(largest.canIncreaseTextSize)
    }

    @Test
    fun `out of range values are clamped, never stored`() {
        assertEquals(EditorViewSettings.DEFAULT_TEXT_SIZE_SP, EditorViewSettings.normalizeTextSize(Float.NaN))
        assertEquals(8, EditorViewSettings.normalizeTextSize(0f))
        assertEquals(32, EditorViewSettings.normalizeTextSize(99f))
    }

    @Test
    fun `line numbers toggle keeps the font size`() {
        val settings = EditorViewSettings(textSizeSp = 20)

        val visible = settings.withLineNumbers(true)

        assertTrue(visible.lineNumbers)
        assertEquals(20, visible.textSizeSp)
        assertFalse(visible.withLineNumbers(false).lineNumbers)
    }

    @Test
    fun `an unchanged value returns the same instance`() {
        val settings = EditorViewSettings()

        assertTrue(settings === settings.withTextSize(14f))
        assertTrue(settings === settings.withLineNumbers(true))
        assertTrue(settings === settings.withSoftWrap(false))
        assertTrue(settings === settings.withWrapColumns(0))
        assertTrue(settings === settings.withTabWidth(4))
        assertTrue(settings === settings.withSoftTabs(true))
        assertTrue(settings === settings.withInstalledTabWidth(4))
        assertTrue(settings === settings.withShowWhitespace(true))
    }

    @Test
    fun `wrap width changes invalidate the installed columns`() {
        val settings = EditorViewSettings(softWrap = true, wrapColumns = 40)

        assertEquals(40, settings.withWrapColumns(40).wrapColumns)
        assertEquals(20, settings.withWrapColumns(20).wrapColumns)
        assertEquals(0, settings.withWrapColumns(-3).wrapColumns)
    }

    @Test
    fun `a wrap rebuild can be observed by the menu`() {
        val settings = EditorViewSettings().withWrapBuilding(true)

        assertTrue(settings.wrapBuilding)
        assertFalse(settings.withWrapBuilding(false).wrapBuilding)
    }

    @Test
    fun `tab settings clamp to one through eight and keep the other fields`() {
        val settings = EditorViewSettings(textSizeSp = 20)

        assertEquals(1, settings.withTabWidth(0).tabWidth)
        assertEquals(8, settings.withTabWidth(99).tabWidth)
        assertEquals(6, settings.withTabWidth(6).tabWidth)
        assertEquals(20, settings.withTabWidth(6).textSizeSp)
        assertFalse(settings.withSoftTabs(false).softTabs)
    }

    @Test
    fun `show whitespace toggles independently of the other settings`() {
        val settings = EditorViewSettings(textSizeSp = 20)

        val disabled = settings.withShowWhitespace(false)

        assertFalse(disabled.showWhitespace)
        assertTrue(disabled.withShowWhitespace(true).showWhitespace)
        assertEquals(20, disabled.textSizeSp)
        assertEquals(settings.tabWidth, disabled.tabWidth)
    }

    @Test
    fun `installed tab width tracks the Rust index separately from the request`() {
        val requested = EditorViewSettings().withTabWidth(8)

        assertEquals(8, requested.tabWidth)
        assertEquals(4, requested.installedTabWidth)
        assertEquals(8, requested.withInstalledTabWidth(8).installedTabWidth)
        assertEquals(1, requested.withInstalledTabWidth(0).installedTabWidth)
        assertEquals(8, requested.withInstalledTabWidth(99).installedTabWidth)
    }
}
