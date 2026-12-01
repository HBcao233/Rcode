package com.hbcao.rcode

import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hbcao.rcode.bridge.UniffiEditorSession
import com.hbcao.rcode.editor.EditorSessionApi
import com.hbcao.rcode.editor.EditorView
import com.hbcao.rcode.ui.theme.EditorColors
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * T-0021 on a device: font-size changes and the line-number gutter against a real
 * Rust session.
 *
 * The tests drive the view through its internal hooks, like the T-0015/T-0031 suites,
 * so they stay deterministic. The physical gestures (IME composing underlines, handle
 * dragging at a new size, 10 MB scrolling) are manual cases in the task file.
 */
@RunWith(AndroidJUnit4::class)
class EditorSettingsInstrumentedTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val session: EditorSessionApi = UniffiEditorSession()

    @After
    fun tearDown() {
        session.close()
    }

    /** U5: taller glyphs mean a taller row and fewer fully visible rows. */
    @Test
    fun biggerFontMeansTallerLinesAndFewerRows() {
        instrumentation.runOnMainSync {
            val view = openSessionView(document(200))
            val lineHeightBefore = view.lineHeightPx()
            val rowsBefore = view.visibleRowsForTest()

            view.setTextSizeSp(24f)

            assertEquals(24, view.textSizeSpForTest())
            assertTrue("line height must grow with the font", view.lineHeightPx() > lineHeightBefore)
            assertTrue("fewer rows fit at a bigger font", view.visibleRowsForTest() < rowsBefore)
        }
    }

    /** U4: 8..32 with whole points; fractions round and out-of-range values clamp. */
    @Test
    fun fontSizeIsClampedToTheSupportedRange() {
        instrumentation.runOnMainSync {
            val view = openSessionView(document(20))

            view.setTextSizeSp(4f)
            assertEquals(8, view.textSizeSpForTest())

            view.setTextSizeSp(60f)
            assertEquals(32, view.textSizeSpForTest())

            view.setTextSizeSp(14.6f)
            assertEquals(15, view.textSizeSpForTest())
        }
    }

    /** U2: neither setting is a document change; no version, no undo step. */
    @Test
    fun settingsNeverTouchTheDocument() {
        instrumentation.runOnMainSync {
            val view = openSessionView(document(20))
            val versionBefore = session.version()

            view.setTextSizeSp(20f)
            view.setLineNumbersVisible(true)

            assertEquals(versionBefore, session.version())
            assertEquals("0123456789", session.text().lineSequence().first())
        }
    }

    /** Q-T21-4: the first visible line stays the anchor and the caret stays visible. */
    @Test
    fun fontChangeKeepsTheAnchorAndTheCaret() {
        instrumentation.runOnMainSync {
            val view = openSessionView(document(200))
            session.moveCursor(0)
            view.refreshViewport()
            assertEquals(0, view.firstVisibleLine)
            val caretByte = session.cursor().byteOffset

            view.setTextSizeSp(28f)

            assertEquals(caretByte, session.cursor().byteOffset)
            assertEquals("Q-T21-4: the top line is the anchor", 0, view.firstVisibleLine)
            val caretX = view.caretScreenXPixels()
            assertNotNull("the caret line must stay loaded", caretX)
            assertTrue(caretX!! >= view.textOriginXPixels())
            assertTrue(caretX <= VIEW_WIDTH.toFloat())
        }
    }

    /** U7/U8: the gutter moves the text origin but never takes part in hit testing. */
    @Test
    fun lineNumbersMoveTheTextOriginAndIgnoreTouches() {
        instrumentation.runOnMainSync {
            val view = openSessionView(document(200))
            assertEquals("no view padding in the test view", 0f, view.textOriginXPixels(), 0f)

            view.setLineNumbersVisible(true)

            assertTrue("the text moves right of the gutter", view.textOriginXPixels() > 0f)
            assertEquals(view.gutterWidthPixels(), view.textOriginXPixels(), 0f)
            assertEquals("the first row is labelled 1", "1", view.lineNumberLabelForTest(0))

            // A tap in the gutter is pure decoration (Q-T21-2).
            session.moveCursor(5)
            view.refreshViewport()
            val caretBefore = session.cursor().byteOffset
            val selectionBefore = session.selection()
            view.moveCaretForTest(1f, view.lineHeightPx() * 2.5f)
            assertEquals(caretBefore, session.cursor().byteOffset)
            assertEquals(selectionBefore, session.selection())

            // The first text column is reachable right after the gutter.
            view.moveCaretForTest(view.textOriginXPixels() + 1f, view.lineHeightPx() * 2.5f)
            assertEquals(2 * (LINE_LENGTH + 1), session.cursor().byteOffset)
        }
    }

    /** U8: the gutter does not follow the horizontal scroll. */
    @Test
    fun gutterStaysFixedWhileScrollingHorizontally() {
        instrumentation.runOnMainSync {
            val long = "x".repeat(2_000)
            val view = openSessionView(("$long\n" + document(50)).encodeToByteArray())
            view.setLineNumbersVisible(true)
            val origin = view.textOriginXPixels()

            view.scrollContentForTest(300f, 0f)

            assertTrue("expected a horizontal scroll", view.scrollXPixels > 0f)
            assertEquals(origin, view.textOriginXPixels(), 0f)
            assertEquals("1", view.lineNumberLabelForTest(0))
        }
    }

    /** U9: the width changes once, when 9 lines become 10. */
    @Test
    fun gutterWidensFromOneToTwoDigits() {
        instrumentation.runOnMainSync {
            val view = openSessionView(document(9))
            view.setLineNumbersVisible(true)
            val oneDigit = view.gutterWidthPixels()

            session.insertText("\n")
            view.refreshViewport()

            assertTrue("10 lines need a second digit", view.gutterWidthPixels() > oneDigit)
        }
    }

    /** U9: the width changes once, when 99 lines become 100. */
    @Test
    fun gutterWidensFromTwoToThreeDigits() {
        instrumentation.runOnMainSync {
            val view = openSessionView(document(99))
            view.setLineNumbersVisible(true)
            val twoDigits = view.gutterWidthPixels()

            session.insertText("\n")
            view.refreshViewport()

            assertTrue("100 lines need a third digit", view.gutterWidthPixels() > twoDigits)
        }
    }

    /** U9: turning the gutter off restores the layout and the horizontal range. */
    @Test
    fun turningLineNumbersOffRestoresTheLayout() {
        instrumentation.runOnMainSync {
            val long = "x".repeat(2_000)
            val view = openSessionView(("$long\n" + document(20)).encodeToByteArray())
            val rangeWithout = view.maxScrollXPixels()

            view.setLineNumbersVisible(true)
            val rangeWith = view.maxScrollXPixels()
            assertTrue("the gutter narrows the text area, so more can be scrolled", rangeWith > rangeWithout)

            view.setLineNumbersVisible(false)

            assertEquals(0f, view.textOriginXPixels(), 0f)
            assertEquals(0f, view.gutterWidthPixels(), 0f)
            assertEquals(rangeWithout, view.maxScrollXPixels(), 1f)
        }
    }

    private fun openSessionView(bytes: ByteArray): EditorView {
        session.open(bytes)
        val view = EditorView(instrumentation.targetContext, session, colors())
        view.layout(0, 0, VIEW_WIDTH, VIEW_HEIGHT)
        view.refreshViewport()
        return view
    }

    private fun document(lines: Int): ByteArray = (0 until lines).joinToString("\n") { "0123456789" }.encodeToByteArray()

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

        /** "0123456789" is 10 bytes. */
        const val LINE_LENGTH = 10
    }
}
