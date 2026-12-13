package com.hbcao.rcode.editor

/**
 * Screen point → UTF-8 byte offset: the hit-testing chain shared by every input path
 * (T-0078, `backlog.md` §4.8).
 *
 * The touch tap, the mouse press, the right click and the selection drag all ask the
 * same two questions: which row is under the finger, and which character of that row is
 * nearest to its x. [byteOffsetAt] answers both for a click, [byteForDrag] for an active
 * drag (a handle drag resolves its line from the grabbed handle instead of the finger).
 * The view keeps only the selection side effects (`placeCaretOrExtend`, menus, IME
 * updates), which move to T-0080.
 *
 * **Units**
 * - [byteOffsetAt], [byteAtRow] and [byteForDrag] take **screen** coordinates: `x` and
 *   `y` are raw device pixels that have *not* had `scrollX` / `scrollY` or
 *   `paddingTopPx` subtracted. The subtraction happens inside, per call.
 * - They return a UTF-8 byte offset in document coordinates (the unit of
 *   [EditorSessionApi.moveCursor]). The UTF-16 indices used to measure a row never
 *   cross a function boundary.
 * - Rows are visual rows: with soft wrap on, one logical line occupies several rows
 *   (T-0034).
 *
 * **Threading**
 * Main thread only. [EditorViewHost] members and the [EditorViewHost.session] FFI are
 * synchronous and not thread-safe, and Android text measurement is main-thread
 * work too.
 *
 * **State ownership**
 * [EditorPaintState], [EditorLayoutState], [EditorSelectionInteractionState] and
 * [EditorLayoutController] are created by the view and injected here. This class only
 * reads them; it never creates, replaces or re-lays them out — scrolling belongs to
 * T-0079 and the layout cache to [EditorLayoutController] (`geometry` is only used
 * through side-effect-free queries: `textOriginX`, `rowCount`, `rowAt`, `layoutAt`,
 * `sliceForLine`, `segmentsFrom`, `segmentLayout`). [EditorViewHost.session] is read on
 * each use, never cached, because a tab switch replaces it.
 *
 * **Boundaries**
 * This file must not import `android.view.View` and must not refer to the editor view
 * class. The chain is allowed exactly two FFI calls, both inherited unchanged from the
 * pre-T-0078 code and both only when the point lands on a row that is not loaded:
 * `lineAtVisualRow` in [byteAtRow] (soft wrap on) and the `viewport` fallback inside
 * [EditorLayoutController.sliceForLine]. Hitting a loaded row performs zero FFI.
 */
internal class EditorHitTester(
    private val host: EditorViewHost,
    private val paint: EditorPaintState,
    private val layout: EditorLayoutState,
    private val selection: EditorSelectionInteractionState,
    private val geometry: EditorLayoutController,
) {
    /**
     * UTF-8 byte offset of the character boundary at screen (x, y).
     *
     * Blank space below the last line counts as the end of the document (C3), and a point
     * outside the loaded window returns `null`. Shared by the touch tap, the mouse press
     * and the right click so all three stack identically.
     */
    fun byteOffsetAt(
        x: Float,
        y: Float,
    ): Int? {
        if (host.widthPx <= 0 || host.heightPx <= 0) return null
        // Q-T21-2: the gutter is decoration; a touch there never hits the text.
        if (x < geometry.textOriginX()) return null
        val contentY = y + layout.scrollY - host.paddingTopPx
        if (contentY > geometry.rowCount() * paint.lineHeight) {
            // Blank space below the last row: the end of the document (C3).
            return Int.MAX_VALUE
        }
        val row = rowUnderFinger(y)
        return byteAtRow(row, x)
    }

    /**
     * UTF-8 byte offset of the character at screen x in [row] (T-0034 §7).
     *
     * A row that is not loaded is resolved on demand (one FFI call): dropping the hit
     * would leave the tap silently dead, which reads as "the caret does not go there".
     */
    fun byteAtRow(
        row: Int,
        x: Float,
    ): Int? {
        geometry.rowAt(row)?.let { entry -> return byteInRow(entry, x) }
        val lineX = x + layout.scrollX - geometry.textOriginX()
        if (layout.softWrapEnabled) {
            val location = host.session.lineAtVisualRow(row)
            val line = geometry.sliceForLine(location.line) ?: return null
            val (base, segments) = geometry.segmentsFrom(line, location.segment)
            val segment = segments.getOrNull((location.segment - base).coerceAtLeast(0)) ?: return null
            val layout = geometry.segmentLayout(line, segment)
            val utf16 = segment.startUtf16 + layout.textIndexForX(lineX)
            return line.startByte + Utf8Offsets.utf8Length(line.text.substring(0, utf16.coerceIn(0, line.text.length)))
        }
        // Wrap off: row == line.
        val slice = geometry.sliceForLine(row) ?: return null
        return EditorHitTest.byteOffsetFor(layoutForTap(slice, lineX), lineX)
    }

    /** UTF-8 byte offset of the character at screen x inside [entry] (T-0034 §7). */
    private fun byteInRow(
        entry: SegmentRow,
        x: Float,
    ): Int {
        val lineX = x + layout.scrollX - geometry.textOriginX()
        val utf16 = entry.layout.textIndexForX(lineX)
        return entry.startByte + Utf8Offsets.utf8Length(entry.layout.text.substring(0, utf16))
    }

    /**
     * Layout used for a tap. A line that was truncated by the scroll window is measured
     * once with a window that reaches the tap (Q-T15-4); the result is not cached.
     */
    private fun layoutForTap(
        slice: EditorLineSlice,
        lineX: Float,
    ): LaidOutLine {
        val cached = geometry.layoutAt(slice.index)
        if (cached != null && (!cached.truncated || lineX <= cached.width)) return cached
        val window =
            maxOf(layout.layoutWindowPx, lineX + paint.lineHeight)
                .coerceIn(paint.lineHeight.coerceAtLeast(1f), MAX_LINE_LAYOUT_WINDOW_PX)
        return layout.layoutBuilder.layout(slice, window, layout.tabWidth)
    }

    /**
     * UTF-8 byte offset for a drag at screen (x, y).
     *
     * A handle drag resolves its line from the grabbed handle (see
     * [SelectionHandleGeometry.lineForHandleDrag]), so dragging the teardrop below a
     * line never jumps to the next line; a long-press drag uses the row under the
     * finger. Both map x on the resolved line, and the blank area below the last line
     * counts as the last line.
     */
    fun byteForDrag(
        x: Float,
        y: Float,
    ): Int? {
        val row = rowForDrag(y)
        // W2: a long-press drag only extends inside the loaded rows (it must not scroll).
        if (selection.selectionDrag == DRAG_LONG_PRESS && geometry.rowAt(row) == null) return null
        return byteAtRow(row, x)
    }

    /** Row an active drag targets; see [byteForDrag]. */
    private fun rowForDrag(y: Float): Int =
        when (selection.selectionDrag) {
            DRAG_CARET_HANDLE, DRAG_HANDLE_START, DRAG_HANDLE_END ->
                SelectionHandleGeometry.lineForHandleDrag(
                    grabLine = selection.dragOriginLine,
                    grabContentY = selection.dragGrabContentY,
                    currentContentY = y + layout.scrollY - host.paddingTopPx,
                    lineHeight = paint.lineHeight,
                    lineCount = geometry.rowCount(),
                )
            else -> rowUnderFinger(y)
        }

    /** Row under a screen y; blank space below the last row counts as the last row. */
    private fun rowUnderFinger(y: Float): Int {
        val contentY = y + layout.scrollY - host.paddingTopPx
        val last = (geometry.rowCount() - 1).coerceAtLeast(0)
        if (contentY > geometry.rowCount() * paint.lineHeight) return last
        return EditorScrollGeometry.lineForContentY(contentY, paint.lineHeight, geometry.rowCount())
    }
}
