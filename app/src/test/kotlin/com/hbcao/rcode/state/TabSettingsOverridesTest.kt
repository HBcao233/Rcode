package com.hbcao.rcode.state

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T-0049 V1: the per-tab session container.
 *
 * The container is deliberately a plain in-memory map: these tests pin the per-tab
 * isolation, the normalization, and the "clear one key / clear a tab" rules that
 * T-0066 exposes in the UI.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TabSettingsOverridesTest {
    @Test
    fun `a tab without changes has no overrides`() {
        val overrides = TabSettingsOverrides()

        assertEquals(SettingsOverrides(), overrides.of(1L))
        assertTrue(overrides.of(1L).isEmpty)
        assertFalse(overrides.of(1L).isOverridden(SettingsOverrideKey.TEXT_SIZE_SP))
        assertTrue(overrides.overrides.value.isEmpty())
    }

    @Test
    fun `each key is stored per tab and read back`() {
        val overrides = TabSettingsOverrides()

        overrides.setTextSizeSp(1L, 18)
        overrides.setLineNumbers(1L, false)
        overrides.setSoftWrap(1L, true)
        overrides.setTabWidth(1L, 6)
        overrides.setSoftTabs(1L, false)

        val tab1 = overrides.of(1L)
        assertEquals(18, tab1.textSizeSp)
        assertFalse(tab1.lineNumbers!!)
        assertTrue(tab1.softWrap!!)
        assertEquals(6, tab1.tabWidth)
        assertFalse(tab1.softTabs!!)
        assertTrue(tab1.isOverridden(SettingsOverrideKey.TEXT_SIZE_SP))
        assertTrue(tab1.isOverridden(SettingsOverrideKey.LINE_NUMBERS))
        assertTrue(tab1.isOverridden(SettingsOverrideKey.SOFT_WRAP))
        assertTrue(tab1.isOverridden(SettingsOverrideKey.TAB_WIDTH))
        assertTrue(tab1.isOverridden(SettingsOverrideKey.SOFT_TABS))

        // Another tab is untouched: this is the T-0066 isolation requirement.
        assertEquals(SettingsOverrides(), overrides.of(2L))
    }

    @Test
    fun `values are normalized before they are stored`() {
        val overrides = TabSettingsOverrides()

        overrides.setTextSizeSp(1L, 100)
        overrides.setTabWidth(1L, 0)

        assertEquals(EditorViewSettings.MAX_TEXT_SIZE_SP, overrides.of(1L).textSizeSp)
        assertEquals(EditorViewSettings.MIN_TAB_WIDTH, overrides.of(1L).tabWidth)

        overrides.setTextSizeSp(1L, 0)
        overrides.setTabWidth(1L, 9)

        assertEquals(EditorViewSettings.MIN_TEXT_SIZE_SP, overrides.of(1L).textSizeSp)
        assertEquals(EditorViewSettings.MAX_TAB_WIDTH, overrides.of(1L).tabWidth)
    }

    @Test
    fun `clearing one key preserves the others and the tab follows the global layer again`() {
        val overrides = TabSettingsOverrides()
        overrides.setTextSizeSp(1L, 20)
        overrides.setLineNumbers(1L, false)

        overrides.clear(1L, SettingsOverrideKey.TEXT_SIZE_SP)

        val tab = overrides.of(1L)
        assertEquals(null, tab.textSizeSp)
        assertEquals(false, tab.lineNumbers)
        assertFalse(tab.isOverridden(SettingsOverrideKey.TEXT_SIZE_SP))
        assertTrue(tab.isOverridden(SettingsOverrideKey.LINE_NUMBERS))
    }

    @Test
    fun `clearing the last key drops the tab entry`() {
        val overrides = TabSettingsOverrides()
        overrides.setSoftWrap(1L, true)

        overrides.clear(1L, SettingsOverrideKey.SOFT_WRAP)

        assertTrue(overrides.overrides.value.isEmpty())
        assertTrue(overrides.of(1L).isEmpty)
    }

    @Test
    fun `clearing a tab releases all of its overrides`() {
        val overrides = TabSettingsOverrides()
        overrides.setTextSizeSp(1L, 20)
        overrides.setTabWidth(1L, 2)
        overrides.setTabWidth(2L, 8)

        overrides.clear(1L)

        assertTrue(overrides.of(1L).isEmpty)
        assertEquals(8, overrides.of(2L).tabWidth)
        assertEquals(setOf(2L), overrides.overrides.value.keys)
    }

    @Test
    fun `the override flow emits every change`() =
        runTest {
            val overrides = TabSettingsOverrides()
            val emissions = mutableListOf<Map<Long, SettingsOverrides>>()
            // A real collector: the view model re-merges once per emission, so the flow
            // must publish each intermediate state, not only the last one.
            val job =
                launch(UnconfinedTestDispatcher(testScheduler)) {
                    overrides.overrides.collect { emissions += it }
                }

            overrides.setTextSizeSp(1L, 16)
            overrides.setLineNumbers(1L, false)
            overrides.clear(1L, SettingsOverrideKey.TEXT_SIZE_SP)

            job.cancel()

            // The current value plus one emission per change.
            assertEquals(4, emissions.size)
            assertTrue(emissions.first().isEmpty())
            assertEquals(16, emissions[1].getValue(1L).textSizeSp)
            assertEquals(setOf(1L), emissions.last().keys)
            assertNull(emissions.last().getValue(1L).textSizeSp)
            assertFalse(emissions.last().getValue(1L).lineNumbers!!)
        }
}
