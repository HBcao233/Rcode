package com.hbcao.rcode.editor

import android.view.MotionEvent
import kotlin.math.roundToInt

/**
 * Pixel scroll offsets, inertial scrolling, scrollbars and the viewport refresh of one
 * editor view (T-0079, `backlog.md` §4.8).
 *
 * This is the single exit of the three scroll inputs: a finger drag and its fling
 * (`GestureDetector` plus `computeScroll`), the wheel (`onGenericMotionEvent`) and the
 * draggable scrollbars all end in [scrollContentTo], which clamps the offsets, re-lays
 * the window it just crossed and repaints. [refreshViewport] reloads the loaded rows and
 * (optionally) scrolls the caret into view after edits, size changes and tab switches.
 *
 * **Units**
 * - [EditorLayoutState.scrollX] / [EditorLayoutState.scrollY] are *content* pixel
 *   offsets: `scrollY = 0` puts the first row against `paddingTopPx`, `scrollX = 0` puts
 *   column 0 at `geometry.textOriginX()`. They are never screen coordinates.
 * - `dx` / `dy` increments and [EditorScrollBar.Thumb] positions are content pixels too.
 * - [beginScrollBarDrag] and [handleScrollBarTouch] take **screen** coordinates: `x` /
 *   `y` are raw device pixels with neither the scroll offsets nor the padding
 *   subtracted.
 * - Rows are visual rows (one logical line per row with soft wrap off, several with it
 *   on); byte offsets never appear here.
 *
 * **Threading**
 * Main thread only, like every collaborator of [EditorViewHost]. The FFI happens only
 * through [EditorLayoutController] ([EditorLayoutController.loadViewport] and, with
 * soft wrap on, `lineAtVisualRow`), always synchronously on the main thread. A scroll
 * frame that stays inside the loaded window performs zero FFI calls:
 * `relayoutIfWindowChanged` only re-measures cached slices and `refreshLineLabels` only
 * reads the cache.
 *
 * **State ownership**
 * [EditorPaintState], [EditorLayoutState] and [EditorPointerState] are created by the
 * view and injected here; the controller never creates or replaces a holder and never
 * caches [EditorViewHost.session]. It writes three pointer fields — `scroller`,
 * `scrollBarDragAxis` and `scrollBarGrabOffset` — and no other pointer state (the rest
 * belongs to T-0082). [EditorLayoutState.scrollX] / [EditorLayoutState.scrollY] are the
 * offsets this controller owns; the layout is only asked to follow them.
 *
 * **Boundaries**
 * This file must not import `android.view.View` and must not refer to the view class.
 * [MotionEvent] appears only in the [handleScrollBarTouch] signature (Q-T79-2), where
 * only `actionMasked`, `x` and `y` are read. [hideSelectionMenuForScroll] and
 * [showPendingSelectionMenu] are the view's menu side effects; they become real methods
 * of `EditorClipboardController` in T-0081.
 */
internal class EditorScrollController(
    private val host: EditorViewHost,
    private val paint: EditorPaintState,
    private val layout: EditorLayoutState,
    private val pointer: EditorPointerState,
    private val geometry: EditorLayoutController,
    private val hideSelectionMenuForScroll: () -> Unit,
    private val showPendingSelectionMenu: () -> Unit,
) {
    /** Moves the viewport by [dx] / [dy] px, clamped to the scrollable range. */
    internal fun scrollContentBy(
        dx: Float,
        dy: Float,
    ) {
        scrollContentTo(layout.scrollX + dx, layout.scrollY + dy)
    }

    private fun scrollContentTo(
        x: Float,
        y: Float,
    ) {
        if (host.widthPx <= 0 || host.heightPx <= 0) return
        val clampedX = x.coerceIn(0f, maxScrollX())
        val clampedY = y.coerceIn(0f, maxScrollY())
        if (clampedX == layout.scrollX && clampedY == layout.scrollY) return
        layout.scrollX = clampedX
        layout.scrollY = clampedY
        geometry.relayoutIfWindowChanged()
        geometry.ensureVisibleLinesLaidOut()
        // The drawn row range moved, so the line numbers must follow (U8).
        geometry.refreshLineLabels()
        host.invalidate()
    }

    /** Largest horizontal offset; always `0` while lines are wrapped (Q-T34-4). */
    internal fun maxScrollX(): Float =
        if (layout.softWrapEnabled) {
            // Q-T34-4: wrapped lines never scroll horizontally.
            0f
        } else {
            EditorScrollGeometry.maxScrollX(
                maxLineWidth = layout.maxLineWidth,
                caretWidth = paint.caretWidth,
                contentWidth = geometry.textAreaWidthPx(),
            )
        }

    /** Largest vertical offset; the last row may still be pulled up half a view. */
    internal fun maxScrollY(): Float =
        EditorScrollGeometry.maxScrollY(
            lineCount = geometry.rowCount(),
            lineHeight = paint.lineHeight,
            paddingTop = host.paddingTopPx,
            paddingBottom = host.paddingBottomPx,
            viewHeight = host.heightPx,
            // Issue 2: after the last line, allow pulling the content up half a view.
            overscrollPx = host.heightPx / 2f,
        )

    /** Height of the visible content area (view height minus vertical padding), in px. */
    private fun contentHeight(): Float = (host.heightPx - host.paddingTopPx - host.paddingBottomPx).toFloat()

    /** Clamps both offsets after the document, the view size or the font changed. */
    internal fun clampScrollOffsets() {
        // Q-T34-4: no horizontal scrolling while lines are wrapped.
        if (layout.softWrapEnabled) layout.scrollX = 0f
        layout.scrollX = layout.scrollX.coerceIn(0f, maxScrollX())
        layout.scrollY = layout.scrollY.coerceIn(0f, maxScrollY())
        // Always re-check the window: revealing the caret can jump `scrollX` across a
        // layout-window bucket without changing the clamped value, and the stale
        // (truncated) layouts would leave the right part of the line unpainted.
        geometry.relayoutIfWindowChanged()
    }

    /**
     * Scrolls [row]'s caret into view after an edit, a caret move or a size change
     * (T-0085).
     *
     * One call for the four steps the selection controller used to repeat inline — the
     * same sequence [refreshViewport] runs when it follows the caret: reveal the row
     * vertically (reading [contentHeight]), clamp, reveal horizontally, clamp again. The
     * second clamp is deliberate: the vertical reveal can jump the window and the
     * horizontal one can then cross a layout-window bucket.
     */
    internal fun revealCaret(row: Int) {
        layout.scrollY =
            EditorScrollGeometry.scrollYToRevealRow(
                row = row,
                lineHeight = paint.lineHeight,
                scrollY = layout.scrollY,
                contentHeight = contentHeight(),
            )
        clampScrollOffsets()
        revealCaretHorizontally()
        clampScrollOffsets()
    }

    /**
     * Scrolls horizontally just enough to show the caret.
     *
     * The vertical part is handled by [EditorScrollGeometry.scrollYToRevealRow]. With
     * soft wrap on every line fits the text area, so there is nothing to reveal
     * horizontally (Q-T34-4).
     */
    private fun revealCaretHorizontally() {
        if (layout.softWrapEnabled) return
        val caret = layout.caretRect ?: return
        val caretX = caret.left + paint.caretInset
        val leftLimit = geometry.textOriginX()
        val rightLimit = host.widthPx - host.paddingRightPx - paint.caretWidth
        val screenX = caretX - layout.scrollX
        when {
            screenX < leftLimit -> layout.scrollX = caretX - leftLimit
            screenX > rightLimit -> layout.scrollX = caretX - rightLimit
        }
    }

    /** Position and length of the vertical thumb, or `null` while nothing overflows. */
    internal fun verticalThumb(): EditorScrollBar.Thumb? =
        EditorScrollBar.thumb(
            viewLength = contentHeight(),
            maxScroll = maxScrollY(),
            scroll = layout.scrollY,
            minThumbPx = paint.scrollBarMinLength,
        )

    /** Position and length of the horizontal thumb, or `null` while nothing overflows. */
    internal fun horizontalThumb(): EditorScrollBar.Thumb? =
        EditorScrollBar.thumb(
            viewLength = geometry.textAreaWidthPx().toFloat(),
            maxScroll = maxScrollX(),
            scroll = layout.scrollX,
            minThumbPx = paint.scrollBarMinLength,
        )

    /**
     * Starts a scrollbar drag when [x] / [y] lands on a bar; returns whether it did.
     *
     * The visible bar is [scrollBarThickness] wide, but the touch target next to the edge
     * is [scrollBarTouchWidth] so it can actually be grabbed with a finger. Touching the
     * track away from the thumb centers the thumb there before dragging.
     */
    internal fun beginScrollBarDrag(
        x: Float,
        y: Float,
    ): Boolean {
        if (host.widthPx <= 0 || host.heightPx <= 0) return false
        val vertical = verticalThumb()
        if (vertical != null) {
            val touchLeft = host.widthPx - host.paddingRightPx - paint.scrollBarTouchWidth
            if (x >= touchLeft && y >= host.paddingTopPx && y <= host.heightPx - host.paddingBottomPx) {
                pointer.scroller.forceFinished(true)
                pointer.scrollBarDragAxis = SCROLLBAR_VERTICAL
                val thumbTop = host.paddingTopPx + vertical.start
                pointer.scrollBarGrabOffset =
                    if (y >= thumbTop && y <= thumbTop + vertical.length) {
                        y - thumbTop
                    } else {
                        vertical.length / 2f
                    }
                dragScrollBarTo(y)
                return true
            }
        }
        val horizontal = horizontalThumb()
        if (horizontal != null) {
            val touchTop = host.heightPx - host.paddingBottomPx - paint.scrollBarTouchWidth
            if (y >= touchTop && x >= geometry.textOriginX() && x <= host.widthPx - host.paddingRightPx) {
                pointer.scroller.forceFinished(true)
                pointer.scrollBarDragAxis = SCROLLBAR_HORIZONTAL
                val thumbLeft = geometry.textOriginX() + horizontal.start
                pointer.scrollBarGrabOffset =
                    if (x >= thumbLeft && x <= thumbLeft + horizontal.length) {
                        x - thumbLeft
                    } else {
                        horizontal.length / 2f
                    }
                dragScrollBarTo(x)
                return true
            }
        }
        return false
    }

    /** Moves the viewport so the dragged thumb follows [position] (px on its axis). */
    private fun dragScrollBarTo(position: Float) {
        when (pointer.scrollBarDragAxis) {
            SCROLLBAR_VERTICAL -> {
                val thumbStart = position - host.paddingTopPx - pointer.scrollBarGrabOffset
                val scroll =
                    EditorScrollBar.scrollForThumbStart(
                        thumbStart = thumbStart,
                        viewLength = contentHeight(),
                        maxScroll = maxScrollY(),
                        minThumbPx = paint.scrollBarMinLength,
                    )
                scrollContentTo(layout.scrollX, scroll)
            }

            SCROLLBAR_HORIZONTAL -> {
                val thumbStart = position - geometry.textOriginX() - pointer.scrollBarGrabOffset
                val scroll =
                    EditorScrollBar.scrollForThumbStart(
                        thumbStart = thumbStart,
                        viewLength = geometry.textAreaWidthPx().toFloat(),
                        maxScroll = maxScrollX(),
                        minThumbPx = paint.scrollBarMinLength,
                    )
                scrollContentTo(scroll, layout.scrollY)
            }
        }
    }

    /**
     * Applies one scrollbar [event]: a MOVE follows the finger, UP/CANCEL ends the drag.
     *
     * Only `actionMasked`, `x` and `y` are read, so the pointer controller can pass the
     * same event it owns (Q-T79-2).
     */
    internal fun handleScrollBarTouch(event: MotionEvent) {
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                hideSelectionMenuForScroll()
                dragScrollBarTo(if (pointer.scrollBarDragAxis == SCROLLBAR_VERTICAL) event.y else event.x)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                pointer.scrollBarDragAxis = SCROLLBAR_NONE
                showPendingSelectionMenu()
            }
            else -> Unit
        }
    }

    /**
     * Starts the inertial scroll for a fling that began in `GestureDetector.onFling`
     * (T-0082 Q-T82-6).
     *
     * The content follows the finger, so the platform velocities are negated. The
     * start comes from the clamped offsets and the end from [maxScrollX] / [maxScrollY],
     * so a fling can never scroll past the content.
     */
    internal fun fling(
        velocityX: Float,
        velocityY: Float,
    ) {
        pointer.scroller.fling(
            layout.scrollX.roundToInt(),
            layout.scrollY.roundToInt(),
            -velocityX.roundToInt(),
            -velocityY.roundToInt(),
            0,
            maxScrollX().roundToInt(),
            0,
            maxScrollY().roundToInt(),
        )
        host.postInvalidateOnAnimation()
    }

    /**
     * Advances the fling by one frame; `false` when the scroller has nothing left.
     *
     * A frame that does not move the clamped offsets performs no relayout and no
     * repaint ([scrollContentTo] returns early), and [flingFinished] tells the caller
     * when to reopen the selection menu instead of scheduling another frame (Q-T79-1).
     */
    internal fun advanceFling(): Boolean {
        if (!pointer.scroller.computeScrollOffset()) return false
        scrollContentTo(pointer.scroller.currX.toFloat(), pointer.scroller.currY.toFloat())
        return true
    }

    /** `true` once the fling started in `GestureDetector.onFling` has reached its end. */
    internal val flingFinished: Boolean
        get() = pointer.scroller.isFinished

    /**
     * Applies a new view height: row count, layout cache, gutter and viewport (Q-T79-3).
     *
     * [heightPx] is the height `onSizeChanged` received, not `host.heightPx`: it is the
     * authoritative new value at that point in the layout pass.
     */
    internal fun onViewSizeChanged(
        heightPx: Int,
        widthChanged: Boolean,
    ) {
        val rows = geometry.visibleRowsFor(heightPx)
        geometry.applyViewSize(rows, widthChanged)
        // A height change (IME opening) does not touch the cache, but the gutter and
        // the layout window still follow the view width and padding (T-0021).
        geometry.updateGutterWidth()
        refreshViewport()
    }

    /** Reloads the loaded rows and reveals the caret (the default refresh). */
    internal fun refreshViewport() {
        refreshViewport(followCaret = true)
    }

    internal fun refreshViewport(followCaret: Boolean) {
        if (host.widthPx <= 0 || host.heightPx <= 0) return
        if (contentHeight() <= 0f) return
        val rows = geometry.updateVisibleRows()

        // Anchor the fetch on the rows the user is looking at, not on the caret: after
        // scrolling away from the caret a tap only *reveals* the caret, so a window
        // loaded around the old caret would leave the visible rows without layouts and
        // part of the text would not be painted. The reveal below moves the viewport at
        // most one screen, and [ensureVisibleLinesLaidOut] covers the rest.
        geometry.loadViewport(rows, geometry.firstVisibleRow())

        if (followCaret) {
            // S4 / V7: after an edit, a caret move or a size change the caret row is
            // scrolled into view with the smallest possible movement.
            layout.scrollY =
                EditorScrollGeometry.scrollYToRevealRow(
                    row = geometry.caretRow() ?: geometry.firstVisibleRow(),
                    lineHeight = paint.lineHeight,
                    scrollY = layout.scrollY,
                    contentHeight = contentHeight(),
                )
            clampScrollOffsets()
            revealCaretHorizontally()
            clampScrollOffsets()
        }
        // Load whatever the (possibly clamped, possibly revealed) viewport needs. This
        // covers the caret jump case, a clamp after the document or the view height
        // changed, and the `followCaret = false` refresh at the start of a touch.
        geometry.ensureVisibleLinesLaidOut()
        host.invalidate()
    }

    /** Current pixel scroll offsets, `x to y`. */
    internal fun scrollOffsets(): Pair<Float, Float> = layout.scrollX to layout.scrollY

    /**
     * Applies ([x], [y]) to the current document, clamped to its content (step 4).
     *
     * Soft wrap keeps [EditorLayoutState.scrollX] at zero, like every other scroll path
     * (Q-T34-4). No fling or scroller is started, and the caret is not revealed, so a
     * restored viewport is exactly what the user last saw.
     *
     * @param x saved horizontal offset in content pixels.
     * @param y saved vertical offset in content pixels.
     */
    internal fun restoreScroll(
        x: Float,
        y: Float,
    ) {
        if (host.widthPx <= 0 || host.heightPx <= 0) {
            layout.scrollX = if (layout.softWrapEnabled) 0f else x.coerceAtLeast(0f)
            layout.scrollY = y.coerceAtLeast(0f)
            return
        }
        layout.scrollX = if (layout.softWrapEnabled) 0f else x.coerceAtLeast(0f)
        layout.scrollY = y.coerceAtLeast(0f)
        geometry.loadViewport(geometry.updateVisibleRows(), geometry.firstVisibleRow())
        clampScrollOffsets()
        geometry.ensureVisibleLinesLaidOut()
        geometry.refreshLineLabels()
        host.invalidate()
    }
}
