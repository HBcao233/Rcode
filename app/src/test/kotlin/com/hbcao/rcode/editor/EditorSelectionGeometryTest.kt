package com.hbcao.rcode.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for the selection highlight geometry (T-0031, H3).
 *
 * Advances are faked: ASCII is 1px, CJK and emoji are 2px, so byte/UTF-16/UTF-8 unit
 * mistakes show up in the expected x coordinates.
 */
class EditorSelectionGeometryTest {
    private val paddingLeft = 10f
    private val paddingTop = 20f
    private val lineHeight = 16f

    @Test
    fun singleLineSelectionStartsAndEndsAtTheCharacterBoundaries() {
        val document = "abcdef"
        val layout = layout("abcdef")

        val rows = rows(selection(1, 3), document, listOf(layout), firstVisible = 0, visible = 10)

        assertEquals(1, rows.size)
        assertEquals(0, rows[0].lineIndex)
        assertEquals(paddingLeft + 1f, rows[0].left, 0f)
        assertEquals(paddingLeft + 3f, rows[0].right, 0f)
        assertEquals(paddingTop, rows[0].top, 0f)
        assertEquals(paddingTop + lineHeight, rows[0].bottom, 0f)
    }

    @Test
    fun multiLineSelectionDrawsMiddleLinesToTheLineEnd() {
        // "abc\ndef\nghi": line starts at bytes 0, 4 and 8.
        val document = "abc\ndef\nghi"
        val layouts = listOf(layout("abc", index = 0), layout("def", index = 1), layout("ghi", index = 2))

        // 1..10 covers "bc\ndef\ngh".
        val rows = rows(selection(1, 10), document, layouts, firstVisible = 0, visible = 10)

        assertEquals(listOf(0, 1, 2), rows.map { it.lineIndex })
        assertEquals(paddingLeft + 1f, rows[0].left, 0f)
        assertEquals(paddingLeft + 3f, rows[0].right, 0f)
        assertEquals(paddingLeft, rows[1].left, 0f)
        assertEquals(paddingLeft + 3f, rows[1].right, 0f)
        assertEquals(paddingLeft, rows[2].left, 0f)
        assertEquals(paddingLeft + 2f, rows[2].right, 0f)
        assertEquals(paddingTop + lineHeight, rows[1].top, 0f)
        assertEquals(paddingTop + 2 * lineHeight, rows[2].top, 0f)
    }

    @Test
    fun emptyLineInsideASelectionGetsAZeroWidthRow() {
        // "a\n\nb": line starts at bytes 0, 2 and 3; line 1 is empty.
        val document = "a\n\nb"
        val layouts = listOf(layout("a", index = 0), layout("", index = 1), layout("b", index = 2))

        val rows = rows(selection(0, 3), document, layouts, firstVisible = 0, visible = 10)

        assertEquals(listOf(0, 1), rows.map { it.lineIndex })
        assertEquals(paddingLeft, rows[1].left, 0f)
        assertEquals(paddingLeft, rows[1].right, 0f)
    }

    @Test
    fun selectionEndingAtALineStartDoesNotTouchTheNextLine() {
        // Selecting "abc\n" (bytes 0..4) highlights line 0 only, not line 1.
        val document = "abc\ndef"
        val layouts = listOf(layout("abc", index = 0), layout("def", index = 1))

        val rows = rows(selection(0, 4), document, layouts, firstVisible = 0, visible = 10)

        assertEquals(listOf(0), rows.map { it.lineIndex })
        assertEquals(paddingLeft + 3f, rows[0].right, 0f)
    }

    @Test
    fun tabsUseTheExpandedDisplayWidth() {
        val document = "a\tb"
        val layout = layout("a\tb")

        val rows = rows(selection(0, 3), document, listOf(layout), firstVisible = 0, visible = 10)

        assertEquals(paddingLeft, rows[0].left, 0f)
        assertEquals(paddingLeft + 6f, rows[0].right, 0f)
    }

    @Test
    fun surrogatePairsMapToWholeCharacterCells() {
        // "a😀b": 😀 is 4 UTF-8 bytes and 2 UTF-16 units, 2px wide here.
        val document = "a\uD83D\uDE00b"
        val layout = layout(document)

        val rows = rows(selection(1, 5), document, listOf(layout), firstVisible = 0, visible = 10)

        assertEquals(paddingLeft + 1f, rows[0].left, 0f)
        assertEquals(paddingLeft + 3f, rows[0].right, 0f)
    }

    @Test
    fun truncatedLineUsesTheWidenedLayoutTheCallerSupplies() {
        val document = "abcdef"
        val narrow = LineLayoutBuilder(measurer()).layout(slice("abcdef", 0), maxWidthPx = 3f)
        assertTrue("precondition: the line must be truncated", narrow.truncated)

        val narrowRows = rows(selection(0, 6), document, listOf(narrow), firstVisible = 0, visible = 10)
        assertEquals(paddingLeft + narrow.width, narrowRows[0].right, 0f)

        // EditorView measures the endpoint line once with a wide window (Q-T15-4).
        val wide = LineLayoutBuilder(measurer()).layout(slice("abcdef", 0), maxWidthPx = 1_000f)
        val wideRows = rows(selection(0, 6), document, listOf(wide), firstVisible = 0, visible = 10)
        assertEquals(paddingLeft + 6f, wideRows[0].right, 0f)
    }

    @Test
    fun linesOutsideTheViewportAreSkipped() {
        val document = "a\nb\nc"
        val layouts = listOf(layout("a", index = 0), layout("b", index = 1), layout("c", index = 2))

        val rows = rows(selection(0, 5), document, layouts, firstVisible = 1, visible = 1)

        assertEquals(listOf(1), rows.map { it.lineIndex })
    }

    @Test
    fun emptySelectionHasNoRows() {
        val document = "abc"
        val roots = rows(selection(2, 2), document, listOf(layout("abc")), firstVisible = 0, visible = 10)
        assertTrue(roots.isEmpty())
    }

    private fun rows(
        selection: EditorSelectionState,
        document: String,
        layouts: List<LaidOutLine>,
        firstVisible: Int,
        visible: Int,
    ): List<SelectionRowRect> {
        val slices = slices(document)
        val byIndex = layouts.associateBy { it.index }
        return EditorSelectionGeometry.rows(
            selection = selection,
            slices = slices,
            layoutFor = { byIndex[it.index] },
            firstVisibleLine = firstVisible,
            visibleLineCount = visible,
            paddingLeft = paddingLeft,
            paddingTop = paddingTop,
            lineHeight = lineHeight,
        )
    }

    private fun slices(document: String): List<EditorLineSlice> {
        var byteStart = 0
        return document.split("\n").mapIndexed { index, text ->
            val slice = EditorLineSlice(index = index, startByte = byteStart, text = text)
            byteStart += Utf8Offsets.utf8Length(text) + 1
            slice
        }
    }

    private fun selection(
        start: Int,
        end: Int,
    ) = EditorSelectionState(startByte = start, endByte = end)

    private fun layout(
        text: String,
        index: Int = 0,
    ): LaidOutLine = LineLayoutBuilder(measurer()).layout(slice(text, index), maxWidthPx = 1_000f)

    private fun slice(
        text: String,
        index: Int,
    ) = EditorLineSlice(index = index, startByte = index * 4, text = text)

    private fun measurer() = FixedMeasurer()

    private class FixedMeasurer : LineMeasurer {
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
                out[index - start] = if (codePoint <= 0x7F) 1f else 2f
                if (units == 2) out[index - start + 1] = 0f
                index += units
            }
        }
    }
}
