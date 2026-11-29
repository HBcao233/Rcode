package com.hbcao.rcode.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** JVM tests for the handle placement and hit testing (T-0031, Q-T31-2, H2/H4). */
class SelectionHandleGeometryTest {
    private val lineHeight = 16f
    private val gap = 6f

    @Test
    fun caretHandleHangsBelowTheLine() {
        val center =
            SelectionHandleGeometry.caretCenter(
                caretX = 42f,
                lineTop = 100f,
                lineHeight = lineHeight,
                gap = gap,
                lineIndex = 7,
            )

        assertEquals(SelectionHandleKind.CARET, center.kind)
        assertEquals(42f, center.x, 0f)
        assertEquals(100f + lineHeight + gap, center.y, 0f)
        assertEquals(7, center.lineIndex)
    }

    @Test
    fun selectionHandlesSitUnderTheirOwnEndpoints() {
        val handles =
            SelectionHandleGeometry.selectionCenters(
                startX = 5f,
                startLineTop = 0f,
                startLineIndex = 0,
                endX = 90f,
                endLineTop = lineHeight * 3,
                endLineIndex = 3,
                lineHeight = lineHeight,
                gap = gap,
            )

        assertEquals(2, handles.size)
        assertEquals(SelectionHandleKind.START, handles[0].kind)
        assertEquals(5f, handles[0].x, 0f)
        assertEquals(lineHeight + gap, handles[0].y, 0f)
        assertEquals(0, handles[0].lineIndex)
        assertEquals(SelectionHandleKind.END, handles[1].kind)
        assertEquals(90f, handles[1].x, 0f)
        assertEquals(lineHeight * 3 + lineHeight + gap, handles[1].y, 0f)
        assertEquals(3, handles[1].lineIndex)
    }

    @Test
    fun handleDragKeepsTheGrabbedLineUntilTheFingerMovesALine() {
        val grabLine = 2
        val grabY = 40f

        // A teardrop hangs below its line: tiny vertical movements must not jump a line.
        assertEquals(2, lineAfterDrag(grabLine, grabY, grabY + lineHeight * 0.5f))
        assertEquals(2, lineAfterDrag(grabLine, grabY, grabY - lineHeight * 0.5f))
        // A full line of travel moves the endpoint one line.
        assertEquals(3, lineAfterDrag(grabLine, grabY, grabY + lineHeight))
        assertEquals(1, lineAfterDrag(grabLine, grabY, grabY - lineHeight))
    }

    @Test
    fun handleDragClampsToTheDocument() {
        // Dragging below the last line counts as the last line (lineCount is the row count).
        assertEquals(4, lineAfterDrag(grabLine = 1, grabY = 0f, currentY = 10_000f, lineCount = 5))
        // ...and dragging above the first line stays on the first line.
        assertEquals(0, lineAfterDrag(grabLine = 1, grabY = 0f, currentY = -10_000f, lineCount = 5))
    }

    private fun lineAfterDrag(
        grabLine: Int,
        grabY: Float,
        currentY: Float,
        lineCount: Int = 100,
    ): Int =
        SelectionHandleGeometry.lineForHandleDrag(
            grabLine = grabLine,
            grabContentY = grabY,
            currentContentY = currentY,
            lineHeight = lineHeight,
            lineCount = lineCount,
        )

    @Test
    fun hitTestConvertsContentCoordinatesToScreenCoordinates() {
        val handles =
            listOf(
                SelectionHandleGeometry.caretCenter(
                    100f,
                    lineTop = 0f,
                    lineHeight = lineHeight,
                    gap = gap,
                    lineIndex = 0,
                ),
            )

        val inContent = SelectionHandleGeometry.handleAt(handles, x = 102f, y = 30f, scrollX = 0f, scrollY = 0f, touchRadius = 16f)
        assertEquals(SelectionHandleKind.CARET, inContent?.kind)

        // Same content point, but the viewport scrolled by (40, 10).
        val scrolled = SelectionHandleGeometry.handleAt(handles, x = 62f, y = 20f, scrollX = 40f, scrollY = 10f, touchRadius = 16f)
        assertEquals(SelectionHandleKind.CARET, scrolled?.kind)
    }

    @Test
    fun hitTestReturnsNothingOutsideTheTouchRadius() {
        val handles =
            listOf(
                SelectionHandleGeometry.caretCenter(
                    100f,
                    0f,
                    lineHeight,
                    gap,
                    lineIndex = 0,
                ),
            )

        assertNull(SelectionHandleGeometry.handleAt(handles, x = 100f, y = 200f, scrollX = 0f, scrollY = 0f, touchRadius = 16f))
        assertNull(SelectionHandleGeometry.handleAt(handles, x = 100f, y = 30f, scrollX = 0f, scrollY = 0f, touchRadius = 0f))
    }

    @Test
    fun nearestHandleWinsWhenBothAreInRange() {
        val handles =
            SelectionHandleGeometry.selectionCenters(
                startX = 10f,
                startLineTop = 0f,
                startLineIndex = 0,
                endX = 40f,
                endLineTop = 0f,
                endLineIndex = 0,
                lineHeight = lineHeight,
                gap = gap,
            )

        val nearEnd =
            SelectionHandleGeometry.handleAt(
                handles,
                x = 38f,
                y = lineHeight + gap,
                scrollX = 0f,
                scrollY = 0f,
                touchRadius = 24f,
            )
        val nearStart =
            SelectionHandleGeometry.handleAt(
                handles,
                x = 12f,
                y = lineHeight + gap,
                scrollX = 0f,
                scrollY = 0f,
                touchRadius = 24f,
            )

        assertEquals(SelectionHandleKind.END, nearEnd?.kind)
        assertEquals(SelectionHandleKind.START, nearStart?.kind)
    }

    @Test
    fun centersAreClampedInsideTheViewport() {
        // Content x -5 with no scroll is left of the view: clamp to half the shape.
        assertEquals(6f, SelectionHandleGeometry.clampCenterX(-5f, scrollX = 0f, viewWidth = 100, halfSize = 6f), 0f)
        // Right overflow clamps to viewWidth - halfSize.
        assertEquals(94f, SelectionHandleGeometry.clampCenterX(500f, scrollX = 0f, viewWidth = 100, halfSize = 6f), 0f)
        // Already inside: unchanged.
        assertEquals(50f, SelectionHandleGeometry.clampCenterX(50f, scrollX = 0f, viewWidth = 100, halfSize = 6f), 0f)
    }

    @Test
    fun clampingRespectsTheScrollOffset() {
        // Content x 130 is screen x 30 when scrolled by 100: inside a 100 px view.
        assertEquals(130f, SelectionHandleGeometry.clampCenterX(130f, scrollX = 100f, viewWidth = 100, halfSize = 6f), 0f)
        // Content x 250 would be screen 150..162: clamp to screen 94 -> content 194.
        assertEquals(194f, SelectionHandleGeometry.clampCenterX(250f, scrollX = 100f, viewWidth = 100, halfSize = 6f), 0f)
    }

    @Test
    fun touchInsideTheTextLineDoesNotGrabTheHandle() {
        // The caret handle hangs below the line; a tap on the lower half of the line
        // itself must still be a tap, never a handle drag (double-tap regression).
        val handles =
            listOf(
                SelectionHandleGeometry.caretCenter(
                    100f,
                    lineTop = 0f,
                    lineHeight = lineHeight,
                    gap = gap,
                    lineIndex = 0,
                ),
            )

        assertNull(
            SelectionHandleGeometry.handleAt(
                handles,
                x = 100f,
                y = lineHeight - 1f,
                scrollX = 0f,
                scrollY = 0f,
                touchRadius = 16f,
            ),
        )
        assertEquals(
            SelectionHandleKind.CARET,
            SelectionHandleGeometry
                .handleAt(
                    handles,
                    x = 100f,
                    y = lineHeight,
                    scrollX = 0f,
                    scrollY = 0f,
                    touchRadius = 16f,
                )?.kind,
        )
    }

    @Test
    fun degenerateViewportDoesNotThrow() {
        val clamped = SelectionHandleGeometry.clampCenterX(10f, scrollX = 0f, viewWidth = 0, halfSize = 6f)
        assertTrue(clamped.isFinite())
    }
}
