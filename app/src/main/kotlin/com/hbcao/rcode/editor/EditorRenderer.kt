package com.hbcao.rcode.editor

import android.graphics.Canvas
import android.graphics.Paint

/**
 * Draws one frame of the editor.
 *
 * This is the whole paint path: the background, the selection highlight, the text runs,
 * the IME composing underline, the caret, the line-number gutter, the selection handles
 * and the scrollbars. The view calls [draw] from `onDraw` after `super.onDraw` and keeps
 * a one-line public delegation to [applyHighlightedVersion]; no other drawing code stays
 * in the view.
 *
 * # Units
 *
 * - The selection rows, the text, the composing underlines and the caret are in
 *   *content* coordinates: [draw] applies the `-scrollX` / `-scrollY` translation once
 *   and restores it before painting the overlays.
 * - The line-number gutter, the selection handles and the scrollbars are in *screen*
 *   coordinates. They are painted after `canvas.restore()`, so their x does not follow
 *   `scrollX`; only y follows `scrollY`.
 * - All pixels are raw device pixels; nothing here converts dp or sp.
 *
 * # Threading
 *
 * Main thread only, like every collaborator of [EditorViewHost]. A [Canvas] is only
 * valid for the duration of one [draw] call and must never be cached. The session is
 * read in exactly one place — the single `viewport` call in [applyHighlightedVersion] —
 * so [draw] performs zero FFI calls.
 *
 * # Boundaries
 *
 * This file must not import `android.view.View` and must not refer to the view class.
 * [draw] allocates nothing on the layout/text path; the only per-frame allocation is the
 * [EditorScrollBar.Thumb] that [EditorScrollBar.thumb] returns for each visible scrollbar.
 */
internal class EditorRenderer(
    private val host: EditorViewHost,
    private val paint: EditorPaintState,
    private val layout: EditorLayoutState,
    private val selection: EditorSelectionInteractionState,
    private val geometry: EditorLayoutController,
    private val verticalThumb: () -> EditorScrollBar.Thumb?,
    private val horizontalThumb: () -> EditorScrollBar.Thumb?,
) {
    /** Paints one frame into [canvas]; the caller has already drawn the view itself. */
    fun draw(canvas: Canvas) {
        canvas.drawColor(paint.colors.background)
        val baselineOffset = -paint.textPaint.fontMetrics.ascent
        val topRow = geometry.firstVisibleRow()
        val bottomRowExclusive = topRow + layout.visibleRows + 1
        val textOrigin = geometry.textOriginX()
        // Content coordinates are translated once per frame; nothing is allocated.
        canvas.save()
        canvas.translate(-layout.scrollX, -layout.scrollY)
        // the content is clipped at the text origin, so a line scrolled to the
        // left can never paint over the line-number gutter. The clip is in content
        // coordinates and only tightens the left edge; the view bounds already limited
        // the other three.
        canvas.save()
        canvas.clipRect(
            layout.scrollX + textOrigin,
            layout.scrollY,
            layout.scrollX + host.widthPx.toFloat(),
            layout.scrollY + host.heightPx.toFloat(),
        )
        // Layer 1: trailing-whitespace backgrounds. Selection is painted on top of them
        // below so the selection tint stays visible, and all rows share the text clip.
        if (layout.showWhitespace) {
            for (entry in layout.laidOutRows) {
                if (entry.row < topRow || entry.row >= bottomRowExclusive) continue
                val marks = entry.layout.whitespace
                if (marks.trailingStart < 0 || marks.trailingEnd <= marks.trailingStart) continue
                val offsets = entry.layout.xOffsets
                val left = textOrigin + offsets[marks.trailingStart.coerceIn(0, offsets.lastIndex)]
                val right = textOrigin + offsets[marks.trailingEnd.coerceIn(0, offsets.lastIndex)]
                val top = geometry.rowTop(entry.row)
                paint.trailingSpaceRect.set(left, top, right, top + paint.lineHeight)
                canvas.drawRect(paint.trailingSpaceRect, paint.trailingSpacePaint)
            }
        }
        // Selection highlight next, so the text and composing underline stay readable.
        // Rows were computed off the draw path; canvas clipping trims the
        // prefetch rows for free.
        for (row in selection.selectionRows) {
            paint.selectionRowRect.set(row.left, row.top, row.right, row.bottom)
            canvas.drawRect(paint.selectionRowRect, paint.selectionPaint)
        }
        // Only fully visible rows are drawn; prefetch rows are laid out, not painted.
        layout.drawnRunCount = 0
        for (entry in layout.laidOutRows) {
            if (entry.row < topRow || entry.row >= bottomRowExclusive) continue
            val y = geometry.rowTop(entry.row) + baselineOffset
            val displayText = entry.layout.displayText
            val offsets = entry.layout.xOffsets
            val marks = entry.layout.whitespace
            if (displayText.isNotEmpty()) {
                val runs = entry.runs
                if (runs.isEmpty()) {
                    // No highlight (yet): one draw with the default text paint.
                    drawTextWithoutSpecials(
                        canvas,
                        displayText,
                        offsets,
                        marks.specials,
                        0,
                        displayText.length,
                        textOrigin,
                        y,
                        paint.textPaint,
                    )
                    layout.drawnRunCount += 1
                } else {
                    for (run in runs) {
                        // `Canvas.drawText(text, start, end, x, y, paint)` takes x as the
                        // origin of the **substring**, not of the whole line. Each run
                        // therefore needs the measured advance of everything before it,
                        // otherwise every run is painted at the line start and overlaps.
                        drawTextWithoutSpecials(
                            canvas,
                            displayText,
                            offsets,
                            marks.specials,
                            run.startDisplay,
                            run.endDisplay,
                            textOrigin,
                            y,
                            syntaxPaintFor(run.kind),
                        )
                    }
                    layout.drawnRunCount += runs.size
                }
            }
            if (layout.showWhitespace) {
                val spaces = marks.spaces
                for (index in spaces.indices) {
                    val x = textOrigin + offsets[spaces[index].coerceIn(0, offsets.lastIndex)]
                    canvas.drawText(WhitespaceRendering.SPACE_MARKER, x, y, paint.whitespacePaint)
                }
                val tabs = marks.tabs
                for (index in tabs.indices) {
                    val x = textOrigin + offsets[tabs[index].coerceIn(0, offsets.lastIndex)]
                    canvas.drawText(WhitespaceRendering.TAB_MARKER, x, y, paint.whitespacePaint)
                }
            }
            val specials = marks.specials
            for (index in specials.indices) {
                val x = textOrigin + offsets[specials[index].coerceIn(0, offsets.lastIndex)]
                canvas.drawText(WhitespaceRendering.SPECIAL_MARKER, x, y, paint.specialCharPaint)
            }
            if (layout.showWhitespace && entry.drawsLineBreak && !entry.layout.truncated) {
                canvas.drawText(
                    WhitespaceRendering.LINE_BREAK_MARKER,
                    textOrigin + entry.layout.width,
                    y,
                    paint.whitespacePaint,
                )
            }
        }
        for (underline in layout.composingUnderlines) {
            canvas.drawLine(underline.startX, underline.y, underline.endX, underline.y, paint.composingPaint)
        }
        layout.caretRect?.let { canvas.drawRect(it, paint.caretPaint) }
        canvas.restore()
        canvas.restore()
        // the gutter and the handles are painted after the content translation,
        // in screen coordinates. Line numbers therefore keep their x while the content
        // scrolls horizontally and are never covered by it; the teardrops are
        // not clipped and may still reach towards the gutter.
        if (paint.lineNumbersVisible) drawLineNumbers(canvas, topRow, bottomRowExclusive, baselineOffset)
        drawHandles(canvas)
        drawScrollBars(canvas)
    }

    /**
     * Paints one text range except the red-bullet placeholders, which layer 4 draws.
     *
     * Splitting by [specials] keeps the normal text layer from painting a syntax-coloured
     * bullet under the red one (anti-aliased edges would otherwise blend both colours).
     * Called from `onDraw`, so it only indexes precomputed arrays.
     */
    private fun drawTextWithoutSpecials(
        canvas: Canvas,
        text: String,
        offsets: FloatArray,
        specials: IntArray,
        start: Int,
        end: Int,
        textOrigin: Float,
        y: Float,
        runPaint: Paint,
    ) {
        var cursor = start
        for (index in specials.indices) {
            val special = specials[index]
            if (special < cursor) continue
            if (special >= end) break
            if (special > cursor) {
                canvas.drawText(
                    text,
                    cursor,
                    special,
                    textOrigin + offsets[cursor.coerceIn(0, offsets.lastIndex)],
                    y,
                    runPaint,
                )
            }
            cursor = special + 1
        }
        if (cursor < end) {
            canvas.drawText(
                text,
                cursor,
                end,
                textOrigin + offsets[cursor.coerceIn(0, offsets.lastIndex)],
                y,
                runPaint,
            )
        }
    }

    /**
     * Paints the cached line numbers for the drawn rows.
     *
     * Called in screen coordinates, after the content translation is restored, so the
     * numbers keep a fixed x while the content scrolls horizontally;
     * only y follows `layout.scrollY`. Right aligned at the end of the gutter, on the
     * same baseline as the text. Only segment 0 of a logical line gets a number;
     * continuation rows stay blank. The strings were generated by
     * `refreshLineLabels` outside the draw path, so this loop allocates nothing and
     * calls no FFI.
     */
    private fun drawLineNumbers(
        canvas: Canvas,
        topRow: Int,
        bottomRowExclusive: Int,
        baselineOffset: Float,
    ) {
        val x = host.paddingLeftPx + paint.gutterWidth - paint.gutterPaddingEnd
        for (entry in layout.laidOutRows) {
            if (entry.row < topRow || entry.row >= bottomRowExclusive) continue
            if (entry.segment != 0) continue
            val label = paint.lineNumberLabels.labelAt(entry.lineIndex) ?: continue
            canvas.drawText(label, x, geometry.rowTop(entry.row) + baselineOffset - layout.scrollY, paint.gutterPaint)
        }
    }

    /**
     * Draws the teardrops: two mirrored handles for a selection, otherwise one under
     * the caret. Paths are pre-built and only translated, so a frame
     * allocates nothing. Screen coordinates: the callers draw after the content
     * translation, and the same x clamp (with the gutter as the left limit) is used by
     * hit testing.
     */
    private fun drawHandles(canvas: Canvas) {
        if (!host.focused) return
        for (center in selection.handleCenters) {
            val path =
                when (center.kind) {
                    SelectionHandleKind.END -> paint.handlePathRight
                    SelectionHandleKind.START -> paint.handlePathLeft
                    SelectionHandleKind.CARET -> paint.handlePathCenter
                }
            val x =
                SelectionHandleGeometry.drawnCenterX(
                    center.x,
                    center.kind,
                    layout.scrollX,
                    host.widthPx,
                    paint.handleHalfSize,
                ) - layout.scrollX
            canvas.save()
            canvas.translate(x, center.y - layout.scrollY)
            canvas.drawPath(path, paint.handlePaint)
            canvas.restore()
        }
    }

    /**
     * Colour paint of a run; `null` is the default text colour.
     *
     * Called from `onDraw`, so it only indexes a pre-built array: no allocation and
     * no font metrics work happens here.
     */
    private fun syntaxPaintFor(kind: HighlightKind?): Paint = if (kind == null) paint.textPaint else paint.syntaxPaints[kind.ordinal]

    /** Draws the thumbs on top of the text, outside the scrolled content translation. */
    private fun drawScrollBars(canvas: Canvas) {
        verticalThumb()?.let { thumb ->
            val left = host.widthPx - host.paddingRightPx - paint.scrollBarInset - paint.scrollBarThickness
            val top = host.paddingTopPx + thumb.start
            canvas.drawRoundRect(
                left,
                top,
                left + paint.scrollBarThickness,
                top + thumb.length,
                paint.scrollBarRadius,
                paint.scrollBarRadius,
                paint.scrollBarPaint,
            )
        }
        horizontalThumb()?.let { thumb ->
            val top = host.heightPx - host.paddingBottomPx - paint.scrollBarInset - paint.scrollBarThickness
            val left = geometry.textOriginX() + thumb.start
            canvas.drawRoundRect(
                left,
                top,
                left + thumb.length,
                top + paint.scrollBarThickness,
                paint.scrollBarRadius,
                paint.scrollBarRadius,
                paint.scrollBarPaint,
            )
        }
    }

    /**
     * Applies a completed highlight pass to the already loaded rows.
     *
     * Called from `AndroidView.update` when the view model publishes a new
     * `highlightVersion`; the version is the only trigger, so the view never polls.
     * Text, layout and scroll position are unchanged, so only the run arrays are
     * rebuilt and the view is invalidated; no `onDraw`-time FFI or allocation is
     * added. The single `viewport` call fetches the spans of the same window the
     * rows were laid out from.
     */
    fun applyHighlightedVersion(highlightedVersion: Long) {
        if (highlightedVersion <= 0) return
        if (highlightedVersion == layout.appliedHighlightVersion) return
        if (highlightedVersion != layout.laidOutVersion) return
        val refreshed = host.session.viewport(layout.loadedFirstLine, layout.loadedLineCount)
        if (refreshed.version != layout.laidOutVersion || refreshed.highlightedVersion != highlightedVersion) return
        layout.viewportSnapshot = refreshed
        layout.laidOutSlices = refreshed.lines
        for (entry in layout.laidOutRows) {
            entry.runs =
                SyntaxHighlightRuns.runsForRow(
                    entry.startByte,
                    entry.layout.text,
                    entry.layout.displayText,
                    refreshed.spans,
                    layout.tabWidth,
                )
        }
        layout.appliedHighlightVersion = refreshed.highlightedVersion
        host.invalidate()
    }
}
