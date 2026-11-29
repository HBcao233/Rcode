package com.hbcao.rcode.editor

/**
 * Selection highlight rectangle for one line, in content coordinates (px).
 *
 * Content coordinates exclude the scroll offset and include the view padding:
 * `left`/`right` are absolute x positions of the glyph boundaries plus
 * `paddingLeft`, `top`/`bottom` are the line's row edges including `paddingTop`.
 */
internal data class SelectionRowRect(
    val lineIndex: Int,
    val left: Float,
    val right: Float,
    val top: Float,
    val bottom: Float,
)

/**
 * Turns a selection and the loaded line layouts into highlight rectangles (T-0031).
 *
 * Pure geometry: no `Canvas`, no `RectF`, so the interesting cases (multi-line,
 * empty lines, tabs, surrogate pairs, truncated long lines, endpoints outside the
 * viewport) are unit-tested on the JVM. `EditorView` converts each rectangle to a
 * reused `RectF` while drawing.
 *
 * Endpoints are UTF-8 bytes, like everywhere else. A line is drawn from the column
 * of one endpoint to the column of the other; the lines in between are drawn from
 * column 0 to the end of the line content (excluding the newline). Lines outside
 * `firstVisibleLine until firstVisibleLine + visibleLineCount` are skipped, so a
 * prefetch line never leaks into the painted viewport.
 */
internal object EditorSelectionGeometry {
    /**
     * Highlight rows for [selection], one per visible line it covers.
     *
     * @param slices the loaded lines (contiguous, starting at some line).
     * @param layoutFor layout of a slice; the caller supplies a widened layout when
     *   the selection endpoint is past the truncated prefix of a long line.
     * @param firstVisibleLine first line painted by the viewport.
     * @param visibleLineCount number of painted rows.
     */
    fun rows(
        selection: EditorSelectionState,
        slices: List<EditorLineSlice>,
        layoutFor: (EditorLineSlice) -> LaidOutLine?,
        firstVisibleLine: Int,
        visibleLineCount: Int,
        paddingLeft: Float,
        paddingTop: Float,
        lineHeight: Float,
    ): List<SelectionRowRect> {
        if (selection.isEmpty || lineHeight <= 0f || visibleLineCount <= 0) return emptyList()
        val lastVisibleExclusive = firstVisibleLine + visibleLineCount
        val result = ArrayList<SelectionRowRect>(4)
        for (slice in slices) {
            if (slice.index < firstVisibleLine || slice.index >= lastVisibleExclusive) continue
            val lineStart = slice.startByte
            val lineEnd = lineStart + Utf8Offsets.utf8Length(slice.text)
            // No overlap: the selection ends at this line's start or begins at its end.
            if (selection.endByte <= lineStart || selection.startByte >= lineEnd) {
                // An empty line inside a multi-line selection still gets a zero-width
                // row, matching how other editors show the break being selected.
                if (!(lineEnd == lineStart && selection.startByte < lineStart && selection.endByte > lineStart)) {
                    continue
                }
            }
            val layout = layoutFor(slice) ?: continue
            val spanStart = maxOf(selection.startByte, lineStart) - lineStart
            val spanEnd = minOf(selection.endByte, lineEnd) - lineStart
            val startX =
                if (spanStart <= 0) {
                    0f
                } else {
                    layout.xForTextIndex(Utf8Offsets.byteToUtf16Index(layout.text, spanStart))
                }
            val endX =
                if (spanEnd >= lineEnd - lineStart) {
                    // Draw to the measured line end (includes trailing spaces).
                    layout.xForTextIndex(layout.text.length)
                } else {
                    layout.xForTextIndex(Utf8Offsets.byteToUtf16Index(layout.text, spanEnd))
                }
            val top = paddingTop + slice.index * lineHeight
            result +=
                SelectionRowRect(
                    lineIndex = slice.index,
                    left = paddingLeft + minOf(startX, endX),
                    right = paddingLeft + maxOf(startX, endX),
                    top = top,
                    bottom = top + lineHeight,
                )
        }
        return result
    }
}
