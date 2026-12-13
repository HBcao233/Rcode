package com.hbcao.rcode.editor

import kotlin.math.roundToInt

/**
 * Selection input and geometry of one editor view (T-0080, `backlog.md` §4.8).
 *
 * This is the single write path of the selection: a tap ([moveCaretTo]), a long press or
 * double tap ([handleLongPress], [handleDoubleTap]) and the teardrop handles
 * ([handleAt], [beginHandleDrag], [trackSelectionDrag], [finishSelectionDrag]) all end in
 * one `setSelection` / `moveCursor` call on [EditorViewHost.session], followed by
 * [refreshSelectionVisual] and the IME report ([notifySelectionChanged]). Edge
 * auto-scroll advances the viewport while a drag is held near an edge, and
 * [rebuildSelectionVisuals] turns the selection plus the loaded rows into highlight
 * rectangles and handle centers for [EditorRenderer].
 *
 * Gesture detection, the touch state machine and the mouse press path stay on the view
 * until T-0082; the floating menu and the clipboard stay there until T-0081.
 *
 * **Units**
 * - The `x` / `y` parameters of [moveCaretTo], [handleLongPress], [handleDoubleTap],
 *   [handleAt] and [trackSelectionDrag] are **screen** coordinates: raw device pixels with
 *   neither the scroll offsets nor the padding subtracted.
 * - [EditorSelectionInteractionState.handleCenters],
 *   [EditorSelectionInteractionState.selectionRows], `scrollX` / `scrollY` and
 *   [EditorLayoutState.caretRect] are **content** coordinates.
 * - Byte offsets are UTF-8; string indices and the two [EditorViewHost.updateImeSelection]
 *   endpoints are UTF-16.
 * - `lineIndex`, `row`, `startRow` and `endRow` are global visual rows (segment rows with
 *   soft wrap on, logical lines with it off).
 *
 * **Threading**
 * Main thread only, like every collaborator of [EditorViewHost]. The FFI is reached only
 * through [EditorViewHost.session] and [EditorLayoutController] (`loadViewport` and, with
 * soft wrap on, `lineAtVisualRow`), always synchronously. A drag frame that stays inside
 * the loaded window performs exactly one selection FFI call and no `viewport` call.
 *
 * **State ownership**
 * [EditorPaintState], [EditorLayoutState], [EditorSelectionInteractionState],
 * [EditorPointerState] and [EditorLayoutController] are created by the view and injected
 * here; the controller never creates or replaces a holder and never caches
 * [EditorViewHost.session]. It writes `selection`, `selectionRows`, `handleCenters`,
 * `selectionDrag`, `dragFixedByte`, `dragTouchX` / `dragTouchY`, `dragOriginLine`,
 * `dragGrabContentY`, `dragAutoScrollX` / `dragAutoScrollY` and `edgeScrollScheduled`.
 * `shiftSelecting` / `shiftAnchorByte` belong to `setShiftSelecting` (T-0084) and are only
 * read here. The double-tap detector is reset (never read) when a handle drag starts, so a
 * grab cannot complete a pending tap sequence; the rest of [EditorPointerState] belongs to
 * T-0082.
 *
 * **Boundaries**
 * This file must not import `android.view.View` and must not refer to the editor view
 * class; it reaches the platform only through [EditorViewHost] ([performClick],
 * [requestFocus], [showKeyboard], [invalidate], [postOnAnimation], [removeCallbacks],
 * [updateImeSelection]) and the injected controllers. The only side effects outside this
 * class are the two menu callbacks, which become real methods of
 * `EditorClipboardController` in T-0081.
 */
internal class EditorSelectionController(
    private val host: EditorViewHost,
    private val paint: EditorPaintState,
    private val layout: EditorLayoutState,
    private val selection: EditorSelectionInteractionState,
    private val pointer: EditorPointerState,
    private val geometry: EditorLayoutController,
    private val scroll: EditorScrollController,
    private val hitTester: EditorHitTester,
    private val dismissSelectionMenu: () -> Unit,
    private val showSelectionMenu: () -> Unit,
) {
    /**
     * Places the caret at a tap: line from the y coordinate, nearest character boundary
     * from the x coordinate, then [EditorSessionApi.moveCursor] (Rust snaps and clamps).
     *
     * While the bottom-bar Shift toggle is on, the tap extends a selection from the
     * anchor recorded when Shift was switched on instead (T-0028, Q-T28-3).
     */
    fun moveCaretTo(
        x: Float,
        y: Float,
    ) {
        placeCaretOrExtend(hitTester.byteOffsetAt(x, y) ?: return)
    }

    /** Moves the caret, or extends the Shift anchor to [byteOffset]; Rust clamps both (T-0028). */
    fun placeCaretOrExtend(byteOffset: Int) {
        if (selection.shiftSelecting) {
            host.session.setSelection(selection.shiftAnchorByte, byteOffset)
        } else {
            host.session.moveCursor(byteOffset)
        }
        selection.selection = host.session.selection()
        notifySelectionChanged()
        scroll.refreshViewport()
        if (selection.shiftSelecting) showSelectionMenu()
    }

    /** Tells the IME about the caret and the selected range (T-0031, I1). */
    fun notifySelectionChanged() {
        selection.selection = host.session.selection()
        val (start, end) = selectionUtf16()
        host.updateImeSelection(start, end)
    }

    /**
     * Selection endpoints in UTF-16 code units for `updateSelection`.
     *
     * The caret is always one endpoint (T-0016), so the other one is derived from the
     * selected text length; a selection past the 1 MiB copy cap only reports the
     * caret, because its length cannot be measured without copying it.
     */
    fun selectionUtf16(): Pair<Int, Int> {
        val caret = host.session.cursorUtf16Offset()
        val state = host.session.selection()
        if (state.isEmpty) return caret to caret
        if (state.byteCount > EditorSelectionState.MAX_SELECTED_TEXT_BYTES) return caret to caret
        val length = host.session.selectedText(EditorSelectionState.MAX_SELECTED_TEXT_BYTES).length
        val caretByte = host.session.cursor().byteOffset
        return if (state.endByte == caretByte) {
            (caret - length).coerceAtLeast(0) to caret
        } else {
            caret to caret + length
        }
    }

    /**
     * Anchor for a keyboard selection extension: the far end of a non-empty
     * selection, or the caret when there is none. Deriving it from the session
     * keeps `Shift+arrow` repeatable without extra view state.
     *
     * Used by the Shift+arrow path (T-0083) and by the Shift+left-click drag anchor
     * (T-0082 Q-T82-4); both only read the session.
     */
    fun anchorForExtension(): Int {
        val current = host.session.selection()
        if (current.isEmpty) return host.session.cursor().byteOffset
        val caret = host.session.cursor().byteOffset
        return if (caret == current.startByte) current.endByte else current.startByte
    }

    /**
     * Long press: focus, end composing, select the word and start the extend drag.
     *
     * A long press on whitespace or below the last line only moves the caret
     * (Q-T31-4): the selection stays empty and no menu opens (W4).
     */
    fun handleLongPress(
        touchX: Float,
        touchY: Float,
    ) {
        host.performClick()
        if (!host.focused) host.requestFocus()
        host.showKeyboard()
        dismissSelectionMenu()
        if (host.inputHandler.isComposing) {
            host.inputHandler.finishComposingText()
            scroll.refreshViewport(followCaret = false)
        }
        if (host.widthPx <= 0 || host.heightPx <= 0) return
        // Q-T21-2: the gutter is decoration; a long press there changes nothing.
        if (touchX < geometry.textOriginX()) {
            selection.selectionDrag = DRAG_NONE
            return
        }
        val contentY = touchY + layout.scrollY - host.paddingTopPx
        if (contentY > geometry.rowCount() * paint.lineHeight) {
            host.session.moveCursor(Int.MAX_VALUE)
            syncFromSession()
            selection.selectionDrag = DRAG_NONE
            refreshSelectionVisual(followCaret = true)
            notifySelectionChanged()
            return
        }
        if (!selectWordAt(touchX, touchY)) {
            // Whitespace or an empty line: only the caret moves (W4), no menu.
            selection.selectionDrag = DRAG_NONE
            refreshSelectionVisual(followCaret = true)
            notifySelectionChanged()
            return
        }
        // The anchor stays at the pressed word start while the focus follows the finger.
        selection.dragFixedByte = selection.selection.startByte
        selection.dragTouchX = touchX
        selection.dragTouchY = touchY
        selection.dragAutoScrollX = 0
        selection.dragAutoScrollY = 0
        selection.selectionDrag = DRAG_LONG_PRESS
        refreshSelectionVisual(followCaret = false)
        notifySelectionChanged()
        showSelectionMenu()
    }

    /**
     * Double tap: select the word under the tap and show the menu (Q-T31-7).
     *
     * The first tap already moved the caret; this one only replaces it with the word
     * selection. On whitespace or below the last line the selection stays empty and
     * only the menu is closed.
     */
    fun handleDoubleTap(
        x: Float,
        y: Float,
    ) {
        if (host.widthPx <= 0 || host.heightPx <= 0) return
        if (!selectWordAt(x, y)) {
            dismissSelectionMenu()
            refreshSelectionVisual(followCaret = true)
            notifySelectionChanged()
            return
        }
        refreshSelectionVisual(followCaret = true)
        notifySelectionChanged()
        showSelectionMenu()
    }

    /**
     * Selects the word at a screen point and returns whether anything was selected.
     *
     * Shared by the long press and the double tap so both use the same blank-area
     * rule (below the last line is not a word) and the same Rust call.
     */
    private fun selectWordAt(
        x: Float,
        y: Float,
    ): Boolean {
        // Q-T21-2: a long press or double tap in the gutter selects nothing.
        if (x < geometry.textOriginX()) return false
        val contentY = y + layout.scrollY - host.paddingTopPx
        if (contentY > geometry.rowCount() * paint.lineHeight) return false
        val byte = hitTester.byteOffsetAt(x, y) ?: return false
        host.session.selectWordAt(byte)
        syncFromSession()
        return !selection.selection.isEmpty
    }

    /** Nearest handle under a screen point, respecting the 32 dp touch target. */
    fun handleAt(
        x: Float,
        y: Float,
    ): SelectionHandleCenter? {
        if (!host.focused) return null
        return SelectionHandleGeometry.handleAt(
            handles = selection.handleCenters,
            x = x,
            y = y,
            scrollX = layout.scrollX,
            scrollY = layout.scrollY,
            viewWidth = host.widthPx,
            halfSize = paint.handleHalfSize,
            touchRadius = paint.handleTouchRadius,
        )
    }

    fun beginHandleDrag(
        handle: SelectionHandleCenter,
        touchY: Float,
    ) {
        dismissSelectionMenu()
        stopEdgeAutoScroll()
        selection.dragAutoScrollX = 0
        selection.dragAutoScrollY = 0
        // The teardrop hangs below its line: remember that line and the grab point so
        // the drag counts line steps instead of reading the row under the finger.
        selection.dragOriginLine = handle.lineIndex
        selection.dragGrabContentY = touchY + layout.scrollY - host.paddingTopPx
        pointer.doubleTapDetector.reset()
        when (handle.kind) {
            SelectionHandleKind.CARET -> selection.selectionDrag = DRAG_CARET_HANDLE
            SelectionHandleKind.START -> {
                selection.selectionDrag = DRAG_HANDLE_START
                selection.dragFixedByte = selection.selection.endByte
            }

            SelectionHandleKind.END -> {
                selection.selectionDrag = DRAG_HANDLE_END
                selection.dragFixedByte = selection.selection.startByte
            }
        }
        host.invalidate()
    }

    fun trackSelectionDrag(
        x: Float,
        y: Float,
    ) {
        selection.dragTouchX = x
        selection.dragTouchY = y
        applyDragTo(x, y)
        updateEdgeAutoScroll(x, y)
    }

    /** Moves the dragged endpoint to the character under the finger. */
    private fun applyDragTo(
        x: Float,
        y: Float,
    ) {
        if (host.widthPx <= 0 || host.heightPx <= 0) return
        val byte = hitTester.byteForDrag(x, y) ?: return
        when (selection.selectionDrag) {
            DRAG_CARET_HANDLE -> host.session.moveCursor(byte)
            DRAG_HANDLE_START -> host.session.setSelection(byte, selection.dragFixedByte)
            DRAG_HANDLE_END -> host.session.setSelection(selection.dragFixedByte, byte)
            DRAG_LONG_PRESS, DRAG_MOUSE -> host.session.setSelection(selection.dragFixedByte, byte)
            else -> return
        }
        syncFromSession()
        // A drag that leaves the loaded three-screen window needs one `viewport` call;
        // inside the window the drag never touches the session beyond the selection.
        // The anchor is a *row*: passing the logical line index would load the wrong
        // window once soft wrap is on.
        if (!selectionInLoadedWindow()) {
            geometry.loadViewport(layout.visibleRows, geometry.caretRow() ?: geometry.firstVisibleRow())
        }
        geometry.ensureVisibleLinesLaidOut()
        refreshSelectionVisual(followCaret = false)
    }

    fun finishSelectionDrag(showMenu: Boolean = true) {
        selection.selectionDrag = DRAG_NONE
        stopEdgeAutoScroll()
        syncFromSession()
        refreshSelectionVisual(followCaret = false)
        notifySelectionChanged()
        // Q-T30-4: the mouse opens the menu only on a right click, a drag ends silently.
        if (showMenu && !selection.selection.isEmpty) showSelectionMenu()
    }

    /**
     * Refreshes the selection and the caret from the session without a `viewport`
     * call: a handle drag can call `setSelection` once per frame, and the cached
     * snapshot must still hold the current caret for the caret geometry.
     */
    fun syncFromSession() {
        selection.selection = host.session.selection()
        val snapshot = layout.viewportSnapshot ?: return
        layout.viewportSnapshot = snapshot.copy(cursor = host.session.cursor(), selection = selection.selection)
    }

    /** `true` when both endpoints are inside the lines currently in memory. */
    private fun selectionInLoadedWindow(): Boolean {
        if (selection.selection.isEmpty || layout.laidOutSlices.isEmpty()) return true
        val first = layout.laidOutSlices.first().startByte
        val lastSlice = layout.laidOutSlices.last()
        val last = lastSlice.startByte + Utf8Offsets.utf8Length(lastSlice.text)
        return selection.selection.startByte >= first && selection.selection.endByte <= last
    }

    private val edgeScrollRunnable =
        object : Runnable {
            override fun run() {
                selection.edgeScrollScheduled = false
                if (selection.selectionDrag == DRAG_NONE ||
                    (selection.dragAutoScrollX == 0 && selection.dragAutoScrollY == 0)
                ) {
                    return
                }
                val beforeX = layout.scrollX
                val beforeY = layout.scrollY
                scroll.scrollContentBy(selection.dragAutoScrollX * paint.lineHeight, selection.dragAutoScrollY * paint.lineHeight)
                if (layout.scrollX != beforeX || layout.scrollY != beforeY) applyDragTo(selection.dragTouchX, selection.dragTouchY)
                if (layout.scrollX != beforeX || layout.scrollY != beforeY) startEdgeAutoScroll()
            }
        }

    private fun updateEdgeAutoScroll(
        x: Float,
        y: Float,
    ) {
        if (selection.selectionDrag == DRAG_LONG_PRESS) {
            // W2: extending a long-press selection must not scroll the viewport.
            selection.dragAutoScrollX = 0
            selection.dragAutoScrollY = 0
        } else {
            val edge = dp(EDGE_SCROLL_DP, host.density)
            selection.dragAutoScrollY =
                when {
                    y < host.paddingTopPx + edge -> -1
                    y > host.heightPx - host.paddingBottomPx - edge -> 1
                    else -> 0
                }
            selection.dragAutoScrollX =
                when {
                    x < geometry.textOriginX() + edge -> -1
                    x > host.widthPx - host.paddingRightPx - edge -> 1
                    else -> 0
                }
        }
        if (selection.dragAutoScrollX != 0 || selection.dragAutoScrollY != 0) startEdgeAutoScroll() else stopEdgeAutoScroll()
    }

    private fun startEdgeAutoScroll() {
        if (selection.edgeScrollScheduled) return
        selection.edgeScrollScheduled = true
        host.postOnAnimation(edgeScrollRunnable)
    }

    fun stopEdgeAutoScroll() {
        selection.dragAutoScrollX = 0
        selection.dragAutoScrollY = 0
        if (selection.edgeScrollScheduled) {
            host.removeCallbacks(edgeScrollRunnable)
            selection.edgeScrollScheduled = false
        }
    }

    /**
     * Layout callback (T-0076 seam, moved from the view in T-0080): the caret geometry
     * just changed, so the cached selection snapshot and the highlight rows follow.
     */
    fun onCaretGeometryChanged(snapshot: EditorViewportSnapshot) {
        selection.selection = snapshot.selection
        rebuildSelectionVisuals()
    }

    /**
     * Recomputes the highlight rows and handle centers from the current selection and
     * the loaded rows. Runs on selection/layout changes, never from `onDraw`.
     */
    fun rebuildSelectionVisuals() {
        val snapshot = layout.viewportSnapshot
        if (snapshot == null) {
            selection.selectionRows = emptyList()
            selection.handleCenters = emptyList()
            return
        }
        if (selection.selection.isEmpty) {
            selection.selectionRows = emptyList()
            selection.handleCenters = if (host.focused) caretHandleCenter()?.let { listOf(it) } ?: emptyList() else emptyList()
            return
        }
        if (layout.softWrapEnabled) {
            selection.selectionRows = wrappedSelectionRows()
            selection.handleCenters = buildHandleCenters(rowOfByte(selection.selection.startByte), rowOfByte(selection.selection.endByte))
            return
        }
        val startLine = endpointLineIndex(selection.selection.startByte, preferLast = false)
        val endLine = endpointLineIndex(selection.selection.endByte, preferLast = true)
        selection.selectionRows =
            EditorSelectionGeometry.rows(
                selection = selection.selection,
                slices = layout.laidOutSlices,
                layoutFor = { slice -> selectionLayout(slice, startLine, endLine) },
                firstVisibleLine = layout.layoutFirstRow,
                visibleLineCount = layout.laidOutRows.size,
                paddingLeft = geometry.textOriginX(),
                paddingTop = host.paddingTopPx.toFloat(),
                lineHeight = paint.lineHeight,
            )
        selection.handleCenters = buildHandleCenters(startLine, endLine)
    }

    /**
     * Selection rectangles for the wrapped rows (T-0034).
     *
     * Each row is treated as a "line" whose content is the segment text, so the shared
     * [EditorSelectionGeometry] produces one rectangle per segment with no gap at a
     * wrap boundary. The row's global index is passed as `lineIndex`, and
     * `paddingTop + row * lineHeight` is exactly the row's top edge.
     */
    private fun wrappedSelectionRows(): List<SelectionRowRect> {
        val slices = ArrayList<EditorLineSlice>(layout.laidOutRows.size)
        val layouts = HashMap<Int, LaidOutLine>(layout.laidOutRows.size)
        for (entry in layout.laidOutRows) {
            slices += EditorLineSlice(index = entry.row, startByte = entry.startByte, text = entry.layout.text)
            layouts[entry.row] = entry.layout
        }
        return EditorSelectionGeometry.rows(
            selection = selection.selection,
            slices = slices,
            layoutFor = { slice -> layouts[slice.index] },
            // The synthetic slices are indexed by *global* visual row, so the visible
            // window must start at the first loaded row rather than at 0: `rows()`
            // drops `slice.index < firstVisibleLine`, which would hide every row once
            // the window does not begin at the top of the document.
            firstVisibleLine = layout.layoutFirstRow,
            visibleLineCount = slices.size,
            paddingLeft = geometry.textOriginX(),
            paddingTop = host.paddingTopPx.toFloat(),
            lineHeight = paint.lineHeight,
        )
    }

    /** Global row of [byte] among the loaded rows; `-1` when it is outside them. */
    private fun rowOfByte(byte: Int): Int {
        var candidate = -1
        for (entry in layout.laidOutRows) {
            val end = entry.startByte + Utf8Offsets.utf8Length(entry.layout.text)
            if (byte < entry.startByte) break
            candidate = entry.row
            if (byte < end) break
        }
        return candidate
    }

    /** Line index of the loaded line containing [byte], or -1 when outside the window. */
    private fun endpointLineIndex(
        byte: Int,
        preferLast: Boolean,
    ): Int {
        var found = -1
        for (slice in layout.laidOutSlices) {
            val end = slice.startByte + Utf8Offsets.utf8Length(slice.text)
            if (byte in slice.startByte..end) {
                found = slice.index
                if (!preferLast) return found
            }
        }
        return found
    }

    /**
     * Layout for a line crossed by the selection: endpoint lines are measured once with
     * the wide window so a selection past a truncated prefix maps to the real column
     * (Q-T15-4); middle lines keep their cached (possibly truncated) layout.
     */
    private fun selectionLayout(
        slice: EditorLineSlice,
        startLine: Int,
        endLine: Int,
    ): LaidOutLine? {
        val cached = geometry.layoutAt(slice.index) ?: return null
        if (!cached.truncated || (slice.index != startLine && slice.index != endLine)) return cached
        return layout.layoutBuilder.layout(slice, MAX_LINE_LAYOUT_WINDOW_PX, layout.tabWidth)
    }

    private fun buildHandleCenters(
        startRow: Int,
        endRow: Int,
    ): List<SelectionHandleCenter> {
        if (startRow < 0 || endRow < 0) return emptyList()
        val firstVisible = geometry.firstVisibleRow()
        val lastVisibleExclusive = firstVisible + layout.visibleRows
        val centers = ArrayList<SelectionHandleCenter>(2)
        if (startRow in firstVisible until lastVisibleExclusive) {
            endpointCenter(selection.selection.startByte, startRow, SelectionHandleKind.START)?.let(centers::add)
        }
        if (endRow in firstVisible until lastVisibleExclusive) {
            endpointCenter(selection.selection.endByte, endRow, SelectionHandleKind.END)?.let(centers::add)
        }
        return centers
    }

    private fun endpointCenter(
        byte: Int,
        row: Int,
        kind: SelectionHandleKind,
    ): SelectionHandleCenter? {
        val entry = geometry.rowAt(row) ?: return null
        val text = entry.layout.text
        // Wrap off: an endpoint past the truncated prefix needs a wider measurement
        // (Q-T15-4); wrapped segments always fit, so they use their row layout.
        val layout =
            if (!layout.softWrapEnabled && entry.layout.truncated) {
                layout.laidOutSlices
                    .firstOrNull { it.index == entry.lineIndex }
                    ?.let { layout.layoutBuilder.layout(it, MAX_LINE_LAYOUT_WINDOW_PX, layout.tabWidth) }
                    ?: entry.layout
            } else {
                entry.layout
            }
        val prefix = (byte - entry.startByte).coerceIn(0, Utf8Offsets.utf8Length(entry.layout.text))
        val x = geometry.textOriginX() + layout.xForTextIndex(Utf8Offsets.byteToUtf16Index(layout.text, prefix))
        val top = geometry.rowTop(row)
        return SelectionHandleCenter(
            kind = kind,
            x = x,
            y = top + paint.lineHeight + paint.handleGap,
            lineBottom = top + paint.lineHeight,
            lineIndex = row,
        )
    }

    private fun caretHandleCenter(): SelectionHandleCenter? {
        val caret = layout.caretRect ?: return null
        val row = geometry.caretRow() ?: return null
        return SelectionHandleGeometry.caretCenter(
            caretX = caret.left + paint.caretInset,
            lineTop = caret.top,
            lineHeight = paint.lineHeight,
            gap = paint.handleGap,
            lineIndex = row,
        )
    }

    /** Rebuilds the highlight/handles and optionally scrolls the caret into view. */
    fun refreshSelectionVisual(followCaret: Boolean) {
        if (layout.viewportSnapshot == null) return
        geometry.updateCaretGeometry()
        if (followCaret) {
            val caret = layout.caretRect
            if (caret != null) {
                val row = geometry.caretRow() ?: ((caret.top - host.paddingTopPx) / paint.lineHeight).roundToInt()
                layout.scrollY =
                    EditorScrollGeometry.scrollYToRevealRow(
                        row = row,
                        lineHeight = paint.lineHeight,
                        scrollY = layout.scrollY,
                        contentHeight = scroll.contentHeight(),
                    )
                scroll.clampScrollOffsets()
                scroll.revealCaretHorizontally()
                scroll.clampScrollOffsets()
            }
        }
        // Revealing a selection endpoint can move the viewport outside the loaded rows
        // (a handle drag or a Shift-tap from far away); a drag can also clamp the scroll
        // while the selection was already loaded.
        geometry.ensureVisibleLinesLaidOut()
        geometry.refreshLineLabels()
        host.invalidate()
    }
}
