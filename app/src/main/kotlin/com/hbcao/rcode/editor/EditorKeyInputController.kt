package com.hbcao.rcode.editor

import android.util.Log
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import com.hbcao.rcode.state.ActionBarItemId

/**
 * Keyboard and IME input of one editor view: the `InputConnection` bridge, the hardware
 * key dispatcher and its shortcuts, the bottom-bar modifier/action mirror and the
 * bottom-bar text and caret actions (T-0083, `backlog.md` §4.8).
 *
 * This is the single entry of every keyboard input. The platform's `InputConnection`
 * callbacks arrive through one-line delegations, `onKeyDown` / `onKeyUp` and the IME's
 * forwarded keys all end in [handleHardwareKey], and the bottom-bar buttons call the
 * `*BarAction` methods; the two chains share [performKeyCommand] / [performEditorKey] and
 * [finishBarAction]'s refresh path. The soft-keyboard requests themselves
 * (`showKeyboard`, `updateImeSelection`, `onCheckIsTextEditor`) stay on the host.
 *
 * **Units**
 * - IME text lengths, the offsets of [setSelectionFromIme] and the arguments of both
 *   `deleteSurroundingText` variants are **UTF-16 code units**, the platform's own unit;
 *   [commitText]'s `newCursorPosition` follows the Android convention (`1` = after the
 *   committed text, `0` = before it).
 * - The offsets handed to [EditorSessionApi] are **UTF-8 byte offsets**; `deltaChars`
 *   counts characters and `deltaLines` counts lines.
 * - Context copies are clamped by [MAX_CONTEXT_UNITS] and the caret-relative walk by
 *   [MAX_SELECTION_UTF16_WINDOW].
 * - No pixel value enters or leaves this file: the vertical caret move forwards the
 *   caret's content x to the layout controller, which owns the pixel semantics.
 *
 * **Threading**
 * Main thread only, like every collaborator of [EditorViewHost]. `InputMethodManager`
 * calls stay inside the host ([EditorViewHost.updateImeSelection],
 * [EditorViewHost.showKeyboard]); the FFI is reached only through
 * [EditorViewHost.session] and [EditorViewHost.inputHandler], always synchronously. This
 * class creates no thread and no `KeyEvent` may come back from another one.
 *
 * **State ownership**
 * [EditorLayoutState] and [EditorInputState] are created by the view and injected here.
 * This controller writes `input.reportedCtrl`, `input.reportedShift` and
 * `input.reportedBarKeyCode` (the de-duplication state of the bottom-bar mirror) and
 * reads `input.inputSuppressed`; it never writes `input.keyboardShowCount`,
 * `input.keyboardOpenAtWindowFocusLoss` (the pointer controller owns those) or
 * `input.inputHandler` itself. From [EditorLayoutState] it only reads
 * `softWrapEnabled`, `softTabs`, `requestedTabWidth`, `caretRect` and
 * `visualRowCount`. It creates or replaces no holder and never caches
 * [EditorViewHost.session] / [EditorViewHost.inputHandler]: a tab hand-over swaps both.
 *
 * **Boundaries**
 * This file must not import `android.view.View`, `InputMethodManager`, the
 * `InputConnection` subclass or the editor view class. Platform capabilities arrive only
 * through [EditorViewHost] ([EditorViewHost.session], [EditorViewHost.inputHandler],
 * [EditorViewHost.onEditorInteraction], [EditorViewHost.onSaveRequested],
 * [EditorViewHost.onHardwareModifiersChanged],
 * [EditorViewHost.onHardwareActionChanged]) and through the injected controllers. The
 * observable side effects are unchanged: document edits, composition state, caret and
 * selection, the viewport refresh, menu dismissal, the bottom-bar Ctrl and button
 * highlights, and the unhandled-key [Log.d].
 */
internal class EditorKeyInputController(
    private val host: EditorViewHost,
    private val layout: EditorLayoutState,
    private val input: EditorInputState,
    private val geometry: EditorLayoutController,
    private val scroll: EditorScrollController,
    private val selection: EditorSelectionController,
    private val clipboard: EditorClipboardController,
) {
    /** Fills the IME attributes of `InputConnection.onCreateInputConnection` (Q-T83-3). */
    fun configureEditorInfo(outAttrs: EditorInfo) {
        outAttrs.inputType = EditorInfo.TYPE_CLASS_TEXT or EditorInfo.TYPE_TEXT_FLAG_MULTI_LINE
        outAttrs.imeOptions = EditorInfo.IME_ACTION_NONE or EditorInfo.IME_FLAG_NO_FULLSCREEN
        val (start, end) = selection.selectionUtf16()
        outAttrs.initialSelStart = start
        outAttrs.initialSelEnd = end
    }

    /** Applies `InputConnection.commitText` to the document (replaces a selection). */
    fun commitText(
        text: String,
        newCursorPosition: Int,
    ) {
        host.onEditorInteraction()
        host.inputHandler.commitText(text, newCursorPosition)
        scroll.refreshViewport()
        selection.notifySelectionChanged()
        clipboard.dismissSelectionMenu()
    }

    /** Applies `InputConnection.setComposingText` to the document (replaces a selection). */
    fun setComposingText(
        text: String,
        newCursorPosition: Int,
    ) {
        host.onEditorInteraction()
        host.inputHandler.setComposingText(text, newCursorPosition)
        scroll.refreshViewport()
        clipboard.dismissSelectionMenu()
    }

    /** Ends composing without changing text. */
    fun finishComposingText() {
        host.inputHandler.finishComposingText()
        scroll.refreshViewport()
    }

    /** Applies `InputConnection.deleteSurroundingText` in UTF-16 code units. */
    fun deleteSurroundingText(
        beforeUtf16Units: Int,
        afterUtf16Units: Int,
    ) {
        host.onEditorInteraction()
        host.inputHandler.deleteSurroundingText(beforeUtf16Units, afterUtf16Units)
        scroll.refreshViewport()
        selection.notifySelectionChanged()
    }

    fun deleteSurroundingTextInCodePoints(
        beforeCodePoints: Int,
        afterCodePoints: Int,
    ) {
        host.onEditorInteraction()
        host.inputHandler.deleteSurroundingTextInCodePoints(beforeCodePoints, afterCodePoints)
        scroll.refreshViewport()
        selection.notifySelectionChanged()
    }

    fun textBeforeCursor(maxUtf16Units: Int): CharSequence = host.session.contextBeforeCursor(maxUtf16Units.coerceIn(0, MAX_CONTEXT_UNITS))

    fun textAfterCursor(maxUtf16Units: Int): CharSequence = host.session.contextAfterCursor(maxUtf16Units.coerceIn(0, MAX_CONTEXT_UNITS))

    /**
     * `InputConnection.getSelectedText`: `null` when nothing is selected or when the
     * selection exceeds the 1 MiB copy cap (Q-T31-6).
     */
    fun selectedTextForIme(): CharSequence? {
        val state = host.session.selection()
        if (state.isEmpty || state.byteCount > EditorSelectionState.MAX_SELECTED_TEXT_BYTES) return null
        return host.session.selectedText(EditorSelectionState.MAX_SELECTED_TEXT_BYTES).ifEmpty { null }
    }

    /**
     * `InputConnection.setSelection` in UTF-16 code units. Offsets are mapped to
     * bytes relative to the caret, so the IME never needs the full document text.
     */
    fun setSelectionFromIme(
        start: Int,
        end: Int,
    ): Boolean {
        if (host.inputHandler.isComposing) host.inputHandler.finishComposingText()
        val anchor = byteOffsetForUtf16(start)
        val focus = byteOffsetForUtf16(end)
        host.session.setSelection(anchor, focus)
        clipboard.dismissSelectionMenu()
        // Reload the snapshot: the caret and selection changed without a version bump.
        scroll.refreshViewport()
        selection.notifySelectionChanged()
        return true
    }

    /**
     * Byte offset of a UTF-16 document offset, computed from the caret.
     *
     * Walking at most [MAX_SELECTION_UTF16_WINDOW] units keeps a huge IME request
     * from copying the document; farther offsets clamp to that window (known limit).
     */
    fun byteOffsetForUtf16(utf16Offset: Int): Int {
        val caretUtf16 = host.session.cursorUtf16Offset()
        val caretByte = host.session.cursor().byteOffset
        if (utf16Offset == caretUtf16) return caretByte
        return if (utf16Offset > caretUtf16) {
            val window = (utf16Offset - caretUtf16).coerceAtMost(MAX_SELECTION_UTF16_WINDOW)
            caretByte + Utf8Offsets.utf8Length(host.session.contextAfterCursor(window))
        } else {
            val window = (caretUtf16 - utf16Offset).coerceAtMost(MAX_SELECTION_UTF16_WINDOW)
            (caretByte - Utf8Offsets.utf8Length(host.session.contextBeforeCursor(window))).coerceAtLeast(0)
        }
    }

    /**
     * `InputConnection.sendKeyEvent`: the IME can forward hardware keys (Gboard does
     * this for a Bluetooth keyboard), so this path must use the same dispatcher as
     * `onKeyDown` or letters would be dropped (T-0029).
     */
    fun handleImeKeyEvent(event: KeyEvent): Boolean = handleHardwareKey(event, viaIme = true)

    /** Hardware key press; the host adds its own `super.onKeyDown` fallback (Q-T83-2). */
    fun onKeyDown(event: KeyEvent): Boolean = handleHardwareKey(event, viaIme = false)

    /** Hardware key release; the host adds its own `super.onKeyUp` fallback (Q-T83-2). */
    fun onKeyUp(event: KeyEvent): Boolean = handleHardwareKey(event, viaIme = false)

    private fun performEditorKey(keyCode: Int): Boolean {
        if (isArrowKey(keyCode) && host.inputHandler.isComposing) {
            // Moving away from the composing span ends the IME composition, so the
            // next input starts a new undo group.
            host.inputHandler.finishComposingText()
        }
        val handled =
            when (keyCode) {
                KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                    host.inputHandler.commitText("\n", 1)
                    true
                }

                KeyEvent.KEYCODE_DEL -> {
                    host.inputHandler.deleteBackward()
                    true
                }

                KeyEvent.KEYCODE_FORWARD_DEL -> {
                    host.inputHandler.deleteForward()
                    true
                }

                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    host.inputHandler.moveHorizontal(-1)
                    true
                }

                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    host.inputHandler.moveHorizontal(1)
                    true
                }

                KeyEvent.KEYCODE_DPAD_UP -> {
                    if (layout.softWrapEnabled) moveCaretVertically(-1, extend = false) else host.inputHandler.moveVertical(-1)
                    true
                }

                KeyEvent.KEYCODE_DPAD_DOWN -> {
                    if (layout.softWrapEnabled) moveCaretVertically(1, extend = false) else host.inputHandler.moveVertical(1)
                    true
                }

                else -> false
            }
        if (handled) {
            host.onEditorInteraction()
            clipboard.dismissSelectionMenu()
            scroll.refreshViewport()
            selection.notifySelectionChanged()
        }
        return handled
    }

    private fun isArrowKey(keyCode: Int): Boolean =
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_DPAD_DOWN,
            -> true

            else -> false
        }

    private fun isEditorKey(keyCode: Int): Boolean =
        when (keyCode) {
            KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_NUMPAD_ENTER,
            KeyEvent.KEYCODE_DEL,
            KeyEvent.KEYCODE_FORWARD_DEL,
            KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_DPAD_DOWN,
            -> true

            else -> false
        }

    /**
     * Single dispatcher for hardware keys, whichever way they arrive (T-0029).
     *
     * A physical keyboard usually reaches `onKeyDown`, but an active IME may consume
     * the keys first and forward them through `InputConnection.sendKeyEvent`; before
     * this unified path, only the keys that `performEditorKey` knew worked in that
     * case and letters/symbols disappeared.
     */
    private fun handleHardwareKey(
        event: KeyEvent,
        viaIme: Boolean,
    ): Boolean {
        // T-0049: a covering page owns the input; never edit the hidden document.
        if (input.inputSuppressed) return false
        reportHardwareModifiers(event)
        val command = EditorKeyCommands.commandFor(strokeOf(event))
        if (event.action == KeyEvent.ACTION_DOWN) {
            if (command != null) {
                // Q-T29-4: movement and text repeat while held; shortcuts run once.
                if (event.repeatCount == 0 || command.repeatable) performKeyCommand(command)
                reportHardwareAction(event.keyCode, EditorKeyCommands.barItemFor(command))
                return true
            }
            if (performEditorKey(event.keyCode)) {
                reportHardwareAction(event.keyCode, EditorKeyCommands.barItemForKeyCode(event.keyCode))
                return true
            }
            // Never swallowed silently: this line is what tells a dropped-key bug
            // (e.g. an unknown key map) apart from a key the platform handles.
            Log.d(
                LOG_TAG,
                "unhandled key: keyCode=${event.keyCode} meta=${event.metaState} " +
                    "unicode=${event.getUnicodeChar(event.metaState)} fromIme=$viaIme",
            )
            return false
        }
        // The matching release ends the bottom-bar highlight (T-0033) and consumes the
        // release of every key whose press was consumed, so keyboards never see an
        // unbalanced pair (the command is not executed again here).
        releaseHardwareAction(event.keyCode)
        return command != null || isEditorKey(event.keyCode)
    }

    /** Platform-neutral view of [event] for [EditorKeyCommands] (T-0029). */
    private fun strokeOf(event: KeyEvent) =
        EditorKeyStroke(
            keyCode = event.keyCode,
            ctrl = event.isCtrlPressed,
            shift = event.isShiftPressed,
            alt = event.isAltPressed,
            meta = event.isMetaPressed,
            unicodeChar = event.getUnicodeChar(event.metaState),
            repeatCount = event.repeatCount,
        )

    /**
     * Runs a hardware-keyboard command (T-0029). Commands share the bottom bar's
     * refresh path: the Rust session stays authoritative, cursor-only changes do
     * not touch the document version, and input releases the bottom-bar Ctrl.
     */
    private fun performKeyCommand(command: EditorKeyCommand) {
        when (command) {
            is EditorKeyCommand.InsertText -> commitText(command.text, 1)

            EditorKeyCommand.Tab -> commitText(tabText(), 1)

            EditorKeyCommand.Save -> host.onSaveRequested()

            EditorKeyCommand.Undo,
            EditorKeyCommand.Redo,
            -> {
                finishComposingForCaretMove()
                val changed =
                    if (command == EditorKeyCommand.Undo) host.session.undo() != null else host.session.redo() != null
                // A no-op undo/redo must not reload the viewport (K3).
                if (changed) finishBarAction(editorInteraction = true) else host.onEditorInteraction()
            }

            EditorKeyCommand.Copy -> {
                host.onEditorInteraction()
                clipboard.copySelection(deleteAfterCopy = false)
            }

            EditorKeyCommand.Cut -> {
                host.onEditorInteraction()
                clipboard.copySelection(deleteAfterCopy = true)
            }

            EditorKeyCommand.Paste -> {
                host.onEditorInteraction()
                clipboard.pasteFromClipboard()
            }

            EditorKeyCommand.SelectAll -> {
                finishComposingForCaretMove()
                // K5: one byte-length query, never the document text.
                host.session.setSelection(0, host.session.byteLength())
                finishBarAction(editorInteraction = true)
            }

            is EditorKeyCommand.MoveHorizontal -> extendCaretBy { host.session.moveCursorHorizontal(command.delta) }

            is EditorKeyCommand.MoveVertical ->
                if (layout.softWrapEnabled) {
                    moveCaretVertically(command.deltaLines, command.extend)
                } else {
                    extendCaretBy { host.session.moveCursorVertical(command.deltaLines) }
                }

            is EditorKeyCommand.GoToLineEdge -> {
                moveCaretToTarget(command.extend) {
                    host.session.lineEdgeOffset(host.session.cursor().byteOffset, command.edge)
                }
            }

            is EditorKeyCommand.GoToDocumentEdge -> {
                moveCaretToTarget(command.extend) {
                    if (command.toEnd) host.session.byteLength() else 0
                }
            }
        }
    }

    /** `Shift+arrow`: keeps the current anchor and moves the focus (K9). */
    private fun extendCaretBy(move: () -> Unit) {
        finishComposingForCaretMove()
        val anchor = selection.anchorForExtension()
        move()
        host.session.setSelection(anchor, host.session.cursor().byteOffset)
        finishBarAction(editorInteraction = true)
    }

    /** `HOME`/`END` and their document variants, with or without `Shift` (K6–K8). */
    private fun moveCaretToTarget(
        extend: Boolean,
        target: () -> Int,
    ) {
        finishComposingForCaretMove()
        val anchor = if (extend) selection.anchorForExtension() else 0
        val offset = target()
        if (extend) host.session.setSelection(anchor, offset) else host.session.moveCursor(offset)
        finishBarAction(editorInteraction = true)
    }

    /** K11: a caret move or edit ends an IME composition first. */
    fun finishComposingForCaretMove() {
        if (host.inputHandler.isComposing) host.inputHandler.finishComposingText()
    }

    private fun reportHardwareModifiers(event: KeyEvent) {
        val ctrl = event.isCtrlPressed
        val shift = event.isShiftPressed
        if (ctrl == input.reportedCtrl && shift == input.reportedShift) return
        input.reportedCtrl = ctrl
        input.reportedShift = shift
        host.onHardwareModifiersChanged(ctrl, shift)
    }

    /** Focus loss / detach: nothing can still be held, so stop lighting the bar. */
    fun resetHardwareModifiers() {
        resetHardwareAction()
        if (!input.reportedCtrl && !input.reportedShift) return
        input.reportedCtrl = false
        input.reportedShift = false
        host.onHardwareModifiersChanged(false, false)
    }

    /**
     * Lights [item] for [keyCode] (T-0033). Unmapped keys leave the current
     * highlight alone: a still-held arrow followed by a letter keeps the arrow lit.
     */
    private fun reportHardwareAction(
        keyCode: Int,
        item: ActionBarItemId?,
    ) {
        if (item == null) return
        input.reportedBarKeyCode = keyCode
        host.onHardwareActionChanged(item)
    }

    private fun releaseHardwareAction(keyCode: Int) {
        if (input.reportedBarKeyCode != keyCode) return
        input.reportedBarKeyCode = null
        host.onHardwareActionChanged(null)
    }

    /** Focus loss / detach: nothing can still be held, so stop lighting the bar. */
    private fun resetHardwareAction() {
        if (input.reportedBarKeyCode == null) return
        input.reportedBarKeyCode = null
        host.onHardwareActionChanged(null)
    }

    /** Bottom-bar Undo: one undo group, then a full refresh (T-0028, E1). */
    fun undoBarAction(): Boolean {
        if (host.session.undo() == null) return false
        finishBarAction(editorInteraction = false)
        return true
    }

    /** Bottom-bar Redo: one redo group, then a full refresh (T-0028, E1). */
    fun redoBarAction(): Boolean {
        if (host.session.redo() == null) return false
        finishBarAction(editorInteraction = false)
        return true
    }

    /** Bottom-bar arrow: collapses a selection, then moves by [deltaChars] characters. */
    fun moveCaretHorizontalBarAction(deltaChars: Int) {
        host.inputHandler.moveHorizontal(deltaChars)
        finishBarAction(editorInteraction = true)
    }

    /** Bottom-bar arrow: collapses a selection, then moves by [deltaLines] rows. */
    fun moveCaretVerticalBarAction(deltaLines: Int) {
        if (layout.softWrapEnabled) {
            moveCaretVertically(deltaLines, extend = false)
            finishBarAction(editorInteraction = true)
            return
        }
        host.inputHandler.moveVertical(deltaLines)
        finishBarAction(editorInteraction = true)
    }

    /**
     * Moves the caret by [deltaRows] visual rows, keeping the caret's x (Q-T34-3).
     *
     * The target row is resolved through the Rust index, so a wrapped line maps to the
     * segment the user actually sees; a target segment narrower than the caret's x puts
     * the caret at its end. With [extend] the selection anchor stays fixed.
     */
    private fun moveCaretVertically(
        deltaRows: Int,
        extend: Boolean,
    ) {
        if (deltaRows == 0) return
        finishComposingForCaretMove()
        val caret = geometry.caretRow() ?: return
        val targetRow = (caret + deltaRows).coerceIn(0, (layout.visualRowCount - 1).coerceAtLeast(0))
        if (targetRow == caret) {
            finishBarAction(editorInteraction = true)
            return
        }
        val caretX = layout.caretRect?.left ?: geometry.textOriginX()
        val location = host.session.lineAtVisualRow(targetRow)
        val line = geometry.sliceForLine(location.line) ?: return
        val (base, segments) = geometry.segmentsFrom(line, location.segment)
        val segment = segments.getOrNull((location.segment - base).coerceAtLeast(0)) ?: return
        val layout = geometry.segmentLayout(line, segment)
        val indexInSegment = layout.textIndexForX(caretX - geometry.textOriginX())
        val utf16 = segment.startUtf16 + indexInSegment
        val byte = line.startByte + Utf8Offsets.utf8Length(line.text.substring(0, utf16.coerceIn(0, line.text.length)))
        if (extend) {
            val anchor = selection.anchorForExtension()
            host.session.setSelection(anchor, byte)
        } else {
            host.session.moveCursor(byte)
        }
        finishBarAction(editorInteraction = true)
    }

    /**
     * Bottom-bar text (Tab spaces, brackets): one edit at the caret, replacing the
     * selection, so it is a single undoable step (T-0028, range 3/5).
     */
    fun insertTextBarAction(text: String) {
        if (text.isEmpty()) return
        commitText(text, 1)
    }

    /**
     * Bottom-bar Tab button (T-0064): inserts exactly what a hardware Tab inserts.
     * Goes through [commitText], so a selection is replaced as one undoable step.
     */
    fun insertTabBarAction() {
        commitText(tabText(), 1)
    }

    /** Refreshes text, caret, selection and the IME after a bar action (T-0028). */
    private fun finishBarAction(editorInteraction: Boolean) {
        if (editorInteraction) host.onEditorInteraction()
        clipboard.dismissSelectionMenu()
        scroll.refreshViewport()
        selection.notifySelectionChanged()
    }

    /** Text one Tab key or the bottom-bar Tab button inserts (ADR-0007). */
    private fun tabText(): String = TabPolicy.text(layout.softTabs, layout.requestedTabWidth)
}
