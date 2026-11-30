package com.hbcao.rcode.editor

import android.view.KeyEvent

/**
 * One hardware key event, reduced to the values [EditorKeyCommands] needs.
 *
 * Built by `EditorView` from a `KeyEvent`; kept as plain data so the mapping rules
 * are unit-testable on the JVM without an Android runtime (T-0029).
 */
data class EditorKeyStroke(
    val keyCode: Int,
    val ctrl: Boolean = false,
    val shift: Boolean = false,
    val alt: Boolean = false,
    val meta: Boolean = false,
    /** `KeyEvent.getUnicodeChar(metaState)`; `0` when the key produces no character. */
    val unicodeChar: Int = 0,
    /** `0` for the initial press, `> 0` for keyboard auto-repeat (Q-T29-4). */
    val repeatCount: Int = 0,
)

/**
 * What a hardware key should do, or a deliberate `null` from
 * [EditorKeyCommands.commandFor] when the platform must handle the key.
 *
 * Movement and insertion commands are [repeatable]; shortcuts are not, so holding
 * `Ctrl+S` cannot queue several saves (the same rule the T-0028/T-0013 save
 * shortcut already used).
 */
sealed interface EditorKeyCommand {
    /** `true` when holding the key may run the command again (Q-T29-4). */
    val repeatable: Boolean get() = true

    /** Inserts [text] at the caret (replacing a selection) through the IME handler. */
    data class InsertText(
        val text: String,
    ) : EditorKeyCommand

    /** One undo group. */
    data object Undo : EditorKeyCommand {
        override val repeatable: Boolean get() = false
    }

    /** One redo group. */
    data object Redo : EditorKeyCommand {
        override val repeatable: Boolean get() = false
    }

    /** Copies the selection; a no-op without one (Q-T29-8). */
    data object Copy : EditorKeyCommand {
        override val repeatable: Boolean get() = false
    }

    /** Cuts the selection; a no-op without one (Q-T29-8). */
    data object Cut : EditorKeyCommand {
        override val repeatable: Boolean get() = false
    }

    /** Pastes the clipboard text, replacing the selection. */
    data object Paste : EditorKeyCommand {
        override val repeatable: Boolean get() = false
    }

    /** Selects the whole document without copying its text (T-0029, K5). */
    data object SelectAll : EditorKeyCommand {
        override val repeatable: Boolean get() = false
    }

    /** Saves the document (Q-T13-1). */
    data object Save : EditorKeyCommand {
        override val repeatable: Boolean get() = false
    }

    /**
     * Moves the caret one or more characters; [extend] keeps the selection anchor
     * (`Shift` held).
     */
    data class MoveHorizontal(
        val delta: Int,
        val extend: Boolean,
    ) : EditorKeyCommand

    /** Moves the caret by [deltaLines]; [extend] keeps the selection anchor. */
    data class MoveVertical(
        val deltaLines: Int,
        val extend: Boolean,
    ) : EditorKeyCommand

    /** Jumps to the start or end of the caret's line (T-0029, Q-T29-3). */
    data class GoToLineEdge(
        val edge: LineEdge,
        val extend: Boolean,
    ) : EditorKeyCommand

    /** Jumps to the start or end of the document (`Ctrl+Home` / `Ctrl+End`). */
    data class GoToDocumentEdge(
        val toEnd: Boolean,
        val extend: Boolean,
    ) : EditorKeyCommand
}

/**
 * Hardware-key mapping for the editor (T-0029).
 *
 * Rules, in priority order:
 *
 * 1. `Ctrl` (without `Alt`) shortcuts: undo/redo, clipboard, select-all, save and
 *    the document edges. They win over text insertion, so `Ctrl+Z` never inserts
 *    `U+001A`.
 * 2. `HOME`/`END` (`KEYCODE_MOVE_HOME` / `KEYCODE_MOVE_END`; the system
 *    `KEYCODE_HOME` button is never touched) and `Shift+arrow` extension.
 * 3. `TAB` inserts four spaces (Q-T29-2), matching the bottom bar.
 * 4. Any remaining key with a printable `unicodeChar` inserts that character.
 *    `Ctrl` (without `Alt`), `Meta` and control characters are rejected; `AltGr`
 *    arrives as `Ctrl+Alt` and must keep working for layouts such as German.
 *
 * Plain arrows, Enter and Backspace/Delete are not mapped here: `EditorView`
 * keeps its existing dispatch for them so the IME's `sendKeyEvent` path stays
 * unchanged.
 */
internal object EditorKeyCommands {
    /** Q-T29-2: `TAB` inserts the same four spaces as the bottom-bar Tab button. */
    const val TAB_TEXT: String = "    "

    /**
     * Returns the command for [stroke], or `null` when the platform should handle
     * the key. A `null` result must not be consumed.
     */
    fun commandFor(stroke: EditorKeyStroke): EditorKeyCommand? {
        val keyCode = stroke.keyCode

        // AltGr is Ctrl+Alt on Android; only Ctrl alone (or Meta) marks a command.
        val commandDown = stroke.meta || (stroke.ctrl && !stroke.alt)
        if (stroke.ctrl && !stroke.alt) {
            shortcutFor(keyCode, stroke.shift)?.let { return it }
        }

        when (keyCode) {
            KeyEvent.KEYCODE_MOVE_HOME ->
                return if (commandDown) {
                    EditorKeyCommand.GoToDocumentEdge(toEnd = false, extend = stroke.shift)
                } else {
                    EditorKeyCommand.GoToLineEdge(edge = LineEdge.Start, extend = stroke.shift)
                }

            KeyEvent.KEYCODE_MOVE_END ->
                return if (commandDown) {
                    EditorKeyCommand.GoToDocumentEdge(toEnd = true, extend = stroke.shift)
                } else {
                    EditorKeyCommand.GoToLineEdge(edge = LineEdge.End, extend = stroke.shift)
                }

            KeyEvent.KEYCODE_DPAD_LEFT ->
                if (stroke.shift) return EditorKeyCommand.MoveHorizontal(delta = -1, extend = true)

            KeyEvent.KEYCODE_DPAD_RIGHT ->
                if (stroke.shift) return EditorKeyCommand.MoveHorizontal(delta = 1, extend = true)

            KeyEvent.KEYCODE_DPAD_UP ->
                if (stroke.shift) return EditorKeyCommand.MoveVertical(deltaLines = -1, extend = true)

            KeyEvent.KEYCODE_DPAD_DOWN ->
                if (stroke.shift) return EditorKeyCommand.MoveVertical(deltaLines = 1, extend = true)

            KeyEvent.KEYCODE_TAB ->
                // Shift+Tab stays with the platform (focus navigation).
                if (!stroke.shift && !commandDown) return EditorKeyCommand.InsertText(TAB_TEXT)
        }

        if (commandDown) return null
        val printable = stroke.unicodeChar
        if (printable < FIRST_PRINTABLE || printable == DELETE_CHARACTER) return null
        return EditorKeyCommand.InsertText(String(Character.toChars(printable)))
    }

    /** `Ctrl` shortcuts; `Ctrl+Shift+Z` redoes, `Ctrl+Shift+<anything else>` is unused. */
    private fun shortcutFor(
        keyCode: Int,
        shift: Boolean,
    ): EditorKeyCommand? =
        when (keyCode) {
            KeyEvent.KEYCODE_Z -> if (shift) EditorKeyCommand.Redo else EditorKeyCommand.Undo
            KeyEvent.KEYCODE_Y -> if (shift) null else EditorKeyCommand.Redo
            KeyEvent.KEYCODE_C -> if (shift) null else EditorKeyCommand.Copy
            KeyEvent.KEYCODE_X -> if (shift) null else EditorKeyCommand.Cut
            KeyEvent.KEYCODE_V -> if (shift) null else EditorKeyCommand.Paste
            KeyEvent.KEYCODE_A -> if (shift) null else EditorKeyCommand.SelectAll
            KeyEvent.KEYCODE_S -> if (shift) null else EditorKeyCommand.Save
            else -> null
        }

    /** First code point that may be typed as text (space). */
    private const val FIRST_PRINTABLE = 0x20

    /** `DEL` is a control character, not text. */
    private const val DELETE_CHARACTER = 0x7F
}
