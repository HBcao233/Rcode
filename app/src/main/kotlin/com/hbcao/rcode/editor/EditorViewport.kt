package com.hbcao.rcode.editor

/**
 * The slice of the editor view that a tab switch needs.
 *
 * `MainViewModel` owns the tab state, so it also drives the five-step hand-over:
 * commit (or drop) the IME composition of the old tab, read its pixel scroll
 * offsets, rebind to the neighbour's session, restore the saved offsets clamped to
 * the new content, and only then let the IME query the new session. Keeping the
 * hand-over in one place means the order cannot be rearranged by a recomposition;
 * this interface is what a JVM test replaces with a fake.
 *
 * Implemented by [EditorView]. `MainScreen` attaches the live view, and detaches it
 * when the `AndroidView` leaves the composition, so the view model never keeps a
 * destroyed view.
 */
interface EditorViewport {
    /** `true` while the IME holds a composition on the currently bound session. */
    fun isComposing(): Boolean

    /**
     * Ends the composition on the old session while keeping its text (the text of a
     * composition is already in the buffer; this only closes the undo group).
     */
    fun commitComposition()

    /**
     * Drops the composition state without closing its group; only used when the tab
     * is discarded, so the open group dies with the session.
     */
    fun abandonComposition()

    /** Current pixel scroll offsets of the viewport, `x to y`. */
    fun scrollOffsets(): Pair<Float, Float>

    /**
     * Installs the visual-index state of the session that is about to be bound.
     *
     * Called before [rebindSession], so the first frame of a tab uses the width its
     * Rust index is actually built with instead of the previous tab's values. Fakes and
     * views without a visual index may keep the no-op default.
     */
    fun applyInstalledVisualState(
        tabWidth: Int,
        wrapColumns: Int,
    ) = Unit

    /**
     * Suspends keyboard and hardware-key input while another page covers the editor.
     *
     * The settings overlay keeps the editor in the composition, so without this the
     * hidden `EditorView` would still hold Android focus and hardware shortcuts
     * (`Ctrl+S`, `Ctrl+Z`, `Tab`, arrows) would edit the document behind the page.
     * Releasing the flag returns focus but does **not** reopen the IME: the page is
     * entered from a menu that hid it. Fakes may keep the no-op default.
     */
    fun setInputSuppressed(suppressed: Boolean) = Unit

    /**
     * Blocks text input while an in-place reload replaces the bound document.
     *
     * Unlike [setInputSuppressed] this keeps focus and the IME open; input callbacks
     * that arrive while the flag is set are ignored. Fakes may keep the no-op default.
     */
    fun setReloading(reloading: Boolean) = Unit

    /**
     * Binds the view to [newSession] / [documentId] and restores the viewport to
     * ([scrollX], [scrollY]) clamped to the new content; `restartInput` runs last.
     *
     * Idempotent: when the view is already bound to the same session and document it
     * does nothing, so callers may invoke it from a recomposition.
     */
    fun rebindSession(
        newSession: EditorSessionApi,
        documentId: Long,
        scrollX: Float = 0f,
        scrollY: Float = 0f,
    )

    /**
     * Forces a full layout/IME refresh after the bound session replaced its whole
     * document in place while keeping the same `session` and `documentId`.
     *
     * Restores the viewport to ([scrollX], [scrollY]) clamped to the new content and
     * restarts input. Fakes may keep the no-op default.
     */
    fun reloadDocument(
        scrollX: Float,
        scrollY: Float,
    ) = Unit
}
