package com.hbcao.rcode.editor

import android.content.Context
import android.graphics.Rect
import com.hbcao.rcode.state.ActionBarItemId

/**
 * Narrow seam between the editor's controllers and the Android canvas that hosts them
 * (T-0075).
 *
 * Every behaviour that is still on [EditorView] today talks to the platform through
 * `View` primitives (`width`, `padding*`, `post*`, `invalidate`, `requestFocus`, the
 * soft keyboard, the window visible frame) and reports back through the six callbacks
 * that `EditorView` receives from `MainScreen`. Controllers extracted from T-0076
 * onward depend on this interface instead, so they can run against a fake in JVM tests
 * and never need to know that an `EditorView` exists.
 *
 * **`View` should not leak past this seam (convention, not enforced by the compiler).**
 * Controllers take an [EditorViewHost], never a `View` or `EditorView`; a controller
 * that needs a platform operation asks for a named member here. That is also why
 * [viewContext] replaces `View.getContext()` and [showKeyboard] hides
 * `InputMethodManager`: a `Context` is only a handle for `Toast` / `ViewConfiguration`,
 * not a way back to the view hierarchy.
 *
 * Known exceptions that predate this seam and stay as they are: `SelectionMenu` takes
 * its `anchor: View` directly, and that anchor is still the `EditorView` (T-0081
 * Q-T81-1): the view constructs the menu with `anchor = this` and injects it into
 * `EditorClipboardController`, which only calls `show` / `dismiss` / `isShowing` and
 * so never needs a `View` itself. `EditorViewConstants.kt`'s `View.dp` extension and the
 * `EditorView` test hook `selectionMenuRootViewForTest()` mention `View` for the same
 * reason.
 *
 * ### Units
 *
 * - Every member ending in `Px` ([widthPx], [heightPx], [paddingLeftPx] …) is a raw
 *   device-pixel value, exactly like the corresponding `View` getter (no dp rounding).
 * - [density] is the display density multiplier (`px = dp * density`) and [spToPx] is
 *   the scale-independent one (`px = sp * scaledDensity`, via
 *   `TypedValue.applyDimension`); they are the only two conversions this interface
 *   exposes (T-0084).
 * - The pixel offsets, byte offsets and text sizes that are not part of this interface
 *   keep the units of the code that owns them ([EditorLayoutState] and the Rust
 *   session); nothing here changes them.
 *
 * ### Threading
 *
 * All members — reads, callbacks and scheduled [Runnable]s — are **main thread
 * only**. They forward to `View` and to the bound [EditorSessionApi], neither of which
 * is thread-safe ([EditorSessionApi] calls are synchronous FFI). A controller that
 * needs to do background work (document decoding, highlight rebuilding) must hand the
 * result back to the main thread before touching this host.
 *
 * ### Lifetime
 *
 * [session] and [inputHandler] belong to the document/tab that is currently bound: a
 * tab switch replaces both (T-0037/T-0084). They are **read-only** here. The only write
 * path is `EditorDocumentBinder.rebindSession`, which swaps them as a pair and commits
 * any composition on the old session first. A controller must read them on each use and
 * must not cache them across a hand-over.
 */
interface EditorViewHost {
    /** Width of the host in pixels (`View.getWidth()`); `0` before the first layout. */
    val widthPx: Int

    /** Height of the host in pixels (`View.getHeight()`); `0` before the first layout. */
    val heightPx: Int

    /** Left padding in pixels; the text area starts at the layout's `textOriginX`, not here. */
    val paddingLeftPx: Int

    /** Top padding in pixels; edge auto-scroll measures against `paddingTopPx + edge`. */
    val paddingTopPx: Int

    /** Right padding in pixels. */
    val paddingRightPx: Int

    /** Bottom padding in pixels. */
    val paddingBottomPx: Int

    /** Display density multiplier (`px = dp * density`). */
    val density: Float

    /**
     * Height of the whole display in pixels (`DisplayMetrics.heightPixels`).
     *
     * Besides [heightPx] the host needs it to compare against the window visible frame
     * and tell whether the soft keyboard covers the bottom of the window (T-0082).
     */
    val displayHeightPx: Int

    /**
     * A `Context` for platform services that are not view-shaped — `Toast` and
     * `ViewConfiguration`.
     *
     * It is deliberately **not** a `View`: a controller must not reach the view
     * hierarchy, focus it, or add/remove children through it.
     */
    val viewContext: Context

    /**
     * `true` while the host holds Android focus (caret handle and IME are tied to it).
     *
     * Same value as `View.isFocused`: the name cannot be `isFocused` here, because a
     * Kotlin property with that name would collide with the final `View.isFocused()`
     * JVM method (T-0075).
     */
    val focused: Boolean

    /** `true` while the host's window has focus (used to restore a keyboard that was open). */
    val hasWindowFocus: Boolean

    /**
     * `true` once the host is attached to a window; geometry is meaningless before that.
     *
     * Same value as `View.isAttachedToWindow`, renamed for the same JVM-collision reason
     * as [focused].
     */
    val attachedToWindow: Boolean

    /**
     * Asks the platform for focus.
     *
     * Returns the platform's answer (`View.requestFocus`); true when focus was granted.
     * The interface cannot declare this as `Unit`: a Kotlin `Unit` member clashes with
     * the inherited `boolean View.requestFocus()` (T-0075).
     */
    fun requestFocus(): Boolean

    /** Drops focus (used when a covering page must not receive hardware shortcuts). */
    fun clearFocus()

    /** Schedules a redraw of the host on the next frame. */
    fun invalidate()

    /** Schedules a redraw for the next animation frame (used from gesture callbacks). */
    fun postInvalidateOnAnimation()

    /** Runs [action] on the next animation frame (edge auto-scroll). */
    fun postOnAnimation(action: Runnable)

    /**
     * Posts [action] to the host's message queue.
     *
     * Returns `true` when the runnable was enqueued (`View.post`), `false` when the
     * host is not attached to a window yet.
     */
    fun post(action: Runnable): Boolean

    /**
     * Posts [action] to run after [delayMillis] milliseconds (`View.postDelayed`).
     *
     * Returns `true` when the runnable was enqueued (`View.postDelayed`).
     */
    fun postDelayed(
        action: Runnable,
        delayMillis: Long,
    ): Boolean

    /**
     * Cancels a pending [post] / [postOnAnimation] / [postDelayed] of [action].
     *
     * Returns `true` when the runnable was removed (`View.removeCallbacks`).
     */
    fun removeCallbacks(action: Runnable): Boolean

    /**
     * Opens the soft keyboard for the host if it is focused and input is not suppressed.
     *
     * The `InputMethodManager` stays inside the view: a controller only decides *when*
     * the keyboard should appear, never *how* it is requested.
     */
    fun showKeyboard()

    /**
     * Reports the caret and the selected range to the IME
     * (`InputMethodManager.updateSelection`) in UTF-16 code units (T-0080).
     *
     * The manager needs the `View`, so the call stays inside the host; a controller only
     * decides *when* the IME must be told.
     */
    fun updateImeSelection(
        startUtf16: Int,
        endUtf16: Int,
    )

    /**
     * Asks the IME to forget its cached text and query the host again
     * (`InputMethodManager.restartInput`).
     *
     * Used by `EditorDocumentBinder.onDocumentOpened` after the session and the document
     * changed (T-0084): the composing range, the surrounding text and the selection all
     * became stale, so the IME must read them from the new session.
     */
    fun restartInput()

    /**
     * Sets the host's own background colour (a raw ARGB `Int`, as
     * `View.setBackgroundColor` takes it).
     *
     * Only the theme switch uses it (`EditorAppearance.setColors`, T-0084); it never
     * touches the paints or the document.
     */
    fun setHostBackgroundColor(color: Int)

    /**
     * Converts a scale-independent pixel size to raw device pixels
     * (`TypedValue.applyDimension(COMPLEX_UNIT_SP, …)`), the same value `View.sp` returns.
     *
     * Body and gutter font sizes are sp values; the paints need pixels (T-0084).
     */
    fun spToPx(value: Float): Float

    /**
     * Writes the visible window frame into [outRect] in screen coordinates
     * (`View.getWindowVisibleDisplayFrame`); used to detect a covering soft keyboard.
     */
    fun getWindowVisibleDisplayFrame(outRect: Rect)

    /** Plays the platform click feedback for a completed tap (`View.performClick`). */
    fun performClick(): Boolean

    /** Session of the document/tab currently bound; changes only via `rebindSession`. */
    val session: EditorSessionApi

    /** IME bridge for [session]; replaced together with it, never on its own. */
    val inputHandler: EditorInputHandler

    /** New document version after every edit, open or undo/redo (bumps the layout cache). */
    val onVersionChanged: (Long) -> Unit

    /** Ctrl+S from a hardware keyboard (T-0013). */
    val onSaveRequested: () -> Unit

    /** IME or hardware-key input happened; the bottom bar releases Ctrl (Q-T28-7). */
    val onEditorInteraction: () -> Unit

    /** Physical Ctrl/Shift went down or up; the bottom bar mirrors it visually (Q-T29-5). */
    val onHardwareModifiersChanged: (ctrl: Boolean, shift: Boolean) -> Unit

    /** A non-modifier hardware key the bottom bar also has as a button went down/up (T-0033). */
    val onHardwareActionChanged: (ActionBarItemId?) -> Unit

    /** Asks for a new soft-wrap width in display columns (T-0034, ADR-0003 §5); `0` is off. */
    val onWrapColumnsRequested: (Int) -> Unit
}
