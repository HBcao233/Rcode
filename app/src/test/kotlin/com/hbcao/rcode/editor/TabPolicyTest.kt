package com.hbcao.rcode.editor

import com.hbcao.rcode.state.EditorViewSettings
import org.junit.Assert.assertEquals
import org.junit.Test

/** T-0064: the one policy shared by the bottom-bar and hardware Tab (ADR-0007). */
class TabPolicyTest {
    @Test
    fun softTabsInsertTheConfiguredNumberOfSpaces() {
        for (width in 1..8) {
            assertEquals("width=$width", " ".repeat(width), TabPolicy.text(softTabs = true, tabWidth = width))
        }
    }

    @Test
    fun hardTabsInsertOneTabCharacter() {
        for (width in 1..8) {
            assertEquals("\t", TabPolicy.text(softTabs = false, tabWidth = width))
        }
    }

    @Test
    fun outOfRangeWidthsAreClamped() {
        assertEquals(" ", TabPolicy.text(softTabs = true, tabWidth = 0))
        assertEquals(" ".repeat(8), TabPolicy.text(softTabs = true, tabWidth = 99))
        assertEquals(
            " ",
            TabPolicy.text(softTabs = true, tabWidth = -1),
        )
    }

    @Test
    fun theDefaultMatchesTheCurrentEditorBehaviour() {
        assertEquals("    ", TabPolicy.text(EditorViewSettings.DEFAULT_SOFT_TABS, EditorViewSettings.DEFAULT_TAB_WIDTH))
        assertEquals(4, EditorViewSettings.DEFAULT_TAB_WIDTH)
        assertEquals(true, EditorViewSettings.DEFAULT_SOFT_TABS)
    }
}
