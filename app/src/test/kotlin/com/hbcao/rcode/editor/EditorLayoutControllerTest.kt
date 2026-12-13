package com.hbcao.rcode.editor

import android.util.DisplayMetrics
import com.hbcao.rcode.ui.theme.LightEditorColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

private const val DOCUMENT_ID = 1L

private const val GUTTER_DIGIT_WIDTH = 7f

private const val DENSITY = 2f

/** Gutter paddings in px, derived from the same dp constants the production code uses. */
private const val GUTTER_PADDING_START_PX = LineNumberGutter.PADDING_START_DP * DENSITY

private const val GUTTER_PADDING_END_PX = LineNumberGutter.PADDING_END_DP * DENSITY

/** 40 lines, so a fetch can be anchored on the last line the caret is on. */
private val TEXT: String = (1..40).joinToString("\n") { line -> "line $line" }

private fun displayMetrics(): DisplayMetrics = DisplayMetrics().apply { density = DENSITY }

/**
 * JVM tests for the layout controller (T-0076, T-0085 Q-T85-6).
 *
 * The fake host supplies the geometry and a [FakeEditorSession] supplies the viewport,
 * so the whole "fetch → lay out → gutter/labels → caret" transition runs without an
 * emulator. Android graphics are stubs (`unitTests.isReturnDefaultValues`): what these
 * tests assert is the controller's own arithmetic and the arguments it sends to the
 * session, not measured text widths (those stay with the instrumented tests).
 */
class EditorLayoutControllerTest {
    @Test
    fun visibleRowsForDividesTheTextAreaByTheLineHeight() {
        val fixture = Fixture(TEXT, heightPx = 200, paddingTopPx = 20, paddingBottomPx = 20, lineHeightPx = 15f)

        assertEquals(10, fixture.controller.visibleRowsFor(fixture.host.heightPx))
    }

    @Test
    fun visibleRowsForNeverReturnsZero() {
        val fixture = Fixture(TEXT, heightPx = 10, paddingTopPx = 10, lineHeightPx = 20f)

        assertEquals(1, fixture.controller.visibleRowsFor(fixture.host.heightPx))
    }

    @Test
    fun updateVisibleRowsStoresTheRowCountAndGrowsTheCache() {
        val fixture = Fixture(TEXT, heightPx = 200, lineHeightPx = 20f)
        fixture.layout.lineCount = 40

        assertEquals(10, fixture.controller.updateVisibleRows())
        assertEquals(10, fixture.layout.visibleRows)
        assertEquals(EditorLineLayoutCache.capacityFor(10), fixture.layout.layoutCache.capacity)
    }

    @Test
    fun updateGutterWidthFollowsTheLineCountAndVisibility() {
        val fixture = Fixture(TEXT, lineNumbersVisible = true)

        fixture.layout.lineCount = 9
        fixture.controller.updateGutterWidth()
        assertEquals(
            GUTTER_DIGIT_WIDTH + GUTTER_PADDING_START_PX + GUTTER_PADDING_END_PX,
            fixture.paint.gutterWidth,
            0.001f,
        )

        fixture.layout.lineCount = 1_234
        fixture.controller.updateGutterWidth()
        assertEquals(
            4 * GUTTER_DIGIT_WIDTH + GUTTER_PADDING_START_PX + GUTTER_PADDING_END_PX,
            fixture.paint.gutterWidth,
            0.001f,
        )

        fixture.paint.lineNumbersVisible = false
        fixture.controller.updateGutterWidth()
        assertEquals(0f, fixture.paint.gutterWidth, 0f)
    }

    @Test
    fun textOriginAndTextAreaFollowThePaddingAndGutter() {
        val fixture = Fixture(TEXT, paddingLeftPx = 10, paddingRightPx = 5, lineNumbersVisible = true)
        fixture.layout.lineCount = 1_234
        fixture.controller.updateGutterWidth()

        val gutterWidth = 4 * GUTTER_DIGIT_WIDTH + GUTTER_PADDING_START_PX + GUTTER_PADDING_END_PX
        assertEquals(fixture.host.paddingLeftPx + gutterWidth, fixture.controller.textOriginX(), 0.001f)
        val textAreaWidth = fixture.host.widthPx - fixture.host.paddingLeftPx - fixture.host.paddingRightPx
        assertEquals((textAreaWidth - gutterWidth).toInt(), fixture.controller.textAreaWidthPx())
    }

    @Test
    fun loadViewportFetchesThreeScreensAnchoredOneScreenAbove() {
        val fixture = Fixture(TEXT)

        fixture.controller.loadViewport(rows = 5, anchorRow = 39)

        assertEquals(listOf(34 to 15), fixture.session.viewportCalls)
        assertEquals(34, fixture.layout.layoutFirstRow)
        assertEquals(6, fixture.layout.laidOutRows.size)
        assertEquals(34, fixture.layout.loadedFirstLine)
        assertEquals(6, fixture.layout.loadedLineCount)
        assertEquals(40, fixture.layout.lineCount)
        assertEquals(40, fixture.layout.visualRowCount)
    }

    @Test
    fun loadViewportClampsTheWindowToMaxViewportLines() {
        val fixture = Fixture(TEXT)

        fixture.controller.loadViewport(rows = 4_000, anchorRow = 0)

        assertEquals(0 to MAX_VIEWPORT_LINES, fixture.session.viewportCalls.first())
        assertEquals(40, fixture.layout.laidOutRows.size)
    }

    @Test
    fun loadViewportReportsEachVersionOnlyOnce() {
        val fixture = Fixture(TEXT)

        fixture.controller.loadViewport(rows = 5, anchorRow = 39)
        assertEquals(listOf(1L), fixture.host.versionChanges)

        fixture.controller.loadViewport(rows = 5, anchorRow = 39)
        assertEquals(listOf(1L), fixture.host.versionChanges)

        fixture.session.insertText("!")
        fixture.controller.loadViewport(rows = 5, anchorRow = 39)
        assertEquals(listOf(1L, 2L), fixture.host.versionChanges)
    }

    @Test
    fun loadViewportRefreshesTheLineNumberLabels() {
        val fixture = Fixture(TEXT, lineNumbersVisible = true)

        fixture.controller.loadViewport(rows = 5, anchorRow = 39)

        assertEquals("35", fixture.paint.lineNumberLabels.labelAt(34))
        assertEquals("40", fixture.paint.lineNumberLabels.labelAt(39))
        assertNull(fixture.paint.lineNumberLabels.labelAt(40))
    }

    @Test
    fun loadViewportStoresTheCaretGeometryThenClamps() {
        val fixture = Fixture(TEXT)

        fixture.controller.loadViewport(rows = 5, anchorRow = 39)

        assertEquals(1, fixture.caretSnapshots.size)
        assertEquals(1, fixture.clampCalls)
        assertNotNull(fixture.layout.caretRect)
    }

    @Test
    fun applyViewSizeDropsTheCacheOnlyOnAWidthChange() {
        val fixture = Fixture(TEXT)
        fixture.layout.layoutWindowPx = 123f
        fixture.layout.maxLineWidth = 9f
        val cache = fixture.layout.layoutCache

        fixture.controller.applyViewSize(rows = 200, widthChanged = true)

        assertEquals(200, fixture.layout.visibleRows)
        assertEquals(0f, fixture.layout.layoutWindowPx, 0f)
        assertEquals(0f, fixture.layout.maxLineWidth, 0f)
        assertNotSame(cache, fixture.layout.layoutCache)
        assertEquals(EditorLineLayoutCache.capacityFor(200), fixture.layout.layoutCache.capacity)

        val kept = fixture.layout.layoutCache
        fixture.controller.applyViewSize(rows = 100, widthChanged = false)

        assertEquals(100, fixture.layout.visibleRows)
        assertSame(kept, fixture.layout.layoutCache)
        assertEquals("a height change never shrinks the cache", EditorLineLayoutCache.capacityFor(200), kept.capacity)
    }

    @Test
    fun relayoutIfWindowChangedRebuildsTheRowsAfterTheWindowBucketChanged() {
        val fixture = Fixture(TEXT)
        fixture.controller.loadViewport(rows = 5, anchorRow = 39)
        val rows = fixture.layout.laidOutRows
        assertEquals(420f, fixture.layout.layoutWindowPx, 0.001f)

        fixture.layout.scrollX = SCROLL_WINDOW_BUCKET_PX
        val caretsBefore = fixture.caretSnapshots.size
        fixture.controller.relayoutIfWindowChanged()

        assertEquals(932f, fixture.layout.layoutWindowPx, 0.001f)
        assertNotSame(rows, fixture.layout.laidOutRows)
        assertEquals(caretsBefore + 1, fixture.caretSnapshots.size)
    }

    @Test
    fun relayoutIfWindowChangedDoesNothingWhileSoftWrapIsOn() {
        val fixture = Fixture(TEXT)
        fixture.controller.loadViewport(rows = 5, anchorRow = 39)
        fixture.layout.softWrapEnabled = true
        fixture.layout.scrollX = SCROLL_WINDOW_BUCKET_PX
        val window = fixture.layout.layoutWindowPx
        val caretsBefore = fixture.caretSnapshots.size

        fixture.controller.relayoutIfWindowChanged()

        assertEquals(window, fixture.layout.layoutWindowPx, 0f)
        assertEquals(caretsBefore, fixture.caretSnapshots.size)
    }

    @Test
    fun rowQueriesFollowTheLayoutState() {
        val fixture = Fixture(TEXT, paddingTopPx = 5, lineHeightPx = 20f)
        fixture.layout.lineCount = 40
        fixture.layout.visualRowCount = 99

        assertEquals(40, fixture.controller.rowCount())

        fixture.layout.softWrapEnabled = true
        assertEquals(99, fixture.controller.rowCount())

        fixture.layout.scrollY = 40f
        assertEquals(2, fixture.controller.firstVisibleRow())
        assertEquals(65f, fixture.controller.rowTop(3), 0.001f)
    }

    /**
     * Layout controller wired to a fake host and the in-memory session.
     *
     * `density = 2` makes the dp paddings of the gutter (8 dp / 12 dp) predictable; the
     * one-digit advance is [GUTTER_DIGIT_WIDTH] because a stub `Paint` cannot measure.
     */
    private class Fixture(
        text: String,
        widthPx: Int = 400,
        heightPx: Int = 200,
        paddingLeftPx: Int = 0,
        paddingTopPx: Int = 0,
        paddingRightPx: Int = 0,
        paddingBottomPx: Int = 0,
        lineHeightPx: Float = 20f,
        lineNumbersVisible: Boolean = false,
    ) {
        val session = FakeEditorSession(text)
        val host =
            FakeEditorViewHost(
                session = session,
                widthPx = widthPx,
                heightPx = heightPx,
                paddingLeftPx = paddingLeftPx,
                paddingTopPx = paddingTopPx,
                paddingRightPx = paddingRightPx,
                paddingBottomPx = paddingBottomPx,
            )
        val paint =
            EditorPaintState(displayMetrics(), LightEditorColors).apply {
                this.lineHeight = lineHeightPx
                this.lineNumbersVisible = lineNumbersVisible
                this.gutterDigitWidth = GUTTER_DIGIT_WIDTH
            }
        val layout = EditorLayoutState(paint)
        val caretSnapshots: MutableList<EditorViewportSnapshot> = mutableListOf()
        var clampCalls: Int = 0
            private set
        val controller =
            EditorLayoutController(
                host = host,
                paint = paint,
                layout = layout,
                documentId = { DOCUMENT_ID },
                clampScrollOffsets = { clampCalls += 1 },
                onCaretGeometryChanged = { snapshot -> caretSnapshots += snapshot },
            )
    }
}
