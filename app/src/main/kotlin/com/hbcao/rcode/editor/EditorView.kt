package com.hbcao.rcode.editor

import android.content.Context
import android.graphics.Canvas
import android.view.GestureDetector
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import androidx.annotation.VisibleForTesting
import com.hbcao.rcode.state.ActionBarItemId
import com.hbcao.rcode.state.EditorViewSettings
import com.hbcao.rcode.ui.theme.EditorColors

/**
 * Custom text editor view: construction, assembly of the collaborators below and the
 * `View` / [EditorViewport] / [EditorViewHost] overrides, each a one-line delegation.
 *
 * Text lives in Rust ([EditorSessionApi]); this view only caches the visible lines and
 * caret geometry of the current version. Every behaviour is a controller
 * under `editor/` — see `editor/README.md` for the layer map, ownership and drawing
 * rules; `onDraw` calls no FFI and allocates nothing per frame, and no controller reads
 * `this` during construction (so the fields below may refer forward to each other).
 */
class EditorView(
    context: Context,
    session: EditorSessionApi,
    /** Active palette; replaced by [setColors] when the theme changes. */
    colors: EditorColors,
    /** Receives the new document version after every edit, open or undo/redo. */
    override val onVersionChanged: (Long) -> Unit = {},
    /** Ctrl+S from a hardware keyboard. */
    override val onSaveRequested: () -> Unit = {},
    /** IME or hardware-key input happened; the bottom bar releases Ctrl. */
    override val onEditorInteraction: () -> Unit = {},
    /**
     * Physical Ctrl/Shift went down or up; the bottom bar mirrors it visually.
     * Not called for touch toggles.
     */
    override val onHardwareModifiersChanged: (ctrl: Boolean, shift: Boolean) -> Unit = { _, _ -> },
    /**
     * A non-modifier hardware key that the bottom bar also has as a button went down
     * or up; the bar lights that button. `null` means "released".
     */
    override val onHardwareActionChanged: (ActionBarItemId?) -> Unit = {},
    /**
     * Asks for a new soft-wrap width in display columns.
     *
     * The view owns the text metrics, so it computes the column count; the
     * receiver rebuilds the Rust index off the UI thread and publishes the installed
     * value back through [EditorAppearance]. `0` turns wrapping off.
     */
    override val onWrapColumnsRequested: (Int) -> Unit = {},
) : View(context),
    EditorViewport,
    EditorViewHost {
    /** Editing session of the active tab; replaced on a tab switch by [EditorDocumentBinder]. */
    override val session: EditorSessionApi get() = documentBinder.session

    // State holders: every controller below receives them; values only.

    /** Colours, typeface, font and gutter metrics. */
    private val paint = EditorPaintState(resources.displayMetrics, colors)

    /** Loaded rows, layout cache, pixel scroll offsets and wrap/Tab configuration. */
    private val layout = EditorLayoutState(paint)

    /** Rust's selection mirror, highlight rows, handle centers and drag flags. */
    private val sel = EditorSelectionInteractionState()

    /** Gesture detector, wheel banker, scroller and scrollbar drag. */
    private val pointer = EditorPointerState(context)

    /** IME handler, hardware-key flags and the input-suppression flag. */
    private val input = EditorInputState(session)

    /** Viewport window, line layout and caret/gutter geometry; the controllers' geometry. */
    private val layoutController =
        EditorLayoutController(
            host = this,
            paint = paint,
            layout = layout,
            documentId = { documentBinder.documentId },
            clampScrollOffsets = { scroll.clampScrollOffsets() },
            onCaretGeometryChanged = { snapshot -> selection.onCaretGeometryChanged(snapshot) },
        )

    /** Pixel offsets, fling, scrollbars and the viewport refresh; takes the geometry. */
    private val scroll: EditorScrollController =
        EditorScrollController(
            host = this,
            paint = paint,
            layout = layout,
            pointer = pointer,
            geometry = layoutController,
            hideSelectionMenuForScroll = { clipboard.hideSelectionMenuForScroll() },
            showPendingSelectionMenu = { clipboard.showPendingSelectionMenu() },
        )

    /** Draws background, selection, runs, caret, gutter, handles and scrollbars. */
    private val renderer =
        EditorRenderer(
            host = this,
            paint = paint,
            layout = layout,
            selection = sel,
            geometry = layoutController,
            verticalThumb = { scroll.verticalThumb() },
            horizontalThumb = { scroll.horizontalThumb() },
        )

    /** Screen point → UTF-8 byte offset for taps, mouse clicks and drags. */
    private val hitTester =
        EditorHitTester(
            host = this,
            paint = paint,
            layout = layout,
            selection = sel,
            geometry = layoutController,
        )

    /** Selection gestures, handles, edge auto-scroll and the IME report. */
    private val selection: EditorSelectionController =
        EditorSelectionController(
            host = this,
            paint = paint,
            layout = layout,
            selection = sel,
            pointer = pointer,
            geometry = layoutController,
            scroll = scroll,
            hitTester = hitTester,
            dismissSelectionMenu = { clipboard.dismissSelectionMenu() },
            showSelectionMenu = { clipboard.showSelectionMenu() },
        )

    /** The floating Copy/Cut/Paste menu; must precede [clipboard], which is injected with it. */
    private val selectionMenu =
        SelectionMenu(
            anchor = this,
            onCopy = { clipboard.copySelection(deleteAfterCopy = false) },
            onCut = { clipboard.copySelection(deleteAfterCopy = true) },
            onPaste = { clipboard.pasteFromClipboard() },
        )

    /** Copy/cut/paste and the menu's show/hide/placement; declared after the menu object. */
    private val clipboard: EditorClipboardController =
        EditorClipboardController(
            host = this,
            paint = paint,
            layout = layout,
            selection = sel,
            input = input,
            geometry = layoutController,
            scroll = scroll,
            selectionController = selection,
            menu = selectionMenu,
        )

    /** IME bridge, hardware keys and shortcuts, the bottom-bar mirror and bar actions. */
    private val keyInput: EditorKeyInputController =
        EditorKeyInputController(
            host = this,
            layout = layout,
            input = input,
            geometry = layoutController,
            scroll = scroll,
            selection = selection,
            clipboard = clipboard,
        )

    /** Touch, mouse, wheel, focus/attach lifecycle and the keyboard-visibility check. */
    private val pointerController: EditorPointerController =
        EditorPointerController(
            host = this,
            paint = paint,
            sel = sel,
            pointer = pointer,
            input = input,
            hitTester = hitTester,
            scroll = scroll,
            selection = selection,
            clipboard = clipboard,
            finishComposition = { keyInput.finishComposingForCaretMove() },
            resetHardwareState = { keyInput.resetHardwareModifiers() },
        )

    /** Font size, line numbers, Tab, soft wrap and the palette. */
    private val appearance =
        EditorAppearance(
            host = this,
            paint = paint,
            layout = layout,
            selection = sel,
            geometry = layoutController,
            scroll = scroll,
        )

    /**
     * Bound session/document, per-document reset and the tab hand-over.
     * `initialSession = session` is the primary-constructor parameter, not the delegating
     * [session] property, which can only be read after this field is assigned.
     */
    private val documentBinder =
        EditorDocumentBinder(
            host = this,
            paint = paint,
            layout = layout,
            selection = sel,
            pointer = pointer,
            input = input,
            scroll = scroll,
            selectionController = selection,
            clipboard = clipboard,
            initialSession = session,
        )

    // Test-only seam: the 44 hooks are in
    // `com.hbcao.rcode.EditorViewTestHooks`, which must share the androidTest package to
    // keep the call sites import-free. These `internal` accessors are the only members
    // the view keeps for them; they serve `app/src/androidTest` only and no `ui/`,
    // `state/` or `platform/` code may read them.

    /** androidTest-only seam: paint and palette holder; never read outside the hooks. */
    @VisibleForTesting
    internal val testPaint: EditorPaintState get() = paint

    /** androidTest-only seam: layout and viewport holder; never read outside the hooks. */
    @VisibleForTesting
    internal val testLayout: EditorLayoutState get() = layout

    /** androidTest-only seam: selection-drag holder; never read outside the hooks. */
    @VisibleForTesting
    internal val testSelectionInteraction: EditorSelectionInteractionState get() = sel

    /** androidTest-only seam: IME/key holder; never read outside the hooks. */
    @VisibleForTesting
    internal val testInput: EditorInputState get() = input

    /** androidTest-only seam: scroll controller; never read outside the hooks. */
    @VisibleForTesting
    internal val testScroll: EditorScrollController get() = scroll

    /** androidTest-only seam: layout controller; never read outside the hooks. */
    @VisibleForTesting
    internal val testGeometry: EditorLayoutController get() = layoutController

    /** androidTest-only seam: selection controller; never read outside the hooks. */
    @VisibleForTesting
    internal val testSelectionController: EditorSelectionController get() = selection

    /** androidTest-only seam: clipboard controller; never read outside the hooks. */
    @VisibleForTesting
    internal val testClipboard: EditorClipboardController get() = clipboard

    /** androidTest-only seam: floating menu; never read outside the hooks. */
    @VisibleForTesting
    internal val testMenu: SelectionMenu get() = selectionMenu

    // One-line delegation to the `View` primitives and the session; this seam's KDoc is
    // in `EditorViewHost.kt`. Nothing else may be added here: controllers use the host.
    override val widthPx: Int get() = width
    override val heightPx: Int get() = height
    override val paddingLeftPx: Int get() = paddingLeft
    override val paddingTopPx: Int get() = paddingTop
    override val paddingRightPx: Int get() = paddingRight
    override val paddingBottomPx: Int get() = paddingBottom
    override val density: Float get() = resources.displayMetrics.density

    override fun spToPx(value: Float): Float = sp(value)

    override val displayHeightPx: Int get() = resources.displayMetrics.heightPixels
    override val viewContext: Context get() = getContext()
    override val focused: Boolean get() = isFocused()
    override val hasWindowFocus: Boolean get() = hasWindowFocus()
    override val attachedToWindow: Boolean get() = isAttachedToWindow()
    override val inputHandler: EditorInputHandler get() = input.inputHandler

    override fun setHostBackgroundColor(color: Int) = setBackgroundColor(color)

    init {
        isFocusable = true
        isFocusableInTouchMode = true
        isClickable = true
        setBackgroundColor(paint.colors.background)
    }

    override fun onCheckIsTextEditor(): Boolean = true

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection {
        keyInput.configureEditorInfo(outAttrs)
        return EditorInputConnection(this, clipboard)
    }

    // The `InputConnection` bridge and the hardware keys; every body and its KDoc live
    // in `EditorKeyInputController`, so each member below is one delegation.
    internal fun commitText(
        text: String,
        newCursorPosition: Int,
    ) {
        keyInput.commitText(text, newCursorPosition)
    }

    internal fun setComposingText(
        text: String,
        newCursorPosition: Int,
    ) {
        keyInput.setComposingText(text, newCursorPosition)
    }

    internal fun finishComposingText() {
        keyInput.finishComposingText()
    }

    internal fun deleteSurroundingText(
        beforeUtf16Units: Int,
        afterUtf16Units: Int,
    ) {
        keyInput.deleteSurroundingText(beforeUtf16Units, afterUtf16Units)
    }

    internal fun deleteSurroundingTextInCodePoints(
        beforeCodePoints: Int,
        afterCodePoints: Int,
    ) {
        keyInput.deleteSurroundingTextInCodePoints(beforeCodePoints, afterCodePoints)
    }

    internal fun textBeforeCursor(maxUtf16Units: Int): CharSequence = keyInput.textBeforeCursor(maxUtf16Units)

    internal fun textAfterCursor(maxUtf16Units: Int): CharSequence = keyInput.textAfterCursor(maxUtf16Units)

    /** `InputConnection.getSelectedText`; `null` when empty or over the 1 MiB copy cap. */
    internal fun selectedTextForIme(): CharSequence? = keyInput.selectedTextForIme()

    /** `InputConnection.setSelection` in UTF-16 units, mapped to bytes from the caret. */
    internal fun setSelectionFromIme(
        start: Int,
        end: Int,
    ): Boolean = keyInput.setSelectionFromIme(start, end)

    /** Byte offset of a UTF-16 offset, walking at most [MAX_SELECTION_UTF16_WINDOW] units. */
    internal fun byteOffsetForUtf16(utf16Offset: Int): Int = keyInput.byteOffsetForUtf16(utf16Offset)

    /** `InputConnection.sendKeyEvent`: forwarded IME keys reuse the key dispatcher. */
    internal fun handleImeKeyEvent(event: KeyEvent): Boolean = keyInput.handleImeKeyEvent(event)

    override fun onKeyDown(
        keyCode: Int,
        event: KeyEvent,
    ): Boolean = keyInput.onKeyDown(event) || super.onKeyDown(keyCode, event)

    override fun onKeyUp(
        keyCode: Int,
        event: KeyEvent,
    ): Boolean = keyInput.onKeyUp(event) || super.onKeyUp(keyCode, event)

    override fun onTouchEvent(event: MotionEvent): Boolean = pointerController.onTouchEvent(event) ?: super.onTouchEvent(event)

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    override fun onGenericMotionEvent(event: MotionEvent): Boolean =
        pointerController.onGenericMotionEvent(event) ?: super.onGenericMotionEvent(event)

    /** Wraps the inertial scroll started by [GestureDetector.SimpleOnGestureListener.onFling]. */
    override fun computeScroll() {
        if (!scroll.advanceFling()) return
        if (scroll.flingFinished) clipboard.showPendingSelectionMenu() else postInvalidateOnAnimation()
    }

    override fun onFocusChanged(
        gainFocus: Boolean,
        direction: Int,
        previouslyFocusedRect: android.graphics.Rect?,
    ) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
        pointerController.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
    }

    /** Drops/returns keyboard input for a covering page. */
    override fun setInputSuppressed(suppressed: Boolean) {
        pointerController.setInputSuppressed(suppressed)
    }

    /** Blocks edits while the bound document is replaced in place. */
    override fun setReloading(reloading: Boolean) {
        pointerController.setReloading(reloading)
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        pointerController.onWindowFocusChanged(hasWindowFocus)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        pointerController.onAttachedToWindow()
    }

    override fun onDetachedFromWindow() {
        pointerController.onDetachedFromWindow()
        super.onDetachedFromWindow()
    }

    override fun showKeyboard() = openSoftKeyboard()

    private fun openSoftKeyboard() {
        if (input.inputSuppressed || !isFocused) return
        input.keyboardShowCount += 1
        val manager = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager ?: return
        manager.showSoftInput(this, InputMethodManager.SHOW_IMPLICIT)
    }

    /** One-line `InputMethodManager.updateSelection`; the endpoints are UTF-16. */
    override fun updateImeSelection(
        startUtf16: Int,
        endUtf16: Int,
    ) {
        val manager = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        manager?.updateSelection(this, startUtf16, endUtf16, -1, -1)
    }

    /** One-line `InputMethodManager.restartInput` after a document switch. */
    override fun restartInput() {
        (context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)?.restartInput(this)
    }

    override fun onSizeChanged(
        width: Int,
        height: Int,
        oldWidth: Int,
        oldHeight: Int,
    ) {
        super.onSizeChanged(width, height, oldWidth, oldHeight)
        scroll.onViewSizeChanged(height, width != oldWidth)
        // A width change also changes the columns per row.
        appearance.requestWrapColumnsIfNeeded()
    }

    /** Reloads the visible lines after an edit, a caret move or a size change. */
    fun refreshViewport() {
        scroll.refreshViewport()
    }

    fun setShiftSelecting(active: Boolean) = appearance.setShiftSelecting(active)

    /** Bottom-bar Undo: one undo group, then a full refresh (E1). */
    fun undoBarAction(): Boolean = keyInput.undoBarAction()

    /** Bottom-bar Redo: one redo group, then a full refresh (E1). */
    fun redoBarAction(): Boolean = keyInput.redoBarAction()

    /** Bottom-bar arrow: collapses a selection, then moves by [deltaChars] characters. */
    fun moveCaretHorizontalBarAction(deltaChars: Int) {
        keyInput.moveCaretHorizontalBarAction(deltaChars)
    }

    /** Bottom-bar arrow: collapses a selection, then moves by [deltaLines] rows. */
    fun moveCaretVerticalBarAction(deltaLines: Int) {
        keyInput.moveCaretVerticalBarAction(deltaLines)
    }

    /** One edit at the caret replacing the selection: a single undoable step. */
    fun insertTextBarAction(text: String) {
        keyInput.insertTextBarAction(text)
    }

    /** Exactly what a hardware Tab inserts, through [commitText]. */
    fun insertTabBarAction() {
        keyInput.insertTabBarAction()
    }

    fun onDocumentOpened(
        restoreScrollX: Float = 0f,
        restoreScrollY: Float = 0f,
    ) = documentBinder.onDocumentOpened(restoreScrollX, restoreScrollY)

    fun showDocument(documentId: Long) = documentBinder.showDocument(documentId)

    override fun rebindSession(
        newSession: EditorSessionApi,
        documentId: Long,
        scrollX: Float,
        scrollY: Float,
    ) = documentBinder.rebindSession(newSession, documentId, scrollX, scrollY)

    override fun reloadDocument(
        scrollX: Float,
        scrollY: Float,
    ) = documentBinder.reloadDocument(scrollX, scrollY)

    override fun applyInstalledVisualState(
        tabWidth: Int,
        wrapColumns: Int,
    ) = documentBinder.applyInstalledVisualState(tabWidth, wrapColumns)

    override fun isComposing(): Boolean = documentBinder.isComposing()

    override fun commitComposition() = documentBinder.commitComposition()

    override fun abandonComposition() = documentBinder.abandonComposition()

    override fun scrollOffsets(): Pair<Float, Float> = documentBinder.scrollOffsets()

    fun restoreScroll(
        x: Float,
        y: Float,
    ) = documentBinder.restoreScroll(x, y)

    // Session overrides: font, gutter, wrapping, Tab and palette.
    fun applySettings(settings: EditorViewSettings) = appearance.applySettings(settings)

    fun setSoftTabs(enabled: Boolean) = appearance.setSoftTabs(enabled)

    fun setShowWhitespace(enabled: Boolean) = appearance.setShowWhitespace(enabled)

    fun setTabWidth(newTabWidth: Int) = appearance.setTabWidth(newTabWidth)

    fun setSoftWrap(enabled: Boolean) = appearance.setSoftWrap(enabled)

    fun setInstalledWrapColumns(columns: Int) = appearance.setInstalledWrapColumns(columns)

    fun setTextSizeSp(newSize: Float) = appearance.setTextSizeSp(newSize)

    fun setLineNumbersVisible(visible: Boolean) = appearance.setLineNumbersVisible(visible)

    fun setColors(palette: EditorColors) = appearance.setColors(palette)

    fun invalidateAll() = appearance.invalidateAll()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        renderer.draw(canvas)
    }

    /** Public entry point of a completed highlight pass; the renderer owns the body. */
    fun applyHighlightedVersion(highlightedVersion: Long) = renderer.applyHighlightedVersion(highlightedVersion)
}
