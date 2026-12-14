package com.hbcao.rcode.editor

import android.content.ContextWrapper
import android.graphics.RectF
import android.util.DisplayMetrics
import com.hbcao.rcode.ui.theme.LightEditorColors
import org.junit.Assert.assertEquals
import org.junit.Test

private const val DOCUMENT_ID = 1L

private const val DENSITY = 2f

/** 40 lines, so a reveal can move inside the document and past its end. */
private val TEXT: String = (1..40).joinToString("\n") { line -> "line $line" }

private fun displayMetrics(): DisplayMetrics = DisplayMetrics().apply { density = DENSITY }

/**
 * JVM tests for the caret reveal of the scroll controller (T-0087 Q-T87-1).
 *
 * `revealCaret` is the shared four-step sequence (vertical reveal, clamp, horizontal
 * reveal, clamp again) that `refreshViewport(followCaret = true)` now reuses, so these
 * tests pin both its arithmetic and the equivalence. [EditorPointerState] is built with a
 * `ContextWrapper(null)` (its platform fields `scroller` and `doubleTapDetector` are lazy
 * and no scroll test ever reads them); `android.test.mock.MockContext` is no longer part
 * of the compile SDK's `android.jar`, so it cannot be used on the JVM.
 *
 * Android graphics are stubs (`unitTests.isReturnDefaultValues`), so a stub `Paint`
 * measures every line as zero wide. The horizontal tests therefore seed
 * `layout.maxLineWidth` and `layout.caretRect` directly (both are plain state the
 * controller reads) instead of pretending the stub can measure text.
 */
class EditorScrollControllerTest {
    @Test
    fun revealCaretScrollsDownJustEnoughForARowBelowTheViewport() {
        val fixture = loadedFixture()
        fixture.layout.scrollY = 0f
        val callsBefore = fixture.session.viewportCalls.size

        fixture.controller.revealCaret(15)

        // Row 15 ends at 320 px; the 200 px view must start at 120 px, not one row more.
        assertEquals(120f, fixture.layout.scrollY, 0.001f)
        assertEquals("revealing a caret never fetches a viewport", callsBefore, fixture.session.viewportCalls.size)
    }

    @Test
    fun revealCaretScrollsUpJustEnoughForARowAboveTheViewport() {
        val fixture = loadedFixture()
        fixture.layout.scrollY = 200f

        fixture.controller.revealCaret(3)

        // The row top lands on the first visible pixel; the row stays fully visible.
        assertEquals(60f, fixture.layout.scrollY, 0.001f)
    }

    @Test
    fun revealCaretLeavesTheViewportAloneWhenTheRowIsAlreadyVisible() {
        val fixture = loadedFixture()
        fixture.layout.scrollY = 100f

        fixture.controller.revealCaret(6)

        // Row 6 spans 120..140 px inside the 100..300 px viewport.
        assertEquals(100f, fixture.layout.scrollY, 0.001f)
    }

    @Test
    fun revealCaretClampsTheEndOfTheDocumentToMaxScrollY() {
        val fixture = loadedFixture()
        fixture.layout.scrollY = 0f

        // A stale row past the last line (a document that just shrank): the reveal asks
        // for far more than the content allows.
        fixture.controller.revealCaret(1_000)

        // 40 rows * 20 px - 200 px view + 100 px half-view overscroll.
        assertEquals(700f, fixture.controller.maxScrollY(), 0.001f)
        assertEquals(fixture.controller.maxScrollY(), fixture.layout.scrollY, 0.001f)
    }

    @Test
    fun revealCaretMovesScrollXSoTheCaretClearsTheRightEdge() {
        val fixture = loadedFixture()
        fixture.layout.softWrapEnabled = false
        fixture.layout.maxLineWidth = 600f
        fixture.layout.caretRect = caretRect(left = 500f)

        fixture.controller.revealCaret(1)

        // caretX = 500 + caretInset 2 = 502; rightLimit = 400 - 0 - caretWidth 4 = 396.
        assertEquals(106f, fixture.layout.scrollX, 0.001f)
        assertEquals(502f, fixture.layout.scrollX + 396f, 0.001f)
    }

    @Test
    fun revealCaretLetsTheSecondClampWinWhenTheContentIsNarrowerThanTheView() {
        val fixture = loadedFixture()
        fixture.layout.softWrapEnabled = false
        // maxScrollX() = 50 + 4 - 400 < 0 -> 0, so the horizontal reveal is undone.
        fixture.layout.maxLineWidth = 50f
        fixture.layout.caretRect = caretRect(left = 500f)

        fixture.controller.revealCaret(1)

        assertEquals(0f, fixture.controller.maxScrollX(), 0.001f)
        assertEquals(0f, fixture.layout.scrollX, 0.001f)
    }

    @Test
    fun revealCaretKeepsScrollXAtZeroWhileSoftWrapIsOn() {
        val fixture = loadedFixture()
        fixture.layout.softWrapEnabled = true
        fixture.layout.maxLineWidth = 600f
        fixture.layout.caretRect = caretRect(left = 500f)

        fixture.controller.revealCaret(1)

        assertEquals(0f, fixture.layout.scrollX, 0.001f)
    }

    @Test
    fun refreshViewportFollowingTheCaretMatchesAnExplicitRevealCaret() {
        val followed = loadedFixture()
        val revealed = loadedFixture()
        followed.layout.scrollY = 100f
        revealed.layout.scrollY = 100f
        val caretRow = revealed.geometry.caretRow()!!

        followed.controller.refreshViewport(followCaret = true)
        revealed.controller.revealCaret(caretRow)

        assertEquals(revealed.layout.scrollY, followed.layout.scrollY, 0.001f)
        assertEquals(revealed.layout.scrollX, followed.layout.scrollX, 0.001f)
    }

    /** A fixture that already loaded the 40-line document, so the scroll range is real. */
    private fun loadedFixture(): Fixture = Fixture(lineHeightPx = 20f).also { it.controller.refreshViewport(followCaret = false) }

    /**
     * Caret rectangle in content coordinates.
     *
     * The fields are assigned after construction because a stubbed `RectF(left, top,
     * right, bottom)` constructor does not store its arguments on the JVM
     * (`unitTests.isReturnDefaultValues`); `left`/`top`/`right`/`bottom` are plain public
     * fields, so these assignments work exactly like the real ones.
     */
    private fun caretRect(left: Float): RectF =
        RectF().apply {
            this.left = left
            this.right = left + 4f
            this.top = 20f
            this.bottom = 40f
        }

    /**
     * Scroll controller wired to the fake host and the in-memory session.
     *
     * The view is 400 x 200 px with no padding, so the 200 px content area holds ten
     * rows of [lineHeightPx]; `lineHeightPx` is set explicitly because a stub `Paint`
     * cannot measure its font.
     */
    private class Fixture(
        lineHeightPx: Float = 20f,
        heightPx: Int = 200,
        widthPx: Int = 400,
    ) {
        val session = FakeEditorSession(TEXT)
        val host = FakeEditorViewHost(session = session, widthPx = widthPx, heightPx = heightPx)
        val paint =
            EditorPaintState(displayMetrics(), LightEditorColors).apply {
                lineHeight = lineHeightPx
            }
        val layout = EditorLayoutState(paint)
        private val context = ContextWrapper(null)
        val pointer = EditorPointerState(context)
        val geometry: EditorLayoutController =
            EditorLayoutController(
                host = host,
                paint = paint,
                layout = layout,
                documentId = { DOCUMENT_ID },
                clampScrollOffsets = { controller.clampScrollOffsets() },
                onCaretGeometryChanged = { },
            )
        val controller: EditorScrollController =
            EditorScrollController(
                host = host,
                paint = paint,
                layout = layout,
                pointer = pointer,
                geometry = geometry,
                hideSelectionMenuForScroll = { },
                showPendingSelectionMenu = { },
            )
    }
}
