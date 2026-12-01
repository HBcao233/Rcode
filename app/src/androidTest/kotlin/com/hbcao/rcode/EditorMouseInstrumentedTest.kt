package com.hbcao.rcode

import android.graphics.Color
import android.os.Build
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import androidx.activity.ComponentActivity
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hbcao.rcode.bridge.UniffiEditorSession
import com.hbcao.rcode.editor.DocumentFormat
import com.hbcao.rcode.editor.EditorCursorState
import com.hbcao.rcode.editor.EditorSessionApi
import com.hbcao.rcode.editor.EditorView
import com.hbcao.rcode.editor.EditorViewportSnapshot
import com.hbcao.rcode.editor.EncodedDocument
import com.hbcao.rcode.editor.OpenedDocumentState
import com.hbcao.rcode.ui.theme.EditorColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * T-0030 on a device: a mouse (USB / Bluetooth / DeX / Chromebook) is turned into caret
 * moves, drag selections, a context menu and wheel scrolling, against the real
 * `EditorView` and `UniffiEditorSession`.
 *
 * Events are built with `MotionEvent.obtain` and `source = SOURCE_MOUSE` and dispatched
 * through `dispatchTouchEvent` / `dispatchGenericMotionEvent`, so the real dispatch path
 * (including the button/axis extraction) is exercised, not a test-only shortcut. The
 * wheel-with-a-button-state overload needs API 29, so the class is skipped before that.
 */
@RunWith(AndroidJUnit4::class)
class EditorMouseInstrumentedTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

    @Before
    fun requireMouseEventOverload() {
        assumeTrue(
            "mouse MotionEvents with a button state need API 29",
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q,
        )
    }

    // region left button (U1–U3)

    @Test
    fun leftClickMovesTheCaretWithoutEditing() {
        withEditor(TEXT) { view, session, columns ->
            val version = session.version()

            click(view, columns[5] + 1f, halfLine(view))

            assertEquals(5, session.cursor().byteOffset)
            assertEquals("a click must not edit the document", version, session.version())
        }
    }

    @Test
    fun leftClickOnTheLineEndPlacesTheCaretThere() {
        withEditor(TEXT) { view, session, columns ->
            click(view, columns[TEXT.length] + 1f, halfLine(view))

            assertEquals(TEXT.length, session.cursor().byteOffset)
        }
    }

    @Test
    fun leftClickBelowTheLastLineGoesToTheEndOfTheDocument() {
        withEditor(TEXT) { view, session, columns ->
            click(view, columns[0] + 1f, view.lineHeightPx() * 3f)

            assertEquals(TEXT.length, session.cursor().byteOffset)
        }
    }

    @Test
    fun leftClickOnAnEmptyLinePlacesTheCaretAtItsStart() {
        withEditor("one\n\ntwo") { view, session, _ ->
            click(view, 1f, view.lineHeightPx() + view.lineHeightPx() * 0.5f)

            assertEquals(4, session.cursor().byteOffset)
        }
    }

    @Test
    fun leftDragSelectsFromThePressedCharacter() {
        withEditor(TEXT) { view, session, columns ->
            val y = halfLine(view)

            press(view, columns[4] + 1f, y)
            move(view, columns[10] + 1f, y)
            release(view, columns[10] + 1f, y)

            val selection = session.selection()
            assertEquals(4, selection.startByte)
            assertEquals(10, selection.endByte)
            assertEquals(10, session.cursor().byteOffset)
            assertTrue("the selection must be painted", view.selectionRowCountForTest() >= 1)
            assertFalse("a mouse drag must not open the menu (Q-T30-4)", view.isSelectionMenuShowingForTest())
            assertEquals("bar b", session.selectedText(64))
        }
    }

    @Test
    fun leftDragInsideTheViewportDoesNotScroll() {
        withEditor(manyLines(200)) { view, session, _ ->
            view.scrollContentForTest(0f, view.lineHeightPx() * 20f)
            val before = view.scrollOffsetsForTest()
            val y = view.lineHeightPx() * 2.5f

            press(view, 10f, y)
            move(view, 300f, y + view.lineHeightPx())
            release(view, 300f, y + view.lineHeightPx())

            assertEquals(before, view.scrollOffsetsForTest())
        }
    }

    @Test
    fun shiftClickExtendsFromTheCurrentCaretAndShrinksBack() {
        withEditor(TEXT) { view, session, columns ->
            session.moveCursor(7)
            view.refreshViewport()
            val y = halfLine(view)

            click(view, columns[2] + 1f, y, shift = true)
            assertEquals(2, session.selection().startByte)
            assertEquals(7, session.selection().endByte)
            assertEquals(2, session.cursor().byteOffset)

            // The anchor stays at the far end, so clicking back towards it shrinks.
            click(view, columns[5] + 1f, y, shift = true)
            assertEquals(5, session.selection().startByte)
            assertEquals(7, session.selection().endByte)
        }
    }

    // endregion

    // region right button (U4–U5)

    @Test
    fun rightClickOnTheSelectionKeepsItAndShowsTheMenu() {
        withEditor(TEXT) { view, session, columns ->
            view.longPressForTest(x = columns[5] + 1f, y = halfLine(view))
            val selection = session.selection()
            val caret = session.cursor().byteOffset

            rightClick(view, columns[5] + 1f, halfLine(view))

            assertEquals(selection, session.selection())
            assertEquals(caret, session.cursor().byteOffset)
            assertTrue("right click must show the menu", view.isSelectionMenuShowingForTest())
        }
    }

    @Test
    fun rightClickOutsideTheSelectionCollapsesItThere() {
        withEditor(TEXT) { view, session, columns ->
            view.longPressForTest(x = columns[5] + 1f, y = halfLine(view))

            // The button-state variant (ACTION_DOWN + BUTTON_SECONDARY, Q-T30-1).
            rightClick(view, columns[0] + 1f, halfLine(view), viaButtonState = true)

            assertTrue("right click outside the selection collapses it", session.selection().isEmpty)
            assertEquals(0, session.cursor().byteOffset)
            assertTrue("the menu must still show", view.isSelectionMenuShowingForTest())
        }
    }

    @Test
    fun rightClickWithNoSelectionShowsTheMenuWithoutFocusingOrTyping() {
        withEditor(TEXT) { view, _, columns ->
            view.clearFocus()
            val keyboards = view.keyboardShowCountForTest()

            rightClick(view, columns[0] + 1f, halfLine(view))

            assertTrue("the menu must show with an empty selection", view.isSelectionMenuShowingForTest())
            assertFalse("right click must not focus the editor", view.isFocused)
            assertEquals("right click must not open the IME", keyboards, view.keyboardShowCountForTest())
        }
    }

    @Test
    fun rightClickDoesNotScrollOrEdit() {
        withEditor(manyLines(200)) { view, session, _ ->
            view.scrollContentForTest(0f, view.lineHeightPx() * 10f)
            val version = session.version()
            val before = view.scrollOffsetsForTest()

            rightClick(view, 100f, view.lineHeightPx() * 2f)

            assertEquals(before, view.scrollOffsetsForTest())
            assertEquals(version, session.version())
        }
    }

    // endregion

    // region wheel (U6–U7)

    @Test
    fun oneWheelNotchScrollsThreeLines() {
        withEditor(manyLines(200)) { view, _, _ ->
            // Turning the wheel down reports a negative axis value and scrolls down.
            wheel(view, vertical = -1f)

            assertEquals(3 * view.lineHeightPx(), view.scrollOffsetsForTest().second, 0.5f)
        }
    }

    @Test
    fun wheelUpScrollsBackTowardsTheTop() {
        withEditor(manyLines(200)) { view, _, _ ->
            wheel(view, vertical = -2f)
            val scrolled = view.scrollOffsetsForTest().second

            wheel(view, vertical = 1f)

            assertEquals(scrolled - 3 * view.lineHeightPx(), view.scrollOffsetsForTest().second, 0.5f)
        }
    }

    @Test
    fun fractionalAxisValuesScrollOneNotchTogether() {
        withEditor(manyLines(200)) { view, _, _ ->
            wheel(view, vertical = -0.5f)
            assertEquals(0f, view.scrollOffsetsForTest().second, 0f)

            wheel(view, vertical = -0.5f)

            assertEquals(3 * view.lineHeightPx(), view.scrollOffsetsForTest().second, 0.5f)
        }
    }

    @Test
    fun shiftWheelScrollsHorizontallyOnly() {
        withEditor(LONG_LINE) { view, _, _ ->
            // Wheel down + Shift scrolls to the right.
            wheel(view, vertical = -1f, shift = true)

            val (x, y) = view.scrollOffsetsForTest()
            assertEquals(horizontalNotch(view), x, 0.5f)
            assertEquals("Shift+wheel must not scroll vertically", 0f, y, 0f)
        }
    }

    @Test
    fun theNativeHorizontalAxisScrollsRight() {
        withEditor(LONG_LINE) { view, _, _ ->
            // A trackpad swipe left reports a negative H axis and scrolls right.
            wheel(view, horizontal = -1f)

            val (x, y) = view.scrollOffsetsForTest()
            assertEquals(horizontalNotch(view), x, 0.5f)
            assertEquals(0f, y, 0f)
        }
    }

    @Test
    fun wheelStopsAtTheFirstAndLastLine() {
        withEditor(manyLines(200)) { view, _, _ ->
            repeat(200) { wheel(view, vertical = -1f) }
            assertEquals(view.maxScrollYPixels(), view.scrollOffsetsForTest().second, 0f)

            repeat(200) { wheel(view, vertical = 1f) }
            assertEquals(0f, view.scrollOffsetsForTest().second, 0f)
        }
    }

    @Test
    fun wheelDoesNotMoveTheCaretEditOrReadTheDocument() {
        val session = TextCountingSession(UniffiEditorSession())
        val scenario = ActivityScenario.launch(ComponentActivity::class.java)
        try {
            scenario.onActivity { activity ->
                val view = openEditor(activity, session, manyLines(200))
                session.moveCursor(0)
                view.refreshViewport()
                val version = session.version()
                val caret = session.cursor()
                val textCalls = session.textCalls

                wheel(view, vertical = -1f)
                wheel(view, horizontal = -1f)

                assertEquals(caret, session.cursor())
                assertEquals(version, session.version())
                assertFalse("a wheel scroll is not an edit", session.canUndo())
                assertEquals("a wheel scroll must not read the text", textCalls, session.textCalls)
            }
        } finally {
            scenario.close()
            session.close()
        }
    }

    /**
     * Dragging to the bottom edge keeps extending the selection while the viewport
     * auto-scrolls (U2). The scroll steps run on the next animation frame, so the check
     * polls instead of assuming a frame has been drawn.
     */
    @Test
    fun mouseDragAtTheBottomEdgeAutoScrolls() {
        val session = UniffiEditorSession()
        val scenario = ActivityScenario.launch(ComponentActivity::class.java)
        try {
            lateinit var view: EditorView
            scenario.onActivity { activity ->
                view = openEditor(activity, session, manyLines(200))
                val y = view.lineHeightPx() * 2.5f
                press(view, 10f, y)
                move(view, 10f, VIEW_HEIGHT - 2f)
            }
            val before: Pair<Float, Float> = readOnMainThread { view.scrollOffsetsForTest() }

            val deadline = SystemClock.uptimeMillis() + AUTO_SCROLL_TIMEOUT_MS
            var scrolled = before
            while (scrolled.second <= before.second && SystemClock.uptimeMillis() < deadline) {
                SystemClock.sleep(FRAME_POLL_MS)
                scrolled = readOnMainThread { view.scrollOffsetsForTest() }
            }
            onMainThread { release(view, 10f, VIEW_HEIGHT - 2f) }

            assertTrue("dragging into the bottom edge must auto-scroll", scrolled.second > before.second)
            assertEquals("the drag itself must not scroll sideways", before.first, scrolled.first, 0f)
            assertTrue(
                "the selection must grow with the auto-scroll",
                session.selection().endByte > session.selection().startByte,
            )
        } finally {
            scenario.close()
            session.close()
        }
    }

    @Test
    fun mouseDragDoesNotReadTheDocument() {
        val session = TextCountingSession(UniffiEditorSession())
        val scenario = ActivityScenario.launch(ComponentActivity::class.java)
        try {
            scenario.onActivity { activity ->
                val view = openEditor(activity, session, manyLines(200))
                val textCalls = session.textCalls
                val y = view.lineHeightPx() * 2.5f

                press(view, 10f, y)
                move(view, 400f, y + view.lineHeightPx() * 2f)
                release(view, 400f, y + view.lineHeightPx() * 2f)

                assertEquals("a drag selection must not read the text", textCalls, session.textCalls)
            }
        } finally {
            scenario.close()
            session.close()
        }
    }

    // endregion

    private fun onMainThread(block: () -> Unit): Unit = instrumentation.runOnMainSync(block)

    private fun <T> readOnMainThread(block: () -> T): T {
        var result: T? = null
        instrumentation.runOnMainSync { result = block() }
        @Suppress("UNCHECKED_CAST")
        return result as T
    }

    /** Opens [text] in a laid-out [EditorView] attached to [activity]. */
    private fun openEditor(
        activity: ComponentActivity,
        session: EditorSessionApi,
        text: String,
    ): EditorView {
        session.open(text.encodeToByteArray())
        val view = EditorView(activity, session, colors())
        activity.setContentView(view)
        view.layout(0, 0, VIEW_WIDTH, VIEW_HEIGHT)
        view.refreshViewport()
        return view
    }

    /** Opens [text] and hands the test its columns; everything runs on the main thread. */
    private fun withEditor(
        text: String,
        block: (EditorView, EditorSessionApi, FloatArray) -> Unit,
    ) {
        val session = UniffiEditorSession()
        val scenario = ActivityScenario.launch(ComponentActivity::class.java)
        try {
            scenario.onActivity { activity ->
                val view = openEditor(activity, session, text)
                block(view, session, columns(view, session))
            }
        } finally {
            scenario.close()
            session.close()
        }
    }

    /**
     * Screen x of every character boundary, measured by moving the caret (T-0015).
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

    private fun horizontalNotch(view: EditorView): Float = 48f * view.resources.displayMetrics.density

    private fun click(
        view: View,
        x: Float,
        y: Float,
        shift: Boolean = false,
    ) {
        press(view, x, y, shift)
        release(view, x, y, shift)
    }

    private fun press(
        view: View,
        x: Float,
        y: Float,
        shift: Boolean = false,
    ) = dispatchTouch(view, MotionEvent.ACTION_DOWN, x, y, BUTTON_PRIMARY, shift)

    private fun move(
        view: View,
        x: Float,
        y: Float,
    ) = dispatchTouch(view, MotionEvent.ACTION_MOVE, x, y, BUTTON_PRIMARY)

    private fun release(
        view: View,
        x: Float,
        y: Float,
        shift: Boolean = false,
    ) = dispatchTouch(view, MotionEvent.ACTION_UP, x, y, buttons = 0, shift = shift)

    /**
     * Right click at a point. [viaButtonState] picks the `ACTION_DOWN` + `BUTTON_SECONDARY`
     * variant, otherwise `ACTION_BUTTON_PRESS` / `ACTION_BUTTON_RELEASE` is used with the
     * button in the (non-public) upper bits of the action, which is how the platform
     * reports it (Q-T30-1).
     */
    private fun rightClick(
        view: View,
        x: Float,
        y: Float,
        viaButtonState: Boolean = false,
    ) {
        if (viaButtonState) {
            dispatchTouch(view, MotionEvent.ACTION_DOWN, x, y, BUTTON_SECONDARY)
            dispatchTouch(view, MotionEvent.ACTION_UP, x, y, buttons = 0)
            return
        }
        dispatchTouch(view, MotionEvent.ACTION_BUTTON_PRESS, x, y, buttons = 0, actionButton = BUTTON_SECONDARY)
        dispatchTouch(view, MotionEvent.ACTION_BUTTON_RELEASE, x, y, buttons = 0, actionButton = BUTTON_SECONDARY)
    }

    /** One wheel event with the given axis values (`ACTION_SCROLL`); negative = down / left. */
    private fun wheel(
        view: View,
        vertical: Float = 0f,
        horizontal: Float = 0f,
        shift: Boolean = false,
    ) {
        val event =
            mouseEvent(
                action = MotionEvent.ACTION_SCROLL,
                x = 100f,
                y = 100f,
                metaState = if (shift) KeyEvent.META_SHIFT_ON else 0,
                verticalAxis = vertical,
                horizontalAxis = horizontal,
            )
        try {
            view.dispatchGenericMotionEvent(event)
        } finally {
            event.recycle()
        }
    }

    private fun dispatchTouch(
        view: View,
        action: Int,
        x: Float,
        y: Float,
        buttons: Int = 0,
        shift: Boolean = false,
        actionButton: Int = 0,
    ) {
        val event =
            mouseEvent(
                action = action,
                x = x,
                y = y,
                buttonState = buttons,
                metaState = if (shift) KeyEvent.META_SHIFT_ON else 0,
                actionButton = actionButton,
            )
        try {
            view.dispatchTouchEvent(event)
        } finally {
            event.recycle()
        }
    }

    @Suppress("LongParameterList")
    private fun mouseEvent(
        action: Int,
        x: Float,
        y: Float,
        buttonState: Int = 0,
        metaState: Int = 0,
        actionButton: Int = 0,
        verticalAxis: Float = 0f,
        horizontalAxis: Float = 0f,
    ): MotionEvent {
        val now = SystemClock.uptimeMillis()
        val properties =
            MotionEvent.PointerProperties().apply {
                id = 0
                toolType = MotionEvent.TOOL_TYPE_MOUSE
            }
        val coords =
            MotionEvent.PointerCoords().apply {
                this.x = x
                this.y = y
                pressure = 1f
                size = 1f
                if (verticalAxis != 0f) setAxisValue(MotionEvent.AXIS_VSCROLL, verticalAxis)
                if (horizontalAxis != 0f) setAxisValue(MotionEvent.AXIS_HSCROLL, horizontalAxis)
            }
        val encodedAction = if (actionButton != 0) action or (actionButton shl ACTION_BUTTON_SHIFT) else action
        return MotionEvent.obtain(
            now,
            now,
            encodedAction,
            1,
            arrayOf(properties),
            arrayOf(coords),
            metaState,
            buttonState,
            1f,
            1f,
            0,
            0,
            InputDevice.SOURCE_MOUSE,
            0,
        )
    }

    private fun manyLines(count: Int): String = (0 until count).joinToString("\n") { "line $it" }

    private fun colors() =
        EditorColors(
            background = Color.WHITE,
            text = Color.BLACK,
            caret = Color.BLACK,
            composingUnderline = Color.BLACK,
            selection = Color.argb(72, 0, 0, 0),
            lineNumber = Color.GRAY,
        )

    /** Counts `text()` reads so a scroll can be asserted not to copy the document (U9). */
    private class TextCountingSession(
        private val delegate: EditorSessionApi,
    ) : EditorSessionApi by delegate {
        var textCalls = 0
            private set

        override fun open(bytes: ByteArray): OpenedDocumentState = delegate.open(bytes)

        override fun text(): String {
            textCalls += 1
            return delegate.text()
        }

        override fun viewport(
            firstLine: Int,
            maxLines: Int,
        ): EditorViewportSnapshot = delegate.viewport(firstLine, maxLines)

        override fun cursor(): EditorCursorState = delegate.cursor()

        override fun version(): Long = delegate.version()

        override fun format(): DocumentFormat = delegate.format()

        override fun encode(format: DocumentFormat): EncodedDocument = delegate.encode(format)
    }

    private companion object {
        const val VIEW_WIDTH = 1_080
        const val VIEW_HEIGHT = 600
        const val TEXT = "foo bar baz"

        /** Wide enough to need horizontal scrolling in the test viewport. */
        val LONG_LINE = "x".repeat(400)

        const val BUTTON_PRIMARY = 1
        const val BUTTON_SECONDARY = 2

        /** `MotionEvent.ACTION_BUTTON_SHIFT`, which the public API does not expose. */
        const val ACTION_BUTTON_SHIFT = 8

        const val AUTO_SCROLL_TIMEOUT_MS = 3_000L
        const val FRAME_POLL_MS = 16L
    }
}
