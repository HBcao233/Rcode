package com.hbcao.rcode.editor

import com.hbcao.rcode.state.EditorViewSettings
import com.hbcao.rcode.ui.theme.EditorColors

/**
 * View settings and palette of one editor view: the body font size, the line-number
 * gutter, both Tab policies, soft wrap, the theme switch and the layout reset they all
 * end in.
 *
 * Every entry is idempotent, because `AndroidView.update` calls [applySettings] and
 * [setColors] on every recomposition: a value that did not change does nothing. None of
 * the settings touches the Rust buffer, the document version, the undo stack, `dirty`,
 * the caret or the selection — a font or palette change only re-measures and repaints.
 * [setShiftSelecting] is the one exception in scope: it is the bottom bar's Shift toggle
 * rather than a persisted setting, but it is applied the same way (record the value, no
 * session write) so it lives here instead of in the selection controller.
 *
 * **Units**
 * - [applySettings] takes the session's [EditorViewSettings]: `textSizeSp` is an `Int`
 *   sp value, `wrapColumns` is display columns, `installedTabWidth` / `tabWidth` are tab
 *   column widths (normalized by [EditorViewSettings.normalizeTabWidth]).
 * - [setTextSizeSp] takes an sp value as a `Float` (fractions round through
 *   [EditorViewSettings.normalizeTextSize]) and [setTabWidth] / [setInstalledWrapColumns]
 *   take installed column counts; [setInstalledWrapColumns]' `0` means "unwrapped".
 * - Pixel values are produced here, never taken: [EditorViewHost.spToPx] is the only
 *   font conversion, `lineHeight`, `gutterWidth`, `gutterDigitWidth` and
 *   [EditorLayoutState.scrollX] / [EditorLayoutState.scrollY] stay content pixels, and
 *   [requestWrapColumnsIfNeeded] divides [EditorLayoutController.textAreaWidthPx] by the
 *   advance of one monospace digit.
 * - [setShiftSelecting] carries no unit: the anchor is a UTF-8 byte offset.
 *
 * **Threading**
 * Main thread only, like every collaborator of [EditorViewHost]. The FFI is reached only
 * through [EditorViewHost.session] (one `cursor()` call in [setShiftSelecting], and only
 * when the cached caret is missing) and always synchronously; soft wrap never waits for
 * the background rebuild — it only asks for a new column count through
 * [EditorViewHost.onWrapColumnsRequested] and keeps the installed geometry until
 * [setInstalledWrapColumns] reports back. This class creates no thread.
 *
 * **Boundaries**
 * This file must not import `android.view.View` (or the view class) and must not touch
 * the IME manager: the background colour, the sp conversion, the wrap-column
 * callback, the redraw and the viewport refresh arrive as [EditorViewHost] members or as
 * calls on the injected controllers. It may import [EditorViewSettings] and
 * [EditorColors] because they are the value types of the settings it applies.
 */
internal class EditorAppearance(
    private val host: EditorViewHost,
    private val paint: EditorPaintState,
    private val layout: EditorLayoutState,
    private val selection: EditorSelectionInteractionState,
    private val geometry: EditorLayoutController,
    private val scroll: EditorScrollController,
) {
    /**
     * Applies the bottom bar's Shift toggle.
     *
     * Switching it on records the current caret as the anchor; switching it
     * off stops extending the selection. Repeated calls with the same value do nothing,
     * so the screen can call this from every recomposition.
     */
    fun setShiftSelecting(active: Boolean) {
        if (active == selection.shiftSelecting) return
        selection.shiftSelecting = active
        if (active) {
            // Use the cached caret, so tapping Shift is not an FFI round trip (P).
            selection.shiftAnchorByte =
                layout.viewportSnapshot?.cursor?.byteOffset ?: host.session.cursor().byteOffset
        }
    }

    /**
     * Applies the session view settings: body font size and line numbers.
     *
     * Idempotent, so `AndroidView.update` calls it on every recomposition and nothing
     * happens unless a value really changed. Neither setting touches the Rust buffer,
     * the version, the undo stack or `dirty`.
     */
    fun applySettings(settings: EditorViewSettings) {
        setTextSizeSp(settings.textSizeSp.toFloat())
        setLineNumbersVisible(settings.lineNumbers)
        // Install the tab's index width first: `setSoftWrap` may need to request a
        // width, and it must compare against the new tab's installed value (the
        // previous tab's wrap width may coincidentally look up to date).
        setInstalledWrapColumns(settings.wrapColumns)
        setSoftWrap(settings.softWrap)
        setSoftTabs(settings.softTabs)
        setShowWhitespace(settings.showWhitespace)
        setTabWidth(settings.installedTabWidth)
        layout.requestedTabWidth = EditorViewSettings.normalizeTabWidth(settings.tabWidth)
    }

    /**
     * Shows or hides whitespace marks.
     *
     * Pure painting switch: the layout geometry and cache are untouched and the view
     * only repaints. Control and invisible-character substitutions stay active in both
     * states because they are part of the line layout.
     */
    fun setShowWhitespace(enabled: Boolean) {
        if (enabled == layout.showWhitespace) return
        layout.showWhitespace = enabled
        host.invalidate()
    }

    /**
     * Applies the Tab key policy. It only changes future input; the
     * document bytes, version, caret, selection and undo history stay untouched.
     */
    fun setSoftTabs(enabled: Boolean) {
        layout.softTabs = enabled
    }

    /**
     * Applies the tab width the active Rust index installed.
     *
     * The view only receives installed values, so a background rebuild can never make
     * the drawn geometry disagree with `visualRowOfLine`/`lineAtVisualRow`. Every
     * cache is dropped because tab expansion changes both the text and the x offsets;
     * the text itself is not touched.
     */
    fun setTabWidth(newTabWidth: Int) {
        val installed = EditorViewSettings.normalizeTabWidth(newTabWidth)
        if (installed == layout.tabWidth) return
        layout.tabWidth = installed
        invalidateAll()
    }

    /**
     * Turns soft wrap on or off.
     *
     * Turning it on only *asks* for the new column count: the view keeps the unwrapped
     * path until [setInstalledWrapColumns] reports that the Rust index is ready, so a
     * 10 MB rebuild never blocks drawing or typing. Turning it off returns to the old
     * geometry immediately.
     */
    fun setSoftWrap(enabled: Boolean) {
        if (enabled == layout.softWrapRequested) {
            if (enabled) requestWrapColumnsIfNeeded()
            return
        }
        layout.softWrapRequested = enabled
        if (enabled) {
            requestWrapColumnsIfNeeded()
            return
        }
        layout.softWrapEnabled = false
        layout.wrapColumns = 0
        layout.requestedWrapColumns = -1
        layout.scrollX = 0f
        host.onWrapColumnsRequested(0)
        invalidateAll()
    }

    /**
     * Asks for the columns the current text area width needs, once per distinct value.
     *
     * `columnAdvancePx = textPaint.measureText("0")`, columns =
     * `floor(textAreaWidth / advance)`, and the rebuild runs in the view model on a
     * background dispatcher.
     */
    fun requestWrapColumnsIfNeeded() {
        if (!layout.softWrapRequested) return
        val advance = paint.textPaint.measureText(WRAP_COLUMN_SAMPLE)
        if (advance <= 0f) return
        val columns = (geometry.textAreaWidthPx() / advance).toInt().coerceAtLeast(1)
        if (columns == layout.wrapColumns || columns == layout.requestedWrapColumns) return
        layout.requestedWrapColumns = columns
        host.onWrapColumnsRequested(columns)
    }

    /**
     * Applies the wrap width the session installed.
     *
     * Switching between the wrapped and unwrapped geometry drops every layout and keeps
     * the top row where it was, so content does not jump; the caret is revealed again by
     * [EditorScrollController.refreshViewport]. `0` means the Rust index is unwrapped.
     */
    fun setInstalledWrapColumns(columns: Int) {
        val installed = columns.coerceAtLeast(0)
        if (installed == layout.wrapColumns) return
        val anchorRow = geometry.firstVisibleRow()
        layout.wrapColumns = installed
        layout.softWrapEnabled = installed > 0
        layout.requestedWrapColumns = installed
        if (!layout.softWrapEnabled) layout.scrollX = 0f
        layout.scrollY = anchorRow * paint.lineHeight
        invalidateAll()
    }

    /**
     * Sets the body font size in sp (Q8 8..32, step 1; fractions round).
     *
     * the first visible logical line stays the anchor across the change, then
     * the caret is revealed with the smallest scroll. The line geometry was measured
     * with the old font, so it is dropped and rebuilt (U5).
     */
    fun setTextSizeSp(newSize: Float) {
        val size = EditorViewSettings.normalizeTextSize(newSize)
        if (size == paint.textSizeSp) return
        val anchorRow = geometry.firstVisibleRow()
        paint.textSizeSp = size
        paint.textPaint.textSize = host.spToPx(size.toFloat())
        paint.lineHeight = paint.textPaint.fontSpacing
        paint.syntaxPaints = paint.createSyntaxPaints()
        paint.whitespacePaint.textSize = paint.textPaint.textSize
        paint.specialCharPaint.textSize = paint.textPaint.textSize
        layout.layoutBuilder.clearMetricCaches()
        paint.gutterPaint.textSize = host.spToPx((size - GUTTER_SIZE_STEP_SP).toFloat())
        paint.gutterDigitWidth = paint.gutterPaint.measureText(GUTTER_DIGIT_SAMPLE)
        geometry.updateGutterWidth()
        // Keep the top row where it was before the rows got taller or shorter.
        layout.scrollY = anchorRow * paint.lineHeight
        invalidateAll()
        // A new font can fit a different number of columns per row.
        requestWrapColumnsIfNeeded()
    }

    /**
     * Shows or hides the line-number gutter.
     *
     * The text moves right by the gutter width and back again; the layout window, the
     * horizontal scroll range and every coordinate follow `textOriginX`.
     */
    fun setLineNumbersVisible(visible: Boolean) {
        if (visible == paint.lineNumbersVisible) return
        paint.lineNumbersVisible = visible
        geometry.updateGutterWidth()
        if (!visible) paint.lineNumberLabels.clear()
        invalidateAll()
    }

    /**
     * Applies a new palette in place.
     *
     * Switching the theme must not rebuild the view: a new view instance would lose the
     * viewport and the IME composing state. Colours do not affect font metrics, line
     * layout, the document or the highlight spans, so this only repaints: the paints are
     * recoloured, the background is reset and the view invalidates. It never calls the
     * session and never changes the document version, selection or scroll position.
     * A no-op when the palette is unchanged, so `AndroidView.update` can call it freely.
     */
    fun setColors(palette: EditorColors) {
        if (palette == paint.colors) return
        paint.colors = palette
        paint.textPaint.color = palette.text
        paint.gutterPaint.color = palette.lineNumber
        paint.caretPaint.color = palette.caret
        paint.composingPaint.color = palette.composingUnderline
        paint.selectionPaint.color = palette.selection
        paint.handlePaint.color = palette.caret
        paint.scrollBarPaint.color = palette.scrollbar
        paint.whitespacePaint.color = palette.whitespace
        paint.specialCharPaint.color = palette.specialChar
        paint.trailingSpacePaint.color = palette.trailingSpace
        paint.syntaxPaints = paint.createSyntaxPaints()
        host.setHostBackgroundColor(palette.background)
        // Layout keys contain the font, not the colours, so the caches stay valid.
        host.invalidate()
    }

    /**
     * Drops every cached line layout and redraws; calls this after a font change.
     *
     * The cache key already contains the [FontConfig], so a new font would also miss;
     * clearing here releases the old geometry instead of waiting for eviction.
     */
    fun invalidateAll() {
        layout.layoutCache.invalidateAll()
        layout.laidOutRows = emptyList()
        layout.layoutWindowPx = 0f
        layout.maxLineWidth = 0f
        scroll.refreshViewport()
    }
}
