package com.hbcao.rcode.editor

import android.view.KeyEvent
import com.hbcao.rcode.state.ActionBarItemId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** T-0033: which bottom-bar button a hardware key lights (H1–H4). */
class EditorBarHighlightTest {
    @Test
    fun tabLightsTheTabButton() {
        assertEquals(
            ActionBarItemId.Tab,
            EditorKeyCommands.barItemFor(EditorKeyCommand.InsertText(EditorKeyCommands.TAB_TEXT)),
        )
    }

    @Test
    fun bracketCharactersLightTheirBarButtons() {
        assertEquals(
            ActionBarItemId.BraceOpen,
            EditorKeyCommands.barItemFor(EditorKeyCommand.InsertText("{")),
        )
        assertEquals(
            ActionBarItemId.BraceClose,
            EditorKeyCommands.barItemFor(EditorKeyCommand.InsertText("}")),
        )
        assertEquals(
            ActionBarItemId.BracketOpen,
            EditorKeyCommands.barItemFor(EditorKeyCommand.InsertText("[")),
        )
        assertEquals(
            ActionBarItemId.BracketClose,
            EditorKeyCommands.barItemFor(EditorKeyCommand.InsertText("]")),
        )
    }

    @Test
    fun shiftArrowsLightTheArrowTheyMoveTo() {
        assertEquals(
            ActionBarItemId.MoveRight,
            EditorKeyCommands.barItemFor(EditorKeyCommand.MoveHorizontal(delta = 1, extend = true)),
        )
        assertEquals(
            ActionBarItemId.MoveLeft,
            EditorKeyCommands.barItemFor(EditorKeyCommand.MoveHorizontal(delta = -1, extend = true)),
        )
        assertEquals(
            ActionBarItemId.MoveDown,
            EditorKeyCommands.barItemFor(EditorKeyCommand.MoveVertical(deltaLines = 1, extend = true)),
        )
        assertEquals(
            ActionBarItemId.MoveUp,
            EditorKeyCommands.barItemFor(EditorKeyCommand.MoveVertical(deltaLines = -1, extend = true)),
        )
    }

    @Test
    fun plainArrowsLightLookedUpByKeyCode() {
        assertEquals(ActionBarItemId.MoveLeft, EditorKeyCommands.barItemForKeyCode(KeyEvent.KEYCODE_DPAD_LEFT))
        assertEquals(ActionBarItemId.MoveRight, EditorKeyCommands.barItemForKeyCode(KeyEvent.KEYCODE_DPAD_RIGHT))
        assertEquals(ActionBarItemId.MoveUp, EditorKeyCommands.barItemForKeyCode(KeyEvent.KEYCODE_DPAD_UP))
        assertEquals(ActionBarItemId.MoveDown, EditorKeyCommands.barItemForKeyCode(KeyEvent.KEYCODE_DPAD_DOWN))
    }

    @Test
    fun keysWithoutABarButtonStayUnlit() {
        // Letters, digits, parentheses and the other editing keys have no button.
        assertNull(EditorKeyCommands.barItemFor(EditorKeyCommand.InsertText("a")))
        assertNull(EditorKeyCommands.barItemFor(EditorKeyCommand.InsertText("(")))
        // Shortcuts and jumps map to commands but to no bar button.
        assertNull(EditorKeyCommands.barItemFor(EditorKeyCommand.Undo))
        assertNull(EditorKeyCommands.barItemFor(EditorKeyCommand.SelectAll))
        assertNull(
            EditorKeyCommands.barItemFor(
                EditorKeyCommand.GoToLineEdge(edge = LineEdge.Start, extend = false),
            ),
        )

        // Key codes that the view handles through `performEditorKey` but that have no
        // button either.
        assertNull(EditorKeyCommands.barItemForKeyCode(KeyEvent.KEYCODE_ENTER))
        assertNull(EditorKeyCommands.barItemForKeyCode(KeyEvent.KEYCODE_DEL))
        assertNull(EditorKeyCommands.barItemForKeyCode(KeyEvent.KEYCODE_A))
    }

    @Test
    fun everyBarItemTagKeepsTheInstrumentedTestIds() {
        // The `testTag` strings are part of the UI contract; the instrumented tests
        // locate every button by these values.
        assertEquals("row1_0", ActionBarItemId.Ctrl.tag)
        assertEquals("row1_1", ActionBarItemId.Tab.tag)
        assertEquals("row2_0", ActionBarItemId.MoveLeft.tag)
        assertEquals("row2_7", ActionBarItemId.BracketClose.tag)
        assertEquals(
            (0..7).map { "row1_$it" },
            ActionBarItemId.entries.filter { it.tag.startsWith("row1_") }.map { it.tag },
        )
        assertEquals(
            (0..7).map { "row2_$it" },
            ActionBarItemId.entries.filter { it.tag.startsWith("row2_") }.map { it.tag },
        )
    }
}
