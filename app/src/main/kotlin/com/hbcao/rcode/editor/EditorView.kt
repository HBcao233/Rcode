package com.hbcao.rcode.editor

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.text.InputType
import android.util.Log
import android.util.TypedValue
import android.view.GestureDetector
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import android.widget.OverScroller
import android.widget.Toast
import com.hbcao.rcode.R
import com.hbcao.rcode.state.ActionBarItemId
import com.hbcao.rcode.state.EditorViewSettings
import com.hbcao.rcode.ui.theme.EditorColors
import kotlin.math.roundToInt

/**
 * Custom text editor view for M1.
 *
 * Text lives in the Rust [EditorSessionApi]; this view only caches the visible lines
 * and the caret geometry for the current document version (see ADR-0002). Drawing is
 * pure Canvas work over that cache, so `onDraw` performs no FFI calls and allocates
 * nothing per frame.
 *
 * Since T-0015 the viewport is pixel-based: [scrollX] / [scrollY] are the content
 * offsets, single-finger drags move them, flings animate them through an
 * [OverScroller], and a tap moves the caret through `moveCursor`. Rust remains the
 * owner of the caret position; this view only asks for it.
 *
 * Since T-0031 the selection is painted and edited from this view: a long press
 * selects a word and can be dragged to extend it, a double tap selects a word, the
 * two selection handles and the
 * caret handle move endpoints through `setSelection` / `moveCursor`, and a floating
 * Copy/Cut/Paste menu ([SelectionMenu]) acts on the selection. Selection changes do
 * not change the document version, so they invalidate directly instead of waiting
 * for [onVersionChanged].
 *
 * Since T-0030 a mouse or DeX/Chromebook pointer is handled in [onTouchEvent] and
 * [onGenericMotionEvent]: the left button places the caret and drag-selects from the
 * pressed character (Shift extends from the current end), the right button opens the
 * floating menu at the pointer without focusing or opening the IME, and the wheel
 * scrolls the viewport. Touch sources keep the original gesture chain untouched.
 *
 * Since T-0021 the body font size and the optional line-number gutter are session
 * settings ([applySettings]): the text area starts at [textOriginX] instead of the
 * view padding, so every coordinate conversion goes through it.
 *
 * Since T-0035 the content is clipped at [textOriginX] and the line numbers are drawn
 * in screen coordinates after the content translation: horizontal scrolling neither
 * moves the gutter nor paints text over it, and a handle pinned to the left edge sits
 * against the text area instead of half inside the gutter.
 */
class EditorView(
    context: Context,
    session: EditorSessionApi,
    /** Active palette; replaced by [setColors] when the theme changes (T-0050). */
    private var colors: EditorColors,
    /** Receives the new document version after every edit, open or undo/redo. */
    private val onVersionChanged: (Long) -> Unit = {},
    /** Ctrl+S from a hardware keyboard (T-0013, Q-T13-1). */
    private val onSaveRequested: () -> Unit = {},
    /** IME or hardware-key input happened; the bottom bar releases Ctrl (Q-T28-7). */
    private val onEditorInteraction: () -> Unit = {},
    /**
     * Physical Ctrl/Shift went down or up; the bottom bar mirrors it visually
     * (Q-T29-5). Not called for touch toggles.
     */
    private val onHardwareModifiersChanged: (ctrl: Boolean, shift: Boolean) -> Unit = { _, _ -> },
    /**
     * A non-modifier hardware key that the bottom bar also has as a button went down
     * or up (T-0033); the bar lights that button. `null` means "released".
     */
    private val onHardwareActionChanged: (ActionBarItemId?) -> Unit = {},
    /**
     * Asks for a new soft-wrap width in display columns (T-0034, ADR-0003 §5).
     *
     * The view owns the `Paint` metrics, so it computes the column count; the
     * receiver rebuilds the Rust index off the UI thread and publishes the installed
     * value back through [applySettings]. `0` turns wrapping off.
     */
    private val onWrapColumnsRequested: (Int) -> Unit = {},
) : View(context),
    EditorViewport {
    /** Editing session of the active tab; replaced by [rebindSession] on a tab switch. */
    private var session: EditorSessionApi = session
    private var inputHandler = EditorInputHandler(session)

    /** Session font size in sp; mirrored from [EditorViewSettings] (T-0021, Q-T21-1). */
    private var textSizeSp: Int = EditorViewSettings.DEFAULT_TEXT_SIZE_SP

    /** Whether the line-number gutter is drawn (Q-T21-2); default off. */
    private var lineNumbersVisible: Boolean = false

    private val textPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.MONOSPACE
            textSize = sp(textSizeSp.toFloat())
            color = colors.text
        }

    /**
     * Line numbers: one point smaller than the body text (Q-T21-3), right aligned at
     * the end of the gutter so no measurement is needed while drawing.
     */
    private val gutterPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.MONOSPACE
            textSize = sp((textSizeSp - GUTTER_SIZE_STEP_SP).toFloat())
            color = colors.lineNumber
            textAlign = Paint.Align.RIGHT
        }

    private val caretPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = colors.caret
        }

    private val composingPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dp(1.5f)
            color = colors.composingUnderline
        }

    /** Selection highlight; drawn under the text (Q-T31-3 supplies the alpha). */
    private val selectionPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = colors.selection
        }

    /** Handles use the theme primary, which [EditorColors.caret] resolves to. */
    private val handlePaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = colors.caret
        }

    /** Q-T31-2: drawn size 12 dp; touch target 32 dp; small gap under the line. */
    private val handleSize: Float = dp(HANDLE_SIZE_DP)
    private val handleHalfSize: Float = handleSize / 2f
    private val handleGap: Float = dp(HANDLE_GAP_DP)
    private val handleTouchRadius: Float = dp(HANDLE_TOUCH_DP) / 2f
    private val handlePathCenter: Path = createHandlePath(rotate = true, mirrored = false)
    private val handlePathLeft: Path = createHandlePath(rotate = false, mirrored = true)
    private val handlePathRight: Path = createHandlePath(rotate = false, mirrored = false)

    private var lineHeight: Float = textPaint.fontSpacing
    private val caretWidth: Float = dp(2f)
    private val caretInset: Float = dp(1f)

    /** Left and right padding inside the line-number gutter (T-0021). */
    private val gutterPaddingStart: Float = dp(LineNumberGutter.PADDING_START_DP)
    private val gutterPaddingEnd: Float = dp(LineNumberGutter.PADDING_END_DP)

    /** Advance of one gutter digit; measured once per font size (Q-T21-3). */
    private var gutterDigitWidth: Float = gutterPaint.measureText(GUTTER_DIGIT_SAMPLE)

    /** Current gutter width in px; `0` when line numbers are off (Q-T21-2). */
    private var gutterWidth: Float =
        LineNumberGutter.widthPx(
            lineCount = 1,
            digitWidthPx = gutterDigitWidth,
            paddingStartPx = gutterPaddingStart,
            paddingEndPx = gutterPaddingEnd,
            visible = false,
        )

    /** Line-number strings for the drawn rows, generated off the draw path (U10). */
    private val lineNumberLabels = LineNumberLabels()

    /** Drawn scrollbar thumb; the palette supplies its alpha so it stays visible. */
    private val scrollBarPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = colors.scrollbar
        }
    private val scrollBarThickness: Float = dp(SCROLLBAR_THICKNESS_DP)
    private val scrollBarTouchWidth: Float = dp(SCROLLBAR_TOUCH_WIDTH_DP)
    private val scrollBarMinLength: Float = dp(SCROLLBAR_MIN_LENGTH_DP)
    private val scrollBarInset: Float = dp(SCROLLBAR_INSET_DP)
    private val scrollBarRadius: Float = scrollBarThickness / 2f

    /** Measures advances once per text range; shared by every line of this view. */
    private val layoutBuilder = LineLayoutBuilder(PaintLineMeasurer(textPaint))

    /**
     * Paints for the 18 syntax kinds (T-0020 Q-T20-7), indexed by
     * [HighlightKind.ordinal]. Same typeface and size as [textPaint], colour only, so
     * switching runs while drawing cannot re-shape or re-measure text. The default
     * (unhighlighted) run uses [textPaint] itself.
     */
    private var syntaxPaints: Array<Paint> = createSyntaxPaints()

    /** Document version the loaded rows' runs were built from (T-0020). */
    private var appliedHighlightVersion: Long = 0

    /** First line and line count of the loaded window, for a spans-only refresh. */
    private var loadedFirstLine: Int = 0
    private var loadedLineCount: Int = 1

    /** Runs painted by the last `onDraw`, for the rendering tests (T-0020). */
    private var drawnRunCount: Int = 0

    /** Laid-out lines for the current document/version/font; see [EditorLineLayoutCache]. */
    private var layoutCache = EditorLineLayoutCache(layoutBuilder, EditorLineLayoutCache.capacityFor(1))

    /** Pixel offset of the viewport inside the content; `0` is the first line/column. */
    private var scrollX: Float = 0f
    private var scrollY: Float = 0f

    /** Total lines in the last viewport snapshot; bounds the vertical scroll. */
    private var lineCount: Int = 1

    /** Widest measured line for the current document state (T-0015 Q-T15-2). */
    private var maxLineWidth: Float = 0f

    /** Layout window (px) used by the row layouts; a change invalidates every layout. */
    private var layoutWindowPx: Float = 0f

    /** Number of fully visible rows; the prefetch window is one screen on each side. */
    private var visibleRows: Int = 1

    /** Lines returned by the last `viewport` call, kept to re-layout without FFI. */
    private var laidOutSlices: List<EditorLineSlice> = emptyList()

    /** Wrap metrics for the visible lines (ADR-0003 §1); ICU-backed in production. */
    private val wrapMeasurer: WrapMeasurer = IcuWrapMeasurer()

    /** Q7: soft wrap is off until [applySettings] turns it on. */
    private var softWrapEnabled: Boolean = false

    /** What the settings ask for; the view switches only once the index is installed. */
    private var softWrapRequested: Boolean = false

    /** Columns per row the Rust index is installed with; `0` while wrap is off. */
    private var wrapColumns: Int = 0

    /** Last width requested from the view model, so one width is asked for once. */
    private var requestedWrapColumns: Int = -1

    /**
     * Tab width the Rust visual index and this view both use (ADR-0007). Only the
     * installed value from [EditorViewSettings.installedTabWidth] is applied here, so
     * the layout never gets ahead of the background rebuild.
     */
    private var tabWidth: Int = EditorViewSettings.DEFAULT_TAB_WIDTH

    /**
     * Tab width the settings ask for. New Tab input uses this value even while the
     * visual-index rebuild is still running; it only affects inserted spaces.
     */
    private var requestedTabWidth: Int = EditorViewSettings.DEFAULT_TAB_WIDTH

    /** Tab key policy (ADR-0007): spaces or a literal `\t`; only affects new input. */
    private var softTabs: Boolean = EditorViewSettings.DEFAULT_SOFT_TABS

    /** Total visual rows in the document; equals [lineCount] while wrap is off. */
    private var visualRowCount: Int = 1

    /** Global row of [laidOutRows].first(), i.e. the first prefetch row. */
    private var layoutFirstRow: Int = 0

    /** Rows in the loaded window (segment rows); the draw/hit-test source of truth. */
    private var laidOutRows: List<SegmentRow> = emptyList()

    /** Version of the loaded rows; a change resets the accumulated [maxLineWidth]. */
    private var laidOutVersion: Long = -1

    /** Last viewport snapshot; source of the caret and composing geometry. */
    private var viewportSnapshot: EditorViewportSnapshot? = null

    /** Document shown by this view; a change resets the viewport and drops layouts (T-0012). */
    private var documentId: Long = 0

    /** Bottom-bar Shift toggle: while set, a tap extends from [shiftAnchorByte] (T-0028). */
    private var shiftSelecting: Boolean = false

    /** Byte offset recorded when Shift was switched on; stays fixed while taps extend (Q-T28-3). */
    private var shiftAnchorByte: Int = 0

    private var reportedVersion: Long = -1
    private var firstViewportStartedNanos: Long = 0

    private var caretRect: RectF? = null
    private var composingUnderlines: List<ComposingUnderline> = emptyList()

    /** Selection from the last snapshot or session call; Rust stays authoritative. */
    private var selection: EditorSelectionState = EditorSelectionState.collapsed(0)

    /** Highlight rows in content coordinates, rebuilt off the draw path (T-0031). */
    private var selectionRows: List<SelectionRowRect> = emptyList()

    /** Cached handle centers in content coordinates; empty when nothing to draw. */
    private var handleCenters: List<SelectionHandleCenter> = emptyList()

    /** Reused while painting the highlight, so `onDraw` allocates nothing. */
    private val selectionRowRect = RectF()

    /** Active selection drag, or [DRAG_NONE]. */
    private var selectionDrag: Int = DRAG_NONE

    /** Endpoint byte offset that stays fixed while a handle drags the other one. */
    private var dragFixedByte: Int = 0

    /** Content y of the last drag event, used by the edge auto-scroll. */
    private var dragTouchX: Float = 0f
    private var dragTouchY: Float = 0f

    /** Line of the grabbed handle and the finger's content y when it was pressed. */
    private var dragOriginLine: Int = 0
    private var dragGrabContentY: Float = 0f

    private var dragAutoScrollY: Int = 0
    private var dragAutoScrollX: Int = 0

    /** Mouse button that started the current press, or [MouseInput.Button.NONE] (T-0030). */
    private var mouseButton: MouseInput.Button = MouseInput.Button.NONE

    /** Banks the fractional axis values of a high-resolution wheel or trackpad. */
    private val mouseWheel = MouseInput.Wheel()

    /** Copies/cuts/pastes for the floating selection menu (T-0031, Q-T31-4). */
    private val selectionMenu =
        SelectionMenu(
            anchor = this,
            onCopy = { copySelection(deleteAfterCopy = false) },
            onCut = { copySelection(deleteAfterCopy = true) },
            onPaste = { pasteFromClipboard() },
        )

    /**
     * Recognises double taps for word selection without `OnDoubleTapListener`.
     *
     * `ViewConfiguration` supplies the same timeout and slop that `GestureDetector`
     * uses, so the feel matches the platform without disabling `onScroll` for a drag
     * that starts right after a tap (T-0015).
     */
    private val doubleTapDetector =
        DoubleTapDetector(
            timeoutMillis = ViewConfiguration.getDoubleTapTimeout().toLong(),
            minTimeMillis = DOUBLE_TAP_MIN_TIME_MS,
            slopPx = ViewConfiguration.get(context).scaledDoubleTapSlop.toFloat(),
        )

    private val scroller = OverScroller(context)

    /**
     * `true` while a drag or fling has hidden the menu and must reopen it once the
     * content stops moving.
     */
    private var selectionMenuPending = false

    /** Which draggable scrollbar currently owns the touch stream (issue 3). */
    private var scrollBarDragAxis: Int = SCROLLBAR_NONE

    /** Distance from the thumb's start edge to the finger when the drag began. */
    private var scrollBarGrabOffset: Float = 0f

    private val gestureDetector =
        GestureDetector(
            context,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onDown(e: MotionEvent): Boolean = true

                override fun onSingleTapUp(e: MotionEvent): Boolean {
                    performClick()
                    // A tap is the only touch gesture that may focus the editor and open
                    // the IME; a drag must not (it would pop the keyboard up on scroll).
                    if (!isFocused) requestFocus()
                    showKeyboard()
                    dismissSelectionMenu()
                    // Double taps are recognised from completed taps instead of an
                    // OnDoubleTapListener, which would swallow scrolling (T-0015).
                    if (doubleTapDetector.onTap(e.eventTime, e.x, e.y)) {
                        handleDoubleTap(e.x, e.y)
                    } else {
                        moveCaretTo(e.x, e.y)
                    }
                    return true
                }

                override fun onLongPress(e: MotionEvent) {
                    doubleTapDetector.reset()
                    handleLongPress(e.x, e.y)
                }

                override fun onScroll(
                    e1: MotionEvent?,
                    e2: MotionEvent,
                    distanceX: Float,
                    distanceY: Float,
                ): Boolean {
                    // Content follows the finger: swiping up shows the lines below.
                    doubleTapDetector.reset()
                    hideSelectionMenuForScroll()
                    scrollContentBy(distanceX, distanceY)
                    return true
                }

                override fun onFling(
                    e1: MotionEvent?,
                    e2: MotionEvent,
                    velocityX: Float,
                    velocityY: Float,
                ): Boolean {
                    if (e1 == null) return false
                    hideSelectionMenuForScroll()
                    scroller.fling(
                        scrollX.roundToInt(),
                        scrollY.roundToInt(),
                        -velocityX.roundToInt(),
                        -velocityY.roundToInt(),
                        0,
                        maxScrollX().roundToInt(),
                        0,
                        maxScrollY().roundToInt(),
                    )
                    postInvalidateOnAnimation()
                    return true
                }
            },
        )

    /** Everything a line layout depends on besides the text (cache key part, T-0014). */
    private val fontConfig: FontConfig
        get() = FontConfig(System.identityHashCode(textPaint.typeface), textPaint.textSize, lineHeight)

    init {
        isFocusable = true
        isFocusableInTouchMode = true
        isClickable = true
        setBackgroundColor(colors.background)
        // Use the detector only for single taps, drags and flings. `SimpleOnGestureListener`
        // also implements `OnDoubleTapListener`, so the constructor installs it; then a
        // quick second touch after a tap is treated as a double tap, ACTION_MOVE goes to
        // `onDoubleTapEvent` and scrolling is suppressed until the double-tap window
        // expires (tap-then-drag did not scroll). Double-tap word selection is therefore
        // recognised manually from completed taps (`DoubleTapDetector`), not by
        // reinstalling this listener.
        gestureDetector.setOnDoubleTapListener(null)
    }

    // region IME / input path

    override fun onCheckIsTextEditor(): Boolean = true

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection {
        outAttrs.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        outAttrs.imeOptions = EditorInfo.IME_ACTION_NONE or EditorInfo.IME_FLAG_NO_FULLSCREEN
        val (start, end) = selectionUtf16()
        outAttrs.initialSelStart = start
        outAttrs.initialSelEnd = end
        return EditorInputConnection(this)
    }

    /** Applies `InputConnection.commitText` to the document (replaces a selection). */
    internal fun commitText(
        text: String,
        newCursorPosition: Int,
    ) {
        onEditorInteraction()
        inputHandler.commitText(text, newCursorPosition)
        refreshViewport()
        notifySelectionChanged()
        dismissSelectionMenu()
    }

    /** Applies `InputConnection.setComposingText` to the document (replaces a selection). */
    internal fun setComposingText(
        text: String,
        newCursorPosition: Int,
    ) {
        onEditorInteraction()
        inputHandler.setComposingText(text, newCursorPosition)
        refreshViewport()
        dismissSelectionMenu()
    }

    /** Ends composing without changing text. */
    internal fun finishComposingText() {
        inputHandler.finishComposingText()
        refreshViewport()
    }

    /** Applies `InputConnection.deleteSurroundingText` in UTF-16 code units. */
    internal fun deleteSurroundingText(
        beforeUtf16Units: Int,
        afterUtf16Units: Int,
    ) {
        onEditorInteraction()
        inputHandler.deleteSurroundingText(beforeUtf16Units, afterUtf16Units)
        refreshViewport()
        notifySelectionChanged()
    }

    internal fun deleteSurroundingTextInCodePoints(
        beforeCodePoints: Int,
        afterCodePoints: Int,
    ) {
        onEditorInteraction()
        inputHandler.deleteSurroundingTextInCodePoints(beforeCodePoints, afterCodePoints)
        refreshViewport()
        notifySelectionChanged()
    }

    internal fun textBeforeCursor(maxUtf16Units: Int): CharSequence =
        session.contextBeforeCursor(maxUtf16Units.coerceIn(0, MAX_CONTEXT_UNITS))

    internal fun textAfterCursor(maxUtf16Units: Int): CharSequence =
        session.contextAfterCursor(maxUtf16Units.coerceIn(0, MAX_CONTEXT_UNITS))

    /**
     * `InputConnection.getSelectedText`: `null` when nothing is selected or when the
     * selection exceeds the 1 MiB copy cap (Q-T31-6).
     */
    internal fun selectedTextForIme(): CharSequence? {
        val state = session.selection()
        if (state.isEmpty || state.byteCount > EditorSelectionState.MAX_SELECTED_TEXT_BYTES) return null
        return session.selectedText(EditorSelectionState.MAX_SELECTED_TEXT_BYTES).ifEmpty { null }
    }

    /**
     * `InputConnection.setSelection` in UTF-16 code units. Offsets are mapped to
     * bytes relative to the caret, so the IME never needs the full document text.
     */
    internal fun setSelectionFromIme(
        start: Int,
        end: Int,
    ): Boolean {
        if (inputHandler.isComposing) inputHandler.finishComposingText()
        val anchor = byteOffsetForUtf16(start)
        val focus = byteOffsetForUtf16(end)
        session.setSelection(anchor, focus)
        dismissSelectionMenu()
        // Reload the snapshot: the caret and selection changed without a version bump.
        refreshViewport()
        notifySelectionChanged()
        return true
    }

    /**
     * Byte offset of a UTF-16 document offset, computed from the caret.
     *
     * Walking at most [MAX_SELECTION_UTF16_WINDOW] units keeps a huge IME request
     * from copying the document; farther offsets clamp to that window (known limit).
     */
    internal fun byteOffsetForUtf16(utf16Offset: Int): Int {
        val caretUtf16 = session.cursorUtf16Offset()
        val caretByte = session.cursor().byteOffset
        if (utf16Offset == caretUtf16) return caretByte
        return if (utf16Offset > caretUtf16) {
            val window = (utf16Offset - caretUtf16).coerceAtMost(MAX_SELECTION_UTF16_WINDOW)
            caretByte + Utf8Offsets.utf8Length(session.contextAfterCursor(window))
        } else {
            val window = (caretUtf16 - utf16Offset).coerceAtMost(MAX_SELECTION_UTF16_WINDOW)
            (caretByte - Utf8Offsets.utf8Length(session.contextBeforeCursor(window))).coerceAtLeast(0)
        }
    }

    /**
     * `InputConnection.sendKeyEvent`: the IME can forward hardware keys (Gboard does
     * this for a Bluetooth keyboard), so this path must use the same dispatcher as
     * `onKeyDown` or letters would be dropped (T-0029).
     */
    internal fun handleImeKeyEvent(event: KeyEvent): Boolean = handleHardwareKey(event, viaIme = true)

    private fun performEditorKey(keyCode: Int): Boolean {
        if (isArrowKey(keyCode) && inputHandler.isComposing) {
            // Moving away from the composing span ends the IME composition, so the
            // next input starts a new undo group.
            inputHandler.finishComposingText()
        }
        val handled =
            when (keyCode) {
                KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                    inputHandler.commitText("\n", 1)
                    true
                }

                KeyEvent.KEYCODE_DEL -> {
                    inputHandler.deleteBackward()
                    true
                }

                KeyEvent.KEYCODE_FORWARD_DEL -> {
                    inputHandler.deleteForward()
                    true
                }

                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    inputHandler.moveHorizontal(-1)
                    true
                }

                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    inputHandler.moveHorizontal(1)
                    true
                }

                KeyEvent.KEYCODE_DPAD_UP -> {
                    if (softWrapEnabled) moveCaretVertically(-1, extend = false) else inputHandler.moveVertical(-1)
                    true
                }

                KeyEvent.KEYCODE_DPAD_DOWN -> {
                    if (softWrapEnabled) moveCaretVertically(1, extend = false) else inputHandler.moveVertical(1)
                    true
                }

                else -> false
            }
        if (handled) {
            onEditorInteraction()
            dismissSelectionMenu()
            refreshViewport()
            notifySelectionChanged()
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

    override fun onKeyDown(
        keyCode: Int,
        event: KeyEvent,
    ): Boolean = handleHardwareKey(event, viaIme = false) || super.onKeyDown(keyCode, event)

    override fun onKeyUp(
        keyCode: Int,
        event: KeyEvent,
    ): Boolean = handleHardwareKey(event, viaIme = false) || super.onKeyUp(keyCode, event)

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
        if (inputSuppressed) return false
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

            EditorKeyCommand.Save -> onSaveRequested()

            EditorKeyCommand.Undo,
            EditorKeyCommand.Redo,
            -> {
                finishComposingForCaretMove()
                val changed =
                    if (command == EditorKeyCommand.Undo) session.undo() != null else session.redo() != null
                // A no-op undo/redo must not reload the viewport (K3).
                if (changed) finishBarAction(editorInteraction = true) else onEditorInteraction()
            }

            EditorKeyCommand.Copy -> {
                onEditorInteraction()
                copySelection(deleteAfterCopy = false)
            }

            EditorKeyCommand.Cut -> {
                onEditorInteraction()
                copySelection(deleteAfterCopy = true)
            }

            EditorKeyCommand.Paste -> {
                onEditorInteraction()
                pasteFromClipboard()
            }

            EditorKeyCommand.SelectAll -> {
                finishComposingForCaretMove()
                // K5: one byte-length query, never the document text.
                session.setSelection(0, session.byteLength())
                finishBarAction(editorInteraction = true)
            }

            is EditorKeyCommand.MoveHorizontal -> extendCaretBy { session.moveCursorHorizontal(command.delta) }

            is EditorKeyCommand.MoveVertical ->
                if (softWrapEnabled) {
                    moveCaretVertically(command.deltaLines, command.extend)
                } else {
                    extendCaretBy { session.moveCursorVertical(command.deltaLines) }
                }

            is EditorKeyCommand.GoToLineEdge -> {
                moveCaretToTarget(command.extend) {
                    session.lineEdgeOffset(session.cursor().byteOffset, command.edge)
                }
            }

            is EditorKeyCommand.GoToDocumentEdge -> {
                moveCaretToTarget(command.extend) {
                    if (command.toEnd) session.byteLength() else 0
                }
            }
        }
    }

    /** `Shift+arrow`: keeps the current anchor and moves the focus (K9). */
    private fun extendCaretBy(move: () -> Unit) {
        finishComposingForCaretMove()
        val anchor = selectionAnchorForExtension()
        move()
        session.setSelection(anchor, session.cursor().byteOffset)
        finishBarAction(editorInteraction = true)
    }

    /** `HOME`/`END` and their document variants, with or without `Shift` (K6–K8). */
    private fun moveCaretToTarget(
        extend: Boolean,
        target: () -> Int,
    ) {
        finishComposingForCaretMove()
        val anchor = if (extend) selectionAnchorForExtension() else 0
        val offset = target()
        if (extend) session.setSelection(anchor, offset) else session.moveCursor(offset)
        finishBarAction(editorInteraction = true)
    }

    /**
     * Anchor for a keyboard selection extension: the far end of a non-empty
     * selection, or the caret when there is none. Deriving it from the session
     * keeps `Shift+arrow` repeatable without extra view state.
     */
    private fun selectionAnchorForExtension(): Int {
        val selection = session.selection()
        if (selection.isEmpty) return session.cursor().byteOffset
        val caret = session.cursor().byteOffset
        return if (caret == selection.startByte) selection.endByte else selection.startByte
    }

    /** K11: a caret move or edit ends an IME composition first. */
    private fun finishComposingForCaretMove() {
        if (inputHandler.isComposing) inputHandler.finishComposingText()
    }

    // region hardware modifier mirroring (Q-T29-5)

    private var reportedCtrl = false
    private var reportedShift = false

    private fun reportHardwareModifiers(event: KeyEvent) {
        val ctrl = event.isCtrlPressed
        val shift = event.isShiftPressed
        if (ctrl == reportedCtrl && shift == reportedShift) return
        reportedCtrl = ctrl
        reportedShift = shift
        onHardwareModifiersChanged(ctrl, shift)
    }

    private fun resetHardwareModifiers() {
        resetHardwareAction()
        if (!reportedCtrl && !reportedShift) return
        reportedCtrl = false
        reportedShift = false
        onHardwareModifiersChanged(false, false)
    }

    // endregion

    // region hardware action highlight (T-0033)

    /** Key code whose press lit a bottom-bar button, or `null`. */
    private var reportedBarKeyCode: Int? = null

    /**
     * Lights [item] for [keyCode] (T-0033). Unmapped keys leave the current
     * highlight alone: a still-held arrow followed by a letter keeps the arrow lit.
     */
    private fun reportHardwareAction(
        keyCode: Int,
        item: ActionBarItemId?,
    ) {
        if (item == null) return
        reportedBarKeyCode = keyCode
        onHardwareActionChanged(item)
    }

    private fun releaseHardwareAction(keyCode: Int) {
        if (reportedBarKeyCode != keyCode) return
        reportedBarKeyCode = null
        onHardwareActionChanged(null)
    }

    /** Focus loss / detach: nothing can still be held, so stop lighting the bar. */
    private fun resetHardwareAction() {
        if (reportedBarKeyCode == null) return
        reportedBarKeyCode = null
        onHardwareActionChanged(null)
    }

    // endregion

    override fun onTouchEvent(event: MotionEvent): Boolean {
        // A mouse is dispatched before the touch chain (T-0030): its buttons and drags must
        // not reach the gesture detector, where a right click would be taken as a tap that
        // moves the caret and opens the IME.
        if (MouseInput.isMouse(event.source, event.getToolType(0))) return handleMouseEvent(event)
        if (scrollBarDragAxis != SCROLLBAR_NONE) {
            handleScrollBarTouch(event)
            return true
        }
        // A visible teardrop beats the scrollbar's wide touch strip: the strip covers the
        // right edge and the bottom of the view, so a handle at either screen edge would
        // otherwise start a scrollbar drag instead of moving the caret/selection.
        if (event.actionMasked == MotionEvent.ACTION_DOWN &&
            handleAt(event.x, event.y) == null &&
            beginScrollBarDrag(event.x, event.y)
        ) {
            dismissSelectionMenu()
            return true
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dismissSelectionMenu()
                // Touching the editor stops an ongoing fling (S3). Focus and the IME wait for
                // `onSingleTapUp`: a drag starts with the same ACTION_DOWN and must not open
                // the keyboard.
                scroller.forceFinished(true)
                if (inputHandler.isComposing) {
                    // Keep the visible composing text, but do not scroll back to the caret:
                    // the user may be starting a drag (C6).
                    inputHandler.finishComposingText()
                    refreshViewport(followCaret = false)
                }
                // A handle wins over tap/drag/fling (T-0031): the finger must not scroll
                // or move the caret while a teardrop is being dragged.
                val handle = handleAt(event.x, event.y)
                if (handle != null) {
                    beginHandleDrag(handle, event.y)
                    return true
                }
            }

            MotionEvent.ACTION_MOVE -> {
                if (selectionDrag != DRAG_NONE) {
                    trackSelectionDrag(event.x, event.y)
                    return true
                }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (selectionDrag != DRAG_NONE) {
                    finishSelectionDrag()
                    return true
                }
            }
        }
        gestureDetector.onTouchEvent(event)
        // The drag ends here; a fling started by this same event reopens the menu from
        // `computeScroll` once the content settles (T-0031).
        if ((event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) &&
            scroller.isFinished
        ) {
            showPendingSelectionMenu()
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    /**
     * Mouse wheel scrolling (T-0030, Q-T30-6 / Q-T30-7).
     *
     * `ACTION_SCROLL` is only delivered here, never to [onTouchEvent], and carries the
     * movement as axis values. The wheel moves the viewport directly and never starts a
     * fling; it must also not move the caret or touch the document, so a scroll is never
     * an undo step.
     */
    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        if (!MouseInput.isMouse(event.source, event.getToolType(0)) ||
            event.actionMasked != MotionEvent.ACTION_SCROLL
        ) {
            return super.onGenericMotionEvent(event)
        }
        val delta =
            mouseWheel.consume(
                verticalAxis = event.getAxisValue(MotionEvent.AXIS_VSCROLL),
                horizontalAxis = event.getAxisValue(MotionEvent.AXIS_HSCROLL),
                shift = isShiftHeld(event),
                lineHeightPx = lineHeight,
                horizontalNotchPx = dp(MouseInput.HORIZONTAL_NOTCH_DP),
            )
        if (!delta.isZero) {
            // A wheel turn is a deliberate scroll: stop a running fling and close a menu
            // that would otherwise hang over the text that just moved.
            scroller.forceFinished(true)
            dismissSelectionMenu()
            scrollContentBy(delta.dx, delta.dy)
            postInvalidateOnAnimation()
        }
        // Always consumed: the editor owns the wheel even while a fraction of a notch is
        // still banked, so no parent view starts panning instead.
        return true
    }

    // region mouse input (T-0030)

    /**
     * Dispatches a mouse event that arrived through [onTouchEvent] (T-0030).
     *
     * The platform delivers `ACTION_DOWN` / `ACTION_UP` with `getButtonState()`, and on
     * some devices `ACTION_BUTTON_PRESS` / `ACTION_BUTTON_RELEASE` with
     * `getActionButton()` (Q-T30-1). The press is remembered so its release still ends
     * the drag even though a release no longer reports a pressed button. Buttons the
     * editor does not use (middle, side, hover-only moves) go to `super` instead of the
     * touch gesture chain.
     */
    private fun handleMouseEvent(event: MotionEvent): Boolean {
        val action = event.actionMasked
        val classified = MouseInput.buttonFor(event.buttonState, event.actionButton)
        val button = if (classified == MouseInput.Button.NONE) mouseButton else classified
        return when (action) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_BUTTON_PRESS ->
                when (button) {
                    MouseInput.Button.PRIMARY -> {
                        mouseButton = MouseInput.Button.PRIMARY
                        beginMousePress(event.x, event.y, isShiftHeld(event))
                        true
                    }

                    MouseInput.Button.SECONDARY -> {
                        mouseButton = MouseInput.Button.SECONDARY
                        showContextMenuAt(event.x, event.y)
                        true
                    }

                    MouseInput.Button.NONE -> super.onTouchEvent(event)
                }

            MotionEvent.ACTION_MOVE -> {
                // A mouse drag extends the selection; a move without a press is hover
                // noise and must not be turned into a scroll or a caret move.
                if (selectionDrag == DRAG_MOUSE) trackSelectionDrag(event.x, event.y)
                true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_BUTTON_RELEASE, MotionEvent.ACTION_CANCEL -> {
                val pressed = mouseButton
                mouseButton = MouseInput.Button.NONE
                when {
                    // Q-T30-4: a mouse drag ends silently; only the right button opens
                    // the menu.
                    selectionDrag == DRAG_MOUSE -> {
                        finishSelectionDrag(showMenu = false)
                        true
                    }

                    pressed != MouseInput.Button.NONE -> true
                    else -> super.onTouchEvent(event)
                }
            }

            else -> super.onTouchEvent(event)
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
        performClick()
        if (!isFocused) requestFocus()
        showKeyboard()
        dismissSelectionMenu()
        scroller.forceFinished(true)
        // A mouse click is not a tap: it must not complete a double tap that a previous
        // touch tap started, and it must not inherit an edge auto-scroll still queued.
        doubleTapDetector.reset()
        stopEdgeAutoScroll()
        if (inputHandler.isComposing) {
            inputHandler.finishComposingText()
            refreshViewport(followCaret = false)
        }
        val byte = byteOffsetAt(x, y) ?: return
        val anchor = if (shift) selectionAnchorForExtension() else byte
        if (shift) session.setSelection(anchor, byte) else session.moveCursor(byte)
        syncFromSession()
        dragFixedByte = anchor
        dragTouchX = x
        dragTouchY = y
        dragAutoScrollX = 0
        dragAutoScrollY = 0
        selectionDrag = DRAG_MOUSE
        refreshSelectionVisual(followCaret = true)
        notifySelectionChanged()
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
        if (width <= 0 || height <= 0 || !isAttachedToWindow) return
        scroller.forceFinished(true)
        val byte = byteOffsetAt(x, y)
        if (byte != null && !isInsideSelection(byte)) {
            finishComposingForCaretMove()
            session.moveCursor(byte)
            syncFromSession()
            refreshSelectionVisual(followCaret = false)
        }
        // Read the selection from the session: a right click on the selection keeps it,
        // and the menu must reflect the current state either way.
        notifySelectionChanged()
        val copyEnabled = !selection.isEmpty
        selectionMenu.show(
            pasteEnabled = clipboardPlainText() != null,
            copyEnabled = copyEnabled,
            cutEnabled = copyEnabled,
        ) { menuWidth, menuHeight ->
            SelectionMenuGeometry.placementForPoint(
                pointX = x,
                pointY = y,
                menuWidth = menuWidth,
                menuHeight = menuHeight,
                viewWidth = width,
                viewHeight = height,
                paddingTop = paddingTop,
                paddingBottom = paddingBottom,
                margin = dp(MENU_MARGIN_DP),
            )
        }
    }

    /** `true` when [byte] lies inside the current, non-empty selection. */
    private fun isInsideSelection(byte: Int): Boolean {
        val state = session.selection()
        return !state.isEmpty && byte in state.startByte..state.endByte
    }

    // endregion

    /** Wraps the inertial scroll started by [GestureDetector.SimpleOnGestureListener.onFling]. */
    override fun computeScroll() {
        if (!scroller.computeScrollOffset()) return
        scrollContentTo(scroller.currX.toFloat(), scroller.currY.toFloat())
        if (scroller.isFinished) showPendingSelectionMenu() else postInvalidateOnAnimation()
    }

    override fun onFocusChanged(
        gainFocus: Boolean,
        direction: Int,
        previouslyFocusedRect: android.graphics.Rect?,
    ) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
        if (gainFocus) {
            showKeyboard()
        } else {
            dismissSelectionMenu()
            resetHardwareModifiers()
        }
        // The caret handle only exists while focused (Q-T31-1).
        rebuildSelectionVisuals()
        invalidate()
    }

    /**
     * `true` while the IME was open as the window lost focus.
     *
     * A screenshot preview, a permission dialog or the notification shade takes window
     * focus for a moment and gives it straight back. Asking the IME to open on every
     * focus gain popped the soft keyboard over the screen the user had just closed it
     * on (a screenshot tap on Power + Volume Down showed a keyboard instead of the
     * text), so it only comes back when it was open before the focus went away.
     */
    private var keyboardOpenAtWindowFocusLoss = false

    /**
     * `true` while another page (the T-0049 settings overlay) covers the editor.
     *
     * Focus is dropped so hardware keys cannot edit the hidden document, and the IME
     * stays closed even when the window gives focus back. Taps cannot reach the view
     * meanwhile: the overlay consumes them.
     */
    private var inputSuppressed = false

    /**
     * Drops or returns keyboard input for a covering page (T-0049, ADR-0008 §2).
     *
     * Releasing the flag restores focus without opening the IME: the settings page is
     * entered from the More menu, which hid the keyboard on purpose (Q-T15-3); the next
     * tap on the text brings it back.
     */
    override fun setInputSuppressed(suppressed: Boolean) {
        if (suppressed == inputSuppressed) return
        if (!suppressed) {
            // Keep the flag set across `requestFocus`, so `onFocusChanged` cannot pop
            // the IME over the editor the user is coming back to.
            if (!isFocused) requestFocus()
            inputSuppressed = false
            return
        }
        inputSuppressed = true
        if (isFocused) clearFocus()
        dismissSelectionMenu()
        resetHardwareModifiers()
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (hasWindowFocus) {
            // Consume the flag: a second focus gain with no loss in between must not
            // reopen a keyboard the user has closed meanwhile.
            val restoreKeyboard = keyboardOpenAtWindowFocusLoss
            keyboardOpenAtWindowFocusLoss = false
            if (restoreKeyboard) showKeyboard()
        } else {
            keyboardOpenAtWindowFocusLoss = isKeyboardVisible()
        }
    }

    /** `true` when the soft keyboard currently covers the bottom of the window. */
    private fun isKeyboardVisible(): Boolean {
        val frame = android.graphics.Rect()
        getWindowVisibleDisplayFrame(frame)
        return ImeVisibility.isVisible(resources.displayMetrics.heightPixels, frame.bottom)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        post {
            // A re-created view (rotation) must not steal focus back from the overlay.
            if (inputSuppressed) return@post
            if (!isFocused) requestFocus()
            showKeyboard()
        }
    }

    override fun onDetachedFromWindow() {
        dismissSelectionMenu()
        stopEdgeAutoScroll()
        mouseButton = MouseInput.Button.NONE
        resetHardwareModifiers()
        super.onDetachedFromWindow()
    }

    private fun showKeyboard() {
        if (inputSuppressed || !isFocused) return
        keyboardShowCount += 1
        val manager = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager ?: return
        manager.showSoftInput(this, InputMethodManager.SHOW_IMPLICIT)
    }

    /**
     * Number of times this view asked the IME to open.
     *
     * Only read by tests: U5 of T-0030 requires a right click to open no keyboard, and
     * there is no mocking library in the project to spy on `showSoftInput`.
     */
    private var keyboardShowCount: Int = 0

    // endregion

    // region touch scrolling (T-0015)

    /** Moves the viewport by [dx] / [dy] px, clamped to the scrollable range. */
    private fun scrollContentBy(
        dx: Float,
        dy: Float,
    ) {
        scrollContentTo(scrollX + dx, scrollY + dy)
    }

    private fun scrollContentTo(
        x: Float,
        y: Float,
    ) {
        if (width <= 0 || height <= 0) return
        val clampedX = x.coerceIn(0f, maxScrollX())
        val clampedY = y.coerceIn(0f, maxScrollY())
        if (clampedX == scrollX && clampedY == scrollY) return
        scrollX = clampedX
        scrollY = clampedY
        relayoutIfWindowChanged()
        ensureVisibleLinesLaidOut()
        // The drawn row range moved, so the line numbers must follow (U8).
        refreshLineLabels()
        invalidate()
    }

    private fun maxScrollX(): Float =
        if (softWrapEnabled) {
            // Q-T34-4: wrapped lines never scroll horizontally.
            0f
        } else {
            EditorScrollGeometry.maxScrollX(
                maxLineWidth = maxLineWidth,
                caretWidth = caretWidth,
                contentWidth = textAreaWidthPx(),
            )
        }

    private fun maxScrollY(): Float =
        EditorScrollGeometry.maxScrollY(
            lineCount = rowCount(),
            lineHeight = lineHeight,
            paddingTop = paddingTop,
            paddingBottom = paddingBottom,
            viewHeight = height,
            // Issue 2: after the last line, allow pulling the content up half a view.
            overscrollPx = height / 2f,
        )

    private fun contentHeight(): Float = (height - paddingTop - paddingBottom).toFloat()

    /**
     * Content x where the first character of a line is drawn (T-0021, Q-T21-2).
     *
     * Equal to the view's left padding while the gutter is hidden, so the pre-T-0021
     * layout and hit testing are unchanged.
     */
    private fun textOriginX(): Float = LineNumberGutter.textOriginX(paddingLeft.toFloat(), gutterWidth)

    /** Width available to the text: the view minus horizontal padding and the gutter. */
    private fun textAreaWidthPx(): Int =
        (width.toFloat() - textOriginX() - paddingRight)
            .roundToInt()
            .coerceAtLeast(0)

    /**
     * Recomputes the gutter width after the line count, the font or the visibility
     * changed. The width only changes when the digit count does (U9).
     */
    private fun updateGutterWidth() {
        gutterWidth =
            LineNumberGutter.widthPx(
                lineCount = lineCount,
                digitWidthPx = gutterDigitWidth,
                paddingStartPx = gutterPaddingStart,
                paddingEndPx = gutterPaddingEnd,
                visible = lineNumbersVisible,
            )
    }

    /**
     * Recomputes the cached line-number strings for the loaded lines (T-0021, U10).
     *
     * Never called from `onDraw`, so drawing only reads cached strings. The gutter is
     * keyed by logical line, so a wrapped line has one label for all its rows.
     */
    private fun refreshLineLabels() {
        if (!lineNumbersVisible) return
        val start = laidOutSlices.firstOrNull()?.index ?: return
        if (laidOutSlices.isEmpty()) return
        lineNumberLabels.refresh(
            firstLine = start,
            count = laidOutSlices.size,
            version = laidOutVersion,
            textSizePx = textPaint.textSize,
            totalLines = lineCount,
        )
    }

    /**
     * Re-lays out the loaded rows when [scrollX] crossed a layout-window bucket.
     *
     * The cache key does not include the window (T-0014), so a different window must
     * drop the old geometry; the slices are still in memory, so no FFI call is needed.
     * With soft wrap on there is no horizontal window (Q-T34-4), so nothing changes.
     */
    private fun relayoutIfWindowChanged() {
        if (softWrapEnabled) return
        if (computeLayoutWindowPx() == layoutWindowPx) return
        viewportSnapshot?.let { layoutAllRows(it, visibleRows) }
        updateCaretGeometry()
    }

    /** Fetches the three-screen window only when the visible rows left it. */
    private fun ensureVisibleLinesLaidOut() {
        // Two passes: `loadViewport` ends with a clamp, and clamping can move the top
        // out of the window that was just loaded (a shrinking document, an IME height
        // change). A third pass would mean the geometry cannot converge, so stop there
        // rather than loop on the UI thread.
        repeat(2) {
            if (laidOutRows.isEmpty()) {
                loadViewport(visibleRows, firstVisibleRow())
                return
            }
            val top = firstVisibleRow()
            // The overscroll region below the last row does not need more rows.
            val last = minOf(top + visibleRows, (rowCount() - 1).coerceAtLeast(0))
            val laidOutLast = layoutFirstRow + laidOutRows.size - 1
            if (top >= layoutFirstRow && last <= laidOutLast) return
            loadViewport(visibleRows, top)
        }
    }

    /** Clamps both offsets after the document, the view size or the font changed. */
    private fun clampScrollOffsets() {
        // Q-T34-4: no horizontal scrolling while lines are wrapped.
        if (softWrapEnabled) scrollX = 0f
        scrollX = scrollX.coerceIn(0f, maxScrollX())
        scrollY = scrollY.coerceIn(0f, maxScrollY())
        // Always re-check the window: revealing the caret can jump `scrollX` across a
        // layout-window bucket without changing the clamped value, and the stale
        // (truncated) layouts would leave the right part of the line unpainted.
        relayoutIfWindowChanged()
    }

    /**
     * Scrolls horizontally just enough to show the caret.
     *
     * The vertical part is handled by [EditorScrollGeometry.scrollYToRevealRow]. With
     * soft wrap on every line fits the text area, so there is nothing to reveal
     * horizontally (Q-T34-4).
     */
    private fun revealCaretHorizontally() {
        if (softWrapEnabled) return
        val caret = caretRect ?: return
        val caretX = caret.left + caretInset
        val leftLimit = textOriginX()
        val rightLimit = width - paddingRight - caretWidth
        val screenX = caretX - scrollX
        when {
            screenX < leftLimit -> scrollX = caretX - leftLimit
            screenX > rightLimit -> scrollX = caretX - rightLimit
        }
    }

    private fun computeLayoutWindowPx(): Float =
        EditorScrollGeometry.layoutWindowPx(
            contentWidth = textAreaWidthPx(),
            scrollX = scrollX,
            lineHeight = lineHeight,
            bucketPx = SCROLL_WINDOW_BUCKET_PX,
            maxWindowPx = MAX_LINE_LAYOUT_WINDOW_PX,
        )

    // endregion

    // region scrollbars (T-0015 issue 3)

    private fun verticalScrollBarThumb(): EditorScrollBar.Thumb? =
        EditorScrollBar.thumb(
            viewLength = contentHeight(),
            maxScroll = maxScrollY(),
            scroll = scrollY,
            minThumbPx = scrollBarMinLength,
        )

    private fun horizontalScrollBarThumb(): EditorScrollBar.Thumb? =
        EditorScrollBar.thumb(
            viewLength = textAreaWidthPx().toFloat(),
            maxScroll = maxScrollX(),
            scroll = scrollX,
            minThumbPx = scrollBarMinLength,
        )

    /**
     * Starts a scrollbar drag when [x] / [y] lands on a bar; returns whether it did.
     *
     * The visible bar is [scrollBarThickness] wide, but the touch target next to the edge
     * is [scrollBarTouchWidth] so it can actually be grabbed with a finger. Touching the
     * track away from the thumb centers the thumb there before dragging.
     */
    private fun beginScrollBarDrag(
        x: Float,
        y: Float,
    ): Boolean {
        if (width <= 0 || height <= 0) return false
        val vertical = verticalScrollBarThumb()
        if (vertical != null) {
            val touchLeft = width - paddingRight - scrollBarTouchWidth
            if (x >= touchLeft && y >= paddingTop && y <= height - paddingBottom) {
                scroller.forceFinished(true)
                scrollBarDragAxis = SCROLLBAR_VERTICAL
                val thumbTop = paddingTop + vertical.start
                scrollBarGrabOffset =
                    if (y >= thumbTop && y <= thumbTop + vertical.length) {
                        y - thumbTop
                    } else {
                        vertical.length / 2f
                    }
                dragScrollBarTo(y)
                return true
            }
        }
        val horizontal = horizontalScrollBarThumb()
        if (horizontal != null) {
            val touchTop = height - paddingBottom - scrollBarTouchWidth
            if (y >= touchTop && x >= textOriginX() && x <= width - paddingRight) {
                scroller.forceFinished(true)
                scrollBarDragAxis = SCROLLBAR_HORIZONTAL
                val thumbLeft = textOriginX() + horizontal.start
                scrollBarGrabOffset =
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
        when (scrollBarDragAxis) {
            SCROLLBAR_VERTICAL -> {
                val thumbStart = position - paddingTop - scrollBarGrabOffset
                val scroll =
                    EditorScrollBar.scrollForThumbStart(
                        thumbStart = thumbStart,
                        viewLength = contentHeight(),
                        maxScroll = maxScrollY(),
                        minThumbPx = scrollBarMinLength,
                    )
                scrollContentTo(scrollX, scroll)
            }

            SCROLLBAR_HORIZONTAL -> {
                val thumbStart = position - textOriginX() - scrollBarGrabOffset
                val scroll =
                    EditorScrollBar.scrollForThumbStart(
                        thumbStart = thumbStart,
                        viewLength = textAreaWidthPx().toFloat(),
                        maxScroll = maxScrollX(),
                        minThumbPx = scrollBarMinLength,
                    )
                scrollContentTo(scroll, scrollY)
            }
        }
    }

    private fun handleScrollBarTouch(event: MotionEvent) {
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                hideSelectionMenuForScroll()
                dragScrollBarTo(if (scrollBarDragAxis == SCROLLBAR_VERTICAL) event.y else event.x)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                scrollBarDragAxis = SCROLLBAR_NONE
                showPendingSelectionMenu()
            }
            else -> Unit
        }
    }

    /** Draws the thumbs on top of the text, outside the scrolled content translation. */
    private fun drawScrollBars(canvas: Canvas) {
        verticalScrollBarThumb()?.let { thumb ->
            val left = width - paddingRight - scrollBarInset - scrollBarThickness
            val top = paddingTop + thumb.start
            canvas.drawRoundRect(
                left,
                top,
                left + scrollBarThickness,
                top + thumb.length,
                scrollBarRadius,
                scrollBarRadius,
                scrollBarPaint,
            )
        }
        horizontalScrollBarThumb()?.let { thumb ->
            val top = height - paddingBottom - scrollBarInset - scrollBarThickness
            val left = textOriginX() + thumb.start
            canvas.drawRoundRect(
                left,
                top,
                left + thumb.length,
                top + scrollBarThickness,
                scrollBarRadius,
                scrollBarRadius,
                scrollBarPaint,
            )
        }
    }

    // endregion

    // region tap-to-caret (T-0015)

    /**
     * Places the caret at a tap: line from the y coordinate, nearest character boundary
     * from the x coordinate, then [EditorSessionApi.moveCursor] (Rust snaps and clamps).
     *
     * While the bottom-bar Shift toggle is on, the tap extends a selection from the
     * anchor recorded when Shift was switched on instead (T-0028, Q-T28-3).
     */
    private fun moveCaretTo(
        x: Float,
        y: Float,
    ) {
        placeCaretOrExtend(byteOffsetAt(x, y) ?: return)
    }

    /**
     * UTF-8 byte offset of the character boundary at screen (x, y).
     *
     * Blank space below the last line counts as the end of the document (C3), and a point
     * outside the loaded window returns `null`. Shared by the touch tap, the mouse press
     * and the right click so all three stack identically.
     */
    private fun byteOffsetAt(
        x: Float,
        y: Float,
    ): Int? {
        if (width <= 0 || height <= 0) return null
        // Q-T21-2: the gutter is decoration; a touch there never hits the text.
        if (x < textOriginX()) return null
        val contentY = y + scrollY - paddingTop
        if (contentY > rowCount() * lineHeight) {
            // Blank space below the last row: the end of the document (C3).
            return Int.MAX_VALUE
        }
        val row = rowUnderFinger(y)
        return byteAtRow(row, x)
    }

    /**
     * UTF-8 byte offset of the character at screen x in [row] (T-0034 §7).
     *
     * A row that is not loaded is resolved on demand (one FFI call): dropping the hit
     * would leave the tap silently dead, which reads as "the caret does not go there".
     */
    private fun byteAtRow(
        row: Int,
        x: Float,
    ): Int? {
        rowAt(row)?.let { entry -> return byteInRow(entry, x) }
        val lineX = x + scrollX - textOriginX()
        if (softWrapEnabled) {
            val location = session.lineAtVisualRow(row)
            val line = sliceForLine(location.line) ?: return null
            val (base, segments) = segmentsFrom(line, location.segment)
            val segment = segments.getOrNull((location.segment - base).coerceAtLeast(0)) ?: return null
            val layout = segmentLayout(line, segment)
            val utf16 = segment.startUtf16 + layout.textIndexForX(lineX)
            return line.startByte + Utf8Offsets.utf8Length(line.text.substring(0, utf16.coerceIn(0, line.text.length)))
        }
        // Wrap off: row == line.
        val slice = sliceForLine(row) ?: return null
        return EditorHitTest.byteOffsetFor(layoutForTap(slice, lineX), lineX)
    }

    /** UTF-8 byte offset of the character at screen x inside [entry] (T-0034 §7). */
    private fun byteInRow(
        entry: SegmentRow,
        x: Float,
    ): Int {
        val lineX = x + scrollX - textOriginX()
        val utf16 = entry.layout.textIndexForX(lineX)
        return entry.startByte + Utf8Offsets.utf8Length(entry.layout.text.substring(0, utf16))
    }

    /** Moves the caret, or extends the Shift anchor to [byteOffset]; Rust clamps both (T-0028). */
    private fun placeCaretOrExtend(byteOffset: Int) {
        if (shiftSelecting) {
            session.setSelection(shiftAnchorByte, byteOffset)
        } else {
            session.moveCursor(byteOffset)
        }
        selection = session.selection()
        notifySelectionChanged()
        refreshViewport()
        if (shiftSelecting) showSelectionMenu()
    }

    /** Slice of [lineIndex] from the loaded window, or a one-line FFI read on a miss. */
    private fun sliceForLine(lineIndex: Int): EditorLineSlice? {
        // `laidOutSlices` is indexed by line, while `layoutFirstRow` is a *visual row*
        // once soft wrap is on; the snapshot's first line is the right base in both
        // modes.
        val firstLine = viewportSnapshot?.firstLine ?: return session.viewport(lineIndex, 1).lines.firstOrNull()
        laidOutSlices.getOrNull(lineIndex - firstLine)?.let { return it }
        return session.viewport(lineIndex, 1).lines.firstOrNull()
    }

    /**
     * Layout used for a tap. A line that was truncated by the scroll window is measured
     * once with a window that reaches the tap (Q-T15-4); the result is not cached.
     */
    private fun layoutForTap(
        slice: EditorLineSlice,
        lineX: Float,
    ): LaidOutLine {
        val cached = layoutAt(slice.index)
        if (cached != null && (!cached.truncated || lineX <= cached.width)) return cached
        val window =
            maxOf(layoutWindowPx, lineX + lineHeight)
                .coerceIn(lineHeight.coerceAtLeast(1f), MAX_LINE_LAYOUT_WINDOW_PX)
        return layoutBuilder.layout(slice, window, tabWidth)
    }

    /** Tells the IME about the caret and the selected range (T-0031, I1). */
    private fun notifySelectionChanged() {
        selection = session.selection()
        val (start, end) = selectionUtf16()
        (context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)
            ?.updateSelection(this, start, end, -1, -1)
    }

    /**
     * Selection endpoints in UTF-16 code units for `updateSelection`.
     *
     * The caret is always one endpoint (T-0016), so the other one is derived from the
     * selected text length; a selection past the 1 MiB copy cap only reports the
     * caret, because its length cannot be measured without copying it.
     */
    private fun selectionUtf16(): Pair<Int, Int> {
        val caret = session.cursorUtf16Offset()
        val state = session.selection()
        if (state.isEmpty) return caret to caret
        if (state.byteCount > EditorSelectionState.MAX_SELECTED_TEXT_BYTES) return caret to caret
        val length = session.selectedText(EditorSelectionState.MAX_SELECTED_TEXT_BYTES).length
        val caretByte = session.cursor().byteOffset
        return if (state.endByte == caretByte) {
            (caret - length).coerceAtLeast(0) to caret
        } else {
            caret to caret + length
        }
    }

    // endregion

    // region selection (T-0031)

    /**
     * Long press: focus, end composing, select the word and start the extend drag.
     *
     * A long press on whitespace or below the last line only moves the caret
     * (Q-T31-4): the selection stays empty and no menu opens (W4).
     */
    private fun handleLongPress(
        touchX: Float,
        touchY: Float,
    ) {
        performClick()
        if (!isFocused) requestFocus()
        showKeyboard()
        dismissSelectionMenu()
        if (inputHandler.isComposing) {
            inputHandler.finishComposingText()
            refreshViewport(followCaret = false)
        }
        if (width <= 0 || height <= 0) return
        // Q-T21-2: the gutter is decoration; a long press there changes nothing.
        if (touchX < textOriginX()) {
            selectionDrag = DRAG_NONE
            return
        }
        val contentY = touchY + scrollY - paddingTop
        if (contentY > rowCount() * lineHeight) {
            session.moveCursor(Int.MAX_VALUE)
            syncFromSession()
            selectionDrag = DRAG_NONE
            refreshSelectionVisual(followCaret = true)
            notifySelectionChanged()
            return
        }
        if (!selectWordAt(touchX, touchY)) {
            // Whitespace or an empty line: only the caret moves (W4), no menu.
            selectionDrag = DRAG_NONE
            refreshSelectionVisual(followCaret = true)
            notifySelectionChanged()
            return
        }
        // The anchor stays at the pressed word start while the focus follows the finger.
        dragFixedByte = selection.startByte
        dragTouchX = touchX
        dragTouchY = touchY
        dragAutoScrollX = 0
        dragAutoScrollY = 0
        selectionDrag = DRAG_LONG_PRESS
        refreshSelectionVisual(followCaret = false)
        notifySelectionChanged()
        showSelectionMenu()
    }

    /**
     * Double tap: select the word under the tap and show the menu (Q-T31-7).
     *
     * The first tap already moved the caret; this one only replaces it with the word
     * selection. On whitespace or below the last line the selection stays empty and
     * only the menu is closed.
     */
    private fun handleDoubleTap(
        x: Float,
        y: Float,
    ) {
        if (width <= 0 || height <= 0) return
        if (!selectWordAt(x, y)) {
            dismissSelectionMenu()
            refreshSelectionVisual(followCaret = true)
            notifySelectionChanged()
            return
        }
        refreshSelectionVisual(followCaret = true)
        notifySelectionChanged()
        showSelectionMenu()
    }

    /**
     * Selects the word at a screen point and returns whether anything was selected.
     *
     * Shared by the long press and the double tap so both use the same blank-area
     * rule (below the last line is not a word) and the same Rust call.
     */
    private fun selectWordAt(
        x: Float,
        y: Float,
    ): Boolean {
        // Q-T21-2: a long press or double tap in the gutter selects nothing.
        if (x < textOriginX()) return false
        val contentY = y + scrollY - paddingTop
        if (contentY > rowCount() * lineHeight) return false
        val byte = byteOffsetAt(x, y) ?: return false
        session.selectWordAt(byte)
        syncFromSession()
        return !selection.isEmpty
    }

    /** Nearest handle under a screen point, respecting the 32 dp touch target. */
    private fun handleAt(
        x: Float,
        y: Float,
    ): SelectionHandleCenter? {
        if (!isFocused) return null
        return SelectionHandleGeometry.handleAt(
            handles = handleCenters,
            x = x,
            y = y,
            scrollX = scrollX,
            scrollY = scrollY,
            viewWidth = width,
            halfSize = handleHalfSize,
            touchRadius = handleTouchRadius,
        )
    }

    private fun beginHandleDrag(
        handle: SelectionHandleCenter,
        touchY: Float,
    ) {
        dismissSelectionMenu()
        stopEdgeAutoScroll()
        dragAutoScrollX = 0
        dragAutoScrollY = 0
        // The teardrop hangs below its line: remember that line and the grab point so
        // the drag counts line steps instead of reading the row under the finger.
        dragOriginLine = handle.lineIndex
        dragGrabContentY = touchY + scrollY - paddingTop
        doubleTapDetector.reset()
        when (handle.kind) {
            SelectionHandleKind.CARET -> selectionDrag = DRAG_CARET_HANDLE
            SelectionHandleKind.START -> {
                selectionDrag = DRAG_HANDLE_START
                dragFixedByte = selection.endByte
            }

            SelectionHandleKind.END -> {
                selectionDrag = DRAG_HANDLE_END
                dragFixedByte = selection.startByte
            }
        }
        invalidate()
    }

    private fun trackSelectionDrag(
        x: Float,
        y: Float,
    ) {
        dragTouchX = x
        dragTouchY = y
        applyDragTo(x, y)
        updateEdgeAutoScroll(x, y)
    }

    /** Moves the dragged endpoint to the character under the finger. */
    private fun applyDragTo(
        x: Float,
        y: Float,
    ) {
        if (width <= 0 || height <= 0) return
        val byte = byteForDrag(x, y) ?: return
        when (selectionDrag) {
            DRAG_CARET_HANDLE -> session.moveCursor(byte)
            DRAG_HANDLE_START -> session.setSelection(byte, dragFixedByte)
            DRAG_HANDLE_END -> session.setSelection(dragFixedByte, byte)
            DRAG_LONG_PRESS, DRAG_MOUSE -> session.setSelection(dragFixedByte, byte)
            else -> return
        }
        syncFromSession()
        // A drag that leaves the loaded three-screen window needs one `viewport` call;
        // inside the window the drag never touches the session beyond the selection.
        // The anchor is a *row*: passing the logical line index would load the wrong
        // window once soft wrap is on.
        if (!selectionInLoadedWindow()) {
            loadViewport(visibleRows, caretRow() ?: firstVisibleRow())
        }
        ensureVisibleLinesLaidOut()
        refreshSelectionVisual(followCaret = false)
    }

    /**
     * UTF-8 byte offset for a drag at screen (x, y).
     *
     * A handle drag resolves its line from the grabbed handle (see
     * [SelectionHandleGeometry.lineForHandleDrag]), so dragging the teardrop below a
     * line never jumps to the next line; a long-press drag uses the row under the
     * finger. Both map x on the resolved line, and the blank area below the last line
     * counts as the last line.
     */
    private fun byteForDrag(
        x: Float,
        y: Float,
    ): Int? {
        val row = rowForDrag(y)
        // W2: a long-press drag only extends inside the loaded rows (it must not scroll).
        if (selectionDrag == DRAG_LONG_PRESS && rowAt(row) == null) return null
        return byteAtRow(row, x)
    }

    /** Row an active drag targets; see [byteForDrag]. */
    private fun rowForDrag(y: Float): Int =
        when (selectionDrag) {
            DRAG_CARET_HANDLE, DRAG_HANDLE_START, DRAG_HANDLE_END ->
                SelectionHandleGeometry.lineForHandleDrag(
                    grabLine = dragOriginLine,
                    grabContentY = dragGrabContentY,
                    currentContentY = y + scrollY - paddingTop,
                    lineHeight = lineHeight,
                    lineCount = rowCount(),
                )
            else -> rowUnderFinger(y)
        }

    /** Row under a screen y; blank space below the last row counts as the last row. */
    private fun rowUnderFinger(y: Float): Int {
        val contentY = y + scrollY - paddingTop
        val last = (rowCount() - 1).coerceAtLeast(0)
        if (contentY > rowCount() * lineHeight) return last
        return EditorScrollGeometry.lineForContentY(contentY, lineHeight, rowCount())
    }

    private fun finishSelectionDrag(showMenu: Boolean = true) {
        selectionDrag = DRAG_NONE
        stopEdgeAutoScroll()
        syncFromSession()
        refreshSelectionVisual(followCaret = false)
        notifySelectionChanged()
        // Q-T30-4: the mouse opens the menu only on a right click, a drag ends silently.
        if (showMenu && !selection.isEmpty) showSelectionMenu()
    }

    /**
     * Refreshes the selection and the caret from the session without a `viewport`
     * call: a handle drag can call `setSelection` once per frame, and the cached
     * snapshot must still hold the current caret for the caret geometry.
     */
    private fun syncFromSession() {
        selection = session.selection()
        val snapshot = viewportSnapshot ?: return
        viewportSnapshot = snapshot.copy(cursor = session.cursor(), selection = selection)
    }

    /** `true` when both endpoints are inside the lines currently in memory. */
    private fun selectionInLoadedWindow(): Boolean {
        if (selection.isEmpty || laidOutSlices.isEmpty()) return true
        val first = laidOutSlices.first().startByte
        val lastSlice = laidOutSlices.last()
        val last = lastSlice.startByte + Utf8Offsets.utf8Length(lastSlice.text)
        return selection.startByte >= first && selection.endByte <= last
    }

    // region edge auto-scroll

    private var edgeScrollScheduled = false

    private val edgeScrollRunnable =
        object : Runnable {
            override fun run() {
                edgeScrollScheduled = false
                if (selectionDrag == DRAG_NONE || (dragAutoScrollX == 0 && dragAutoScrollY == 0)) return
                val beforeX = scrollX
                val beforeY = scrollY
                scrollContentBy(dragAutoScrollX * lineHeight, dragAutoScrollY * lineHeight)
                if (scrollX != beforeX || scrollY != beforeY) applyDragTo(dragTouchX, dragTouchY)
                if (scrollX != beforeX || scrollY != beforeY) startEdgeAutoScroll()
            }
        }

    private fun updateEdgeAutoScroll(
        x: Float,
        y: Float,
    ) {
        if (selectionDrag == DRAG_LONG_PRESS) {
            // W2: extending a long-press selection must not scroll the viewport.
            dragAutoScrollX = 0
            dragAutoScrollY = 0
        } else {
            val edge = dp(EDGE_SCROLL_DP)
            dragAutoScrollY =
                when {
                    y < paddingTop + edge -> -1
                    y > height - paddingBottom - edge -> 1
                    else -> 0
                }
            dragAutoScrollX =
                when {
                    x < textOriginX() + edge -> -1
                    x > width - paddingRight - edge -> 1
                    else -> 0
                }
        }
        if (dragAutoScrollX != 0 || dragAutoScrollY != 0) startEdgeAutoScroll() else stopEdgeAutoScroll()
    }

    private fun startEdgeAutoScroll() {
        if (edgeScrollScheduled) return
        edgeScrollScheduled = true
        postOnAnimation(edgeScrollRunnable)
    }

    private fun stopEdgeAutoScroll() {
        dragAutoScrollX = 0
        dragAutoScrollY = 0
        if (edgeScrollScheduled) {
            removeCallbacks(edgeScrollRunnable)
            edgeScrollScheduled = false
        }
    }

    // endregion

    /**
     * Recomputes the highlight rows and handle centers from the current selection and
     * the loaded rows. Runs on selection/layout changes, never from `onDraw`.
     */
    private fun rebuildSelectionVisuals() {
        val snapshot = viewportSnapshot
        if (snapshot == null) {
            selectionRows = emptyList()
            handleCenters = emptyList()
            return
        }
        if (selection.isEmpty) {
            selectionRows = emptyList()
            handleCenters = if (isFocused) caretHandleCenter()?.let { listOf(it) } ?: emptyList() else emptyList()
            return
        }
        if (softWrapEnabled) {
            selectionRows = wrappedSelectionRows()
            handleCenters = buildHandleCenters(rowOfByte(selection.startByte), rowOfByte(selection.endByte))
            return
        }
        val startLine = endpointLineIndex(selection.startByte, preferLast = false)
        val endLine = endpointLineIndex(selection.endByte, preferLast = true)
        selectionRows =
            EditorSelectionGeometry.rows(
                selection = selection,
                slices = laidOutSlices,
                layoutFor = { slice -> selectionLayout(slice, startLine, endLine) },
                firstVisibleLine = layoutFirstRow,
                visibleLineCount = laidOutRows.size,
                paddingLeft = textOriginX(),
                paddingTop = paddingTop.toFloat(),
                lineHeight = lineHeight,
            )
        handleCenters = buildHandleCenters(startLine, endLine)
    }

    /**
     * Selection rectangles for the wrapped rows (T-0034).
     *
     * Each row is treated as a "line" whose content is the segment text, so the shared
     * [EditorSelectionGeometry] produces one rectangle per segment with no gap at a
     * wrap boundary. The row's global index is passed as `lineIndex`, and
     * `paddingTop + row * lineHeight` is exactly the row's top edge.
     */
    private fun wrappedSelectionRows(): List<SelectionRowRect> {
        val slices = ArrayList<EditorLineSlice>(laidOutRows.size)
        val layouts = HashMap<Int, LaidOutLine>(laidOutRows.size)
        for (entry in laidOutRows) {
            slices += EditorLineSlice(index = entry.row, startByte = entry.startByte, text = entry.layout.text)
            layouts[entry.row] = entry.layout
        }
        return EditorSelectionGeometry.rows(
            selection = selection,
            slices = slices,
            layoutFor = { slice -> layouts[slice.index] },
            // The synthetic slices are indexed by *global* visual row, so the visible
            // window must start at the first loaded row rather than at 0: `rows()`
            // drops `slice.index < firstVisibleLine`, which would hide every row once
            // the window does not begin at the top of the document.
            firstVisibleLine = layoutFirstRow,
            visibleLineCount = slices.size,
            paddingLeft = textOriginX(),
            paddingTop = paddingTop.toFloat(),
            lineHeight = lineHeight,
        )
    }

    /** Global row of [byte] among the loaded rows; `-1` when it is outside them. */
    private fun rowOfByte(byte: Int): Int {
        var candidate = -1
        for (entry in laidOutRows) {
            val end = entry.startByte + Utf8Offsets.utf8Length(entry.layout.text)
            if (byte < entry.startByte) break
            candidate = entry.row
            if (byte < end) break
        }
        return candidate
    }

    /** Line index of the loaded line containing [byte], or -1 when outside the window. */
    private fun endpointLineIndex(
        byte: Int,
        preferLast: Boolean,
    ): Int {
        var found = -1
        for (slice in laidOutSlices) {
            val end = slice.startByte + Utf8Offsets.utf8Length(slice.text)
            if (byte in slice.startByte..end) {
                found = slice.index
                if (!preferLast) return found
            }
        }
        return found
    }

    /**
     * Layout for a line crossed by the selection: endpoint lines are measured once with
     * the wide window so a selection past a truncated prefix maps to the real column
     * (Q-T15-4); middle lines keep their cached (possibly truncated) layout.
     */
    private fun selectionLayout(
        slice: EditorLineSlice,
        startLine: Int,
        endLine: Int,
    ): LaidOutLine? {
        val cached = layoutAt(slice.index) ?: return null
        if (!cached.truncated || (slice.index != startLine && slice.index != endLine)) return cached
        return layoutBuilder.layout(slice, MAX_LINE_LAYOUT_WINDOW_PX, tabWidth)
    }

    private fun buildHandleCenters(
        startRow: Int,
        endRow: Int,
    ): List<SelectionHandleCenter> {
        if (startRow < 0 || endRow < 0) return emptyList()
        val firstVisible = firstVisibleRow()
        val lastVisibleExclusive = firstVisible + visibleRows
        val centers = ArrayList<SelectionHandleCenter>(2)
        if (startRow in firstVisible until lastVisibleExclusive) {
            endpointCenter(selection.startByte, startRow, SelectionHandleKind.START)?.let(centers::add)
        }
        if (endRow in firstVisible until lastVisibleExclusive) {
            endpointCenter(selection.endByte, endRow, SelectionHandleKind.END)?.let(centers::add)
        }
        return centers
    }

    private fun endpointCenter(
        byte: Int,
        row: Int,
        kind: SelectionHandleKind,
    ): SelectionHandleCenter? {
        val entry = rowAt(row) ?: return null
        val text = entry.layout.text
        // Wrap off: an endpoint past the truncated prefix needs a wider measurement
        // (Q-T15-4); wrapped segments always fit, so they use their row layout.
        val layout =
            if (!softWrapEnabled && entry.layout.truncated) {
                laidOutSlices
                    .firstOrNull { it.index == entry.lineIndex }
                    ?.let { layoutBuilder.layout(it, MAX_LINE_LAYOUT_WINDOW_PX, tabWidth) }
                    ?: entry.layout
            } else {
                entry.layout
            }
        val prefix = (byte - entry.startByte).coerceIn(0, Utf8Offsets.utf8Length(entry.layout.text))
        val x = textOriginX() + layout.xForTextIndex(Utf8Offsets.byteToUtf16Index(layout.text, prefix))
        val top = rowTop(row)
        return SelectionHandleCenter(
            kind = kind,
            x = x,
            y = top + lineHeight + handleGap,
            lineBottom = top + lineHeight,
            lineIndex = row,
        )
    }

    private fun caretHandleCenter(): SelectionHandleCenter? {
        val caret = caretRect ?: return null
        val row = caretRow() ?: return null
        return SelectionHandleGeometry.caretCenter(
            caretX = caret.left + caretInset,
            lineTop = caret.top,
            lineHeight = lineHeight,
            gap = handleGap,
            lineIndex = row,
        )
    }

    /** Rebuilds the highlight/handles and optionally scrolls the caret into view. */
    private fun refreshSelectionVisual(followCaret: Boolean) {
        if (viewportSnapshot == null) return
        updateCaretGeometry()
        if (followCaret) {
            val caret = caretRect
            if (caret != null) {
                val row = caretRow() ?: ((caret.top - paddingTop) / lineHeight).roundToInt()
                scrollY =
                    EditorScrollGeometry.scrollYToRevealRow(
                        row = row,
                        lineHeight = lineHeight,
                        scrollY = scrollY,
                        contentHeight = contentHeight(),
                    )
                clampScrollOffsets()
                revealCaretHorizontally()
                clampScrollOffsets()
            }
        }
        // Revealing a selection endpoint can move the viewport outside the loaded rows
        // (a handle drag or a Shift-tap from far away); a drag can also clamp the scroll
        // while the selection was already loaded.
        ensureVisibleLinesLaidOut()
        refreshLineLabels()
        invalidate()
    }

    // endregion

    // region clipboard and floating menu (T-0031)

    private fun dismissSelectionMenu() {
        selectionMenuPending = false
        selectionMenu.dismiss()
    }

    /**
     * Hides the menu while the finger or a fling moves the content (T-0031).
     *
     * Showing it again on every dragged frame made it chase the text, so a scroll only
     * records that the menu is pending; [showPendingSelectionMenu] reopens it when the
     * drag ends or the fling settles.
     */
    private fun hideSelectionMenuForScroll() {
        selectionMenuPending = !selection.isEmpty
        selectionMenu.dismiss()
    }

    /** Reopens the menu after a scroll, when a selection is still around. */
    private fun showPendingSelectionMenu() {
        if (!selectionMenuPending) return
        selectionMenuPending = false
        showSelectionMenu()
    }

    /**
     * Shows Copy/Cut/Paste above the selection, or below when there is no room.
     *
     * The menu only exists for a non-empty selection (Q-T31-4); Paste is disabled
     * when the clipboard holds no plain text.
     */
    private fun showSelectionMenu() {
        if (selection.isEmpty || width <= 0 || height <= 0 || !isAttachedToWindow) {
            dismissSelectionMenu()
            return
        }
        val topRow = firstVisibleRow()
        val bottomRowExclusive = topRow + visibleRows
        var left = Float.MAX_VALUE
        var right = -Float.MAX_VALUE
        var top = Float.MAX_VALUE
        var bottom = -Float.MAX_VALUE
        for (row in selectionRows) {
            if (row.lineIndex < topRow || row.lineIndex >= bottomRowExclusive) continue
            left = minOf(left, row.left)
            right = maxOf(right, row.right)
            top = minOf(top, row.top)
            bottom = maxOf(bottom, row.bottom)
        }
        if (left > right || top > bottom) {
            dismissSelectionMenu()
            return
        }
        val pasteEnabled = clipboardPlainText() != null
        selectionMenu.show(pasteEnabled = pasteEnabled) { menuWidth, menuHeight ->
            val w = width.toFloat()
            SelectionMenuGeometry.placement(
                anchorLeft = (left - scrollX).coerceIn(0f, w),
                anchorRight = (right - scrollX).coerceIn(0f, w),
                anchorTop = top - scrollY,
                anchorBottom = bottom - scrollY,
                menuWidth = menuWidth,
                menuHeight = menuHeight,
                viewWidth = width,
                viewHeight = height,
                paddingTop = paddingTop,
                paddingBottom = paddingBottom,
                margin = dp(MENU_MARGIN_DP),
                // The teardrops hang `gap` plus half a shape below the last selected
                // line; clear them so a flipped menu never covers the handles.
                belowClearance = handleGap + handleHalfSize,
            )
        }
    }

    private fun clipboardManager(): ClipboardManager? = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager

    /**
     * Plain text on the clipboard, or `null` for an empty/URI/Intent clip.
     *
     * URI and Intent clips are ignored on purpose (T-0031): pasting a file path or a
     * share target into a document is not a text edit.
     */
    private fun clipboardPlainText(): String? {
        val clip =
            try {
                clipboardManager()?.primaryClip
            } catch (error: SecurityException) {
                Log.w(LOG_TAG, "clipboard read denied", error)
                null
            } ?: return null
        if (clip.itemCount == 0) return null
        val item = clip.getItemAt(0)
        if (item.uri != null || item.intent != null) return null
        return item.text?.toString()
    }

    /** Copy (or cut) the selection; Rust supplies the bounded text (Q-T31-6). */
    private fun copySelection(deleteAfterCopy: Boolean) {
        val state = session.selection()
        selection = state
        if (state.isEmpty) {
            dismissSelectionMenu()
            return
        }
        val text = session.selectedText(EditorSelectionState.MAX_SELECTED_TEXT_BYTES)
        if (text.isEmpty()) {
            Log.w(LOG_TAG, "selection copy produced no text (bytes=${state.byteCount})")
            dismissSelectionMenu()
            return
        }
        val manager = clipboardManager()
        if (manager == null) {
            toast(R.string.editor_clipboard_failed)
            dismissSelectionMenu()
            return
        }
        try {
            manager.setPrimaryClip(ClipData.newPlainText(getContext().getString(R.string.app_name), text))
        } catch (error: RuntimeException) {
            Log.w(LOG_TAG, "clipboard write failed", error)
            toast(R.string.editor_clipboard_failed)
            dismissSelectionMenu()
            return
        }
        dismissSelectionMenu()
        val truncated = state.byteCount > EditorSelectionState.MAX_SELECTED_TEXT_BYTES
        if (truncated) {
            // A cut would delete more than it copied: copy the prefix, keep the text.
            toast(
                getContext().getString(
                    R.string.editor_selection_too_large,
                    android.text.format.Formatter.formatShortFileSize(
                        getContext(),
                        EditorSelectionState.MAX_SELECTED_TEXT_BYTES.toLong(),
                    ),
                ),
            )
            return
        }
        if (deleteAfterCopy) {
            session.deleteRange(state.startByte, state.endByte)
            refreshViewport()
            notifySelectionChanged()
        }
    }

    /** Insert clipboard text at the caret, replacing the selection (one undo step). */
    private fun pasteFromClipboard() {
        dismissSelectionMenu()
        val text = clipboardPlainText()
        if (text == null) {
            toast(R.string.editor_paste_unsupported)
            return
        }
        if (text.isEmpty()) return
        session.insertText(text)
        refreshViewport()
        notifySelectionChanged()
    }

    private fun toast(message: Int) {
        Toast.makeText(getContext(), message, Toast.LENGTH_SHORT).show()
    }

    private fun toast(message: String) {
        Toast.makeText(getContext(), message, Toast.LENGTH_SHORT).show()
    }

    // endregion

    // region viewport and rendering

    override fun onSizeChanged(
        width: Int,
        height: Int,
        oldWidth: Int,
        oldHeight: Int,
    ) {
        super.onSizeChanged(width, height, oldWidth, oldHeight)
        // A layout depends on the width (the x window it was measured against), not on
        // the height; only a width change invalidates every entry. The IME opening or
        // closing (adjustResize) changes the height alone, so the cache survives it and
        // only the row count / capacity is recomputed (T-0014).
        val rows = visibleRowsFor(height)
        visibleRows = rows
        if (width != oldWidth) {
            layoutCache = EditorLineLayoutCache(layoutBuilder, EditorLineLayoutCache.capacityFor(rows))
            layoutWindowPx = 0f
            maxLineWidth = 0f
        } else {
            ensureCacheCapacity(rows)
        }
        // A height change (IME opening) does not touch the cache, but the gutter and
        // the layout window still follow the view width and padding (T-0021).
        updateGutterWidth()
        refreshViewport()
        // A width change also changes the columns per row (ADR-0003 §5).
        requestWrapColumnsIfNeeded()
    }

    /**
     * Reloads the visible lines from the Rust session. Called after edits and size
     * changes, never from `onDraw` or a scroll frame that stays inside the loaded window.
     *
     * One `viewport` call fetches the visible rows plus one prefetch screen above and
     * below (Q-T14-2); each row is laid out once per document version and font (T-0014).
     */
    fun refreshViewport() {
        refreshViewport(followCaret = true)
    }

    // region bottom action bar (T-0028)

    /**
     * Applies the bottom bar's Shift toggle.
     *
     * Switching it on records the current caret as the anchor (Q-T28-3); switching it
     * off stops extending the selection. Repeated calls with the same value do nothing,
     * so the screen can call this from every recomposition.
     */
    fun setShiftSelecting(active: Boolean) {
        if (active == shiftSelecting) return
        shiftSelecting = active
        if (active) {
            // Use the cached caret, so tapping Shift is not an FFI round trip (P).
            shiftAnchorByte = viewportSnapshot?.cursor?.byteOffset ?: session.cursor().byteOffset
        }
    }

    /** Bottom-bar Undo: one undo group, then a full refresh (T-0028, E1). */
    fun undoBarAction(): Boolean {
        if (session.undo() == null) return false
        finishBarAction(editorInteraction = false)
        return true
    }

    /** Bottom-bar Redo: one redo group, then a full refresh (T-0028, E1). */
    fun redoBarAction(): Boolean {
        if (session.redo() == null) return false
        finishBarAction(editorInteraction = false)
        return true
    }

    /** Bottom-bar arrow: collapses a selection, then moves by [deltaChars] characters. */
    fun moveCaretHorizontalBarAction(deltaChars: Int) {
        inputHandler.moveHorizontal(deltaChars)
        finishBarAction(editorInteraction = true)
    }

    /** Bottom-bar arrow: collapses a selection, then moves by [deltaLines] rows. */
    fun moveCaretVerticalBarAction(deltaLines: Int) {
        if (softWrapEnabled) {
            moveCaretVertically(deltaLines, extend = false)
            finishBarAction(editorInteraction = true)
            return
        }
        inputHandler.moveVertical(deltaLines)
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
        val caret = caretRow() ?: return
        val targetRow = (caret + deltaRows).coerceIn(0, (visualRowCount - 1).coerceAtLeast(0))
        if (targetRow == caret) {
            finishBarAction(editorInteraction = true)
            return
        }
        val caretX = caretRect?.left ?: textOriginX()
        val location = session.lineAtVisualRow(targetRow)
        val line = sliceForLine(location.line) ?: return
        val (base, segments) = segmentsFrom(line, location.segment)
        val segment = segments.getOrNull((location.segment - base).coerceAtLeast(0)) ?: return
        val layout = segmentLayout(line, segment)
        val indexInSegment = layout.textIndexForX(caretX - textOriginX())
        val utf16 = segment.startUtf16 + indexInSegment
        val byte = line.startByte + Utf8Offsets.utf8Length(line.text.substring(0, utf16.coerceIn(0, line.text.length)))
        if (extend) {
            val anchor = selectionAnchorForExtension()
            session.setSelection(anchor, byte)
        } else {
            session.moveCursor(byte)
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
        if (editorInteraction) onEditorInteraction()
        dismissSelectionMenu()
        refreshViewport()
        notifySelectionChanged()
    }

    // endregion

    private fun refreshViewport(followCaret: Boolean) {
        if (width <= 0 || height <= 0) return
        if (contentHeight() <= 0f) return
        val rows = updateVisibleRows()

        // Anchor the fetch on the rows the user is looking at, not on the caret: after
        // scrolling away from the caret a tap only *reveals* the caret, so a window
        // loaded around the old caret would leave the visible rows without layouts and
        // part of the text would not be painted. The reveal below moves the viewport at
        // most one screen, and [ensureVisibleLinesLaidOut] covers the rest.
        loadViewport(rows, firstVisibleRow())

        if (followCaret) {
            // S4 / V7: after an edit, a caret move or a size change the caret row is
            // scrolled into view with the smallest possible movement.
            scrollY =
                EditorScrollGeometry.scrollYToRevealRow(
                    row = caretRow() ?: firstVisibleRow(),
                    lineHeight = lineHeight,
                    scrollY = scrollY,
                    contentHeight = contentHeight(),
                )
            clampScrollOffsets()
            revealCaretHorizontally()
            clampScrollOffsets()
        }
        // Load whatever the (possibly clamped, possibly revealed) viewport needs. This
        // covers the caret jump case, a clamp after the document or the view height
        // changed, and the `followCaret = false` refresh at the start of a touch.
        ensureVisibleLinesLaidOut()
        invalidate()
    }

    private fun updateVisibleRows(): Int {
        val rows = visibleRowsFor(height)
        ensureCacheCapacity(rows)
        visibleRows = rows
        return rows
    }

    /**
     * Fetches the rows around [anchorRow] (one more screen on each side) and lays out
     * their segments (T-0014, T-0034).
     *
     * With soft wrap on, the line range is derived from the Rust row index
     * (`lineAtVisualRow`), so a 10 MB single-line document still fetches about three
     * screens of lines (ADR-0003 §6) and a deep segment starts at its checkpoint.
     */
    private fun loadViewport(
        rows: Int,
        anchorRow: Int,
    ) {
        val windowRows = rows * SCREENS_LAID_OUT
        val firstRow = (anchorRow - rows).coerceAtLeast(0)
        var startSegment = 0
        val viewport: EditorViewportSnapshot =
            if (softWrapEnabled && wrapColumns > 0) {
                val start = session.lineAtVisualRow(firstRow)
                startSegment = start.segment
                val end = session.lineAtVisualRow((firstRow + windowRows - 1).coerceAtLeast(0))
                val lineSpan = (end.line - start.line + 1).coerceAtLeast(1)
                session.viewport(start.line, minOf(lineSpan, MAX_VIEWPORT_LINES))
            } else {
                session.viewport(firstRow, minOf(windowRows, MAX_VIEWPORT_LINES))
            }
        viewportSnapshot = viewport
        laidOutSlices = viewport.lines
        loadedFirstLine = viewport.firstLine
        loadedLineCount = viewport.lines.size.coerceAtLeast(1)
        layoutFirstRow = viewport.firstVisualRow + if (softWrapEnabled) startSegment else 0
        lineCount = viewport.lineCount
        visualRowCount = if (softWrapEnabled) viewport.visualRowCount.coerceAtLeast(1) else viewport.lineCount
        // The gutter width follows the line count, and the layout window depends on it.
        updateGutterWidth()

        if (viewport.version != reportedVersion) {
            reportedVersion = viewport.version
            onVersionChanged(viewport.version)
        }

        layoutAllRows(viewport, rows)
        updateCaretGeometry()
        clampScrollOffsets()

        if (firstViewportStartedNanos != 0L) {
            val elapsedMillis = (System.nanoTime() - firstViewportStartedNanos) / NANOS_PER_MILLI
            Log.i(LOG_TAG, "first viewport after open: ${elapsedMillis}ms")
            firstViewportStartedNanos = 0
        }
    }

    /**
     * Lays out the loaded window into rows (T-0014, T-0034).
     *
     * With soft wrap off, a row is a whole logical line measured with the horizontal
     * window (unchanged from T-0014). With it on, a row is one wrapped segment measured
     * against the text area width; segments start at the nearest checkpoint, so a very
     * long line never scans from its start (ADR-0003 §7).
     */
    private fun layoutAllRows(
        viewport: EditorViewportSnapshot,
        rows: Int,
    ) {
        val window = if (softWrapEnabled) textAreaWidthPx().toFloat() else computeLayoutWindowPx()
        if (window != layoutWindowPx) {
            layoutWindowPx = window
            layoutCache.invalidateAll()
        }
        if (laidOutVersion != viewport.version) {
            laidOutVersion = viewport.version
            maxLineWidth = 0f
        }
        val lastRowExclusive = layoutFirstRow + rows * SCREENS_LAID_OUT
        val firstLineIndex = viewport.lines.firstOrNull()?.index ?: 0
        val startSegment = layoutFirstRow - viewport.firstVisualRow
        val highlightSpans = viewport.spans
        val result = ArrayList<SegmentRow>(rows * SCREENS_LAID_OUT)
        var row = layoutFirstRow
        var widest = maxLineWidth
        for (line in viewport.lines) {
            if (row >= lastRowExclusive) break
            if (!softWrapEnabled) {
                val layout = layoutCache.layoutFor(documentId, viewport.version, fontConfig, line, window, tabWidth)
                if (layout.width > widest) widest = layout.width
                result +=
                    SegmentRow(
                        row,
                        line.index,
                        0,
                        0,
                        line.text.length,
                        line.startByte,
                        layout,
                        SyntaxHighlightRuns.runsForRow(line.startByte, layout.text, layout.displayText, highlightSpans, tabWidth),
                    )
                row += 1
                continue
            }
            val fromSegment = if (line.index == firstLineIndex) startSegment.coerceAtLeast(0) else 0
            val (base, segments) = segmentsFrom(line, fromSegment)
            for (index in (fromSegment - base).coerceAtLeast(0) until segments.size) {
                if (row >= lastRowExclusive) break
                val segment = segments[index]
                val slice = segmentSlice(line, segment)
                val layout = layoutBuilder.layout(slice, window.coerceAtLeast(1f), tabWidth)
                result +=
                    SegmentRow(
                        row,
                        line.index,
                        base + index,
                        segment.startUtf16,
                        segment.endUtf16,
                        slice.startByte,
                        layout,
                        SyntaxHighlightRuns.runsForRow(slice.startByte, layout.text, layout.displayText, highlightSpans, tabWidth),
                    )
                row += 1
            }
        }
        maxLineWidth = widest
        laidOutRows = result
        appliedHighlightVersion = viewport.highlightedVersion
        refreshLineLabels()
    }

    /**
     * Wrapped segments of [line] starting at the checkpoint at or before [fromSegment].
     *
     * Returns the segment index of the first entry, so the caller can map positions.
     * Without checkpoints this is the whole line and `0`.
     */
    private fun segmentsFrom(
        line: EditorLineSlice,
        fromSegment: Int,
    ): Pair<Int, List<VisualSegment>> {
        if (wrapColumns <= 0) return 0 to listOf(VisualSegment(0, line.text.length, 0))
        var base = 0
        var baseUtf16 = 0
        for (checkpoint in line.wrapCheckpoints) {
            if (checkpoint.segment <= fromSegment) {
                base = checkpoint.segment
                baseUtf16 = checkpoint.utf16Offset
            } else {
                break
            }
        }
        if (baseUtf16 == 0) {
            return base to SoftWrap.wrap(line.text, wrapColumns, wrapMeasurer, tabWidth)
        }
        val rest = line.text.substring(baseUtf16)
        val segments =
            SoftWrap.wrap(rest, wrapColumns, wrapMeasurer, tabWidth).map {
                VisualSegment(it.startUtf16 + baseUtf16, it.endUtf16 + baseUtf16, it.startColumn)
            }
        return base to segments
    }

    /** Index of the wrapped segment of [line] that shows [utf16] (ADR-0003 §7). */
    private fun segmentOf(
        line: EditorLineSlice,
        utf16: Int,
    ): Int {
        if (!softWrapEnabled) return 0
        var base = 0
        var baseUtf16 = 0
        for (checkpoint in line.wrapCheckpoints) {
            if (checkpoint.utf16Offset <= utf16) {
                base = checkpoint.segment
                baseUtf16 = checkpoint.utf16Offset
            } else {
                break
            }
        }
        val offset = (utf16 - baseUtf16).coerceAtLeast(0)
        val text = if (baseUtf16 == 0) line.text else line.text.substring(baseUtf16)
        return base + SoftWrap.segmentIndexFor(SoftWrap.wrap(text, wrapColumns, wrapMeasurer, tabWidth), offset)
    }

    /** Slice of one wrapped segment, in the units [LineLayoutBuilder] measures. */
    private fun segmentSlice(
        line: EditorLineSlice,
        segment: VisualSegment,
    ): EditorLineSlice =
        EditorLineSlice(
            index = line.index,
            startByte = line.startByte + Utf8Offsets.utf8Length(line.text.substring(0, segment.startUtf16)),
            text = line.text.substring(segment.startUtf16, segment.endUtf16),
        )

    /** Visual row of the caret, or `null` when the caret line is not loaded. */
    private fun caretRow(): Int? {
        val snapshot = viewportSnapshot ?: return null
        val line = sliceForLine(snapshot.cursor.line) ?: return null
        val utf16 = Utf8Offsets.byteToUtf16Index(line.text, snapshot.cursor.columnBytes)
        return rowForLineSegment(line.index, segmentOf(line, utf16))
    }

    /** Global row of [segment] of [lineIndex], using the loaded rows when possible. */
    private fun rowForLineSegment(
        lineIndex: Int,
        segment: Int,
    ): Int {
        laidOutRows.firstOrNull { it.lineIndex == lineIndex && it.segment == segment }?.let { return it.row }
        if (!softWrapEnabled) return lineIndex
        return session.visualRowOfLine(lineIndex) + segment
    }

    private fun updateCaretGeometry() {
        val snapshot = viewportSnapshot ?: return
        caretRect = caretRect(snapshot)
        composingUnderlines = composingUnderlines(snapshot)
        selection = snapshot.selection
        rebuildSelectionVisuals()
    }

    private fun visibleRowsFor(height: Int): Int = ((height - paddingTop - paddingBottom).toFloat() / lineHeight).toInt().coerceAtLeast(1)

    private fun ensureCacheCapacity(rows: Int) {
        layoutCache.ensureCapacity(EditorLineLayoutCache.capacityFor(rows))
    }

    /** Line drawn at the top of the viewport; `0` after a document is opened (V9). */
    val firstVisibleLine: Int
        get() = firstLine

    /** Image-space x offset used by tests and the accessibility scroll description. */
    internal val scrollXPixels: Float
        get() = scrollX

    /** Image-space y offset used by tests. */
    internal val scrollYPixels: Float
        get() = scrollY

    /** Test hook (T-0030): current `(scrollX, scrollY)` of the wheel and drag tests. */
    internal fun scrollOffsetsForTest(): Pair<Float, Float> = scrollOffsets()

    /** Test hook (T-0030): how often the view asked the IME to open (U5). */
    internal fun keyboardShowCountForTest(): Int = keyboardShowCount

    /**
     * Test hook (screenshot fix): plants the IME state read at window focus loss.
     *
     * The IME lives in another process, so an instrumented test cannot reliably open or
     * close it; it plants the state the view would have observed instead.
     */
    internal fun recordKeyboardAtWindowFocusLossForTest(open: Boolean) {
        keyboardOpenAtWindowFocusLoss = open
    }

    /**
     * Test hook (T-0014): drawable text of [lineIndex]'s first segment when it is drawn.
     *
     * Returns `null` for lines outside the drawn rows (including prefetch rows above or
     * below the viewport), so tests can assert both the drawn content and the range.
     */
    internal fun visibleTextAt(lineIndex: Int): String? {
        val entry = laidOutRows.firstOrNull { it.lineIndex == lineIndex && it.segment == 0 } ?: return null
        return entry.layout.displayText.takeIf { isRowDrawn(entry.row) }
    }

    /** Test hook (T-0034): drawable text of visual [row] when it is drawn. */
    internal fun visibleRowTextAt(row: Int): String? {
        val entry = rowAt(row) ?: return null
        return entry.layout.displayText.takeIf { isRowDrawn(row) }
    }

    /** `true` when [row] is inside the painted range (T-0014). */
    private fun isRowDrawn(row: Int): Boolean {
        val top = firstVisibleRow()
        return row in top until top + visibleRows + 1
    }

    /** Test hook (T-0034): total visual rows after soft wrap (equals lines when off). */
    internal fun visualRowCountForTest(): Int = visualRowCount

    /** Test hook (T-0034): `true` when the wrapped geometry is active. */
    internal fun softWrapEnabledForTest(): Boolean = softWrapEnabled

    /**
     * Test hook (T-0034): top edge of [segment] of [line] in content coordinates.
     *
     * Returns `null` when the row cannot be resolved.
     */
    internal fun rowTopForTest(
        line: Int,
        segment: Int = 0,
    ): Float? = rowTop(rowForLineSegment(line, segment))

    /** Test hook (T-0014): number of cached line layouts. */
    internal fun cachedLayoutCount(): Int = layoutCache.size

    /** Test hook (T-0015): tap without synthesizing a MotionEvent. */
    internal fun moveCaretForTest(
        x: Float,
        y: Float,
    ) {
        dismissSelectionMenu()
        moveCaretTo(x, y)
    }

    /** Test hook (T-0015): scroll without synthesizing a MotionEvent. */
    internal fun scrollContentForTest(
        dx: Float,
        dy: Float,
    ) {
        scrollContentBy(dx, dy)
    }

    /** Test hook (T-0015): maximum horizontal offset. */
    internal fun maxScrollXPixels(): Float = maxScrollX()

    /** Test hook (T-0015): maximum vertical offset. */
    internal fun maxScrollYPixels(): Float = maxScrollY()

    /** Test hook (T-0015): baseline-to-baseline distance in px. */
    internal fun lineHeightPx(): Float = lineHeight

    /** Test hook (T-0021): body font size in sp. */
    internal fun textSizeSpForTest(): Int = textSizeSp

    /** Test hook (T-0021): `true` while the line-number gutter is shown. */
    internal fun lineNumbersVisibleForTest(): Boolean = lineNumbersVisible

    /** Test hook (T-0021): number of fully visible rows at the current font size. */
    internal fun visibleRowsForTest(): Int = visibleRows

    /** Test hook (T-0021): width of the gutter in px, `0` while it is hidden. */
    internal fun gutterWidthPixels(): Float = gutterWidth

    /** Test hook (T-0021): content x where the text starts (padding plus gutter). */
    internal fun textOriginXPixels(): Float = textOriginX()

    /** Test hook (T-0021): cached label of a document line, or `null` outside the drawn range. */
    internal fun lineNumberLabelForTest(lineIndex: Int): String? = lineNumberLabels.labelAt(lineIndex)

    /** Test hook (T-0015): caret x in view coordinates, or `null` when not loaded. */
    internal fun caretScreenXPixels(): Float? = caretRect?.let { it.left + caretInset - scrollX }

    // region test hooks (T-0031)

    /** Test hook: a long press without waiting for `GestureDetector`'s timeout. */
    internal fun longPressForTest(
        x: Float,
        y: Float,
    ) {
        handleLongPress(x, y)
    }

    /** Test hook: the selection as Rust currently reports it. */
    internal fun selectionForTest(): EditorSelectionState = session.selection()

    /** Test hook: `true` while the IME owns a composing span (T-0029, K11). */
    internal fun isComposingForTest(): Boolean = inputHandler.isComposing

    /** Test hook: number of painted highlight rows. */
    internal fun selectionRowCountForTest(): Int = selectionRows.size

    /** Test hook: kinds of the currently drawn/hit-testable handles, in order. */
    internal fun handleKindsForTest(): List<SelectionHandleKind> = handleCenters.map { it.kind }

    /** Test hook: content-space handle center for [kind], or `null` when not drawn. */
    internal fun handleCenterForTest(kind: SelectionHandleKind): SelectionHandleCenter? = handleCenters.firstOrNull { it.kind == kind }

    /** Test hook: screen x where the teardrop is painted and can be grabbed, or `null` when not drawn. */
    internal fun handleScreenXForTest(kind: SelectionHandleKind): Float? {
        val handle = handleCenters.firstOrNull { it.kind == kind } ?: return null
        return SelectionHandleGeometry.drawnCenterX(handle.x, handle.kind, scrollX, width, handleHalfSize) - scrollX
    }

    /** Test hook: start dragging a handle and follow the finger to (x, y). */
    internal fun dragHandleForTest(
        kind: SelectionHandleKind,
        x: Float,
        y: Float,
    ): Boolean {
        val handle = handleCenters.firstOrNull { it.kind == kind } ?: return false
        beginHandleDrag(handle, y)
        trackSelectionDrag(x, y)
        return true
    }

    /** Test hook: one more drag frame at screen (x, y). */
    internal fun dragSelectionToForTest(
        x: Float,
        y: Float,
    ) {
        trackSelectionDrag(x, y)
    }

    /** Test hook: end the current selection drag. */
    internal fun endSelectionDragForTest() {
        if (selectionDrag != DRAG_NONE) finishSelectionDrag()
    }

    /** Test hook: `true` while the selection drag owns the touch stream. */
    internal fun isSelectionDraggingForTest(): Boolean = selectionDrag != DRAG_NONE

    /** Test hook: Copy; `deleteAfterCopy` mirrors Cut. */
    internal fun copySelectionForTest(deleteAfterCopy: Boolean) {
        copySelection(deleteAfterCopy)
    }

    /** Test hook: Paste from the primary clipboard. */
    internal fun pasteForTest() {
        pasteFromClipboard()
    }

    /** Test hook: `true` while the floating menu is showing. */
    internal fun isSelectionMenuShowingForTest(): Boolean = selectionMenu.isShowing

    /** Test hook: window view of the floating menu, to replay an outside touch. */
    internal fun selectionMenuRootViewForTest(): View? = selectionMenu.rootViewForTest()

    /** Test hook: `true` when the menu popup watches outside touches (it must not). */
    internal fun isSelectionMenuOutsideTouchableForTest(): Boolean = selectionMenu.isOutsideTouchableForTest()

    // endregion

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
        firstViewportStartedNanos = System.nanoTime()
        inputHandler.finishComposingText()
        dismissSelectionMenu()
        stopEdgeAutoScroll()
        scroller.forceFinished(true)
        selectionDrag = DRAG_NONE
        selection = EditorSelectionState.collapsed(0)
        selectionRows = emptyList()
        handleCenters = emptyList()
        scrollX = 0f
        scrollY = 0f
        lineCount = 1
        maxLineWidth = 0f
        layoutWindowPx = 0f
        laidOutVersion = -1
        viewportSnapshot = null
        laidOutSlices = emptyList()
        laidOutRows = emptyList()
        appliedHighlightVersion = 0
        drawnRunCount = 0
        loadedFirstLine = 0
        loadedLineCount = 1
        layoutFirstRow = 0
        visualRowCount = 1
        requestedWrapColumns = -1
        layoutCache.invalidateAll()
        // The gutter labels belong to the previous document's line numbers (T-0021).
        lineNumberLabels.clear()
        // A banked wheel fraction belongs to the previous document/font (T-0030).
        mouseWheel.reset()
        mouseButton = MouseInput.Button.NONE
        // The old anchor points into the previous document; a new one starts at 0
        // (`open` puts the caret at offset 0, so no extra FFI call is needed).
        shiftAnchorByte = 0
        // `followCaret = false`: a tab's session already has its caret where the user
        // left it, and the restore below must win over "scroll to the caret". The first
        // load seeds the real line count, so the restore can clamp against it.
        refreshViewport(followCaret = false)
        if (restoreScrollX != 0f || restoreScrollY != 0f) restoreScroll(restoreScrollX, restoreScrollY)
        (context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)?.restartInput(this)
    }

    /**
     * Points this view at the document identified by [documentId], resetting the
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
     * Rebinds this view to [newSession] and document [documentId] (T-0037, ADR-0005 §3).
     *
     * Full hand-over (T-0038): finishes the old composition, drops the selection,
     * handles, menu, fling and layout cache, swaps the session and creates a fresh input
     * handler, restores the [scrollX] / [scrollY] saved for the target tab clamped to
     * its content, and asks the IME to query the new session **after** the restore.
     * `MainViewModel` calls this as step 3–5 of the switch; a second call with the same
     * session and document is a no-op, so `AndroidView.update` may repeat it.
     *
     * The old `InputConnection` keeps referring to this view, so it can only write to
     * the **new** session; it can never keep editing the old one.
     */
    override fun rebindSession(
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
        if (inputHandler.isComposing) inputHandler.finishComposingText()
        session = newSession
        inputHandler = EditorInputHandler(newSession)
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
    override fun applyInstalledVisualState(
        tabWidth: Int,
        wrapColumns: Int,
    ) {
        val installedWrapColumns = wrapColumns.coerceAtLeast(0)
        this.wrapColumns = installedWrapColumns
        softWrapEnabled = installedWrapColumns > 0
        requestedWrapColumns = installedWrapColumns
        if (!softWrapEnabled) scrollX = 0f
        this.tabWidth = EditorViewSettings.normalizeTabWidth(tabWidth)
    }

    // region tab hand-over (T-0038)

    /** `true` while the IME holds a composition on the bound session. */
    override fun isComposing(): Boolean = inputHandler.isComposing

    /**
     * Commits the pending composition on the bound session (ADR-0005 §3 step 1).
     *
     * The composition text is already in the buffer; this only closes the undo group
     * so the switch does not leave the old session with an open group.
     */
    override fun commitComposition() {
        if (!inputHandler.isComposing) return
        inputHandler.finishComposingText()
        composingUnderlines = emptyList()
        refreshViewport()
    }

    /**
     * Drops the pending composition without committing anything (closing a dirty tab).
     *
     * The text belonged to the discarded document; only the view's composing state and
     * its underline need to go, so nothing is written to another session.
     */
    override fun abandonComposition() {
        if (!inputHandler.isComposing) return
        inputHandler.abandonComposition()
        composingUnderlines = emptyList()
        invalidate()
    }

    /** Current pixel scroll offsets, `x to y` (ADR-0005 §3 step 2). */
    override fun scrollOffsets(): Pair<Float, Float> = scrollX to scrollY

    /**
     * Applies ([x], [y]) to the current document, clamped to its content (step 4).
     *
     * Soft wrap keeps [scrollX] at zero, like every other scroll path (Q-T34-4). No
     * fling or scroller is started, and the caret is not revealed, so a restored
     * viewport is exactly what the user last saw.
     */
    fun restoreScroll(
        x: Float,
        y: Float,
    ) {
        if (width <= 0 || height <= 0) {
            scrollX = if (softWrapEnabled) 0f else x.coerceAtLeast(0f)
            scrollY = y.coerceAtLeast(0f)
            return
        }
        scrollX = if (softWrapEnabled) 0f else x.coerceAtLeast(0f)
        scrollY = y.coerceAtLeast(0f)
        loadViewport(updateVisibleRows(), firstVisibleRow())
        clampScrollOffsets()
        ensureVisibleLinesLaidOut()
        refreshLineLabels()
        invalidate()
    }

    // endregion

    /**
     * Applies the session view settings (T-0021): body font size and line numbers.
     *
     * Idempotent, so `AndroidView.update` calls it on every recomposition and nothing
     * happens unless a value really changed. Neither setting touches the Rust buffer,
     * the version, the undo stack or `dirty` (U2).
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
        setTabWidth(settings.installedTabWidth)
        requestedTabWidth = EditorViewSettings.normalizeTabWidth(settings.tabWidth)
    }

    /**
     * Applies the Tab key policy (ADR-0007). It only changes future input; the
     * document bytes, version, caret, selection and undo history stay untouched.
     */
    fun setSoftTabs(softTabs: Boolean) {
        this.softTabs = softTabs
    }

    /**
     * Applies the tab width the active Rust index installed (ADR-0007).
     *
     * The view only receives installed values, so a background rebuild can never make
     * the drawn geometry disagree with `visualRowOfLine`/`lineAtVisualRow`. Every
     * cache is dropped because tab expansion changes both the text and the x offsets;
     * the text itself is not touched.
     */
    fun setTabWidth(tabWidth: Int) {
        val installed = EditorViewSettings.normalizeTabWidth(tabWidth)
        if (installed == this.tabWidth) return
        this.tabWidth = installed
        invalidateAll()
    }

    /** Text one Tab key or the bottom-bar Tab button inserts (ADR-0007). */
    private fun tabText(): String = TabPolicy.text(softTabs, requestedTabWidth)

    /**
     * Turns soft wrap on or off (T-0034, Q7, Q-T34-6).
     *
     * Turning it on only *asks* for the new column count: the view keeps the unwrapped
     * path until [setInstalledWrapColumns] reports that the Rust index is ready, so a
     * 10 MB rebuild never blocks drawing or typing. Turning it off returns to the old
     * geometry immediately.
     */
    fun setSoftWrap(enabled: Boolean) {
        if (enabled == softWrapRequested) {
            if (enabled) requestWrapColumnsIfNeeded()
            return
        }
        softWrapRequested = enabled
        if (enabled) {
            requestWrapColumnsIfNeeded()
            return
        }
        softWrapEnabled = false
        wrapColumns = 0
        requestedWrapColumns = -1
        scrollX = 0f
        onWrapColumnsRequested(0)
        invalidateAll()
    }

    /**
     * Asks for the columns the current text area width needs, once per distinct value.
     *
     * ADR-0003 §2/§5: `columnAdvancePx = textPaint.measureText("0")`, columns =
     * `floor(textAreaWidth / advance)`, and the rebuild runs in the view model on a
     * background dispatcher.
     */
    private fun requestWrapColumnsIfNeeded() {
        if (!softWrapRequested) return
        val advance = textPaint.measureText(WRAP_COLUMN_SAMPLE)
        if (advance <= 0f) return
        val columns = (textAreaWidthPx() / advance).toInt().coerceAtLeast(1)
        if (columns == wrapColumns || columns == requestedWrapColumns) return
        requestedWrapColumns = columns
        onWrapColumnsRequested(columns)
    }

    /**
     * Applies the wrap width the session installed (ADR-0003 §5).
     *
     * Switching between the wrapped and unwrapped geometry drops every layout and keeps
     * the top row where it was, so content does not jump; the caret is revealed again by
     * [refreshViewport]. `0` means the Rust index is unwrapped (Q-T34-4).
     */
    fun setInstalledWrapColumns(columns: Int) {
        val installed = columns.coerceAtLeast(0)
        if (installed == wrapColumns) return
        val anchorRow = firstVisibleRow()
        wrapColumns = installed
        softWrapEnabled = installed > 0
        requestedWrapColumns = installed
        if (!softWrapEnabled) scrollX = 0f
        scrollY = anchorRow * lineHeight
        invalidateAll()
    }

    /**
     * Sets the body font size in sp (Q8 8..32, step 1; fractions round).
     *
     * Q-T21-4: the first visible logical line stays the anchor across the change, then
     * the caret is revealed with the smallest scroll. The line geometry was measured
     * with the old font, so it is dropped and rebuilt (U5).
     */
    fun setTextSizeSp(textSizeSp: Float) {
        val size = EditorViewSettings.normalizeTextSize(textSizeSp)
        if (size == this.textSizeSp) return
        val anchorRow = firstVisibleRow()
        this.textSizeSp = size
        textPaint.textSize = sp(size.toFloat())
        lineHeight = textPaint.fontSpacing
        syntaxPaints = createSyntaxPaints()
        gutterPaint.textSize = sp((size - GUTTER_SIZE_STEP_SP).toFloat())
        gutterDigitWidth = gutterPaint.measureText(GUTTER_DIGIT_SAMPLE)
        updateGutterWidth()
        // Keep the top row where it was before the rows got taller or shorter.
        scrollY = anchorRow * lineHeight
        invalidateAll()
        // A new font can fit a different number of columns per row (ADR-0003 §5).
        requestWrapColumnsIfNeeded()
    }

    /**
     * Shows or hides the line-number gutter (Q-T21-2).
     *
     * The text moves right by the gutter width and back again; the layout window, the
     * horizontal scroll range and every coordinate follow [textOriginX].
     */
    fun setLineNumbersVisible(visible: Boolean) {
        if (visible == lineNumbersVisible) return
        lineNumbersVisible = visible
        updateGutterWidth()
        if (!visible) lineNumberLabels.clear()
        invalidateAll()
    }

    /**
     * Applies a new palette in place (T-0050).
     *
     * Switching the theme must not rebuild the view: a new `EditorView` would lose the
     * viewport and the IME composing state. Colours do not affect font metrics, line
     * layout, the document or the highlight spans, so this only repaints: the paints are
     * recoloured, the background is reset and the view invalidates. It never calls the
     * session and never changes the document version, selection or scroll position.
     * A no-op when the palette is unchanged, so `AndroidView.update` can call it freely.
     */
    fun setColors(colors: EditorColors) {
        if (colors == this.colors) return
        this.colors = colors
        textPaint.color = colors.text
        gutterPaint.color = colors.lineNumber
        caretPaint.color = colors.caret
        composingPaint.color = colors.composingUnderline
        selectionPaint.color = colors.selection
        handlePaint.color = colors.caret
        scrollBarPaint.color = colors.scrollbar
        syntaxPaints = createSyntaxPaints()
        setBackgroundColor(colors.background)
        // Layout keys contain the font, not the colours, so the caches stay valid.
        invalidate()
    }

    /**
     * Drops every cached line layout and redraws; T-0021 calls this after a font change.
     *
     * The cache key already contains the [FontConfig], so a new font would also miss;
     * clearing here releases the old geometry instead of waiting for eviction.
     */
    fun invalidateAll() {
        layoutCache.invalidateAll()
        laidOutRows = emptyList()
        layoutWindowPx = 0f
        maxLineWidth = 0f
        refreshViewport()
    }

    private val firstLine: Int
        get() =
            if (softWrapEnabled) {
                val row = firstVisibleRow()
                laidOutRows.firstOrNull { it.row >= row }?.lineIndex ?: (laidOutSlices.firstOrNull()?.index ?: 0)
            } else {
                EditorScrollGeometry.firstLineFor(scrollY, lineHeight, lineCount)
            }

    /** Number of rows the document occupies: visual rows with wrap on, else lines. */
    private fun rowCount(): Int = if (softWrapEnabled) visualRowCount else lineCount

    /** Top edge of [row] in content coordinates (before the scroll translation). */
    private fun rowTop(row: Int): Float = paddingTop + row * lineHeight

    /** Row drawn at the top of the viewport. */
    private fun firstVisibleRow(): Int = EditorScrollGeometry.firstLineFor(scrollY, lineHeight, rowCount())

    /** Loaded row at [row], or `null` outside the prefetch window. */
    private fun rowAt(row: Int): SegmentRow? = laidOutRows.getOrNull(row - layoutFirstRow)

    /** Loaded row of the first segment of [lineIndex], if any. */
    private fun rowForLine(lineIndex: Int): SegmentRow? = laidOutRows.firstOrNull { it.lineIndex == lineIndex && it.segment == 0 }

    private fun caretRect(viewport: EditorViewportSnapshot): RectF? {
        val line = sliceForLine(viewport.cursor.line) ?: return null
        val textIndex = Utf8Offsets.byteToUtf16Index(line.text, viewport.cursor.columnBytes)
        val segmentIndex = segmentOf(line, textIndex)
        val (base, segments) = segmentsFrom(line, segmentIndex)
        val segment = segments.getOrNull((segmentIndex - base).coerceAtLeast(0)) ?: return null
        val row = rowForLineSegment(line.index, segmentIndex)
        val layout = rowAt(row)?.layout ?: segmentLayout(line, segment)
        val x = textOriginX() + layout.xForTextIndex((textIndex - segment.startUtf16).coerceAtLeast(0))
        val top = rowTop(row)
        return RectF(
            x - caretInset,
            top,
            x - caretInset + caretWidth,
            top + lineHeight,
        )
    }

    /** Layout of one segment measured for the current text area width (not cached). */
    private fun segmentLayout(
        line: EditorLineSlice,
        segment: VisualSegment,
    ): LaidOutLine = layoutBuilder.layout(segmentSlice(line, segment), textAreaWidthPx().toFloat().coerceAtLeast(1f), tabWidth)

    /**
     * Layout of the row that starts [lineIndex].
     *
     * With soft wrap off this is the whole (possibly truncated) line, exactly as before
     * T-0034; with it on it is segment 0, which is what a line-level query wants.
     */
    private fun layoutAt(lineIndex: Int): LaidOutLine? = rowForLine(lineIndex)?.layout

    private fun composingUnderlines(viewport: EditorViewportSnapshot): List<ComposingUnderline> {
        val start = inputHandler.composingStartByte
        val end = inputHandler.composingEndByte
        if (start < 0 || end <= start) return emptyList()
        val result = ArrayList<ComposingUnderline>(1)
        for (entry in laidOutRows) {
            val text = entry.layout.text
            val rowStartByte = entry.startByte
            val rowEndByte = entry.startByte + Utf8Offsets.utf8Length(text)
            if (end <= rowStartByte || start >= rowEndByte) continue
            val rowBytes = Utf8Offsets.utf8Length(text)
            val spanStart = (maxOf(start, rowStartByte) - rowStartByte).coerceIn(0, rowBytes)
            val spanEnd = (minOf(end, rowEndByte) - rowStartByte).coerceIn(0, rowBytes)
            val startIndex = Utf8Offsets.byteToUtf16Index(text, spanStart)
            val endIndex = Utf8Offsets.byteToUtf16Index(text, spanEnd)
            if (endIndex <= startIndex) continue
            result +=
                ComposingUnderline(
                    startX = textOriginX() + entry.layout.xForTextIndex(startIndex),
                    endX = textOriginX() + entry.layout.xForTextIndex(endIndex),
                    y = rowTop(entry.row) + lineHeight - dp(1f),
                )
        }
        return result
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(colors.background)
        val baselineOffset = -textPaint.fontMetrics.ascent
        val topRow = firstVisibleRow()
        val bottomRowExclusive = topRow + visibleRows + 1
        val textOrigin = textOriginX()
        // Content coordinates are translated once per frame; nothing is allocated.
        canvas.save()
        canvas.translate(-scrollX, -scrollY)
        // T-0035: the content is clipped at the text origin, so a line scrolled to the
        // left can never paint over the line-number gutter. The clip is in content
        // coordinates and only tightens the left edge; the view bounds already limited
        // the other three, so a hidden gutter (left edge = the view padding) is the
        // pre-T-0035 behaviour.
        canvas.save()
        canvas.clipRect(scrollX + textOrigin, scrollY, scrollX + width.toFloat(), scrollY + height.toFloat())
        // Selection highlight first, so the text and composing underline stay readable
        // (T-0031). Rows were computed off the draw path; canvas clipping trims the
        // prefetch rows for free.
        for (row in selectionRows) {
            selectionRowRect.set(row.left, row.top, row.right, row.bottom)
            canvas.drawRect(selectionRowRect, selectionPaint)
        }
        // Only fully visible rows are drawn; prefetch rows are laid out, not painted.
        drawnRunCount = 0
        for (entry in laidOutRows) {
            if (entry.row < topRow || entry.row >= bottomRowExclusive) continue
            if (entry.layout.displayText.isEmpty()) continue
            val y = rowTop(entry.row) + baselineOffset
            val runs = entry.runs
            if (runs.isEmpty()) {
                // No highlight (yet): one draw with the default text paint.
                canvas.drawText(entry.layout.displayText, textOrigin, y, textPaint)
                drawnRunCount += 1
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
            drawnRunCount += runs.size
        }
        for (underline in composingUnderlines) {
            canvas.drawLine(underline.startX, underline.y, underline.endX, underline.y, composingPaint)
        }
        caretRect?.let { canvas.drawRect(it, caretPaint) }
        canvas.restore()
        canvas.restore()
        // T-0035: the gutter and the handles are painted after the content translation,
        // in screen coordinates. Line numbers therefore keep their x while the content
        // scrolls horizontally and are never covered by it (Q-T35-1); the teardrops are
        // not clipped and may still reach towards the gutter (Q-T35-2).
        if (lineNumbersVisible) drawLineNumbers(canvas, topRow, bottomRowExclusive, baselineOffset)
        drawHandles(canvas)
        drawScrollBars(canvas)
    }

    /**
     * Paints the cached line numbers for the drawn rows (Q-T21-2/Q-T21-3).
     *
     * Called in screen coordinates, after the content translation is restored, so the
     * numbers keep a fixed x while the content scrolls horizontally (T-0035, Q-T35-1);
     * only y follows [scrollY]. Right aligned at the end of the gutter, on the same
     * baseline as the text. Only segment 0 of a logical line gets a number; continuation
     * rows stay blank (Q-T34-5). The strings were generated by [refreshLineLabels]
     * outside the draw path, so this loop allocates nothing and calls no FFI (U10).
     */
    private fun drawLineNumbers(
        canvas: Canvas,
        topRow: Int,
        bottomRowExclusive: Int,
        baselineOffset: Float,
    ) {
        val x = paddingLeft + gutterWidth - gutterPaddingEnd
        for (entry in laidOutRows) {
            if (entry.row < topRow || entry.row >= bottomRowExclusive) continue
            if (entry.segment != 0) continue
            val label = lineNumberLabels.labelAt(entry.lineIndex) ?: continue
            canvas.drawText(label, x, rowTop(entry.row) + baselineOffset - scrollY, gutterPaint)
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
        if (!isFocused) return
        for (center in handleCenters) {
            val path =
                when (center.kind) {
                    SelectionHandleKind.END -> handlePathRight
                    SelectionHandleKind.START -> handlePathLeft
                    SelectionHandleKind.CARET -> handlePathCenter
                }
            val x = SelectionHandleGeometry.drawnCenterX(center.x, center.kind, scrollX, width, handleHalfSize) - scrollX
            canvas.save()
            canvas.translate(x, center.y - scrollY)
            canvas.drawPath(path, handlePaint)
            canvas.restore()
        }
    }

    /**
     * Colour paint of a run; `null` is the default text colour (T-0020).
     *
     * Called from `onDraw`, so it only indexes a pre-built array: no allocation and
     * no font metrics work happens here.
     */
    private fun syntaxPaintFor(kind: HighlightKind?): Paint = if (kind == null) textPaint else syntaxPaints[kind.ordinal]

    /** Builds the 18 colour paints; called once and after a font-size change. */
    private fun createSyntaxPaints(): Array<Paint> =
        Array(HighlightKind.entries.size) { index ->
            Paint(textPaint).apply { color = colors.syntax.colorFor(HighlightKind.entries[index]) }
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
        if (highlightedVersion == appliedHighlightVersion) return
        if (highlightedVersion != laidOutVersion) return
        val refreshed = session.viewport(loadedFirstLine, loadedLineCount)
        if (refreshed.version != laidOutVersion || refreshed.highlightedVersion != highlightedVersion) return
        viewportSnapshot = refreshed
        laidOutSlices = refreshed.lines
        for (entry in laidOutRows) {
            entry.runs =
                SyntaxHighlightRuns.runsForRow(
                    entry.startByte,
                    entry.layout.text,
                    entry.layout.displayText,
                    refreshed.spans,
                    tabWidth,
                )
        }
        appliedHighlightVersion = refreshed.highlightedVersion
        invalidate()
    }

    /** Test hook (T-0050): the palette currently applied to the view. */
    internal fun colorsForTest(): EditorColors = colors

    /** Test hook (T-0020): runs painted by the last `onDraw`. */
    internal fun drawnRunCountForTest(): Int = drawnRunCount

    /** Test hook (T-0020): `highlightedVersion` of the loaded viewport. */
    internal fun highlightedVersionForTest(): Long = viewportSnapshot?.highlightedVersion ?: 0

    /** Test hook (T-0020): runs of the first loaded row of [lineIndex]. */
    internal fun highlightRunsForTest(lineIndex: Int): List<HighlightRun> =
        laidOutRows.firstOrNull { it.lineIndex == lineIndex }?.runs ?: emptyList()

    /**
     * Builds one 12 dp teardrop pointing up: a rounded square with three 50% corners
     * and one square corner, rotated 45°; [mirrored] flips it horizontally for the
     * right-hand selection handle (Q-T31-2).
     */
    private fun createHandlePath(
        rotate: Boolean,
        mirrored: Boolean,
    ): Path {
        val radii = FloatArray(8) { handleHalfSize }
        // Top-left corner stays square: after the 45° rotation it is the tip.
        radii[0] = 0f
        radii[1] = 0f

        val path = Path()
        path.addRoundRect(
            RectF(
                -handleHalfSize,
                -handleHalfSize,
                handleHalfSize,
                handleHalfSize,
            ),
            radii,
            Path.Direction.CW,
        )
        val matrix = Matrix()
        if (rotate) matrix.setRotate(45f)
        if (mirrored) matrix.postScale(-1f, 1f)
        path.transform(matrix)
        return path
    }

    private class ComposingUnderline(
        val startX: Float,
        val endX: Float,
        val y: Float,
    )

    /**
     * One drawn row (T-0034): a segment of a logical line.
     *
     * With soft wrap off a row is the whole logical line (`segment == 0`), so every
     * drawing and hit-testing path uses the same unit (ADR-0003 §7).
     *
     * @property row global visual row, used for `y` and for the number of the row.
     * @property lineIndex logical line this row belongs to.
     * @property segment zero-based wrapped segment inside that line.
     * @property startUtf16 segment start in the line text (UTF-16).
     * @property startByte document byte offset of [startUtf16].
     * @property layout geometry of the segment text (tabs expanded, caret offsets).
     */
    private class SegmentRow(
        val row: Int,
        val lineIndex: Int,
        val segment: Int,
        val startUtf16: Int,
        val endUtf16: Int,
        val startByte: Int,
        val layout: LaidOutLine,
        /** Colour runs of [layout.displayText], rebuilt when highlight spans arrive. */
        var runs: List<HighlightRun> = emptyList(),
    )

    // endregion

    private fun dp(value: Float): Float = value * resources.displayMetrics.density

    private fun sp(value: Float): Float = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value, resources.displayMetrics)

    private companion object {
        /** Same minimum interval as `GestureDetector` (hidden `ViewConfiguration` value). */
        const val DOUBLE_TAP_MIN_TIME_MS = 40L

        /** Q-T21-3: line numbers are one point smaller than the body text. */
        const val GUTTER_SIZE_STEP_SP = 1

        /** Measured once per font size to size the gutter; monospace digits all match. */
        const val GUTTER_DIGIT_SAMPLE = "0"

        /** ADR-0003 §2: a monospace digit gives the advance of one display column. */
        const val WRAP_COLUMN_SAMPLE = "0"

        const val MAX_CONTEXT_UNITS = 65_536
        const val LOG_TAG = "rcode-editor"
        const val NANOS_PER_MILLI = 1_000_000L

        /** Visible + one prefetch screen above and below (Q-T14-2). */
        const val SCREENS_LAID_OUT = 3

        /** Mirrors the Rust `viewport` clamp (T-0011) so one call never asks for more. */
        const val MAX_VIEWPORT_LINES = 10_000

        /** Q-T15-1: horizontal window grows in these steps while dragging. */
        const val SCROLL_WINDOW_BUCKET_PX = 512f

        /** Q-T15-1: a very long line is never measured past this window. */
        const val MAX_LINE_LAYOUT_WINDOW_PX = 100_000f

        /** Scrollbar geometry (issue 3): thin bar, wide invisible touch target. */
        const val SCROLLBAR_THICKNESS_DP = 4f
        const val SCROLLBAR_TOUCH_WIDTH_DP = 24f
        const val SCROLLBAR_MIN_LENGTH_DP = 24f
        const val SCROLLBAR_INSET_DP = 2f

        const val SCROLLBAR_NONE = 0
        const val SCROLLBAR_VERTICAL = 1
        const val SCROLLBAR_HORIZONTAL = 2

        /** Selection drag modes (T-0031). */
        const val DRAG_NONE = 0
        const val DRAG_CARET_HANDLE = 1
        const val DRAG_HANDLE_START = 2
        const val DRAG_HANDLE_END = 3
        const val DRAG_LONG_PRESS = 4

        /** Mouse drag-select (T-0030): press point is the anchor, edges auto-scroll. */
        const val DRAG_MOUSE = 5

        /** Q-T31-2: drawn teardrop size, touch target and gap under the line. */
        const val HANDLE_SIZE_DP = 20f
        const val HANDLE_TOUCH_DP = 32f
        const val HANDLE_GAP_DP = 12f

        /** Distance from a view edge where a dragged handle starts auto-scrolling. */
        const val EDGE_SCROLL_DP = 24f

        /** Gap between the selection and the floating menu. */
        const val MENU_MARGIN_DP = 8f

        /** Upper bound for converting an IME UTF-16 offset to bytes relative to the caret. */
        const val MAX_SELECTION_UTF16_WINDOW = 1 shl 20
    }
}
