package com.hbcao.rcode.editor

import com.hbcao.rcode.state.EditorViewSettings

/**
 * Document binding of one editor view: which session/document the view is bound to, the
 * full reset that a new document needs, the tab hand-over and the IME composition
 * endpoints the tab switch calls (T-0084, `backlog.md` §4.8, ADR-0005 §3).
 *
 * This is the only place that changes [session] / [documentId] and the only place that
 * resets the viewport for a new document. The reset is one list on purpose: it clears
 * every cache the appearance settings own (line layouts, gutter labels, wrap columns,
 * tab width, `scrollX` / `scrollY`) together with the selection, the fling and the
 * pointer state, which is why both were extracted in the same task (Q-T84-6).
 *
 * **Units**
 * - [onDocumentOpened] and [restoreScroll] take **content pixel** offsets
 *   ([EditorLayoutState.scrollX] / [EditorLayoutState.scrollY]); `0f` is the first
 *   line/column, never a screen coordinate.
 * - [applyInstalledVisualState] takes the installed `tabWidth` in tab columns and
 *   `wrapColumns` in display columns; `0` columns means "unwrapped". No sp, dp or byte
 *   value enters this file: offsets handed to the session are UTF-8 byte offsets owned
 *   by the selection code, and this class only zeroes one of them.
 *
 * **Threading**
 * Main thread only, like every collaborator of [EditorViewHost]. The FFI is reached only
 * through [EditorViewHost.session] / [EditorViewHost.inputHandler], always synchronously
 * during a hand-over; [onDocumentOpened] also stamps [EditorLayoutState]'s first-frame
 * timer with `System.nanoTime()`, which is timing only and starts no work. This class
 * creates no thread and never decodes or copies document text.
 *
 * **State ownership**
 * [session] and [documentId] live here and are written **only** by [rebindSession] /
 * [showDocument]; the view exposes [session] through its `EditorViewHost`
 * implementation and the layout controller reads [documentId] through a lambda
 * (Q-T84-1). This is also the only writer of [EditorInputState.inputHandler]: a session
 * swap replaces it together with [session], after committing the old composition
 * (ADR-0005 §3). Everything else here is a reset of state owned by the other
 * controllers — the layout fields, the gutter labels, the wrap/Tab settings, the
 * selection, the handles, the drag, the Shift anchor and the pointer wheel/button are
 * cleared, never re-created. The holder objects themselves are injected and never
 * replaced, and [EditorViewHost.session] is never cached.
 *
 * **Boundaries**
 * This file must not import `android.view.View` (or the view class) and must not touch
 * the IME manager: the IME restart, the menu dismissal, the edge-auto-scroll stop,
 * the fling cancel and the redraw are [EditorViewHost] members or methods of the
 * injected controllers. It may import [EditorViewSettings] for
 * [EditorViewSettings.normalizeTabWidth] because tab width is a settings value.
 */
internal class EditorDocumentBinder(
    private val host: EditorViewHost,
    private val paint: EditorPaintState,
    private val layout: EditorLayoutState,
    private val selection: EditorSelectionInteractionState,
    private val pointer: EditorPointerState,
    private val input: EditorInputState,
    private val scroll: EditorScrollController,
    private val selectionController: EditorSelectionController,
    private val clipboard: EditorClipboardController,
    initialSession: EditorSessionApi,
) {
    /** Editing session of the active tab; written only by [rebindSession] (T-0075, Q-T75-3). */
    internal var session: EditorSessionApi = initialSession

    /** Document shown by the view; a change resets the viewport (T-0012). */
    internal var documentId: Long = 0

    /**
     * Resets rendering and the IME after the session replaced its document (T-0012).
     *
     * The composing range, the surrounding-text context and the selection all become
     * stale when `open` swaps the text, hence `restartInput` (Q-T12-6).
     *
     * [restoreScrollX] / [restoreScrollY] are the pixel offsets of the document being
     * shown (T-0038, ADR-0005 §3): the viewport is loaded around them, clamped to the
     * new content, and the caret is deliberately **not** revealed, so the restored
     * position wins over "scroll to the caret".
     */
    fun onDocumentOpened(
        restoreScrollX: Float = 0f,
        restoreScrollY: Float = 0f,
    ) {
        layout.firstViewportStartedNanos = System.nanoTime()
        input.inputHandler.finishComposingText()
        clipboard.dismissSelectionMenu()
        selectionController.stopEdgeAutoScroll()
        pointer.scroller.forceFinished(true)
        selection.selectionDrag = DRAG_NONE
        selection.selection = EditorSelectionState.collapsed(0)
        selection.selectionRows = emptyList()
        selection.handleCenters = emptyList()
        layout.scrollX = 0f
        layout.scrollY = 0f
        layout.lineCount = 1
        layout.maxLineWidth = 0f
        layout.layoutWindowPx = 0f
        layout.laidOutVersion = -1
        layout.viewportSnapshot = null
        layout.laidOutSlices = emptyList()
        layout.laidOutRows = emptyList()
        layout.appliedHighlightVersion = 0
        layout.drawnRunCount = 0
        layout.loadedFirstLine = 0
        layout.loadedLineCount = 1
        layout.layoutFirstRow = 0
        layout.visualRowCount = 1
        layout.requestedWrapColumns = -1
        layout.layoutCache.invalidateAll()
        // The gutter labels belong to the previous document's line numbers (T-0021).
        paint.lineNumberLabels.clear()
        // A banked wheel fraction belongs to the previous document/font (T-0030).
        pointer.mouseWheel.reset()
        pointer.mouseButton = MouseInput.Button.NONE
        // The old anchor points into the previous document; a new one starts at 0
        // (`open` puts the caret at offset 0, so no extra FFI call is needed).
        selection.shiftAnchorByte = 0
        // `followCaret = false`: a tab's session already has its caret where the user
        // left it, and the restore below must win over "scroll to the caret". The first
        // load seeds the real line count, so the restore can clamp against it.
        scroll.refreshViewport(followCaret = false)
        if (restoreScrollX != 0f || restoreScrollY != 0f) restoreScroll(restoreScrollX, restoreScrollY)
        host.restartInput()
    }

    /**
     * Points the view at the document identified by [documentId], resetting the
     * viewport and the layout cache when it differs from the previous one (T-0012).
     *
     * A save-as keeps the same id (T-0013): the text did not change, so both the
     * viewport and the cached layouts stay valid.
     */
    fun showDocument(documentId: Long) {
        if (this.documentId == documentId) return
        this.documentId = documentId
        onDocumentOpened()
    }

    /**
     * Rebinds the view to [newSession] and document [documentId] (T-0037, ADR-0005 §3).
     *
     * Full hand-over (T-0038): finishes the old composition, drops the selection,
     * handles, menu, fling and layout cache, swaps the session and creates a fresh input
     * handler, restores the `scrollX` / `scrollY` saved for the target tab clamped to
     * its content, and asks the IME to query the new session **after** the restore.
     * `MainViewModel` calls this as step 3–5 of the switch; a second call with the same
     * session and document is a no-op, so `AndroidView.update` may repeat it.
     *
     * The old `InputConnection` keeps referring to the view, so it can only write to
     * the **new** session; it can never keep editing the old one.
     */
    fun rebindSession(
        newSession: EditorSessionApi,
        documentId: Long,
        scrollX: Float,
        scrollY: Float,
    ) {
        if (session === newSession) {
            if (this.documentId == documentId) return
            this.documentId = documentId
            onDocumentOpened(scrollX, scrollY)
            return
        }
        // Commit the composition on the old session before it is unbound.
        if (input.inputHandler.isComposing) input.inputHandler.finishComposingText()
        session = newSession
        input.inputHandler = EditorInputHandler(newSession)
        this.documentId = documentId
        onDocumentOpened(scrollX, scrollY)
    }

    /**
     * Applies the visual-index state of the session about to be bound (T-0064).
     *
     * `MainViewModel` calls this immediately before [rebindSession], so the tab's first
     * frame uses the width its Rust index was built with even when the settings flow
     * does not emit (for example when the previous tab had the same values).
     *
     * The values are only **recorded**: the [rebindSession] that follows resets every
     * cache and lays the viewport out with them. Refreshing here would touch the
     * session that is being replaced, which may already be closed by the highlight
     * worker (a tab close and the hand-over race on the FFI object).
     */
    fun applyInstalledVisualState(
        tabWidth: Int,
        wrapColumns: Int,
    ) {
        val columns = wrapColumns.coerceAtLeast(0)
        layout.wrapColumns = columns
        layout.softWrapEnabled = columns > 0
        layout.requestedWrapColumns = columns
        if (!layout.softWrapEnabled) layout.scrollX = 0f
        layout.tabWidth = EditorViewSettings.normalizeTabWidth(tabWidth)
    }

    /** `true` while the IME holds a composition on the bound session. */
    fun isComposing(): Boolean = input.inputHandler.isComposing

    /**
     * Commits the pending composition on the bound session (ADR-0005 §3 step 1).
     *
     * The composition text is already in the buffer; this only closes the undo group
     * so the switch does not leave the old session with an open group.
     */
    fun commitComposition() {
        if (!input.inputHandler.isComposing) return
        input.inputHandler.finishComposingText()
        layout.composingUnderlines = emptyList()
        scroll.refreshViewport()
    }

    /**
     * Drops the pending composition without committing anything (closing a dirty tab).
     *
     * The text belonged to the discarded document; only the view's composing state and
     * its underline need to go, so nothing is written to another session.
     */
    fun abandonComposition() {
        if (!input.inputHandler.isComposing) return
        input.inputHandler.abandonComposition()
        layout.composingUnderlines = emptyList()
        host.invalidate()
    }

    /** Current pixel scroll offsets, `x to y` (ADR-0005 §3 step 2). */
    fun scrollOffsets(): Pair<Float, Float> = scroll.scrollOffsets()

    /**
     * Applies ([x], [y]) to the current document, clamped to its content (step 4).
     *
     * The clamping, the viewport reload and the repaint live in [EditorScrollController];
     * this keeps the public entry point the tab switch calls.
     */
    fun restoreScroll(
        x: Float,
        y: Float,
    ) {
        scroll.restoreScroll(x, y)
    }
}
