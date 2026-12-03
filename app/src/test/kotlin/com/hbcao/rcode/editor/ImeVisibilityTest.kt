package com.hbcao.rcode.editor

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for the "keyboard is up" threshold used by the editor and the Compose
 * screen; no window is involved.
 *
 * The screenshot fix relies on this rule to remember whether the keyboard was open
 * when the window lost focus, so a too-small threshold would let a navigation bar count
 * as a keyboard and could reopen the IME on a screenshot.
 */
class ImeVisibilityTest {
    @Test
    fun closedKeyboardIsNotVisible() {
        // The visible frame ends at the bottom of the display.
        assertFalse(ImeVisibility.isVisible(displayHeightPx = 2_400, visibleFrameBottomPx = 2_400))
    }

    @Test
    fun systemBarsDoNotCountAsAKeyboard() {
        // 126 px of status + navigation bars on a 2 400 px display is nothing.
        assertFalse(ImeVisibility.isVisible(displayHeightPx = 2_400, visibleFrameBottomPx = 2_274))
        // Exactly a quarter is still not a keyboard: the rule is strictly greater.
        assertFalse(ImeVisibility.isVisible(displayHeightPx = 2_400, visibleFrameBottomPx = 1_800))
    }

    @Test
    fun keyboardIsVisibleWhenItCoversMoreThanAQuarter() {
        // A typical Gboard is about 40% of the display.
        assertTrue(ImeVisibility.isVisible(displayHeightPx = 2_400, visibleFrameBottomPx = 1_440))
        // One pixel past the threshold already counts.
        assertTrue(ImeVisibility.isVisible(displayHeightPx = 2_400, visibleFrameBottomPx = 1_799))
        // Floating keyboards can be smaller than half the display.
        assertTrue(ImeVisibility.isVisible(displayHeightPx = 2_400, visibleFrameBottomPx = 1_000))
    }

    @Test
    fun unmeasuredWindowNeverReportsAKeyboard() {
        // Before the first layout the display metrics may still be zero.
        assertFalse(ImeVisibility.isVisible(displayHeightPx = 0, visibleFrameBottomPx = 0))
    }
}
