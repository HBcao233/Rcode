package com.hbcao.rcode.editor

import android.graphics.RectF
import android.util.Log
import kotlin.math.roundToInt

/**
 * Viewport window, line/segment layout, caret and gutter geometry of one editor view.
 *
 * This controller owns the transitions of the loaded rows: it fetches the three-screen
 * window from the session, lays out each row through the layout cache, derives the
 * caret rectangle and IME composing underlines, and keeps the line-number labels and
 * the gutter width in step with the loaded lines. Scrolling, hit testing and drawing
 * read these results from [EditorScrollController], [EditorHitTester] and
 * [EditorRenderer]; selection stays with the view.
 *
 * **Units**
 * - Every coordinate is in *content* coordinates: the scroll offsets (`scrollX`,
 *   `scrollY`) are not applied here. Pixel values are raw device pixels.
 * - Byte offsets are UTF-8; string indices are UTF-16 (the convention of
 *   [EditorLineSlice]).
 * - Rows are global visual rows (segment rows with soft wrap on, logical lines with it
 *   off).
 *
 * **Threading**
 * All members run on the main thread only. [EditorViewHost.session] is a synchronous
 * FFI object, so it must never be read from a background thread, and it is read on
 * every use instead of being cached.
 *
 * **Boundaries**
 * This file must not import `android.view.View` and must not refer to the view class.
 * The constructor reads the [EditorViewHost] at call time only, so the view can hand
 * `this` over during its own initialisation.
 */
internal class EditorLayoutController(
    private val host: EditorViewHost,
    private val paint: EditorPaintState,
    private val layout: EditorLayoutState,
    private val documentId: () -> Long,
    private val clampScrollOffsets: () -> Unit,
    private val onCaretGeometryChanged: (EditorViewportSnapshot) -> Unit,
) {
    /** Everything a line layout depends on besides the text (cache key part). */
    private val fontConfig: FontConfig
        get() = FontConfig(System.identityHashCode(paint.textPaint.typeface), paint.textPaint.textSize, paint.lineHeight)

    /** Content x where the first character of a line is drawn. */
    fun textOriginX(): Float = LineNumberGutter.textOriginX(host.paddingLeftPx.toFloat(), paint.gutterWidth)

    /** Width available to the text: the view minus horizontal padding and the gutter. */
    fun textAreaWidthPx(): Int =
        (host.widthPx.toFloat() - textOriginX() - host.paddingRightPx)
            .roundToInt()
            .coerceAtLeast(0)

    /**
     * Recomputes the gutter width after the line count, the font or the visibility
     * changed. The width only changes when the digit count does (U9).
     */
    fun updateGutterWidth() {
        paint.gutterWidth =
            LineNumberGutter.widthPx(
                lineCount = layout.lineCount,
                digitWidthPx = paint.gutterDigitWidth,
                paddingStartPx = paint.gutterPaddingStart,
                paddingEndPx = paint.gutterPaddingEnd,
                visible = paint.lineNumbersVisible,
            )
    }

    /**
     * Recomputes the cached line-number strings for the loaded lines.
     *
     * Never called from `onDraw`, so drawing only reads cached strings. The gutter is
     * keyed by logical line, so a wrapped line has one label for all its rows.
     */
    fun refreshLineLabels() {
        if (!paint.lineNumbersVisible) return
        val start = layout.laidOutSlices.firstOrNull()?.index ?: return
        if (layout.laidOutSlices.isEmpty()) return
        paint.lineNumberLabels.refresh(
            firstLine = start,
            count = layout.laidOutSlices.size,
            version = layout.laidOutVersion,
            textSizePx = paint.textPaint.textSize,
            totalLines = layout.lineCount,
        )
    }

    /**
     * Re-lays out the loaded rows when [EditorLayoutState.scrollX] crossed a layout-window
     * bucket.
     *
     * The cache key does not include the window, so a different window must
     * drop the old geometry; the slices are still in memory, so no FFI call is needed.
     * With soft wrap on there is no horizontal window, so nothing changes.
     */
    fun relayoutIfWindowChanged() {
        if (layout.softWrapEnabled) return
        if (computeLayoutWindowPx() == layout.layoutWindowPx) return
        layout.viewportSnapshot?.let { layoutAllRows(it, layout.visibleRows) }
        updateCaretGeometry()
    }

    /** Fetches the three-screen window only when the visible rows left it. */
    fun ensureVisibleLinesLaidOut() {
        // Two passes: `loadViewport` ends with a clamp, and clamping can move the top
        // out of the window that was just loaded (a shrinking document, an IME height
        // change). A third pass would mean the geometry cannot converge, so stop there
        // rather than loop on the UI thread.
        repeat(2) {
            if (layout.laidOutRows.isEmpty()) {
                loadViewport(layout.visibleRows, firstVisibleRow())
                return
            }
            val top = firstVisibleRow()
            // The overscroll region below the last row does not need more rows.
            val last = minOf(top + layout.visibleRows, (rowCount() - 1).coerceAtLeast(0))
            val laidOutLast = layout.layoutFirstRow + layout.laidOutRows.size - 1
            if (top >= layout.layoutFirstRow && last <= laidOutLast) return
            loadViewport(layout.visibleRows, top)
        }
    }

    fun computeLayoutWindowPx(): Float =
        EditorScrollGeometry.layoutWindowPx(
            contentWidth = textAreaWidthPx(),
            scrollX = layout.scrollX,
            lineHeight = paint.lineHeight,
            bucketPx = SCROLL_WINDOW_BUCKET_PX,
            maxWindowPx = MAX_LINE_LAYOUT_WINDOW_PX,
        )

    fun updateVisibleRows(): Int {
        val rows = visibleRowsFor(host.heightPx)
        ensureCacheCapacity(rows)
        layout.visibleRows = rows
        return rows
    }

    /**
     * Fetches the rows around [anchorRow] (one more screen on each side) and lays out
     * their segments.
     *
     * With soft wrap on, the line range is derived from the Rust row index
     * (`lineAtVisualRow`), so a 10 MB single-line document still fetches about three
     * screens of lines and a deep segment starts at its checkpoint.
     */
    fun loadViewport(
        rows: Int,
        anchorRow: Int,
    ) {
        val windowRows = rows * SCREENS_LAID_OUT
        val firstRow = (anchorRow - rows).coerceAtLeast(0)
        var startSegment = 0
        val viewport: EditorViewportSnapshot =
            if (layout.softWrapEnabled && layout.wrapColumns > 0) {
                val start = host.session.lineAtVisualRow(firstRow)
                startSegment = start.segment
                val end = host.session.lineAtVisualRow((firstRow + windowRows - 1).coerceAtLeast(0))
                val lineSpan = (end.line - start.line + 1).coerceAtLeast(1)
                host.session.viewport(start.line, minOf(lineSpan, MAX_VIEWPORT_LINES))
            } else {
                host.session.viewport(firstRow, minOf(windowRows, MAX_VIEWPORT_LINES))
            }
        layout.viewportSnapshot = viewport
        layout.laidOutSlices = viewport.lines
        layout.loadedFirstLine = viewport.firstLine
        layout.loadedLineCount = viewport.lines.size.coerceAtLeast(1)
        layout.layoutFirstRow = viewport.firstVisualRow + if (layout.softWrapEnabled) startSegment else 0
        layout.lineCount = viewport.lineCount
        layout.visualRowCount = if (layout.softWrapEnabled) viewport.visualRowCount.coerceAtLeast(1) else viewport.lineCount
        // The gutter width follows the line count, and the layout window depends on it.
        updateGutterWidth()

        if (viewport.version != layout.reportedVersion) {
            layout.reportedVersion = viewport.version
            host.onVersionChanged(viewport.version)
        }

        layoutAllRows(viewport, rows)
        updateCaretGeometry()
        clampScrollOffsets()

        if (layout.firstViewportStartedNanos != 0L) {
            val elapsedMillis = (System.nanoTime() - layout.firstViewportStartedNanos) / NANOS_PER_MILLI
            Log.i(LOG_TAG, "first viewport after open: ${elapsedMillis}ms")
            layout.firstViewportStartedNanos = 0
        }
    }

    /**
     * Lays out the loaded window into rows.
     *
     * With soft wrap off, a row is a whole logical line measured with the horizontal window.
     * With it on, a row is one wrapped segment measured against the text area width;
     * segments start at the nearest checkpoint, so a very long line never scans from its start.
     */
    fun layoutAllRows(
        viewport: EditorViewportSnapshot,
        rows: Int,
    ) {
        val window = if (layout.softWrapEnabled) textAreaWidthPx().toFloat() else computeLayoutWindowPx()
        if (window != layout.layoutWindowPx) {
            layout.layoutWindowPx = window
            layout.layoutCache.invalidateAll()
        }
        if (layout.laidOutVersion != viewport.version) {
            layout.laidOutVersion = viewport.version
            layout.maxLineWidth = 0f
        }
        val lastRowExclusive = layout.layoutFirstRow + rows * SCREENS_LAID_OUT
        val firstLineIndex = viewport.lines.firstOrNull()?.index ?: 0
        val startSegment = layout.layoutFirstRow - viewport.firstVisualRow
        val highlightSpans = viewport.spans
        val result = ArrayList<SegmentRow>(rows * SCREENS_LAID_OUT)
        var row = layout.layoutFirstRow
        var widest = layout.maxLineWidth
        for (line in viewport.lines) {
            if (row >= lastRowExclusive) break
            if (!layout.softWrapEnabled) {
                val layout = layout.layoutCache.layoutFor(documentId(), viewport.version, fontConfig, line, window, layout.tabWidth)
                if (layout.width > widest) widest = layout.width
                result +=
                    SegmentRow(
                        row,
                        line.index,
                        0,
                        0,
                        line.text.length,
                        line.startByte,
                        layout,
                        SyntaxHighlightRuns.runsForRow(line.startByte, layout.text, layout.displayText, highlightSpans, layout.tabWidth),
                        drawsLineBreak =
                            WhitespaceRendering.drawsLineBreak(
                                lineIndex = line.index,
                                lineCount = viewport.lineCount,
                                isLastVisualRow = true,
                            ),
                    )
                row += 1
                continue
            }
            val fromSegment = if (line.index == firstLineIndex) startSegment.coerceAtLeast(0) else 0
            val (base, segments) = segmentsFrom(line, fromSegment)
            val lineTrailingStart = WhitespaceRendering.trailingWhitespaceStart(line.text)
            for (index in (fromSegment - base).coerceAtLeast(0) until segments.size) {
                if (row >= lastRowExclusive) break
                val segment = segments[index]
                val slice = segmentSlice(line, segment)
                val localTrailing =
                    WhitespaceRendering.trailingWhitespaceLocalStart(
                        lineLengthUtf16 = line.text.length,
                        trailingStartUtf16 = lineTrailingStart,
                        segmentStartUtf16 = segment.startUtf16,
                        segmentEndUtf16 = segment.endUtf16,
                    )
                val layout =
                    layout.layoutBuilder.layout(
                        slice,
                        window.coerceAtLeast(1f),
                        layout.tabWidth,
                        localTrailing,
                    )
                result +=
                    SegmentRow(
                        row,
                        line.index,
                        base + index,
                        segment.startUtf16,
                        segment.endUtf16,
                        slice.startByte,
                        layout,
                        SyntaxHighlightRuns.runsForRow(slice.startByte, layout.text, layout.displayText, highlightSpans, layout.tabWidth),
                        drawsLineBreak =
                            WhitespaceRendering.drawsLineBreak(
                                lineIndex = line.index,
                                lineCount = viewport.lineCount,
                                isLastVisualRow = segment.endUtf16 >= line.text.length,
                            ),
                    )
                row += 1
            }
        }
        layout.maxLineWidth = widest
        layout.laidOutRows = result
        layout.appliedHighlightVersion = viewport.highlightedVersion
        refreshLineLabels()
    }

    /**
     * Wrapped segments of [line] starting at the checkpoint at or before [fromSegment].
     *
     * Returns the segment index of the first entry, so the caller can map positions.
     * Without checkpoints this is the whole line and `0`.
     */
    fun segmentsFrom(
        line: EditorLineSlice,
        fromSegment: Int,
    ): Pair<Int, List<VisualSegment>> {
        if (layout.wrapColumns <= 0) return 0 to listOf(VisualSegment(0, line.text.length, 0))
        var base = 0
        var baseUtf16 = 0
        for (checkpoint in line.wrapCheckpoints) {
            if (checkpoint.segment <= fromSegment) {
                base = checkpoint.segment
                baseUtf16 = checkpoint.utf16Offset
            } else {
                break
            }
        }
        if (baseUtf16 == 0) {
            return base to SoftWrap.wrap(line.text, layout.wrapColumns, layout.wrapMeasurer, layout.tabWidth)
        }
        val rest = line.text.substring(baseUtf16)
        val segments =
            SoftWrap.wrap(rest, layout.wrapColumns, layout.wrapMeasurer, layout.tabWidth).map {
                VisualSegment(it.startUtf16 + baseUtf16, it.endUtf16 + baseUtf16, it.startColumn)
            }
        return base to segments
    }

    /** Index of the wrapped segment of [line] that shows [utf16]. */
    fun segmentOf(
        line: EditorLineSlice,
        utf16: Int,
    ): Int {
        if (!layout.softWrapEnabled) return 0
        var base = 0
        var baseUtf16 = 0
        for (checkpoint in line.wrapCheckpoints) {
            if (checkpoint.utf16Offset <= utf16) {
                base = checkpoint.segment
                baseUtf16 = checkpoint.utf16Offset
            } else {
                break
            }
        }
        val offset = (utf16 - baseUtf16).coerceAtLeast(0)
        val text = if (baseUtf16 == 0) line.text else line.text.substring(baseUtf16)
        return base + SoftWrap.segmentIndexFor(SoftWrap.wrap(text, layout.wrapColumns, layout.wrapMeasurer, layout.tabWidth), offset)
    }

    /** Slice of one wrapped segment, in the units [LineLayoutBuilder] measures. */
    fun segmentSlice(
        line: EditorLineSlice,
        segment: VisualSegment,
    ): EditorLineSlice =
        EditorLineSlice(
            index = line.index,
            startByte = line.startByte + Utf8Offsets.utf8Length(line.text.substring(0, segment.startUtf16)),
            text = line.text.substring(segment.startUtf16, segment.endUtf16),
        )

    /** Visual row of the caret, or `null` when the caret line is not loaded. */
    fun caretRow(): Int? {
        val snapshot = layout.viewportSnapshot ?: return null
        val line = sliceForLine(snapshot.cursor.line) ?: return null
        val utf16 = Utf8Offsets.byteToUtf16Index(line.text, snapshot.cursor.columnBytes)
        return rowForLineSegment(line.index, segmentOf(line, utf16))
    }

    /** Global row of [segment] of [lineIndex], using the loaded rows when possible. */
    fun rowForLineSegment(
        lineIndex: Int,
        segment: Int,
    ): Int {
        layout.laidOutRows.firstOrNull { it.lineIndex == lineIndex && it.segment == segment }?.let { return it.row }
        if (!layout.softWrapEnabled) return lineIndex
        return host.session.visualRowOfLine(lineIndex) + segment
    }

    /** Caret rectangle in content coordinates, or `null` when the caret line is not loaded. */
    fun caretRectFor(viewport: EditorViewportSnapshot): RectF? {
        val line = sliceForLine(viewport.cursor.line) ?: return null
        val textIndex = Utf8Offsets.byteToUtf16Index(line.text, viewport.cursor.columnBytes)
        val segmentIndex = segmentOf(line, textIndex)
        val (base, segments) = segmentsFrom(line, segmentIndex)
        val segment = segments.getOrNull((segmentIndex - base).coerceAtLeast(0)) ?: return null
        val row = rowForLineSegment(line.index, segmentIndex)
        val layout = rowAt(row)?.layout ?: segmentLayout(line, segment)
        val x = textOriginX() + layout.xForTextIndex((textIndex - segment.startUtf16).coerceAtLeast(0))
        val top = rowTop(row)
        return RectF(
            x - paint.caretInset,
            top,
            x - paint.caretInset + paint.caretWidth,
            top + paint.lineHeight,
        )
    }

    /** Underlines of the IME composing spans, in content coordinates. */
    fun composingUnderlinesFor(viewport: EditorViewportSnapshot): List<ComposingUnderline> {
        val start = host.inputHandler.composingStartByte
        val end = host.inputHandler.composingEndByte
        if (start < 0 || end <= start) return emptyList()
        val result = ArrayList<ComposingUnderline>(1)
        for (entry in layout.laidOutRows) {
            val text = entry.layout.text
            val rowStartByte = entry.startByte
            val rowEndByte = entry.startByte + Utf8Offsets.utf8Length(text)
            if (end <= rowStartByte || start >= rowEndByte) continue
            val rowBytes = Utf8Offsets.utf8Length(text)
            val spanStart = (maxOf(start, rowStartByte) - rowStartByte).coerceIn(0, rowBytes)
            val spanEnd = (minOf(end, rowEndByte) - rowStartByte).coerceIn(0, rowBytes)
            val startIndex = Utf8Offsets.byteToUtf16Index(text, spanStart)
            val endIndex = Utf8Offsets.byteToUtf16Index(text, spanEnd)
            if (endIndex <= startIndex) continue
            result +=
                ComposingUnderline(
                    startX = textOriginX() + entry.layout.xForTextIndex(startIndex),
                    endX = textOriginX() + entry.layout.xForTextIndex(endIndex),
                    y = rowTop(entry.row) + paint.lineHeight - dp(1f, host.density),
                )
        }
        return result
    }

    /**
     * Stores the caret rectangle and composing underlines of the last viewport, then
     * reports the snapshot so the view can refresh the selection.
     */
    fun updateCaretGeometry() {
        val snapshot = layout.viewportSnapshot ?: return
        layout.caretRect = caretRectFor(snapshot)
        layout.composingUnderlines = composingUnderlinesFor(snapshot)
        onCaretGeometryChanged(snapshot)
    }

    /**
     * Applies a new view size: row count and, on a width change, the layout cache.
     *
     * A layout depends on the width (the x window it was measured against), not on the
     * height; only a width change invalidates every entry. The IME opening or closing
     * (adjustResize) changes the height alone, so the cache survives it and only the row
     * count / capacity is recomputed. The gutter and the viewport follow in
     * [EditorScrollController.onViewSizeChanged].
     */
    fun applyViewSize(
        rows: Int,
        widthChanged: Boolean,
    ) {
        layout.visibleRows = rows
        if (widthChanged) {
            layout.layoutCache = EditorLineLayoutCache(layout.layoutBuilder, EditorLineLayoutCache.capacityFor(rows))
            layout.layoutWindowPx = 0f
            layout.maxLineWidth = 0f
        } else {
            ensureCacheCapacity(rows)
        }
    }

    fun visibleRowsFor(height: Int): Int =
        ((height - host.paddingTopPx - host.paddingBottomPx).toFloat() / paint.lineHeight).toInt().coerceAtLeast(1)

    fun ensureCacheCapacity(rows: Int) {
        layout.layoutCache.ensureCapacity(EditorLineLayoutCache.capacityFor(rows))
    }

    /** Number of rows the document occupies: visual rows with wrap on, else lines. */
    fun rowCount(): Int = if (layout.softWrapEnabled) layout.visualRowCount else layout.lineCount

    /** Top edge of [row] in content coordinates (before the scroll translation). */
    fun rowTop(row: Int): Float = host.paddingTopPx + row * paint.lineHeight

    /** Row drawn at the top of the viewport. */
    fun firstVisibleRow(): Int = EditorScrollGeometry.firstLineFor(layout.scrollY, paint.lineHeight, rowCount())

    /** Loaded row at [row], or `null` outside the prefetch window. */
    fun rowAt(row: Int): SegmentRow? = layout.laidOutRows.getOrNull(row - layout.layoutFirstRow)

    /** Loaded row of the first segment of [lineIndex], if any. */
    fun rowForLine(lineIndex: Int): SegmentRow? = layout.laidOutRows.firstOrNull { it.lineIndex == lineIndex && it.segment == 0 }

    /** Layout of one segment measured for the current text area width (not cached). */
    fun segmentLayout(
        line: EditorLineSlice,
        segment: VisualSegment,
    ): LaidOutLine {
        val localTrailing =
            WhitespaceRendering.trailingWhitespaceLocalStart(
                lineLengthUtf16 = line.text.length,
                trailingStartUtf16 = WhitespaceRendering.trailingWhitespaceStart(line.text),
                segmentStartUtf16 = segment.startUtf16,
                segmentEndUtf16 = segment.endUtf16,
            )
        return layout.layoutBuilder.layout(
            segmentSlice(line, segment),
            textAreaWidthPx().toFloat().coerceAtLeast(1f),
            layout.tabWidth,
            localTrailing,
        )
    }

    /**
     * Layout of the row that starts [lineIndex].
     *
     * With soft wrap off this is the whole (possibly truncated) line, exactly as before;
     * with it on it is segment 0, which is what a line-level query wants.
     */
    fun layoutAt(lineIndex: Int): LaidOutLine? = rowForLine(lineIndex)?.layout

    /** Line drawn at the top of the viewport; `0` after a document is opened (V9). */
    val firstLine: Int
        get() =
            if (layout.softWrapEnabled) {
                val row = firstVisibleRow()
                layout.laidOutRows.firstOrNull { it.row >= row }?.lineIndex ?: (layout.laidOutSlices.firstOrNull()?.index ?: 0)
            } else {
                EditorScrollGeometry.firstLineFor(layout.scrollY, paint.lineHeight, layout.lineCount)
            }

    /** Slice of [lineIndex] from the loaded window, or a one-line FFI read on a miss. */
    fun sliceForLine(lineIndex: Int): EditorLineSlice? {
        // `laidOutSlices` is indexed by line, while `layoutFirstRow` is a *visual row*
        // once soft wrap is on; the snapshot's first line is the right base in both
        // modes.
        val firstLine =
            layout.viewportSnapshot?.firstLine
                ?: return host.session
                    .viewport(lineIndex, 1)
                    .lines
                    .firstOrNull()
        layout.laidOutSlices.getOrNull(lineIndex - firstLine)?.let { return it }
        return host.session
            .viewport(lineIndex, 1)
            .lines
            .firstOrNull()
    }
}
