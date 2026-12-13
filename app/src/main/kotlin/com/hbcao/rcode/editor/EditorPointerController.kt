package com.hbcao.rcode.editor

import android.graphics.Rect
import android.view.GestureDetector
import android.view.KeyEvent
import android.view.MotionEvent

/**
 * Pointer input of one editor view: touch, mouse, wheel, focus and the soft-keyboard
 * visibility check (T-0082, `backlog.md` §4.8).
 *
 * This is the single entry of the pointer chain. [onTouchEvent] dispatches a mouse
 * event before it looks at touches, gives a visible selection handle priority over the
 * scrollbar's wide touch strip, routes an active drag to the selection controller and
 * otherwise forwards the event to the [GestureDetector] that turns it into a tap, a
 * long press, a drag scroll or a fling. [onGenericMotionEvent] owns the wheel. The
 * focus, window-focus, attach, detach and input-suppression paths live here too,
 * because each of them decides whether the IME opens or closes.
 *
 * **Units**
 * - `x` / `y` of the `MotionEvent`s are **view-local pixels**, exactly as the platform
 *   delivers them: neither the scroll offsets nor the padding are subtracted, and no
 *   screen-coordinate conversion happens here.
 * - Wheel axis values are the raw platform axis values; [MouseInput.Wheel.consume]
 *   turns them into pixel deltas with `paint.lineHeight` for a vertical notch and
 *   `dp(MouseInput.HORIZONTAL_NOTCH_DP, host.density)` for a horizontal one.
 * - Byte offsets are UTF-8 (`EditorSessionApi`); `keyboardOpenAtWindowFocusLoss` and
 *   `inputSuppressed` are plain boolean flags with no unit.
 *
 * **Threading**
 * Main thread only, like every collaborator of [EditorViewHost]. `GestureDetector`,
 * `OverScroller` and `InputMethodManager` state are main-thread only. FFI is reached
 * only through [EditorViewHost.session] and the injected controllers, always
 * synchronously; this class creates no thread and no event may come back from another
 * one.
 *
 * **State ownership**
 * [EditorPointerState], [EditorSelectionInteractionState], [EditorInputState] and
 * [EditorPaintState] are created by the view and injected here. This controller writes
 * `pointer.mouseButton`, banks wheel fractions through
 * [EditorPointerState.mouseWheel] and calls [EditorPointerState.doubleTapDetector], writes
 * `sel.selectionDrag` / `dragFixedByte` / `dragTouchX` / `dragTouchY` /
 * `dragAutoScrollX` / `dragAutoScrollY` as the drag origin, and writes
 * `input.inputSuppressed` / `input.keyboardOpenAtWindowFocusLoss`. The scroller's
 * animation is started, advanced and clamped by [EditorScrollController]; this class
 * only stops it with `forceFinished(true)` when the pointer says so, and touches
 * `pointer.scrollBarDragAxis` only through the scroll controller. `input.keyboardShowCount`,
 * the reported hardware state and the rest of `sel` stay with the view (T-0083). It never
 * creates or replaces a holder and never caches [EditorViewHost.session].
 *
 * **Boundaries**
 * This file must not import `android.view.View`, must not refer to the editor view class
 * and must not hold a `SelectionMenu` / `PopupWindow`. Platform capabilities arrive only
 * through [EditorViewHost] ([EditorViewHost.viewContext], [EditorViewHost.widthPx] /
 * [EditorViewHost.heightPx], [EditorViewHost.paddingTopPx] /
 * [EditorViewHost.paddingBottomPx], [EditorViewHost.density],
 * [EditorViewHost.displayHeightPx], [EditorViewHost.focused],
 * [EditorViewHost.hasWindowFocus], [EditorViewHost.attachedToWindow],
 * [EditorViewHost.requestFocus], [EditorViewHost.clearFocus],
 * [EditorViewHost.invalidate], [EditorViewHost.postInvalidateOnAnimation],
 * [EditorViewHost.post], [EditorViewHost.performClick],
 * [EditorViewHost.showKeyboard], [EditorViewHost.getWindowVisibleDisplayFrame],
 * [EditorViewHost.session] and [EditorViewHost.inputHandler]) and through the injected
 * controllers. The observable side effects are unchanged: focus, the IME, the floating
 * menu, scrolling, the selection and the document caret.
 *
 * [finishComposition] and [resetHardwareState] are temporary seams (Q-T82-5): they are
 * the view's IME-composition and hardware-modifier resets, which move to
 * `EditorKeyInputController` in T-0083. Only those two call sites use them.
 */
internal class EditorPointerController(
    private val host: EditorViewHost,
    private val paint: EditorPaintState,
    private val sel: EditorSelectionInteractionState,
    private val pointer: EditorPointerState,
    private val input: EditorInputState,
    private val hitTester: EditorHitTester,
    private val scroll: EditorScrollController,
    private val selection: EditorSelectionController,
    private val clipboard: EditorClipboardController,
    /** Ends an IME composition before a pointer-driven caret move (T-0083 seam). */
    private val finishComposition: () -> Unit,
    /** Drops the bottom bar's hardware modifier/action mirror (T-0083 seam). */
    private val resetHardwareState: () -> Unit,
) {
    private val gestureDetector =
        GestureDetector(
            host.viewContext,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onDown(e: MotionEvent): Boolean = true

                override fun onSingleTapUp(e: MotionEvent): Boolean {
                    host.performClick()
                    // A tap is the only touch gesture that may focus the editor and open
                    // the IME; a drag must not (it would pop the keyboard up on scroll).
                    if (!host.focused) host.requestFocus()
                    host.showKeyboard()
                    clipboard.dismissSelectionMenu()
                    // Double taps are recognised from completed taps instead of an
                    // OnDoubleTapListener, which would swallow scrolling (T-0015).
                    if (pointer.doubleTapDetector.onTap(e.eventTime, e.x, e.y)) {
                        selection.handleDoubleTap(e.x, e.y)
                    } else {
                        selection.moveCaretTo(e.x, e.y)
                    }
                    return true
                }

                override fun onLongPress(e: MotionEvent) {
                    pointer.doubleTapDetector.reset()
                    selection.handleLongPress(e.x, e.y)
                }

                override fun onScroll(
                    e1: MotionEvent?,
                    e2: MotionEvent,
                    distanceX: Float,
                    distanceY: Float,
                ): Boolean {
                    // Content follows the finger: swiping up shows the lines below.
                    pointer.doubleTapDetector.reset()
                    clipboard.hideSelectionMenuForScroll()
                    scroll.scrollContentBy(distanceX, distanceY)
                    return true
                }

                override fun onFling(
                    e1: MotionEvent?,
                    e2: MotionEvent,
                    velocityX: Float,
                    velocityY: Float,
                ): Boolean {
                    if (e1 == null) return false
                    clipboard.hideSelectionMenuForScroll()
                    scroll.fling(velocityX, velocityY)
                    return true
                }
            },
        )

    init {
        // Use the detector only for single taps, drags and flings. `SimpleOnGestureListener`
        // also implements `OnDoubleTapListener`, so the constructor installs it; then a
        // quick second touch after a tap is treated as a double tap, ACTION_MOVE goes to
        // `onDoubleTapEvent` and scrolling is suppressed until the double-tap window
        // expires (tap-then-drag did not scroll). Double-tap word selection is therefore
        // recognised manually from completed taps (`DoubleTapDetector`), not by
        // reinstalling this listener.
        gestureDetector.setOnDoubleTapListener(null)
    }

    // region pointer events

    /**
     * Routes a touch or mouse [event]; `null` means "not handled, the view must call
     * `super`" (Q-T82-1).
     *
     * Every fallback sits at the end of its branch and does the same work the original
     * method did before its `super` call (the mouse release still forgets the pressed
     * button first), so the `?:` in the view is equivalent to the previous code.
     */
    fun onTouchEvent(event: MotionEvent): Boolean? {
        // A mouse is dispatched before the touch chain (T-0030): its buttons and drags must
        // not reach the gesture detector, where a right click would be taken as a tap that
        // moves the caret and opens the IME.
        if (MouseInput.isMouse(event.source, event.getToolType(0))) return handleMouseEvent(event)
        if (pointer.scrollBarDragAxis != SCROLLBAR_NONE) {
            scroll.handleScrollBarTouch(event)
            return true
        }
        // A visible teardrop beats the scrollbar's wide touch strip: the strip covers the
        // right edge and the bottom of the view, so a handle at either screen edge would
        // otherwise start a scrollbar drag instead of moving the caret/selection.
        if (event.actionMasked == MotionEvent.ACTION_DOWN &&
            selection.handleAt(event.x, event.y) == null &&
            scroll.beginScrollBarDrag(event.x, event.y)
        ) {
            clipboard.dismissSelectionMenu()
            return true
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                clipboard.dismissSelectionMenu()
                // Touching the editor stops an ongoing fling (S3). Focus and the IME wait for
                // `onSingleTapUp`: a drag starts with the same ACTION_DOWN and must not open
                // the keyboard.
                pointer.scroller.forceFinished(true)
                if (host.inputHandler.isComposing) {
                    // Keep the visible composing text, but do not scroll back to the caret:
                    // the user may be starting a drag (C6).
                    host.inputHandler.finishComposingText()
                    scroll.refreshViewport(followCaret = false)
                }
                // A handle wins over tap/drag/fling (T-0031): the finger must not scroll
                // or move the caret while a teardrop is being dragged.
                val handle = selection.handleAt(event.x, event.y)
                if (handle != null) {
                    selection.beginHandleDrag(handle, event.y)
                    return true
                }
            }

            MotionEvent.ACTION_MOVE -> {
                if (sel.selectionDrag != DRAG_NONE) {
                    selection.trackSelectionDrag(event.x, event.y)
                    return true
                }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (sel.selectionDrag != DRAG_NONE) {
                    selection.finishSelectionDrag()
                    return true
                }
            }
        }
        gestureDetector.onTouchEvent(event)
        // The drag ends here; a fling started by this same event reopens the menu from
        // `computeScroll` once the content settles (T-0031).
        if ((event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) &&
            pointer.scroller.isFinished
        ) {
            clipboard.showPendingSelectionMenu()
        }
        return true
    }

    /**
     * Mouse wheel scrolling (T-0030, Q-T30-6 / Q-T30-7); `null` means "not a wheel event,
     * the view must call `super`" (Q-T82-1).
     *
     * `ACTION_SCROLL` is only delivered here, never to [onTouchEvent], and carries the
     * movement as axis values. The wheel moves the viewport directly and never starts a
     * fling; it must also not move the caret or touch the document, so a scroll is never
     * an undo step.
     */
    fun onGenericMotionEvent(event: MotionEvent): Boolean? {
        if (!MouseInput.isMouse(event.source, event.getToolType(0)) ||
            event.actionMasked != MotionEvent.ACTION_SCROLL
        ) {
            return null
        }
        val delta =
            pointer.mouseWheel.consume(
                verticalAxis = event.getAxisValue(MotionEvent.AXIS_VSCROLL),
                horizontalAxis = event.getAxisValue(MotionEvent.AXIS_HSCROLL),
                shift = isShiftHeld(event),
                lineHeightPx = paint.lineHeight,
                horizontalNotchPx = dp(MouseInput.HORIZONTAL_NOTCH_DP, host.density),
            )
        if (!delta.isZero) {
            // A wheel turn is a deliberate scroll: stop a running fling and close a menu
            // that would otherwise hang over the text that just moved.
            pointer.scroller.forceFinished(true)
            clipboard.dismissSelectionMenu()
            scroll.scrollContentBy(delta.dx, delta.dy)
            host.postInvalidateOnAnimation()
        }
        // Always consumed: the editor owns the wheel even while a fraction of a notch is
        // still banked, so no parent view starts panning instead.
        return true
    }

    /**
     * Dispatches a mouse event that arrived through [onTouchEvent] (T-0030).
     *
     * The platform delivers `ACTION_DOWN` / `ACTION_UP` with `getButtonState()`, and on
     * some devices `ACTION_BUTTON_PRESS` / `ACTION_BUTTON_RELEASE` with
     * `getActionButton()` (Q-T30-1). The press is remembered so its release still ends
     * the drag even though a release no longer reports a pressed button. Buttons the
     * editor does not use (middle, side, hover-only moves) go to `super` instead of the
     * touch gesture chain — here a `null` return.
     */
    private fun handleMouseEvent(event: MotionEvent): Boolean? {
        val action = event.actionMasked
        val classified = MouseInput.buttonFor(event.buttonState, event.actionButton)
        val button = if (classified == MouseInput.Button.NONE) pointer.mouseButton else classified
        return when (action) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_BUTTON_PRESS ->
                when (button) {
                    MouseInput.Button.PRIMARY -> {
                        pointer.mouseButton = MouseInput.Button.PRIMARY
                        beginMousePress(event.x, event.y, isShiftHeld(event))
                        true
                    }

                    MouseInput.Button.SECONDARY -> {
                        pointer.mouseButton = MouseInput.Button.SECONDARY
                        showContextMenuAt(event.x, event.y)
                        true
                    }

                    MouseInput.Button.NONE -> null
                }

            MotionEvent.ACTION_MOVE -> {
                // A mouse drag extends the selection; a move without a press is hover
                // noise and must not be turned into a scroll or a caret move.
                if (sel.selectionDrag == DRAG_MOUSE) selection.trackSelectionDrag(event.x, event.y)
                true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_BUTTON_RELEASE, MotionEvent.ACTION_CANCEL -> {
                val pressed = pointer.mouseButton
                pointer.mouseButton = MouseInput.Button.NONE
                when {
                    // Q-T30-4: a mouse drag ends silently; only the right button opens
                    // the menu.
                    sel.selectionDrag == DRAG_MOUSE -> {
                        selection.finishSelectionDrag(showMenu = false)
                        true
                    }

                    pressed != MouseInput.Button.NONE -> true
                    else -> null
                }
            }

            else -> null
        }
    }

    /** `true` when a physical Shift is held for this pointer event (Q-T30-3 / Q-T30-7). */
    private fun isShiftHeld(event: MotionEvent): Boolean = event.metaState and KeyEvent.META_SHIFT_ON != 0

    /**
     * Left button pressed: focus, place the caret and start the drag selection.
     *
     * Q-T30-2 keeps the current behaviour for the IME: a left click still focuses the
     * editor and opens the soft keyboard, like a tap. Q-T30-3 anchors the drag at the
     * pressed character (not at the old caret); `Shift` instead extends from the current
     * selection end, and a drag after `Shift` keeps that anchor.
     */
    private fun beginMousePress(
        x: Float,
        y: Float,
        shift: Boolean,
    ) {
        host.performClick()
        if (!host.focused) host.requestFocus()
        host.showKeyboard()
        clipboard.dismissSelectionMenu()
        pointer.scroller.forceFinished(true)
        // A mouse click is not a tap: it must not complete a double tap that a previous
        // touch tap started, and it must not inherit an edge auto-scroll still queued.
        pointer.doubleTapDetector.reset()
        selection.stopEdgeAutoScroll()
        if (host.inputHandler.isComposing) {
            host.inputHandler.finishComposingText()
            scroll.refreshViewport(followCaret = false)
        }
        val byte = hitTester.byteOffsetAt(x, y) ?: return
        val anchor = if (shift) selection.anchorForExtension() else byte
        if (shift) host.session.setSelection(anchor, byte) else host.session.moveCursor(byte)
        selection.syncFromSession()
        sel.dragFixedByte = anchor
        sel.dragTouchX = x
        sel.dragTouchY = y
        sel.dragAutoScrollX = 0
        sel.dragAutoScrollY = 0
        sel.selectionDrag = DRAG_MOUSE
        selection.refreshSelectionVisual(followCaret = true)
        selection.notifySelectionChanged()
    }

    /**
     * Right button: show the context menu at the pointer (T-0030, Q-T30-5).
     *
     * A point inside the current selection keeps it (so Copy acts on the visible block);
     * any other point first collapses the selection here. The menu is shown either way —
     * with nothing selected Copy/Cut are disabled and only Paste stays available. Unlike
     * a left click this never focuses the editor, opens the IME or starts a drag.
     */
    private fun showContextMenuAt(
        x: Float,
        y: Float,
    ) {
        if (host.widthPx <= 0 || host.heightPx <= 0 || !host.attachedToWindow) return
        pointer.scroller.forceFinished(true)
        val byte = hitTester.byteOffsetAt(x, y)
        if (byte != null && !isInsideSelection(byte)) {
            finishComposition()
            host.session.moveCursor(byte)
            selection.syncFromSession()
            selection.refreshSelectionVisual(followCaret = false)
        }
        // Read the selection from the session: a right click on the selection keeps it,
        // and the menu must reflect the current state either way.
        selection.notifySelectionChanged()
        val copyEnabled = !sel.selection.isEmpty
        clipboard.showContextMenuAt(x, y, copyEnabled)
    }

    /** `true` when [byte] lies inside the current, non-empty selection. */
    private fun isInsideSelection(byte: Int): Boolean {
        val state = host.session.selection()
        return !state.isEmpty && byte in state.startByte..state.endByte
    }

    // endregion

    // region focus, attach, suppression

    /** Focus change: opens the IME on gain, closes the menu and the bar mirror on loss. */
    fun onFocusChanged(
        gainFocus: Boolean,
        direction: Int,
        previouslyFocusedRect: Rect?,
    ) {
        if (gainFocus) {
            host.showKeyboard()
        } else {
            clipboard.dismissSelectionMenu()
            resetHardwareState()
        }
        // The caret handle only exists while focused (Q-T31-1).
        selection.rebuildSelectionVisuals()
        host.invalidate()
    }

    /**
     * Drops or returns keyboard input for a covering page (T-0049, ADR-0008 §2).
     *
     * Releasing the flag restores focus without opening the IME: the settings page is
     * entered from the More menu, which hid the keyboard on purpose (Q-T15-3); the next
     * tap on the text brings it back.
     */
    fun setInputSuppressed(suppressed: Boolean) {
        if (suppressed == input.inputSuppressed) return
        if (!suppressed) {
            // Keep the flag set across `requestFocus`, so `onFocusChanged` cannot pop
            // the IME over the editor the user is coming back to.
            if (!host.focused) host.requestFocus()
            input.inputSuppressed = false
            return
        }
        input.inputSuppressed = true
        if (host.focused) host.clearFocus()
        clipboard.dismissSelectionMenu()
        resetHardwareState()
    }

    /** Window focus: remembers an open IME on loss and restores it once on the next gain. */
    fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        if (hasWindowFocus) {
            // Consume the flag: a second focus gain with no loss in between must not
            // reopen a keyboard the user has closed meanwhile.
            val restoreKeyboard = input.keyboardOpenAtWindowFocusLoss
            input.keyboardOpenAtWindowFocusLoss = false
            if (restoreKeyboard) host.showKeyboard()
        } else {
            input.keyboardOpenAtWindowFocusLoss = isKeyboardVisible()
        }
    }

    /** `true` when the soft keyboard currently covers the bottom of the window. */
    private fun isKeyboardVisible(): Boolean {
        val frame = Rect()
        host.getWindowVisibleDisplayFrame(frame)
        return ImeVisibility.isVisible(host.displayHeightPx, frame.bottom)
    }

    /** A re-created view (rotation) takes focus and opens the IME unless input is suppressed. */
    fun onAttachedToWindow() {
        host.post {
            // A re-created view (rotation) must not steal focus back from the overlay.
            if (input.inputSuppressed) return@post
            if (!host.focused) host.requestFocus()
            host.showKeyboard()
        }
    }

    /** Detach: no menu, no edge auto-scroll and no mouse button can survive it. */
    fun onDetachedFromWindow() {
        clipboard.dismissSelectionMenu()
        selection.stopEdgeAutoScroll()
        pointer.mouseButton = MouseInput.Button.NONE
        resetHardwareState()
    }

    // endregion
}
