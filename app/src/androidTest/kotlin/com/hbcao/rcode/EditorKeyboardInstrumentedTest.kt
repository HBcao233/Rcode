package com.hbcao.rcode

import android.graphics.Color
import android.os.SystemClock
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hbcao.rcode.bridge.UniffiEditorSession
import com.hbcao.rcode.editor.EditorSessionApi
import com.hbcao.rcode.editor.EditorView
import com.hbcao.rcode.state.ActionBarItemId
import com.hbcao.rcode.ui.theme.EditorColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * T-0029 on a device: hardware-keyboard input against the real Rust session.
 *
 * The tests drive `EditorView.onKeyDown` / `onKeyUp` with real `KeyEvent`s, which is
 * the same path a Bluetooth/USB keyboard takes once the view is focused. Display and
 * feel stay in the manual checklist of the task file.
 */
@RunWith(AndroidJUnit4::class)
class EditorKeyboardInstrumentedTest {
    @Test
    fun printableKeysInsertEachCharacterOnce() {
        withEditor("") { view, session ->
            press(view, KeyEvent.KEYCODE_A)
            press(view, KeyEvent.KEYCODE_SPACE)
            press(view, KeyEvent.KEYCODE_1)
            press(view, KeyEvent.KEYCODE_SEMICOLON)

            assertEquals("a 1;", session.text())

            // A release must consume the key without inserting a second character.
            assertTrue(view.onKeyUp(KeyEvent.KEYCODE_A, event(KeyEvent.KEYCODE_A, KeyEvent.ACTION_UP)))
            assertEquals("a 1;", session.text())
        }
    }

    @Test
    fun ctrlLettersNeverInsertControlCharacters() {
        withEditor("ab") { view, session ->
            session.moveCursor(2)
            view.refreshViewport()

            press(view, KeyEvent.KEYCODE_B, KeyEvent.META_CTRL_ON)

            assertEquals("ab", session.text())
        }
    }

    @Test
    fun saveShortcutRunsOncePerKeyPress() {
        var saves = 0
        withEditor("", onSave = { saves += 1 }) { view, _ ->
            view.onKeyDown(KeyEvent.KEYCODE_S, event(KeyEvent.KEYCODE_S, metaState = KeyEvent.META_CTRL_ON))
            assertEquals(1, saves)

            // Held key (auto-repeat) must not queue another save (K2).
            view.onKeyDown(
                KeyEvent.KEYCODE_S,
                event(KeyEvent.KEYCODE_S, repeatCount = 2, metaState = KeyEvent.META_CTRL_ON),
            )
            assertEquals(1, saves)
        }
    }

    @Test
    fun undoRedoShortcutsUseOneUndoGroupPerPress() {
        withEditor("") { view, session ->
            press(view, KeyEvent.KEYCODE_A)
            assertEquals("a", session.text())

            press(view, KeyEvent.KEYCODE_Z, KeyEvent.META_CTRL_ON)
            assertEquals("", session.text())

            press(view, KeyEvent.KEYCODE_Y, KeyEvent.META_CTRL_ON)
            assertEquals("a", session.text())

            press(view, KeyEvent.KEYCODE_Z, KeyEvent.META_CTRL_ON)
            assertEquals("", session.text())
            press(view, KeyEvent.KEYCODE_Z, KeyEvent.META_CTRL_ON or KeyEvent.META_SHIFT_ON)
            assertEquals("a", session.text())
        }
    }

    @Test
    fun homeAndEndMoveToTheLineEdges() {
        withEditor("ab\ncd\nef") { view, session ->
            session.moveCursor(4) // line 1, column 1
            view.refreshViewport()

            press(view, KeyEvent.KEYCODE_MOVE_HOME)
            assertEquals(3, session.cursor().byteOffset)

            press(view, KeyEvent.KEYCODE_MOVE_END)
            assertEquals(5, session.cursor().byteOffset)
        }
    }

    @Test
    fun shiftHomeAndEndExtendFromTheAnchor() {
        withEditor("ab\ncd\nef") { view, session ->
            session.moveCursor(4)
            view.refreshViewport()

            press(view, KeyEvent.KEYCODE_MOVE_END, KeyEvent.META_SHIFT_ON)
            assertEquals(4, session.selection().startByte)
            assertEquals(5, session.selection().endByte)
            assertEquals(5, session.cursor().byteOffset)

            press(view, KeyEvent.KEYCODE_MOVE_HOME, KeyEvent.META_SHIFT_ON)
            assertEquals(3, session.selection().startByte)
            assertEquals(4, session.selection().endByte)
            assertEquals(3, session.cursor().byteOffset)
        }
    }

    @Test
    fun ctrlHomeAndEndGoToTheDocumentEdges() {
        withEditor("ab\ncd\nef") { view, session ->
            session.moveCursor(4)
            view.refreshViewport()

            press(view, KeyEvent.KEYCODE_MOVE_HOME, KeyEvent.META_CTRL_ON)
            assertEquals(0, session.cursor().byteOffset)

            press(view, KeyEvent.KEYCODE_MOVE_END, KeyEvent.META_CTRL_ON)
            assertEquals(session.byteLength(), session.cursor().byteOffset)
        }
    }

    @Test
    fun selectAllUsesByteLengthWithoutReadingTheText() {
        val counting = TextCountingSession(UniffiEditorSession())
        withSession(counting, "a中\nb") { view, session ->
            session.moveCursor(1)
            view.refreshViewport()
            counting.textCalls = 0

            press(view, KeyEvent.KEYCODE_A, KeyEvent.META_CTRL_ON)

            assertEquals(0, session.selection().startByte)
            assertEquals(session.byteLength(), session.selection().endByte)
            assertEquals(6, session.byteLength())
            assertEquals("Ctrl+A must not copy the document", 0, counting.textCalls)
        }
    }

    @Test
    fun shiftArrowsExtendAndPlainArrowCollapses() {
        withEditor("abcdef") { view, session ->
            session.moveCursor(2)
            view.refreshViewport()

            press(view, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.META_SHIFT_ON)
            press(view, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.META_SHIFT_ON)
            assertEquals(2, session.selection().startByte)
            assertEquals(4, session.selection().endByte)

            press(view, KeyEvent.KEYCODE_DPAD_LEFT)
            assertEquals(2, session.cursor().byteOffset)
            assertTrue(session.selection().isEmpty)
        }
    }

    @Test
    fun composingEndsBeforeHome() {
        withEditor("") { view, session ->
            view.setComposingText("に", 1)
            assertTrue(view.isComposingForTest())

            press(view, KeyEvent.KEYCODE_MOVE_HOME)

            assertFalse(view.isComposingForTest())
            assertEquals("に", session.text())
            assertEquals(0, session.cursor().byteOffset)
        }
    }

    @Test
    fun tabInsertsFourSpaces() {
        withEditor("") { view, session ->
            press(view, KeyEvent.KEYCODE_TAB)
            assertEquals("    ", session.text())
        }
    }

    @Test
    fun imeForwardedLettersInsertText() {
        // Gboard forwards a Bluetooth keyboard through InputConnection.sendKeyEvent;
        // this path used to drop everything but Enter/Delete/arrows.
        withEditor("") { view, session ->
            assertTrue(view.handleImeKeyEvent(event(KeyEvent.KEYCODE_A)))
            assertEquals("a", session.text())

            assertTrue(view.handleImeKeyEvent(event(KeyEvent.KEYCODE_A, KeyEvent.ACTION_UP)))
            assertEquals("a", session.text())

            view.handleImeKeyEvent(event(KeyEvent.KEYCODE_1))
            assertEquals("a1", session.text())
        }
    }

    @Test
    fun imeForwardedEditingKeysAndShortcutsWork() {
        withEditor("") { view, session ->
            view.handleImeKeyEvent(event(KeyEvent.KEYCODE_A))
            view.handleImeKeyEvent(event(KeyEvent.KEYCODE_ENTER))
            assertEquals("a\n", session.text())

            // Ctrl+Z through the IME path undoes the newline group (Q9 breaks it).
            view.handleImeKeyEvent(event(KeyEvent.KEYCODE_Z, metaState = KeyEvent.META_CTRL_ON))
            assertEquals("a", session.text())

            view.handleImeKeyEvent(event(KeyEvent.KEYCODE_DEL))
            assertEquals("", session.text())
        }
    }

    @Test
    fun unhandledKeysFallThroughToThePlatform() {
        withEditor("") { view, _ ->
            assertFalse(view.onKeyDown(KeyEvent.KEYCODE_VOLUME_UP, event(KeyEvent.KEYCODE_VOLUME_UP)))
            assertFalse(view.onKeyDown(KeyEvent.KEYCODE_BACK, event(KeyEvent.KEYCODE_BACK)))
        }
    }

    @Test
    fun hardwareModifiersAreReportedAndInputReleasesTheBottomBarCtrl() {
        val reported = mutableListOf<Pair<Boolean, Boolean>>()
        var interactions = 0
        withEditor(
            "",
            onInteraction = { interactions += 1 },
            onModifiers = { ctrl, shift -> reported += ctrl to shift },
        ) { view, _ ->
            view.onKeyDown(KeyEvent.KEYCODE_CTRL_LEFT, event(KeyEvent.KEYCODE_CTRL_LEFT, metaState = KeyEvent.META_CTRL_ON))
            view.onKeyUp(KeyEvent.KEYCODE_CTRL_LEFT, event(KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.ACTION_UP))
            assertTrue(reported.isNotEmpty())
            assertEquals(true to false, reported.first())

            press(view, KeyEvent.KEYCODE_A)
            assertTrue("a handled key must release the bottom-bar Ctrl", interactions > 0)
        }
    }

    /** H1–H4: the physical keys the bottom bar also has as buttons light that button. */
    @Test
    fun mappedHardwareKeysLightTheirBarButton() {
        val reported = mutableListOf<ActionBarItemId?>()
        withEditor("", onHardwareAction = { reported += it }) { view, _ ->
            press(view, KeyEvent.KEYCODE_TAB)
            assertEquals(listOf<ActionBarItemId?>(ActionBarItemId.Tab, null), reported)
            reported.clear()

            press(view, KeyEvent.KEYCODE_DPAD_RIGHT)
            assertEquals(listOf<ActionBarItemId?>(ActionBarItemId.MoveRight, null), reported)
            reported.clear()

            // Shift+arrow still lights the arrow it moves the caret to.
            press(view, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.META_SHIFT_ON)
            assertEquals(listOf<ActionBarItemId?>(ActionBarItemId.MoveRight, null), reported)
            reported.clear()

            press(view, KeyEvent.KEYCODE_DPAD_UP)
            assertEquals(listOf<ActionBarItemId?>(ActionBarItemId.MoveUp, null), reported)
            reported.clear()

            // Shift+[ is `{`, Shift+] is `}` (Q-T33-2).
            press(view, KeyEvent.KEYCODE_LEFT_BRACKET, KeyEvent.META_SHIFT_ON)
            assertEquals(listOf<ActionBarItemId?>(ActionBarItemId.BraceOpen, null), reported)
            reported.clear()

            press(view, KeyEvent.KEYCODE_RIGHT_BRACKET, KeyEvent.META_SHIFT_ON)
            assertEquals(listOf<ActionBarItemId?>(ActionBarItemId.BraceClose, null), reported)
            reported.clear()

            press(view, KeyEvent.KEYCODE_LEFT_BRACKET)
            assertEquals(listOf<ActionBarItemId?>(ActionBarItemId.BracketOpen, null), reported)
            reported.clear()

            press(view, KeyEvent.KEYCODE_RIGHT_BRACKET)
            assertEquals(listOf<ActionBarItemId?>(ActionBarItemId.BracketClose, null), reported)
        }
    }

    /** H4: keys without a bar button (and keys the platform owns) stay unlit. */
    @Test
    fun unmappedHardwareKeysDoNotLightAnything() {
        val reported = mutableListOf<ActionBarItemId?>()
        withEditor("", onHardwareAction = { reported += it }) { view, _ ->
            press(view, KeyEvent.KEYCODE_A)
            press(view, KeyEvent.KEYCODE_1)
            press(view, KeyEvent.KEYCODE_ENTER)
            press(view, KeyEvent.KEYCODE_DEL)
            press(view, KeyEvent.KEYCODE_Z, KeyEvent.META_CTRL_ON)
            press(view, KeyEvent.KEYCODE_MOVE_HOME)
            press(view, KeyEvent.KEYCODE_LEFT_BRACKET, KeyEvent.META_CTRL_ON)

            assertTrue("unmapped keys must not light a button: $reported", reported.isEmpty())
        }
    }

    /**
     * Screenshot fix: a window-focus round trip must not open a keyboard the user had
     * closed. SystemUI's screenshot preview (Power + Volume Down), a permission dialog
     * or the notification shade takes window focus for a moment and gives it back, and
     * the old unconditional `showKeyboard()` popped the IME over the screenshot.
     */
    @Test
    fun windowFocusRegainDoesNotOpenAClosedKeyboard() {
        withEditor("") { view, _ ->
            view.requestFocus()
            assertTrue("the editor must be focused", view.isFocused)
            view.recordKeyboardAtWindowFocusLossForTest(open = false)
            val keyboards = view.keyboardShowCountForTest()

            view.onWindowFocusChanged(true)

            assertEquals(
                "regaining window focus must not open the IME",
                keyboards,
                view.keyboardShowCountForTest(),
            )
        }
    }

    /** Coming back from an app switch still restores a keyboard that was open. */
    @Test
    fun windowFocusRegainRestoresAnOpenKeyboard() {
        withEditor("") { view, _ ->
            view.requestFocus()
            assertTrue("the editor must be focused", view.isFocused)
            view.recordKeyboardAtWindowFocusLossForTest(open = true)
            val keyboards = view.keyboardShowCountForTest()

            view.onWindowFocusChanged(true)
            assertEquals(keyboards + 1, view.keyboardShowCountForTest())

            // The state is consumed: another focus gain does not ask the IME again.
            view.onWindowFocusChanged(true)
            assertEquals(keyboards + 1, view.keyboardShowCountForTest())
        }
    }

    private fun press(
        view: EditorView,
        keyCode: Int,
        metaState: Int = 0,
    ) {
        view.onKeyDown(keyCode, event(keyCode, metaState = metaState))
        view.onKeyUp(keyCode, event(keyCode, KeyEvent.ACTION_UP, metaState = metaState))
    }

    private fun event(
        keyCode: Int,
        action: Int = KeyEvent.ACTION_DOWN,
        repeatCount: Int = 0,
        metaState: Int = 0,
    ): KeyEvent {
        val now = SystemClock.uptimeMillis()
        return KeyEvent(now, now, action, keyCode, repeatCount, metaState)
    }

    private fun withEditor(
        text: String,
        onSave: () -> Unit = {},
        onInteraction: () -> Unit = {},
        onModifiers: (Boolean, Boolean) -> Unit = { _, _ -> },
        onHardwareAction: (ActionBarItemId?) -> Unit = {},
        block: (EditorView, EditorSessionApi) -> Unit,
    ) {
        val session = UniffiEditorSession()
        try {
            withSession(session, text, onSave, onInteraction, onModifiers, onHardwareAction, block)
        } finally {
            session.close()
        }
    }

    private fun withSession(
        session: EditorSessionApi,
        text: String,
        onSave: () -> Unit = {},
        onInteraction: () -> Unit = {},
        onModifiers: (Boolean, Boolean) -> Unit = { _, _ -> },
        onHardwareAction: (ActionBarItemId?) -> Unit = {},
        block: (EditorView, EditorSessionApi) -> Unit,
    ) {
        val scenario = ActivityScenario.launch(ComponentActivity::class.java)
        try {
            scenario.onActivity { activity ->
                session.open(text.encodeToByteArray())
                val view =
                    EditorView(
                        activity,
                        session,
                        colors(),
                        onSaveRequested = onSave,
                        onEditorInteraction = onInteraction,
                        onHardwareModifiersChanged = onModifiers,
                        onHardwareActionChanged = onHardwareAction,
                    )
                activity.setContentView(view)
                view.layout(0, 0, VIEW_WIDTH, VIEW_HEIGHT)
                view.refreshViewport()
                block(view, session)
            }
        } finally {
            scenario.close()
        }
    }

    private fun colors() =
        EditorColors(
            background = Color.WHITE,
            text = Color.BLACK,
            caret = Color.BLACK,
            composingUnderline = Color.BLACK,
            selection = Color.argb(72, 0, 0, 0),
            lineNumber = Color.GRAY,
        )

    private companion object {
        const val VIEW_WIDTH = 1_080
        const val VIEW_HEIGHT = 600
    }
}

/** Delegating session that counts bulk reads (K5, K13). */
private class TextCountingSession(
    private val delegate: EditorSessionApi,
) : EditorSessionApi by delegate {
    var textCalls: Int = 0

    override fun text(): String {
        textCalls += 1
        return delegate.text()
    }
}
