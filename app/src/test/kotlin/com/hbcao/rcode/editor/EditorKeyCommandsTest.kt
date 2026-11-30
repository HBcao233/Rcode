package com.hbcao.rcode.editor

import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** T-0029: hardware-key mapping rules (K1, K2, K3, K8, Q-T29-2 … Q-T29-4). */
class EditorKeyCommandsTest {
    private fun stroke(
        keyCode: Int,
        ctrl: Boolean = false,
        shift: Boolean = false,
        alt: Boolean = false,
        meta: Boolean = false,
        unicodeChar: Int = 0,
        repeatCount: Int = 0,
    ) = EditorKeyStroke(
        keyCode = keyCode,
        ctrl = ctrl,
        shift = shift,
        alt = alt,
        meta = meta,
        unicodeChar = unicodeChar,
        repeatCount = repeatCount,
    )

    @Test
    fun printableCharactersBecomeTextInsertions() {
        assertEquals(
            EditorKeyCommand.InsertText("a"),
            EditorKeyCommands.commandFor(stroke(KeyEvent.KEYCODE_A, unicodeChar = 'a'.code)),
        )
        assertEquals(
            EditorKeyCommand.InsertText("Z"),
            EditorKeyCommands.commandFor(stroke(KeyEvent.KEYCODE_Z, shift = true, unicodeChar = 'Z'.code)),
        )
        assertEquals(
            EditorKeyCommand.InsertText("1"),
            EditorKeyCommands.commandFor(stroke(KeyEvent.KEYCODE_1, unicodeChar = '1'.code)),
        )
        assertEquals(
            EditorKeyCommand.InsertText(";"),
            EditorKeyCommands.commandFor(stroke(KeyEvent.KEYCODE_SEMICOLON, unicodeChar = ';'.code)),
        )
        assertEquals(
            EditorKeyCommand.InsertText(" "),
            EditorKeyCommands.commandFor(stroke(KeyEvent.KEYCODE_SPACE, unicodeChar = ' '.code)),
        )
        assertEquals(
            EditorKeyCommand.InsertText("中"),
            EditorKeyCommands.commandFor(stroke(KeyEvent.KEYCODE_UNKNOWN, unicodeChar = '中'.code)),
        )
    }

    @Test
    fun controlCharactersAndCommandModifiersDoNotInsertText() {
        assertNull(EditorKeyCommands.commandFor(stroke(KeyEvent.KEYCODE_B, unicodeChar = 0x02)))
        assertNull(EditorKeyCommands.commandFor(stroke(KeyEvent.KEYCODE_A, unicodeChar = 0x01)))
        assertNull(EditorKeyCommands.commandFor(stroke(KeyEvent.KEYCODE_FORWARD_DEL, unicodeChar = 0x7F)))
        // Ctrl+B is not a shortcut we implement: never fall back to text.
        assertNull(EditorKeyCommands.commandFor(stroke(KeyEvent.KEYCODE_B, ctrl = true, unicodeChar = 0x02)))
        // Meta (Windows/Cmd) combinations belong to the platform.
        assertNull(EditorKeyCommands.commandFor(stroke(KeyEvent.KEYCODE_A, meta = true, unicodeChar = 'a'.code)))
    }

    @Test
    fun altGrStillTypesCharacters() {
        // Android reports AltGr as Ctrl+Alt: layouts such as German need it for '@'.
        assertEquals(
            EditorKeyCommand.InsertText("@"),
            EditorKeyCommands.commandFor(
                stroke(KeyEvent.KEYCODE_2, ctrl = true, alt = true, unicodeChar = '@'.code),
            ),
        )
    }

    @Test
    fun ctrlShortcutsMapToCommands() {
        assertEquals(
            EditorKeyCommand.Undo,
            EditorKeyCommands.commandFor(stroke(KeyEvent.KEYCODE_Z, ctrl = true, unicodeChar = 0x1A)),
        )
        assertEquals(
            EditorKeyCommand.Redo,
            EditorKeyCommands.commandFor(stroke(KeyEvent.KEYCODE_Z, ctrl = true, shift = true, unicodeChar = 0x1A)),
        )
        assertEquals(
            EditorKeyCommand.Redo,
            EditorKeyCommands.commandFor(stroke(KeyEvent.KEYCODE_Y, ctrl = true, unicodeChar = 0x19)),
        )
        assertEquals(
            EditorKeyCommand.Copy,
            EditorKeyCommands.commandFor(stroke(KeyEvent.KEYCODE_C, ctrl = true, unicodeChar = 0x03)),
        )
        assertEquals(
            EditorKeyCommand.Cut,
            EditorKeyCommands.commandFor(stroke(KeyEvent.KEYCODE_X, ctrl = true, unicodeChar = 0x18)),
        )
        assertEquals(
            EditorKeyCommand.Paste,
            EditorKeyCommands.commandFor(stroke(KeyEvent.KEYCODE_V, ctrl = true, unicodeChar = 0x16)),
        )
        assertEquals(
            EditorKeyCommand.SelectAll,
            EditorKeyCommands.commandFor(stroke(KeyEvent.KEYCODE_A, ctrl = true, unicodeChar = 0x01)),
        )
        assertEquals(
            EditorKeyCommand.Save,
            EditorKeyCommands.commandFor(stroke(KeyEvent.KEYCODE_S, ctrl = true, unicodeChar = 0x13)),
        )
        // Ctrl+Shift+<unused letter> must not insert the control character.
        assertNull(EditorKeyCommands.commandFor(stroke(KeyEvent.KEYCODE_C, ctrl = true, shift = true, unicodeChar = 0x03)))
    }

    @Test
    fun shortcutsAreNotRepeatableButMovementAndTextAre() {
        assertFalse(EditorKeyCommand.Undo.repeatable)
        assertFalse(EditorKeyCommand.Redo.repeatable)
        assertFalse(EditorKeyCommand.Save.repeatable)
        assertFalse(EditorKeyCommand.Copy.repeatable)
        assertFalse(EditorKeyCommand.SelectAll.repeatable)

        assertTrue(EditorKeyCommand.InsertText("a").repeatable)
        assertTrue(EditorKeyCommand.MoveHorizontal(delta = -1, extend = false).repeatable)
        assertTrue(EditorKeyCommand.GoToLineEdge(LineEdge.Start, extend = false).repeatable)
    }

    @Test
    fun homeAndEndUseTheMoveKeysOnly() {
        assertEquals(
            EditorKeyCommand.GoToLineEdge(LineEdge.Start, extend = false),
            EditorKeyCommands.commandFor(stroke(KeyEvent.KEYCODE_MOVE_HOME)),
        )
        assertEquals(
            EditorKeyCommand.GoToLineEdge(LineEdge.End, extend = true),
            EditorKeyCommands.commandFor(stroke(KeyEvent.KEYCODE_MOVE_END, shift = true)),
        )
        // KEYCODE_HOME is the device home button; the editor must not consume it.
        assertNull(EditorKeyCommands.commandFor(stroke(KeyEvent.KEYCODE_HOME)))
        assertNull(EditorKeyCommands.commandFor(stroke(KeyEvent.KEYCODE_ENDCALL)))
    }

    @Test
    fun ctrlHomeAndCtrlEndGoToTheDocumentEdges() {
        assertEquals(
            EditorKeyCommand.GoToDocumentEdge(toEnd = false, extend = false),
            EditorKeyCommands.commandFor(stroke(KeyEvent.KEYCODE_MOVE_HOME, ctrl = true)),
        )
        assertEquals(
            EditorKeyCommand.GoToDocumentEdge(toEnd = true, extend = true),
            EditorKeyCommands.commandFor(stroke(KeyEvent.KEYCODE_MOVE_END, ctrl = true, shift = true)),
        )
    }

    @Test
    fun shiftArrowsExtendTheSelectionAndPlainArrowsStayWithTheView() {
        assertEquals(
            EditorKeyCommand.MoveHorizontal(delta = -1, extend = true),
            EditorKeyCommands.commandFor(stroke(KeyEvent.KEYCODE_DPAD_LEFT, shift = true)),
        )
        assertEquals(
            EditorKeyCommand.MoveHorizontal(delta = 1, extend = true),
            EditorKeyCommands.commandFor(stroke(KeyEvent.KEYCODE_DPAD_RIGHT, shift = true)),
        )
        assertEquals(
            EditorKeyCommand.MoveVertical(deltaLines = -1, extend = true),
            EditorKeyCommands.commandFor(stroke(KeyEvent.KEYCODE_DPAD_UP, shift = true)),
        )
        assertEquals(
            EditorKeyCommand.MoveVertical(deltaLines = 1, extend = true),
            EditorKeyCommands.commandFor(stroke(KeyEvent.KEYCODE_DPAD_DOWN, shift = true)),
        )
        // Without Shift the view's existing collapse-then-move path handles arrows.
        assertNull(EditorKeyCommands.commandFor(stroke(KeyEvent.KEYCODE_DPAD_LEFT)))
        assertNull(EditorKeyCommands.commandFor(stroke(KeyEvent.KEYCODE_DPAD_DOWN)))
    }

    @Test
    fun tabInsertsFourSpacesUnlessShiftIsHeld() {
        assertEquals(
            EditorKeyCommand.InsertText("    "),
            EditorKeyCommands.commandFor(stroke(KeyEvent.KEYCODE_TAB)),
        )
        assertNull(EditorKeyCommands.commandFor(stroke(KeyEvent.KEYCODE_TAB, shift = true)))
    }

    @Test
    fun unknownKeysFallThroughToThePlatform() {
        assertNull(EditorKeyCommands.commandFor(stroke(KeyEvent.KEYCODE_VOLUME_UP)))
        assertNull(EditorKeyCommands.commandFor(stroke(KeyEvent.KEYCODE_BACK)))
        assertNull(EditorKeyCommands.commandFor(stroke(KeyEvent.KEYCODE_S, shift = true)))
    }
}
