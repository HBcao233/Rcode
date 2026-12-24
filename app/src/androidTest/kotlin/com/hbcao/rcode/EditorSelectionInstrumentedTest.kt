package com.hbcao.rcode

import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Color
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import androidx.activity.ComponentActivity
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hbcao.rcode.bridge.UniffiEditorSession
import com.hbcao.rcode.editor.EditorSessionApi
import com.hbcao.rcode.editor.EditorView
import com.hbcao.rcode.editor.SelectionHandleKind
import com.hbcao.rcode.ui.theme.EditorColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Long-press selection, handle drags, typing over a selection and
 * the Copy/Cut/Paste actions against the real Rust session and the real clipboard.
 *
 * Long presses and handle drags go through deterministic internal hooks instead of
 * synthesized timing; the physical gesture feel (500 ms, 32 dp target) stays in the
 * manual checklist of the task file.
 */
@RunWith(AndroidJUnit4::class)
class EditorSelectionInstrumentedTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

    @Test
    fun longPressSelectsTheWord() {
        withEditor(TEXT) { view, session, columns ->
            view.longPressForTest(x = columns[5] + 1f, y = halfLine(view))

            val selection = session.selection()
            assertEquals("bar", session.selectedText(64))
            assertEquals(4, selection.startByte)
            assertEquals(7, selection.endByte)
            assertEquals(7, session.cursor().byteOffset)
        }
    }

    @Test
    fun longPressThenDragExtendsTheSelection() {
        withEditor(TEXT) { view, session, columns ->
            view.longPressForTest(x = columns[5] + 1f, y = halfLine(view))
            assertTrue(view.isSelectionDraggingForTest())

            view.dragSelectionToForTest(x = columns[10] + 1f, y = halfLine(view))
            view.endSelectionDragForTest()

            val selection = session.selection()
            assertEquals(4, selection.startByte)
            assertEquals(10, selection.endByte)
            assertEquals("bar b", session.selectedText(64))
        }
    }

    @Test
    fun draggingTheStartHandleMovesOnlyTheStart() {
        withEditor(TEXT) { view, session, columns ->
            view.longPressForTest(x = columns[5] + 1f, y = halfLine(view))
            view.endSelectionDragForTest()
            assertTrue(view.dragHandleForTest(SelectionHandleKind.START, x = columns[0] + 1f, y = halfLine(view)))
            view.endSelectionDragForTest()

            val selection = session.selection()
            assertEquals(0, selection.startByte)
            assertEquals(7, selection.endByte)
        }
    }

    @Test
    fun singleTapClearsTheSelection() {
        withEditor(TEXT) { view, session, columns ->
            view.longPressForTest(x = columns[5] + 1f, y = halfLine(view))
            assertFalse(session.selection().isEmpty)

            view.moveCaretForTest(x = columns[0] + 1f, y = halfLine(view))

            assertTrue(session.selection().isEmpty)
            assertEquals(0, session.cursor().byteOffset)
        }
    }

    // region bottom-bar Shift toggle

    @Test
    fun shiftTapSelectsFromTheAnchorToTheTap() {
        withEditor(TEXT) { view, session, columns ->
            view.setShiftSelecting(true)

            view.moveCaretForTest(x = columns[3] + 1f, y = halfLine(view))

            val selection = session.selection()
            assertEquals(0, selection.startByte)
            assertEquals(3, selection.endByte)
            assertEquals(3, session.cursor().byteOffset)
            assertEquals(listOf(SelectionHandleKind.START, SelectionHandleKind.END), view.handleKindsForTest())
            assertTrue(view.selectionRowCountForTest() >= 1)
        }
    }

    @Test
    fun shiftTapBeforeTheAnchorSelectsBackwards() {
        withEditor(TEXT) { view, session, columns ->
            session.moveCursor(7)
            view.refreshViewport()
            view.setShiftSelecting(true)

            view.moveCaretForTest(x = columns[0] + 1f, y = halfLine(view))

            val selection = session.selection()
            assertEquals(0, selection.startByte)
            assertEquals(7, selection.endByte)
            assertEquals(0, session.cursor().byteOffset)
        }
    }

    @Test
    fun shiftTapKeepsTheActivationAnchorForFurtherTaps() {
        withEditor(TEXT) { view, session, columns ->
            view.setShiftSelecting(true)
            view.moveCaretForTest(x = columns[3] + 1f, y = halfLine(view))

            view.moveCaretForTest(x = columns[7] + 1f, y = halfLine(view))
            assertEquals("foo bar", session.selectedText(64))

            // Clicking back inside the anchor range shrinks the selection again.
            view.moveCaretForTest(x = columns[1] + 1f, y = halfLine(view))
            assertEquals("f", session.selectedText(64))
        }
    }

    @Test
    fun shiftTapAcrossLinesSelectsTheNormalizedRange() {
        withEditor("foo\nbar") { view, session, columns ->
            view.setShiftSelecting(true)

            view.moveCaretForTest(x = columns[6] + 1f, y = halfLine(view) + view.lineHeightPx())

            val selection = session.selection()
            assertEquals(0, selection.startByte)
            assertEquals(6, selection.endByte)
            assertEquals("foo\nba", session.selectedText(64))
        }
    }

    @Test
    fun turningShiftOffMakesTheNextTapCollapseTheSelection() {
        withEditor(TEXT) { view, session, columns ->
            view.setShiftSelecting(true)
            view.moveCaretForTest(x = columns[3] + 1f, y = halfLine(view))
            assertFalse(session.selection().isEmpty)

            view.setShiftSelecting(false)
            view.moveCaretForTest(x = columns[1] + 1f, y = halfLine(view))

            assertTrue(session.selection().isEmpty)
            assertEquals(1, session.cursor().byteOffset)
        }
    }

    @Test
    fun imeInputAndKeysReportEditorInteraction() {
        val session = UniffiEditorSession()
        val scenario = ActivityScenario.launch(ComponentActivity::class.java)
        try {
            scenario.onActivity { activity ->
                session.open("text".encodeToByteArray())
                var interactions = 0
                val view =
                    EditorView(
                        activity,
                        session,
                        colors(),
                        onEditorInteraction = { interactions += 1 },
                    )
                activity.setContentView(view)
                view.layout(0, 0, VIEW_WIDTH, VIEW_HEIGHT)
                view.refreshViewport()

                view.commitText("X", 1)
                assertEquals("a commit releases the modifiers", 1, interactions)

                view.setComposingText("Y", 1)
                assertEquals("composing input releases the modifiers", 2, interactions)

                val now = SystemClock.uptimeMillis()
                view.handleImeKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER, 0))
                assertEquals("a hardware key releases the modifiers", 3, interactions)
            }
        } finally {
            scenario.close()
            session.close()
        }
    }

    // endregion

    @Test
    fun typingReplacesTheSelectionInOneEdit() {
        withEditor(TEXT) { view, session, columns ->
            view.longPressForTest(x = columns[5] + 1f, y = halfLine(view))
            val version = session.version()

            view.commitText("X", 1)

            assertEquals("foo X baz", session.text())
            assertEquals(version + 1, session.version())
            assertTrue(session.selection().isEmpty)
            assertNotNull(session.undo())
            assertEquals(TEXT, session.text())
        }
    }

    @Test
    fun changingTheSelectionKeepsTheVersionAndTheLayoutCache() {
        withEditor(TEXT) { view, session, columns ->
            val version = session.version()
            val cachedLayouts = view.cachedLayoutCount()

            view.longPressForTest(x = columns[5] + 1f, y = halfLine(view))

            assertEquals(version, session.version())
            assertEquals(cachedLayouts, view.cachedLayoutCount())
            assertEquals(1, view.selectionRowCountForTest())
        }
    }

    @Test
    fun imeSelectionTextMatchesTheSelectedRange() {
        withEditor(TEXT) { view, session, columns ->
            view.longPressForTest(x = columns[5] + 1f, y = halfLine(view))

            assertEquals("bar", view.selectedTextForIme()?.toString())
            assertEquals(7, session.cursorUtf16Offset())

            // The IME can select the whole first word from the caret (UTF-16 offsets).
            view.setSelectionFromIme(0, 3)
            assertEquals("foo", view.selectedTextForIme()?.toString())
        }
    }

    @Test
    fun copyPutsTheSelectionOnTheClipboard() {
        withEditor(TEXT) { view, session, columns ->
            clearClipboard()
            view.longPressForTest(x = columns[5] + 1f, y = halfLine(view))

            view.copySelectionForTest(deleteAfterCopy = false)

            assertEquals("bar", clipboardText())
            assertEquals(TEXT, session.text())
            assertFalse(session.selection().isEmpty)
        }
    }

    @Test
    fun cutRemovesTheSelectionAndUndoRestoresIt() {
        withEditor(TEXT) { view, session, columns ->
            clearClipboard()
            view.longPressForTest(x = columns[5] + 1f, y = halfLine(view))
            val version = session.version()

            view.copySelectionForTest(deleteAfterCopy = true)

            assertEquals("foo  baz", session.text())
            assertEquals("bar", clipboardText())
            assertEquals(version + 1, session.version())
            assertEquals(4, session.cursor().byteOffset)
            assertNotNull(session.undo())
            assertEquals(TEXT, session.text())
        }
    }

    @Test
    fun pasteReplacesTheSelection() {
        withEditor(TEXT) { view, session, columns ->
            setClipboard("qux")
            view.longPressForTest(x = columns[5] + 1f, y = halfLine(view))

            view.pasteForTest()

            assertEquals("foo qux baz", session.text())
            assertTrue(session.selection().isEmpty)
        }
    }

    @Test
    fun pasteInsertsAtTheCaretWithoutASelection() {
        withEditor(TEXT) { view, session, columns ->
            setClipboard("qux")
            view.moveCaretForTest(x = columns[0] + 1f, y = halfLine(view))

            view.pasteForTest()

            assertEquals("quxfoo bar baz", session.text())
        }
    }

    @Test
    fun reloadingBlocksPointerAndClipboardEdits() {
        withEditor(TEXT) { view, session, columns ->
            setClipboard("qux")
            view.longPressForTest(x = columns[5] + 1f, y = halfLine(view))
            assertFalse(session.selection().isEmpty)
            val version = session.version()

            view.setReloading(true)
            try {
                assertFalse("reloading closes the selection menu", view.isSelectionMenuShowingForTest())
                view.pasteForTest()
                view.copySelectionForTest(deleteAfterCopy = true)
                assertEquals("clipboard actions must be ignored", TEXT, session.text())
                assertEquals(version, session.version())

                val time = SystemClock.uptimeMillis()
                dispatchEvent(view, MotionEvent.ACTION_DOWN, columns[1] + 1f, halfLine(view), time)
                dispatchEvent(view, MotionEvent.ACTION_UP, columns[1] + 1f, halfLine(view), time)
                assertEquals("pointer gestures must be ignored", version, session.version())
                assertEquals(TEXT, session.text())
            } finally {
                view.setReloading(false)
            }

            view.pasteForTest()
            assertEquals("input works again after the reload", "quxfoo bar baz", session.text())
        }
    }

    @Test
    fun menuAppearsWithASelectionAndClosesOnTap() {
        val session = UniffiEditorSession()
        val scenario = ActivityScenario.launch(ComponentActivity::class.java)
        try {
            scenario.onActivity { activity ->
                session.open(TEXT.encodeToByteArray())
                val view = EditorView(activity, session, colors())
                activity.setContentView(view)
                view.layout(0, 0, VIEW_WIDTH, VIEW_HEIGHT)
                view.refreshViewport()
                val columns = columns(view, session)

                view.longPressForTest(x = columns[5] + 1f, y = halfLine(view))
                assertTrue("a selection must show the menu", view.isSelectionMenuShowingForTest())

                view.moveCaretForTest(x = columns[0] + 1f, y = halfLine(view))
                assertFalse("a tap must hide the menu", view.isSelectionMenuShowingForTest())
            }
        } finally {
            scenario.close()
            session.close()
        }
    }

    /**
     * A scroll gesture hides the menu while the content moves and reopens it only once
     * the content stops.
     */
    @Test
    fun menuHidesWhileDraggingAndReopensWhenTheScrollStops() {
        val document = (0 until 200).joinToString("\n") { TEXT }
        withEditor(document) { view, session, columns ->
            val lineHeight = view.lineHeightPx()
            view.scrollContentForTest(0f, lineHeight * 30f)
            view.longPressForTest(x = columns[5] + 1f, y = lineHeight * 8.5f)
            view.endSelectionDragForTest()
            assertTrue("a selection must show the menu", view.isSelectionMenuShowingForTest())

            // A one-line drag far from the selected line. Every event shares one
            // timestamp, so the gesture carries no velocity and cannot become a fling:
            // the scroll stops on ACTION_UP.
            val time = SystemClock.uptimeMillis()
            val dragX = columns[1]
            val startY = lineHeight * 12.5f
            val draggedY = startY - lineHeight
            val scrollBefore = view.scrollYPixels

            dispatchEvent(view, MotionEvent.ACTION_DOWN, dragX, startY, time)
            dispatchEvent(view, MotionEvent.ACTION_MOVE, dragX, draggedY, time)
            assertTrue("the drag must scroll", view.scrollYPixels > scrollBefore)
            assertFalse(
                "the menu must stay hidden while the content moves",
                view.isSelectionMenuShowingForTest(),
            )

            dispatchEvent(view, MotionEvent.ACTION_UP, dragX, draggedY, time)
            assertTrue(
                "the menu must reopen once the scroll stops",
                view.isSelectionMenuShowingForTest(),
            )
        }
    }

    /**
     * A touch outside the menu (title bar, bottom action bar, IME) must keep it open.
     *
     * The popup used to be watch-outside-touch, so the platform delivered
     * `ACTION_OUTSIDE` for every touch elsewhere on the display and the menu closed even
     * though the selection was untouched. The editor now owns the dismissal.
     */
    @Test
    fun outsideTouchKeepsTheMenuOpen() {
        withEditor(TEXT) { view, session, columns ->
            view.longPressForTest(x = columns[5] + 1f, y = halfLine(view))
            view.endSelectionDragForTest()
            assertTrue("a selection must show the menu", view.isSelectionMenuShowingForTest())

            val root = view.selectionMenuRootViewForTest()
            assertNotNull("the popup must be attached to a window", root)
            assertFalse(
                "the popup must not watch outside touches",
                view.isSelectionMenuOutsideTouchableForTest(),
            )
            dispatch(root!!, MotionEvent.ACTION_OUTSIDE, 1f, 1f)

            assertTrue("an outside touch must not close the menu", view.isSelectionMenuShowingForTest())
            assertEquals("bar", session.selectedText(64))
        }
    }

    @Test
    fun draggingTheCaretHandleKeepsTheLineUnderTheHandle() {
        withEditor("short\nsecond") { view, session, _ ->
            session.moveCursor(5)
            view.refreshViewport()
            val handle = view.handleCenterForTest(SelectionHandleKind.CARET)
            assertNotNull("the caret handle must be drawn", handle)
            val screenY = handle!!.y - view.scrollYPixels

            // Grab the teardrop (which hangs below line 0) and move less than one row.
            assertTrue(view.dragHandleForTest(SelectionHandleKind.CARET, handle.x, screenY))
            view.dragSelectionToForTest(handle.x + 40f, screenY + view.lineHeightPx() * 0.4f)
            view.endSelectionDragForTest()

            // The endpoint must stay on line 0, not jump to the row under the finger.
            assertEquals(0, session.cursor().line)
            assertTrue(session.cursor().byteOffset <= 5)
        }
    }

    @Test
    fun draggingIntoTheBlankAreaBelowTheLastLineStaysOnTheLastLine() {
        withEditor("one\ntwo") { view, session, _ ->
            session.moveCursor(0)
            view.refreshViewport()
            val handle = view.handleCenterForTest(SelectionHandleKind.CARET)
            assertNotNull("the caret handle must be drawn", handle)
            val screenY = handle!!.y - view.scrollYPixels

            assertTrue(view.dragHandleForTest(SelectionHandleKind.CARET, handle.x, screenY))
            view.dragSelectionToForTest(handle.x + 200f, screenY + view.lineHeightPx() * 8f)
            view.endSelectionDragForTest()

            // The blank area below the text belongs to the last line.
            assertEquals(1, session.cursor().line)
            assertEquals(session.text().length, session.cursor().byteOffset)
        }
    }

    @Test
    fun caretHandleAtTheLeftEdgeIsGrabbableAfterScrollingRight() {
        withEditor("x".repeat(200)) { view, session, _ ->
            view.requestFocus()
            session.moveCursor(0)
            view.refreshViewport()
            // Scrolling right moves the caret past the left edge: its teardrop is
            // clamped inside the view and must be grabbed at the painted position.
            view.scrollContentForTest(view.maxScrollXPixels(), 0f)
            val x = view.handleScreenXForTest(SelectionHandleKind.CARET)
            val handle = view.handleCenterForTest(SelectionHandleKind.CARET)
            assertNotNull("the caret handle must be drawn", handle)
            assertNotNull("the caret handle must have a drawn position", x)
            assertTrue("the painted teardrop must stay inside the view", x!! >= 0f)
            val y = handle!!.y - view.scrollYPixels

            dispatch(view, MotionEvent.ACTION_DOWN, x, y)
            assertTrue("a teardrop at the left edge must be draggable", view.isSelectionDraggingForTest())
            dispatch(view, MotionEvent.ACTION_UP, x, y)
        }
    }

    /**
     * With the line-number gutter on, a START handle whose endpoint is
     * scrolled past the left edge is pinned against the text area instead of half
     * inside the gutter, and it is grabbable at its painted position.
     */
    @Test
    fun startHandleStaysRightOfTheGutterAfterScrollingRight() {
        withEditor("x".repeat(200)) { view, session, _ ->
            view.setLineNumbersVisible(true)
            view.requestFocus()
            session.setSelection(0, 4)
            view.refreshViewport()
            view.scrollContentForTest(400f, 0f)
            assertTrue("expected a horizontal scroll", view.scrollXPixels > 0f)

            val origin = view.textOriginXPixels()
            val x = view.handleScreenXForTest(SelectionHandleKind.START)
            val handle = view.handleCenterForTest(SelectionHandleKind.START)
            assertNotNull("the START handle must be drawn", handle)
            assertNotNull("the START handle must have a drawn position", x)
            assertTrue(
                "the teardrop must stay right of the gutter (x=$x, origin=$origin)",
                x!! >= origin,
            )

            val y = handle!!.y - view.scrollYPixels
            dispatch(view, MotionEvent.ACTION_DOWN, x, y)
            assertTrue("a handle pinned to the text area must be grabbable", view.isSelectionDraggingForTest())
            dispatch(view, MotionEvent.ACTION_UP, x, y)
        }
    }

    @Test
    fun caretHandleAtTheRightEdgeBeatsTheScrollbarTouchStrip() {
        // Tall enough for the vertical scrollbar, wide enough for the caret to reach
        // the right edge (its touch strip would otherwise take the ACTION_DOWN).
        val text = "a".repeat(200) + "\n" + "line\n".repeat(20)
        withEditor(text) { view, session, _ ->
            view.requestFocus()
            session.moveCursor(200)
            view.refreshViewport()
            val x = view.handleScreenXForTest(SelectionHandleKind.CARET)
            val handle = view.handleCenterForTest(SelectionHandleKind.CARET)
            assertNotNull("the caret handle must be drawn", handle)
            assertNotNull("the caret handle must have a drawn position", x)
            assertTrue("the painted teardrop must stay inside the view", x!! <= view.width)
            val y = handle!!.y - view.scrollYPixels

            dispatch(view, MotionEvent.ACTION_DOWN, x, y)
            assertTrue("a teardrop must win over the scrollbar strip", view.isSelectionDraggingForTest())
            dispatch(view, MotionEvent.ACTION_UP, x, y)
        }
    }

    @Test
    fun doubleTapSelectsTheWord() {
        withEditor(TEXT) { view, session, columns ->
            val y = halfLine(view)
            val x = columns[5] + 1f

            // Two taps inside the platform double-tap window (40..300 ms, same spot).
            tap(view, x, y, time = 1_000L)
            tap(view, x, y, time = 1_100L)

            assertEquals("bar", session.selectedText(64))
            assertEquals(4, session.selection().startByte)
            assertEquals(7, session.selection().endByte)
            assertTrue("a double tap must open the menu", view.isSelectionMenuShowingForTest())
        }
    }

    @Test
    fun doubleTapOnWhitespaceLeavesTheCaretWithoutASelection() {
        withEditor(TEXT) { view, session, columns ->
            val y = halfLine(view)
            // Column 3 is the space between "foo" and "bar".
            tap(view, columns[3] + 1f, y, time = 1_000L)
            tap(view, columns[3] + 1f, y, time = 1_100L)

            assertTrue(session.selection().isEmpty)
            assertFalse("no selection, no menu", view.isSelectionMenuShowingForTest())
        }
    }

    @Test
    fun doubleTapBelowTheLastLineDoesNotSelectAWord() {
        withEditor(TEXT) { view, session, columns ->
            val y = view.lineHeightPx() * 3f
            tap(view, columns[0] + 1f, y, time = 1_000L)
            tap(view, columns[0] + 1f, y, time = 1_100L)

            assertTrue(session.selection().isEmpty)
            assertFalse("no selection, no menu", view.isSelectionMenuShowingForTest())
        }
    }

    /** Two taps farther apart than the double-tap window keep the single-tap behaviour. */
    @Test
    fun twoSlowTapsAreNotADoubleTap() {
        withEditor(TEXT) { view, session, columns ->
            val y = halfLine(view)
            tap(view, columns[5] + 1f, y, time = 1_000L)
            tap(view, columns[5] + 1f, y, time = 1_400L)

            assertTrue("slow taps must not select a word", session.selection().isEmpty)
            assertEquals(5, session.cursor().byteOffset)
        }
    }

    private fun tap(
        view: View,
        x: Float,
        y: Float,
        time: Long,
    ) {
        dispatchEvent(view, MotionEvent.ACTION_DOWN, x, y, time)
        dispatchEvent(view, MotionEvent.ACTION_UP, x, y, time)
    }

    private fun dispatchEvent(
        view: View,
        action: Int,
        x: Float,
        y: Float,
        time: Long,
    ) {
        val event = MotionEvent.obtain(time, time, action, x, y, 0)
        try {
            view.dispatchTouchEvent(event)
        } finally {
            event.recycle()
        }
    }

    /** Opens [text], attaches the view to an activity and hands the test its columns. */
    private fun withEditor(
        text: String,
        block: (EditorView, EditorSessionApi, FloatArray) -> Unit,
    ) {
        val session = UniffiEditorSession()
        val scenario = ActivityScenario.launch(ComponentActivity::class.java)
        try {
            scenario.onActivity { activity ->
                session.open(text.encodeToByteArray())
                val view = EditorView(activity, session, colors())
                activity.setContentView(view)
                view.layout(0, 0, VIEW_WIDTH, VIEW_HEIGHT)
                view.refreshViewport()
                block(view, session, columns(view, session))
            }
        } finally {
            scenario.close()
            session.close()
        }
    }

    /**
     * Screen x of every character boundary, measured by moving the caret.
     * Leaves the caret at offset 0.
     */
    private fun columns(
        view: EditorView,
        session: EditorSessionApi,
    ): FloatArray {
        val text = session.text()
        val columns = FloatArray(text.length + 1)
        for (offset in 0..text.length) {
            session.moveCursor(offset)
            view.refreshViewport()
            columns[offset] = view.caretScreenXPixels() ?: 0f
        }
        session.moveCursor(0)
        view.refreshViewport()
        return columns
    }

    private fun halfLine(view: EditorView): Float = view.lineHeightPx() * 0.5f

    private fun dispatch(
        view: View,
        action: Int,
        x: Float,
        y: Float,
    ) {
        val now = SystemClock.uptimeMillis()
        val event = MotionEvent.obtain(now, now, action, x, y, 0)
        try {
            view.dispatchTouchEvent(event)
        } finally {
            event.recycle()
        }
    }

    private fun clipboardManager(): ClipboardManager = instrumentation.targetContext.getSystemService(ClipboardManager::class.java)

    private fun clipboardText(): String? =
        clipboardManager()
            .primaryClip
            ?.getItemAt(0)
            ?.text
            ?.toString()

    private fun setClipboard(text: String) {
        clipboardManager().setPrimaryClip(ClipData.newPlainText("test", text))
    }

    private fun clearClipboard() {
        setClipboard("")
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
        const val TEXT = "foo bar baz"
    }
}
