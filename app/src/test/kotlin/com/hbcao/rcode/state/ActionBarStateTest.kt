package com.hbcao.rcode.state

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure modifier-key state machine behind the bottom action bar (T-0028).
 *
 * Covers the questions in the task file: independent toggles (Q-T28-1), release on
 * another bottom-bar button (Q-T28-2), and Ctrl-only release on editor input
 * (Q-T28-7). No Android class is involved, so this runs as a JVM unit test.
 */
class ActionBarStateTest {
    @Test
    fun `ctrl toggles on and off`() {
        val on = ActionBarState().toggledCtrl()
        assertTrue(on.ctrlActive)
        assertFalse(on.shiftActive)

        val off = on.toggledCtrl()
        assertFalse(off.ctrlActive)
        assertFalse(off.shiftActive)
    }

    @Test
    fun `shift toggles on and off`() {
        val on = ActionBarState().toggledShift()
        assertTrue(on.shiftActive)
        assertFalse(on.ctrlActive)

        assertFalse(on.toggledShift().shiftActive)
    }

    @Test
    fun `ctrl and shift are independent toggles`() {
        val both = ActionBarState().toggledCtrl().toggledShift()

        assertTrue(both.ctrlActive)
        assertTrue(both.shiftActive)
        // Toggling one off leaves the other alone (Q-T28-1).
        assertTrue(both.toggledCtrl().shiftActive)
        assertTrue(both.toggledShift().ctrlActive)
    }

    @Test
    fun `another bottom bar button releases both modifiers`() {
        val both = ActionBarState(ctrlActive = true, shiftActive = true)

        val released = both.otherButtonPressed()

        assertFalse(released.ctrlActive)
        assertFalse(released.shiftActive)
    }

    @Test
    fun `another bottom bar button keeps an already released state`() {
        val idle = ActionBarState()

        assertSame(idle, idle.otherButtonPressed())
    }

    @Test
    fun `editor input releases ctrl and keeps shift`() {
        val both = ActionBarState(ctrlActive = true, shiftActive = true)

        val afterInput = both.editorInputReceived()

        assertFalse(afterInput.ctrlActive)
        assertTrue(afterInput.shiftActive)
    }

    @Test
    fun `editor input leaves the state alone when ctrl is inactive`() {
        val shiftOnly = ActionBarState(shiftActive = true)

        assertSame(shiftOnly, shiftOnly.editorInputReceived())
    }

    @Test
    fun `toggling produces a new state instead of mutating`() {
        val idle = ActionBarState()
        val active = idle.toggledCtrl()

        assertEquals(ActionBarState(), idle)
        assertEquals(ActionBarState(ctrlActive = true), active)
    }
}
