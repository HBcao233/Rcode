package com.hbcao.rcode.editor

import android.content.Context
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.util.DisplayMetrics
import android.util.TypedValue
import android.view.ViewConfiguration
import android.widget.OverScroller
import com.hbcao.rcode.state.EditorViewSettings
import com.hbcao.rcode.ui.theme.EditorColors

/**
 * Colours, paints and font/gutter metrics of one editor view.
 *
 * The holder exists so drawing can move out of [EditorView] without widening the
 * view's private state. The view writes these values while applying settings and the
 * renderer only reads them, so nothing here touches the session, the document version
 * or the selection.
 */
internal class EditorPaintState(
    metrics: DisplayMetrics,
    /** Active palette; replaced by [EditorView.setColors] when the theme changes. */
    internal var colors: EditorColors,
) {
    private val density: Float = metrics.density

    private val displayMetrics: DisplayMetrics = metrics

    private fun dp(value: Float): Float = value * density

    private fun sp(value: Float): Float = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value, displayMetrics)

    /** Session font size in sp; mirrored from [EditorViewSettings]. */
    internal var textSizeSp: Int = EditorViewSettings.DEFAULT_TEXT_SIZE_SP

    /** Whether the line-number gutter is drawn; default off. */
    internal var lineNumbersVisible: Boolean = false

    internal val textPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.MONOSPACE
            textSize = sp(textSizeSp.toFloat())
            color = colors.text
        }

    /**
     * Line numbers: one point smaller than the body text, right aligned at
     * the end of the gutter so no measurement is needed while drawing.
     */
    internal val gutterPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.MONOSPACE
            textSize = sp((textSizeSp - GUTTER_SIZE_STEP_SP).toFloat())
            color = colors.lineNumber
            textAlign = Paint.Align.RIGHT
        }

    internal val caretPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = colors.caret
        }

    internal val composingPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dp(1.5f)
            color = colors.composingUnderline
        }

    /** Selection highlight; drawn under the text. */
    internal val selectionPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = colors.selection
        }

    /** Space, Tab and line-break markers; same typeface/size as the body text. */
    internal val whitespacePaint =
        Paint(textPaint).apply {
            color = colors.whitespace
        }

    /** Invisible-format and C1 control bullet; same typeface/size as the body text. */
    internal val specialCharPaint =
        Paint(textPaint).apply {
            color = colors.specialChar
        }

    /** Trailing-whitespace background; drawn under text and selection. */
    internal val trailingSpacePaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = colors.trailingSpace
        }

    /** Handles use the theme primary, which [EditorColors.caret] resolves to. */
    internal val handlePaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = colors.caret
        }

    /** drawn size 12 dp; touch target 32 dp; small gap under the line. */
    internal val handleSize: Float = dp(HANDLE_SIZE_DP)

    internal val handleHalfSize: Float = handleSize / 2f
    internal val handleGap: Float = dp(HANDLE_GAP_DP)
    internal val handleTouchRadius: Float = dp(HANDLE_TOUCH_DP) / 2f
    internal val handlePathCenter: Path = createHandlePath(handleHalfSize, rotate = true, mirrored = false)
    internal val handlePathLeft: Path = createHandlePath(handleHalfSize, rotate = false, mirrored = true)
    internal val handlePathRight: Path = createHandlePath(handleHalfSize, rotate = false, mirrored = false)

    internal var lineHeight: Float = textPaint.fontSpacing
    internal val caretWidth: Float = dp(2f)
    internal val caretInset: Float = dp(1f)

    /** Left and right padding inside the line-number gutter. */
    internal val gutterPaddingStart: Float = dp(LineNumberGutter.PADDING_START_DP)

    internal val gutterPaddingEnd: Float = dp(LineNumberGutter.PADDING_END_DP)

    /** Advance of one gutter digit; measured once per font size. */
    internal var gutterDigitWidth: Float = gutterPaint.measureText(GUTTER_DIGIT_SAMPLE)

    /** Current gutter width in px; `0` when line numbers are off. */
    internal var gutterWidth: Float =
        LineNumberGutter.widthPx(
            lineCount = 1,
            digitWidthPx = gutterDigitWidth,
            paddingStartPx = gutterPaddingStart,
            paddingEndPx = gutterPaddingEnd,
            visible = false,
        )

    /** Line-number strings for the drawn rows, generated off the draw path (U10). */
    internal val lineNumberLabels = LineNumberLabels()

    /** Drawn scrollbar thumb; the palette supplies its alpha so it stays visible. */
    internal val scrollBarPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = colors.scrollbar
        }

    internal val scrollBarThickness: Float = dp(SCROLLBAR_THICKNESS_DP)
    internal val scrollBarTouchWidth: Float = dp(SCROLLBAR_TOUCH_WIDTH_DP)
    internal val scrollBarMinLength: Float = dp(SCROLLBAR_MIN_LENGTH_DP)
    internal val scrollBarInset: Float = dp(SCROLLBAR_INSET_DP)
    internal val scrollBarRadius: Float = scrollBarThickness / 2f

    /**
     * Paints for the 18 syntax kinds, indexed by
     * [HighlightKind.ordinal]. Same typeface and size as [textPaint], colour only, so
     * switching runs while drawing cannot re-shape or re-measure text. The default
     * (unhighlighted) run uses [textPaint] itself.
     */
    internal var syntaxPaints: Array<Paint> = createSyntaxPaints()

    /** Reused while painting the highlight, so `onDraw` allocates nothing. */
    internal val selectionRowRect = RectF()

    /** Reused while painting a trailing-whitespace background row. */
    internal val trailingSpaceRect = RectF()

    /** Builds the 18 colour paints; called once and after a font-size change. */
    internal fun createSyntaxPaints(): Array<Paint> =
        Array(HighlightKind.entries.size) { index ->
            Paint(textPaint).apply { color = colors.syntax.colorFor(HighlightKind.entries[index]) }
        }
}

/**
 * Viewport, layout and spacing state of one editor view.
 *
 * Holds the pixel scroll offsets, the loaded rows, the layout cache and the soft-wrap
 * and tab configuration. The layout code owns the transitions; other collaborators only
 * read it.
 */
internal class EditorLayoutState(
    paint: EditorPaintState,
) {
    /** Measures advances once per text range; shared by every line of this view. */
    internal val layoutBuilder = LineLayoutBuilder(PaintLineMeasurer(paint.textPaint))

    /** Document version the loaded rows' runs were built from. */
    internal var appliedHighlightVersion: Long = 0

    /** First line and line count of the loaded window, for a spans-only refresh. */
    internal var loadedFirstLine: Int = 0

    internal var loadedLineCount: Int = 1

    /** Runs painted by the last `onDraw`, for the rendering tests. */
    internal var drawnRunCount: Int = 0

    /** Laid-out lines for the current document/version/font; see [EditorLineLayoutCache]. */
    internal var layoutCache = EditorLineLayoutCache(layoutBuilder, EditorLineLayoutCache.capacityFor(1))

    /** Pixel offset of the viewport inside the content; `0` is the first line/column. */
    internal var scrollX: Float = 0f

    internal var scrollY: Float = 0f

    /** Total lines in the last viewport snapshot; bounds the vertical scroll. */
    internal var lineCount: Int = 1

    /** Widest measured line for the current document state. */
    internal var maxLineWidth: Float = 0f

    /** Layout window (px) used by the row layouts; a change invalidates every layout. */
    internal var layoutWindowPx: Float = 0f

    /** Number of fully visible rows; the prefetch window is one screen on each side. */
    internal var visibleRows: Int = 1

    /** Lines returned by the last `viewport` call, kept to re-layout without FFI. */
    internal var laidOutSlices: List<EditorLineSlice> = emptyList()

    /** Wrap metrics for the visible lines; ICU-backed in production. */
    internal val wrapMeasurer: WrapMeasurer = IcuWrapMeasurer()

    /** Q7: soft wrap is off until [EditorView.applySettings] turns it on. */
    internal var softWrapEnabled: Boolean = false

    /** Painting-only whitespace marks; toggling it never invalidates the layout cache. */
    internal var showWhitespace: Boolean = EditorViewSettings.DEFAULT_SHOW_WHITESPACE

    /** What the settings ask for; the view switches only once the index is installed. */
    internal var softWrapRequested: Boolean = false

    /** Columns per row the Rust index is installed with; `0` while wrap is off. */
    internal var wrapColumns: Int = 0

    /** Last width requested from the view model, so one width is asked for once. */
    internal var requestedWrapColumns: Int = -1

    /**
     * Tab width the Rust visual index and this view both use. Only the
     * installed value from [EditorViewSettings.installedTabWidth] is applied here, so
     * the layout never gets ahead of the background rebuild.
     */
    internal var tabWidth: Int = EditorViewSettings.DEFAULT_TAB_WIDTH

    /**
     * Tab width the settings ask for. New Tab input uses this value even while the
     * visual-index rebuild is still running; it only affects inserted spaces.
     */
    internal var requestedTabWidth: Int = EditorViewSettings.DEFAULT_TAB_WIDTH

    /** Tab key policy: spaces or a literal `\t`; only affects new input. */
    internal var softTabs: Boolean = EditorViewSettings.DEFAULT_SOFT_TABS

    /** Total visual rows in the document; equals [lineCount] while wrap is off. */
    internal var visualRowCount: Int = 1

    /** Global row of [laidOutRows].first(), i.e. the first prefetch row. */
    internal var layoutFirstRow: Int = 0

    /** Rows in the loaded window (segment rows); the draw/hit-test source of truth. */
    internal var laidOutRows: List<SegmentRow> = emptyList()

    /** Version of the loaded rows; a change resets the accumulated [maxLineWidth]. */
    internal var laidOutVersion: Long = -1

    /** Last viewport snapshot; source of the caret and composing geometry. */
    internal var viewportSnapshot: EditorViewportSnapshot? = null

    /** Version last reported to [EditorView.onVersionChanged]. */
    internal var reportedVersion: Long = -1

    /** Timestamp of the first viewport request after a document is opened. */
    internal var firstViewportStartedNanos: Long = 0

    /** Caret rectangle in content coordinates, or `null` when not loaded. */
    internal var caretRect: RectF? = null

    /** Underlines of the IME composing spans, in content coordinates. */
    internal var composingUnderlines: List<ComposingUnderline> = emptyList()
}

/**
 * Selection and selection-drag state of one editor view.
 *
 * Rust stays authoritative for the selection itself; this holder only mirrors what the
 * last snapshot or session call returned and records which drag (if any) owns the
 * touch stream.
 */
internal class EditorSelectionInteractionState {
    /** Selection from the last snapshot or session call; Rust stays authoritative. */
    internal var selection: EditorSelectionState = EditorSelectionState.collapsed(0)

    /** Highlight rows in content coordinates, rebuilt off the draw path. */
    internal var selectionRows: List<SelectionRowRect> = emptyList()

    /** Cached handle centers in content coordinates; empty when nothing to draw. */
    internal var handleCenters: List<SelectionHandleCenter> = emptyList()

    /** Active selection drag, or [DRAG_NONE]. */
    internal var selectionDrag: Int = DRAG_NONE

    /** Endpoint byte offset that stays fixed while a handle drags the other one. */
    internal var dragFixedByte: Int = 0

    /** Content y of the last drag event, used by the edge auto-scroll. */
    internal var dragTouchX: Float = 0f
    internal var dragTouchY: Float = 0f

    /** Line of the grabbed handle and the finger's content y when it was pressed. */
    internal var dragOriginLine: Int = 0
    internal var dragGrabContentY: Float = 0f

    internal var dragAutoScrollY: Int = 0
    internal var dragAutoScrollX: Int = 0

    /** Bottom-bar Shift toggle: while set, a tap extends from [shiftAnchorByte]. */
    internal var shiftSelecting: Boolean = false

    /** Byte offset recorded when Shift was switched on; stays fixed while taps extend. */
    internal var shiftAnchorByte: Int = 0

    /**
     * `true` while a drag or fling has hidden the menu and must reopen it once the
     * content stops moving.
     */
    internal var selectionMenuPending: Boolean = false

    /** `true` while an edge auto-scroll frame is posted. */
    internal var edgeScrollScheduled: Boolean = false
}

/**
 * Pointer and gesture state of one editor view.
 *
 * `MouseInput.Wheel` banks fractional axis values between events and the scroller owns
 * the fling, so both are per-view state, not configuration.
 */
internal class EditorPointerState(
    private val context: Context,
) {
    /** Mouse button that started the current press, or [MouseInput.Button.NONE]. */
    internal var mouseButton: MouseInput.Button = MouseInput.Button.NONE

    /** Banks the fractional axis values of a high-resolution wheel or trackpad. */
    internal val mouseWheel = MouseInput.Wheel()

    /**
     * Recognises double taps for word selection without `OnDoubleTapListener`.
     *
     * `ViewConfiguration` supplies the same timeout and slop that `GestureDetector`
     * uses, so the feel matches the platform without disabling `onScroll` for a drag
     * that starts right after a tap.
     *
     * Created on first use, like [scroller], so constructing the
     * holder from a JVM test no longer reads `ViewConfiguration`; production still
     * creates it before the first tap, so behaviour is unchanged.
     */
    internal val doubleTapDetector: DoubleTapDetector by lazy(LazyThreadSafetyMode.NONE) {
        DoubleTapDetector(
            timeoutMillis = ViewConfiguration.getDoubleTapTimeout().toLong(),
            minTimeMillis = DOUBLE_TAP_MIN_TIME_MS,
            slopPx = ViewConfiguration.get(context).scaledDoubleTapSlop.toFloat(),
        )
    }

    /**
     * Owns the inertial scroll after a fling.
     *
     * Created on first use: `revealCaret` and `refreshViewport` never read it,
     * so JVM tests can construct the holder with `MockContext`; the editor
     * allocates it on the first fling or drag, still on the main thread.
     */
    internal val scroller: OverScroller by lazy(LazyThreadSafetyMode.NONE) { OverScroller(context) }

    /** Which draggable scrollbar currently owns the touch stream (issue 3). */
    internal var scrollBarDragAxis: Int = SCROLLBAR_NONE

    /** Distance from the thumb's start edge to the finger when the drag began. */
    internal var scrollBarGrabOffset: Float = 0f
}

/**
 * IME and hardware-key state of one editor view.
 *
 * [inputHandler] is replaced when the view rebinds to another tab's session, and the
 * flags below mirror what the bottom bar shows for the physical keyboard plus
 * the input suppression of a covering page.
 */
internal class EditorInputState(
    session: EditorSessionApi,
) {
    internal var inputHandler = EditorInputHandler(session)

    internal var reportedCtrl: Boolean = false
    internal var reportedShift: Boolean = false

    /** Key code whose press lit a bottom-bar button, or `null`. */
    internal var reportedBarKeyCode: Int? = null

    /** `true` while the IME was open as the window lost focus. */
    internal var keyboardOpenAtWindowFocusLoss: Boolean = false

    /** `true` while another page covers the editor. */
    internal var inputSuppressed: Boolean = false

    /** `true` while an in-place document reload owns the session. */
    internal var reloading: Boolean = false

    /** How often the view asked the IME to open; test hook only. */
    internal var keyboardShowCount: Int = 0
}
