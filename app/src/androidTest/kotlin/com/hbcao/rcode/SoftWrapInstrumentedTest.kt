package com.hbcao.rcode

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hbcao.rcode.bridge.UniffiEditorSession
import com.hbcao.rcode.editor.EditorView
import com.hbcao.rcode.state.EditorViewSettings
import com.hbcao.rcode.ui.theme.EditorColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * T-0034 on a device: the visual row geometry of a wrapped document.
 *
 * Every case drives the real [EditorView] and [UniffiEditorSession]; the Rust index is
 * built with the width the view computed, exactly as in the app. Run with
 * `./gradlew :app:connectedDebugAndroidTest --tests '*SoftWrapInstrumentedTest*'`.
 */
@RunWith(AndroidJUnit4::class)
class SoftWrapInstrumentedTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

    /** Opens [text], lays the view out and installs soft wrap with [columns] columns. */
    private fun wrapped(
        text: String,
        columns: Int,
        tabWidth: Int = EditorViewSettings.DEFAULT_TAB_WIDTH,
        block: (UniffiEditorSession, EditorView) -> Unit,
    ) {
        val session = UniffiEditorSession()
        try {
            session.open(text.toByteArray(Charsets.UTF_8))
            val tabResult = session.setTabWidth(tabWidth)
            assertTrue("tab-width install must complete", tabResult.complete)
            instrumentation.runOnMainSync {
                val view = EditorView(instrumentation.targetContext, session, colors())
                view.layout(0, 0, VIEW_WIDTH, VIEW_HEIGHT)
                val settings =
                    EditorViewSettings(
                        softWrap = true,
                        wrapColumns = columns,
                        tabWidth = tabWidth,
                        installedTabWidth = tabWidth,
                    )
                val result = session.setWrapColumns(columns)
                assertTrue("index build must complete", result.complete)
                view.applySettings(settings)
                view.refreshViewport()
                block(session, view)
            }
        } finally {
            session.close()
        }
    }

    @Test
    fun nonDefaultTabWidthKeepsRowsAndHitTestingInSync() {
        // Same mixed input as the Rust/Kotlin parity tests (T-0064).
        wrapped("中\t🙂x", columns = 6, tabWidth = 6) { session, view ->
            assertEquals(3, session.visualRowCount())
            assertEquals(3, view.visualRowCountForTest())
            assertEquals("中", view.visibleRowTextAt(0))
            assertEquals(" ".repeat(6), view.visibleRowTextAt(1))
            assertEquals("🙂x", view.visibleRowTextAt(2))
        }
    }

    @Test
    fun longLineWrapsIntoTheExpectedRowsAndJoinsTheDocumentIndex() {
        wrapped("abcdefghij", columns = 4) { session, view ->
            // "abcdefghij" with 4 columns = 3 rows: abcd / efgh / ij.
            assertEquals(3, session.visualRowCount())
            assertEquals(3, view.visualRowCountForTest())
            assertTrue(view.softWrapEnabledForTest())
            assertEquals("abcd", view.visibleRowTextAt(0))
            assertEquals("efgh", view.visibleRowTextAt(1))
            assertEquals("ij", view.visibleRowTextAt(2))
            // Rows are one line height apart.
            val second = view.rowTopForTest(0, 1)
            val first = view.rowTopForTest(0, 0)
            assertNotNull(second)
            assertNotNull(first)
            assertEquals(view.lineHeightPx(), (second ?: 0f) - (first ?: 0f), 0.5f)
        }
    }

    @Test
    fun tappingTheMiddleOfAContinuationRowHitsTheExpectedByte() {
        wrapped("abcdefghij", columns = 4) { session, view ->
            val secondRowTop = view.rowTopForTest(0, 1) ?: error("row not loaded")
            view.moveCaretForTest(
                view.textOriginXPixels() + 1f,
                secondRowTop + view.lineHeightPx() / 2f,
            )
            // The first character of the second row is 'e', byte offset 4.
            assertEquals(4, session.cursor().byteOffset)
        }
    }

    @Test
    fun disablingWrapRestoresOneRowPerLine() {
        wrapped("abcdefghij", columns = 4) { session, view ->
            assertEquals(3, view.visualRowCountForTest())
            val result = session.setWrapColumns(0)
            assertTrue(result.complete)
            instrumentation.runOnMainSync {
                view.applySettings(EditorViewSettings(softWrap = false, wrapColumns = 0))
                view.refreshViewport()
            }
            assertEquals(1, session.visualRowCount())
            assertEquals(1, view.visualRowCountForTest())
            assertTrue(!view.softWrapEnabledForTest())
            assertEquals(0f, view.maxScrollXPixels(), 0.001f)
        }
    }

    @Test
    fun verticalMovementFollowsVisualRows() {
        wrapped("abcdefghij", columns = 4) { session, view ->
            session.moveCursor(1)
            view.refreshViewport()
            // Down one visual row from column 1 keeps the x and lands on row 1.
            instrumentation.runOnMainSync {
                view.moveCaretVerticalBarAction(1)
            }
            val cursor = session.cursor()
            assertEquals(0, cursor.line)
            assertTrue("caret must move to the second row, was ${cursor.byteOffset}", cursor.byteOffset >= 4)
        }
    }

    @Test
    fun selectionHighlightSurvivesAScrolledWindowAndFindsTheEndpoints() {
        // 300 lines of a wrapped line: the loaded row window no longer starts at row 0
        // once the viewport is scrolled down, which is what hid the highlight (the
        // synthetic row slices are indexed by global row).
        val text = (0 until 300).joinToString("\n") { "abcdefghij" }
        wrapped(text, columns = 4) { session, view ->
            instrumentation.runOnMainSync {
                view.scrollContentForTest(0f, 4 * view.lineHeightPx() * view.visibleRowsForTest())
                view.refreshViewport()
                val x = view.textOriginXPixels() + 2f
                val y = view.lineHeightPx() * 2f
                view.longPressForTest(x, y)
            }
            assertTrue("long press must select a word", !view.selectionForTest().isEmpty)
            assertTrue(
                "the selection must have highlight rows, was ${view.selectionRowCountForTest()}",
                view.selectionRowCountForTest() > 0,
            )
            assertTrue(view.isSelectionMenuShowingForTest())
        }
    }

    @Test
    fun positioningTheCaretAfterScrollingKeepsTheVisibleRowsLoaded() {
        // Scrolling does not move the caret, so a fetch anchored on the old caret would
        // leave the rows the user is looking at without layouts.
        val text = (0 until 300).joinToString("\n") { "abcdefghij" }
        wrapped(text, columns = 4) { _, view ->
            instrumentation.runOnMainSync {
                view.scrollContentForTest(0f, 3f * view.lineHeightPx() * view.visibleRowsForTest())
            }
            val scrollY = view.scrollOffsetsForTest().second
            val topRow = (scrollY / view.lineHeightPx()).toInt()
            assertNotNull("precondition: the scrolled rows are loaded", view.visibleRowTextAt(topRow + 3))

            instrumentation.runOnMainSync {
                view.moveCaretForTest(
                    view.textOriginXPixels() + 1f,
                    3f * view.lineHeightPx() + view.lineHeightPx() / 2f,
                )
            }

            val topAfter = (view.scrollOffsetsForTest().second / view.lineHeightPx()).toInt()
            assertNotNull(
                "the visible rows must stay loaded after positioning the caret",
                view.visibleRowTextAt(topAfter + 3),
            )
        }
    }

    @Test
    fun shrinkingTheViewportForTheImeThenTappingKeepsTheRowsLoaded() {
        // Wrap off, IME open (shorter view), a fast scroll, then a tap: every visible
        // row must still have a layout, and the tap must land on a character.
        val text = (0 until 400).joinToString("\n") { "line $it with some text" }
        val session = UniffiEditorSession()
        try {
            session.open(text.toByteArray(Charsets.UTF_8))
            instrumentation.runOnMainSync {
                val view = EditorView(instrumentation.targetContext, session, colors())
                view.layout(0, 0, VIEW_WIDTH, VIEW_HEIGHT)
                view.refreshViewport()
                // A fast scroll (two flings' worth of rows at once).
                view.scrollContentForTest(0f, 30f * view.lineHeightPx())
                // The IME opens: adjustResize shrinks the view and onSizeChanged runs.
                view.layout(0, 0, VIEW_WIDTH, VIEW_HEIGHT / 2)
                val scrollY = view.scrollOffsetsForTest().second
                val topRow = (scrollY / view.lineHeightPx()).toInt()
                assertNotNull("rows must stay loaded after the resize", view.visibleRowTextAt(topRow + 1))

                session.moveCursor(0)
                view.refreshViewport()
                val topAfterRefresh = (view.scrollOffsetsForTest().second / view.lineHeightPx()).toInt()
                assertNotNull(
                    "a refresh must not unload the visible rows",
                    view.visibleRowTextAt(topAfterRefresh + 1),
                )

                view.moveCaretForTest(view.textOriginXPixels() + 2f, view.lineHeightPx() * 2f)
                assertTrue("the tap must place the caret", session.cursor().byteOffset > 0)
                val topAfterTap = (view.scrollOffsetsForTest().second / view.lineHeightPx()).toInt()
                assertNotNull(
                    "the tap must leave the visible rows loaded",
                    view.visibleRowTextAt(topAfterTap + 1),
                )
            }
        } finally {
            session.close()
        }
    }

    private fun colors() =
        EditorColors(
            background = 0xFFFFFFFF.toInt(),
            text = 0xFF000000.toInt(),
            caret = 0xFF6750A4.toInt(),
            composingUnderline = 0xFF6750A4.toInt(),
            selection = 0x486750A4,
            lineNumber = 0xFF49454F.toInt(),
        )

    private companion object {
        const val VIEW_WIDTH = 720
        const val VIEW_HEIGHT = 1280
    }
}
