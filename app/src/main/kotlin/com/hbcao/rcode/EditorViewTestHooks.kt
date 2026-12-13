package com.hbcao.rcode

import android.view.View
import com.hbcao.rcode.editor.DRAG_NONE
import com.hbcao.rcode.editor.EditorSelectionState
import com.hbcao.rcode.editor.EditorView
import com.hbcao.rcode.editor.HighlightRun
import com.hbcao.rcode.editor.SelectionHandleCenter
import com.hbcao.rcode.editor.SelectionHandleGeometry
import com.hbcao.rcode.editor.SelectionHandleKind
import com.hbcao.rcode.ui.theme.EditorColors

/**
 * Test-only seam of [EditorView] (T-0085).
 *
 * Forty-four members here exist only for the instrumented tests in
 * `app/src/androidTest` (read the loaded layout, plant an IME state, grab a selection
 * handle without a `MotionEvent`). They used to live on the view and made up a quarter of
 * it; the view now only exposes the nine `test*` accessors they read, and the tests keep
 * calling `view.visibleTextAt(0)` unchanged.
 *
 * **Why extensions in this package (fact correction to Q-T85-1).** The approved design
 * was a public interface with `internal` members implemented by the view. Kotlin forbids
 * `internal` interface members ("Modifier 'internal' is not applicable inside
 * 'interface'"), a public interface member cannot expose the internal holders this file
 * reads, and an abstract class is impossible because `EditorView` already extends `View`.
 * Extension functions are the only form that keeps `app/src/androidTest` untouched: the
 * tests live in `com.hbcao.rcode`, so declarations in this package are in scope without
 * an import, while `internal` keeps them out of every other module. The trade-off is the
 * file location: it cannot live under `editor/`, whose package differs.
 *
 * **Contract.** Read-only views over the state holders and the controllers, plus the
 * forwarding entry points the tests need in order to act without a `MotionEvent`: move
 * the caret, scroll, drive a handle drag, copy/paste and plant the IME state observed at
 * window-focus loss. A hook must stay free of behaviour — reading one field or forwarding
 * one call to the controller it exercises is the whole budget; anything more belongs on
 * that controller. No `ui/`, `state/` or `platform/` code may call them.
 */
internal fun EditorView.scrollOffsetsForTest(): Pair<Float, Float> = scrollOffsets()

/** Horizontal content offset of the loaded viewport, in px; the scroll tests read it. */
internal val EditorView.scrollXPixels: Float
    get() = testLayout.scrollX

/** Image-space y offset used by tests. */
internal val EditorView.scrollYPixels: Float
    get() = testLayout.scrollY

/** Line drawn at the top of the viewport; `0` after a document is opened. */
internal val EditorView.firstVisibleLine: Int
    get() = testGeometry.firstLine

/** Test hook (T-0030): how often the view asked the IME to open (U5). */
internal fun EditorView.keyboardShowCountForTest(): Int = testInput.keyboardShowCount

/**
 * Test hook (screenshot fix): plants the IME state read at window focus loss.
 *
 * The IME lives in another process, so an instrumented test cannot reliably open or
 * close it; it plants the state the view would have observed instead.
 */
internal fun EditorView.recordKeyboardAtWindowFocusLossForTest(open: Boolean) {
    testInput.keyboardOpenAtWindowFocusLoss = open
}

/**
 * Test hook (T-0014): drawable text of [lineIndex]'s first segment when it is drawn.
 *
 * Returns `null` for lines outside the drawn rows (including prefetch rows above or
 * below the viewport), so tests can assert both the drawn content and the range.
 */
internal fun EditorView.visibleTextAt(lineIndex: Int): String? {
    val entry = testLayout.laidOutRows.firstOrNull { it.lineIndex == lineIndex && it.segment == 0 } ?: return null
    return entry.layout.displayText.takeIf { isRowDrawn(entry.row) }
}

/** Test hook (T-0034): drawable text of visual [row] when it is drawn. */
internal fun EditorView.visibleRowTextAt(row: Int): String? {
    val entry = testGeometry.rowAt(row) ?: return null
    return entry.layout.displayText.takeIf { isRowDrawn(row) }
}

/** `true` when [row] is inside the painted range (T-0014); only the hooks need it. */
private fun EditorView.isRowDrawn(row: Int): Boolean {
    val top = testGeometry.firstVisibleRow()
    return row in top until top + testLayout.visibleRows + 1
}

/** Test hook (T-0034): total visual rows after soft wrap (equals lines when off). */
internal fun EditorView.visualRowCountForTest(): Int = testLayout.visualRowCount

/** Test hook (T-0034): `true` when the wrapped geometry is active. */
internal fun EditorView.softWrapEnabledForTest(): Boolean = testLayout.softWrapEnabled

/**
 * Test hook (T-0034): top edge of [segment] of [line] in content coordinates.
 *
 * Returns `null` when the row cannot be resolved.
 */
internal fun EditorView.rowTopForTest(
    line: Int,
    segment: Int = 0,
): Float? = testGeometry.rowTop(testGeometry.rowForLineSegment(line, segment))

/** Test hook (T-0014): number of cached line layouts. */
internal fun EditorView.cachedLayoutCount(): Int = testLayout.layoutCache.size

/** Test hook (T-0015): tap without synthesizing a MotionEvent. */
internal fun EditorView.moveCaretForTest(
    x: Float,
    y: Float,
) {
    testClipboard.dismissSelectionMenu()
    testSelectionController.moveCaretTo(x, y)
}

/** Test hook (T-0015): scroll without synthesizing a MotionEvent. */
internal fun EditorView.scrollContentForTest(
    dx: Float,
    dy: Float,
) {
    testScroll.scrollContentBy(dx, dy)
}

/** Test hook (T-0015): maximum horizontal offset. */
internal fun EditorView.maxScrollXPixels(): Float = testScroll.maxScrollX()

/** Test hook (T-0015): maximum vertical offset. */
internal fun EditorView.maxScrollYPixels(): Float = testScroll.maxScrollY()

/** Test hook (T-0015): baseline-to-baseline distance in px. */
internal fun EditorView.lineHeightPx(): Float = testPaint.lineHeight

/** Test hook (T-0021): body font size in sp. */
internal fun EditorView.textSizeSpForTest(): Int = testPaint.textSizeSp

/** Test hook (T-0021): `true` while the line-number gutter is shown. */
internal fun EditorView.lineNumbersVisibleForTest(): Boolean = testPaint.lineNumbersVisible

/** Test hook (T-0021): number of fully visible rows at the current font size. */
internal fun EditorView.visibleRowsForTest(): Int = testLayout.visibleRows

/** Test hook (T-0021): width of the gutter in px, `0` while it is hidden. */
internal fun EditorView.gutterWidthPixels(): Float = testPaint.gutterWidth

/** Test hook (T-0021): content x where the text starts (padding plus gutter). */
internal fun EditorView.textOriginXPixels(): Float = testGeometry.textOriginX()

/** Test hook (T-0021): cached label of a document line, or `null` outside the drawn range. */
internal fun EditorView.lineNumberLabelForTest(lineIndex: Int): String? = testPaint.lineNumberLabels.labelAt(lineIndex)

/** Test hook (T-0015): caret x in view coordinates, or `null` when not loaded. */
internal fun EditorView.caretScreenXPixels(): Float? = testLayout.caretRect?.let { it.left + testPaint.caretInset - testLayout.scrollX }

/** Test hook: a long press without waiting for `GestureDetector`'s timeout. */
internal fun EditorView.longPressForTest(
    x: Float,
    y: Float,
) {
    testSelectionController.handleLongPress(x, y)
}

/** Test hook: the selection as Rust currently reports it. */
internal fun EditorView.selectionForTest(): EditorSelectionState = session.selection()

/** Test hook: `true` while the IME owns a composing span (T-0029, K11). */
internal fun EditorView.isComposingForTest(): Boolean = testInput.inputHandler.isComposing

/** Test hook: number of painted highlight rows. */
internal fun EditorView.selectionRowCountForTest(): Int = testSelectionInteraction.selectionRows.size

/** Test hook: kinds of the currently drawn/hit-testable handles, in order. */
internal fun EditorView.handleKindsForTest(): List<SelectionHandleKind> = testSelectionInteraction.handleCenters.map { it.kind }

/** Test hook: content-space handle center for [kind], or `null` when not drawn. */
internal fun EditorView.handleCenterForTest(kind: SelectionHandleKind): SelectionHandleCenter? =
    testSelectionInteraction.handleCenters.firstOrNull { it.kind == kind }

/** Test hook: screen x where the teardrop is painted and can be grabbed, or `null` when not drawn. */
internal fun EditorView.handleScreenXForTest(kind: SelectionHandleKind): Float? {
    val handle = testSelectionInteraction.handleCenters.firstOrNull { it.kind == kind } ?: return null
    return SelectionHandleGeometry.drawnCenterX(
        handle.x,
        handle.kind,
        testLayout.scrollX,
        widthPx,
        testPaint.handleHalfSize,
    ) - testLayout.scrollX
}

/** Test hook: start dragging a handle and follow the finger to (x, y). */
internal fun EditorView.dragHandleForTest(
    kind: SelectionHandleKind,
    x: Float,
    y: Float,
): Boolean {
    val handle = testSelectionInteraction.handleCenters.firstOrNull { it.kind == kind } ?: return false
    testSelectionController.beginHandleDrag(handle, y)
    testSelectionController.trackSelectionDrag(x, y)
    return true
}

/** Test hook: one more drag frame at screen (x, y). */
internal fun EditorView.dragSelectionToForTest(
    x: Float,
    y: Float,
) {
    testSelectionController.trackSelectionDrag(x, y)
}

/** Test hook: end the current selection drag. */
internal fun EditorView.endSelectionDragForTest() {
    if (testSelectionInteraction.selectionDrag != DRAG_NONE) testSelectionController.finishSelectionDrag()
}

/** Test hook: `true` while the selection drag owns the touch stream. */
internal fun EditorView.isSelectionDraggingForTest(): Boolean = testSelectionInteraction.selectionDrag != DRAG_NONE

/** Test hook: Copy; `deleteAfterCopy` mirrors Cut. */
internal fun EditorView.copySelectionForTest(deleteAfterCopy: Boolean) {
    testClipboard.copySelection(deleteAfterCopy)
}

/** Test hook: Paste from the primary clipboard. */
internal fun EditorView.pasteForTest() {
    testClipboard.pasteFromClipboard()
}

/** Test hook: `true` while the floating menu is showing. */
internal fun EditorView.isSelectionMenuShowingForTest(): Boolean = testMenu.isShowing

/** Test hook: window view of the floating menu, to replay an outside touch. */
internal fun EditorView.selectionMenuRootViewForTest(): View? = testMenu.rootViewForTest()

/** Test hook: `true` when the menu popup watches outside touches (it must not). */
internal fun EditorView.isSelectionMenuOutsideTouchableForTest(): Boolean = testMenu.isOutsideTouchableForTest()

/** Test hook (T-0050): the palette currently applied to the view. */
internal fun EditorView.colorsForTest(): EditorColors = testPaint.colors

/** Test hook (T-0020): runs painted by the last `onDraw`. */
internal fun EditorView.drawnRunCountForTest(): Int = testLayout.drawnRunCount

/** Test hook (T-0020): `highlightedVersion` of the loaded viewport. */
internal fun EditorView.highlightedVersionForTest(): Long = testLayout.viewportSnapshot?.highlightedVersion ?: 0

/** Test hook (T-0020): runs of the first loaded row of [lineIndex]. */
internal fun EditorView.highlightRunsForTest(lineIndex: Int): List<HighlightRun> =
    testLayout.laidOutRows.firstOrNull { it.lineIndex == lineIndex }?.runs ?: emptyList()
