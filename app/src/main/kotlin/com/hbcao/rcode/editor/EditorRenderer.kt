package com.hbcao.rcode.editor

import android.graphics.Canvas
import android.graphics.Paint

/**
 * Draws one frame of the editor (T-0077, `backlog.md` §4.8).
 *
 * This is the whole paint path: the background, the selection highlight, the text runs,
 * the IME composing underline, the caret, the line-number gutter, the selection handles
 * and the scrollbars. The view calls [draw] from `onDraw` after `super.onDraw` and keeps
 * a one-line public delegation to [applyHighlightedVersion]; no other drawing code stays
 * in the view.
 *
 * **Units**
 * - The selection rows, the text, the composing underlines and the caret are in
 *   *content* coordinates: [draw] applies the `-scrollX` / `-scrollY` translation once
 *   and restores it before painting the overlays.
 * - The line-number gutter, the selection handles and the scrollbars are in *screen*
 *   coordinates. They are painted after `canvas.restore()`, so their x does not follow
 *   `scrollX`; only y follows `scrollY` (T-0035, Q-T35-1, Q-T35-2).
 * - All pixels are raw device pixels; nothing here converts dp or sp.
 *
 * **Threading**
 * Main thread only, like every collaborator of [EditorViewHost]. A [Canvas] is only
 * valid for the duration of one [draw] call and must never be cached. The session is
 * read in exactly one place — the single `viewport` call in [applyHighlightedVersion] —
 * so [draw] performs zero FFI calls.
 *
 * **State ownership**
 * [EditorPaintState], [EditorLayoutState] and [EditorSelectionInteractionState] are
 * created by the view and injected here; the renderer reads them and writes only what
 * painting owns: the per-frame counter ([EditorLayoutState.drawnRunCount]) and, in
 * [applyHighlightedVersion], the run arrays plus the applied snapshot
 * ([EditorLayoutState.viewportSnapshot], [EditorLayoutState.laidOutSlices],
 * [EditorLayoutState.appliedHighlightVersion]).
 * It never creates or replaces a holder. [geometry] is read through its side-effect-free
 * queries ([EditorLayoutController.firstVisibleRow], [EditorLayoutController.rowTop],
 * [EditorLayoutController.textOriginX]); the row transitions stay with the controller.
 * The two thumb lambdas read the scroll geometry that still lives in the view (T-0079).
 *
 * **Boundaries**
 * This file must not import `android.view.View` and must not refer to the view class.
 * [draw] allocates nothing on the layout/text path; the only per-frame allocation is the
 * [EditorScrollBar.Thumb] that [EditorScrollBar.thumb] returns for each visible
 * scrollbar, which predates T-0077 and is moved, not added.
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
        // T-0035: the content is clipped at the text origin, so a line scrolled to the
        // left can never paint over the line-number gutter. The clip is in content
        // coordinates and only tightens the left edge; the view bounds already limited
        // the other three, so a hidden gutter (left edge = the view padding) is the
        // pre-T-0035 behaviour.
        canvas.save()
        canvas.clipRect(
            layout.scrollX + textOrigin,
            layout.scrollY,
            layout.scrollX + host.widthPx.toFloat(),
            layout.scrollY + host.heightPx.toFloat(),
        )
        // Selection highlight first, so the text and composing underline stay readable
        // (T-0031). Rows were computed off the draw path; canvas clipping trims the
        // prefetch rows for free.
        for (row in selection.selectionRows) {
            paint.selectionRowRect.set(row.left, row.top, row.right, row.bottom)
            canvas.drawRect(paint.selectionRowRect, paint.selectionPaint)
        }
        // Only fully visible rows are drawn; prefetch rows are laid out, not painted.
        layout.drawnRunCount = 0
        for (entry in layout.laidOutRows) {
            if (entry.row < topRow || entry.row >= bottomRowExclusive) continue
            if (entry.layout.displayText.isEmpty()) continue
            val y = geometry.rowTop(entry.row) + baselineOffset
            val runs = entry.runs
            if (runs.isEmpty()) {
                // No highlight (yet): one draw with the default text paint.
                canvas.drawText(entry.layout.displayText, textOrigin, y, paint.textPaint)
                layout.drawnRunCount += 1
                continue
            }
            for (run in runs) {
                // `Canvas.drawText(text, start, end, x, y, paint)` takes x as the origin
                // of the **substring**, not of the whole line. Each run therefore needs
                // the measured advance of everything before it, otherwise every run is
                // painted at the line start and they overlap (T-0020 drawing fix).
                val runX =
                    textOrigin +
                        entry.layout.xOffsets[run.startDisplay.coerceIn(0, entry.layout.xOffsets.lastIndex)]
                canvas.drawText(
                    entry.layout.displayText,
                    run.startDisplay,
                    run.endDisplay,
                    runX,
                    y,
                    syntaxPaintFor(run.kind),
                )
            }
            layout.drawnRunCount += runs.size
        }
        for (underline in layout.composingUnderlines) {
            canvas.drawLine(underline.startX, underline.y, underline.endX, underline.y, paint.composingPaint)
        }
        layout.caretRect?.let { canvas.drawRect(it, paint.caretPaint) }
        canvas.restore()
        canvas.restore()
        // T-0035: the gutter and the handles are painted after the content translation,
        // in screen coordinates. Line numbers therefore keep their x while the content
        // scrolls horizontally and are never covered by it (Q-T35-1); the teardrops are
        // not clipped and may still reach towards the gutter (Q-T35-2).
        if (paint.lineNumbersVisible) drawLineNumbers(canvas, topRow, bottomRowExclusive, baselineOffset)
        drawHandles(canvas)
        drawScrollBars(canvas)
    }

    /**
     * Paints the cached line numbers for the drawn rows (Q-T21-2/Q-T21-3).
     *
     * Called in screen coordinates, after the content translation is restored, so the
     * numbers keep a fixed x while the content scrolls horizontally (T-0035, Q-T35-1);
     * only y follows `layout.scrollY`. Right aligned at the end of the gutter, on the
     * same baseline as the text. Only segment 0 of a logical line gets a number;
     * continuation rows stay blank (Q-T34-5). The strings were generated by
     * `refreshLineLabels` outside the draw path, so this loop allocates nothing and
     * calls no FFI (U10).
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
     * the caret (Q-T31-1/Q-T31-2). Paths are pre-built and only translated, so a frame
     * allocates nothing. Screen coordinates: the callers draw after the content
     * translation, and the same x clamp (with the gutter as the left limit) is used by
     * hit testing (T-0035, Q-T35-2).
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
     * Colour paint of a run; `null` is the default text colour (T-0020).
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
     * Applies a completed highlight pass to the already loaded rows (T-0020).
     *
     * Called from `AndroidView.update` when the view model publishes a new
     * `highlightVersion`; the version is the only trigger, so the view never polls.
     * Text, layout and scroll position are unchanged, so only the run arrays are
     * rebuilt and the view is invalidated; no `onDraw`-time FFI or allocation is
     * added. The single `viewport` call fetches the spans of the same window the
     * rows were laid out from (a ≤4 ms call by the T-0020 budget).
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
