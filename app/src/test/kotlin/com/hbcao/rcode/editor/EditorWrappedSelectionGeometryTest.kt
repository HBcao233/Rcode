package com.hbcao.rcode.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for the wrapped selection highlight (T-0034, V3).
 *
 * With soft wrap a "line" of [EditorSelectionGeometry] is one *segment*, indexed by the
 * **global visual row**. The interesting regressions are (1) rows being dropped when the
 * loaded window does not start at row 0, and (2) the highlight having gaps or a wrong
 * vertical position at a wrap boundary.
 */
class EditorWrappedSelectionGeometryTest {
    @Test
    fun rowsAreNotDroppedWhenTheWindowStartsBelowRowZero() {
        // Two segments of the same logical line, loaded as global rows 10 and 11.
        val rows = rows(firstRow = 10, texts = listOf("abcd", "efgh"))
        val selection = EditorSelectionState(startByte = 1, endByte = 7)

        val rects = rects(selection, rows, firstVisibleLine = 10)

        assertEquals(2, rects.size)
        // Row 10: "bcd" (columns 1..4); row 11 starts at byte 4: "efg" (columns 0..3).
        assertEquals(4f + 1f, rects[0].left, 0f)
        assertEquals(4f + 4f, rects[0].right, 0f)
        assertEquals(4f, rects[1].left, 0f)
        assertEquals(4f + 3f, rects[1].right, 0f)
        // Tops follow the global row number, not the position in the list.
        assertEquals(8f + 10 * 20f, rects[0].top, 0f)
        assertEquals(8f + 11 * 20f, rects[1].top, 0f)
    }

    @Test
    fun aSelectionEndingAtARowBoundaryFillsTheEarlierRow() {
        val rows = rows(firstRow = 0, texts = listOf("abcd", "efgh"))
        val rects = rects(EditorSelectionState(0, 4), rows, firstVisibleLine = 0)

        assertEquals(1, rects.size)
        assertEquals(4f, rects[0].left, 0f)
        assertEquals(8f, rects[0].right, 0f)
    }

    @Test
    fun aSelectionInsideOneSegmentDoesNotTouchTheNextRow() {
        val rows = rows(firstRow = 3, texts = listOf("abcd", "efgh"))
        val rects = rects(EditorSelectionState(5, 6), rows, firstVisibleLine = 3)

        assertEquals(1, rects.size)
        assertEquals(4f + 1f, rects[0].left, 0f)
        assertEquals(4f + 2f, rects[0].right, 0f)
    }

    @Test
    fun anEmptyRowInsideAWrappedSelectionGetsAZeroWidthRow() {
        // A wrapped line never has an empty segment, but an empty logical line does.
        val rows = rows(firstRow = 0, texts = listOf("abcd", "", "efgh"))
        val rects = rects(EditorSelectionState(1, 9), rows, firstVisibleLine = 0)

        assertEquals(3, rects.size)
        assertEquals(rects[1].left, rects[1].right, 0f)
        assertTrue(rects[2].right > rects[2].left)
    }

    @Test
    fun aSelectionOutsideTheLoadedRowsDrawsNothing() {
        // The loaded rows start 1000 bytes into an earlier document position.
        val rows = rows(firstRow = 10, texts = listOf("abcd", "efgh"), firstByte = 1_000)
        val rects = rects(EditorSelectionState(0, 3), rows, firstVisibleLine = 10)

        assertTrue(rects.isEmpty())
    }

    private class Row(
        val row: Int,
        val slice: EditorLineSlice,
        val layout: LaidOutLine,
    )

    /** Segments laid out like [EditorView] does, with `startByte` following [texts]. */
    private fun rows(
        firstRow: Int,
        texts: List<String>,
        firstByte: Int = 0,
    ): List<Row> {
        var startByte = firstByte
        return texts.mapIndexed { index, text ->
            val slice = EditorLineSlice(index = firstRow + index, startByte = startByte, text = text)
            startByte += Utf8Offsets.utf8Length(text)
            Row(firstRow + index, slice, builder.layout(slice, maxWidthPx = 100f))
        }
    }

    private fun rects(
        selection: EditorSelectionState,
        rows: List<Row>,
        firstVisibleLine: Int,
    ): List<SelectionRowRect> {
        val layouts = rows.associate { it.row to it.layout }
        return EditorSelectionGeometry.rows(
            selection = selection,
            slices = rows.map { it.slice },
            layoutFor = { slice -> layouts[slice.index] },
            firstVisibleLine = firstVisibleLine,
            visibleLineCount = rows.size,
            paddingLeft = 4f,
            paddingTop = 8f,
            lineHeight = 20f,
        )
    }

    private fun builder() = LineLayoutBuilder(UnitWidthMeasurer())

    private val builder = builder()

    /** One px per UTF-16 unit, two for CJK scalars. */
    private class UnitWidthMeasurer : LineMeasurer {
        override fun advances(
            text: CharSequence,
            start: Int,
            end: Int,
            out: FloatArray,
        ) {
            var index = start
            while (index < end) {
                val codePoint = Character.codePointAt(text, index)
                val units = Character.charCount(codePoint)
                out[index - start] = if (codePoint in 0x4E00..0x9FFF) 2f else 1f
                if (units == 2) out[index - start + 1] = 0f
                index += units
            }
        }
    }
}
