package com.hbcao.rcode.editor

import android.graphics.Matrix
import android.graphics.Path
import android.graphics.RectF
import android.util.TypedValue
import android.view.View

// Editor view constants and pure geometry helpers (T-0074). They are top-level
// declarations in the `editor` package so every collaborator can use them without an
// import and without going through `EditorView`.

/** Same minimum interval as `GestureDetector` (hidden `ViewConfiguration` value). */
internal const val DOUBLE_TAP_MIN_TIME_MS = 40L

/** Q-T21-3: line numbers are one point smaller than the body text. */
internal const val GUTTER_SIZE_STEP_SP = 1

/** Measured once per font size to size the gutter; monospace digits all match. */
internal const val GUTTER_DIGIT_SAMPLE = "0"

/** ADR-0003 §2: a monospace digit gives the advance of one display column. */
internal const val WRAP_COLUMN_SAMPLE = "0"

internal const val MAX_CONTEXT_UNITS = 65_536
internal const val LOG_TAG = "rcode-editor"
internal const val NANOS_PER_MILLI = 1_000_000L

/** Visible + one prefetch screen above and below (Q-T14-2). */
internal const val SCREENS_LAID_OUT = 3

/** Mirrors the Rust `viewport` clamp (T-0011) so one call never asks for more. */
internal const val MAX_VIEWPORT_LINES = 10_000

/** Q-T15-1: horizontal window grows in these steps while dragging. */
internal const val SCROLL_WINDOW_BUCKET_PX = 512f

/** Q-T15-1: a very long line is never measured past this window. */
internal const val MAX_LINE_LAYOUT_WINDOW_PX = 100_000f

/** Scrollbar geometry (issue 3): thin bar, wide invisible touch target. */
internal const val SCROLLBAR_THICKNESS_DP = 4f
internal const val SCROLLBAR_TOUCH_WIDTH_DP = 24f
internal const val SCROLLBAR_MIN_LENGTH_DP = 24f
internal const val SCROLLBAR_INSET_DP = 2f

internal const val SCROLLBAR_NONE = 0
internal const val SCROLLBAR_VERTICAL = 1
internal const val SCROLLBAR_HORIZONTAL = 2

/** Selection drag modes (T-0031). */
internal const val DRAG_NONE = 0
internal const val DRAG_CARET_HANDLE = 1
internal const val DRAG_HANDLE_START = 2
internal const val DRAG_HANDLE_END = 3
internal const val DRAG_LONG_PRESS = 4

/** Mouse drag-select (T-0030): press point is the anchor, edges auto-scroll. */
internal const val DRAG_MOUSE = 5

/** Q-T31-2: drawn teardrop size, touch target and gap under the line. */
internal const val HANDLE_SIZE_DP = 20f
internal const val HANDLE_TOUCH_DP = 32f
internal const val HANDLE_GAP_DP = 12f

/** Distance from a view edge where a dragged handle starts auto-scrolling. */
internal const val EDGE_SCROLL_DP = 24f

/** Gap between the selection and the floating menu. */
internal const val MENU_MARGIN_DP = 8f

/** Upper bound for converting an IME UTF-16 offset to bytes relative to the caret. */
internal const val MAX_SELECTION_UTF16_WINDOW = 1 shl 20

/** Density-independent pixels to pixels for [this] view. */
internal fun View.dp(value: Float): Float = dp(value, resources.displayMetrics.density)

/**
 * Pure form of [View.dp] for controllers that only have an [EditorViewHost] (T-0076,
 * Q-T76-3). `px = dp * density`, the same expression as the `View` extension.
 */
internal fun dp(
    value: Float,
    density: Float,
): Float = value * density

/** Scale-independent pixels to pixels for [this] view. */
internal fun View.sp(value: Float): Float = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value, resources.displayMetrics)

/**
 * Builds one [HANDLE_SIZE_DP] dp teardrop pointing up: a rounded square with three
 * 50% corners and one square corner, rotated 45°; [mirrored] flips it horizontally
 * for the right-hand selection handle (Q-T31-2).
 *
 * Pure function: [halfSize] is passed instead of read from the view, so the result
 * never depends on field initialization order (T-0074).
 */
internal fun createHandlePath(
    halfSize: Float,
    rotate: Boolean,
    mirrored: Boolean,
): Path {
    val radii = FloatArray(8) { halfSize }
    // Top-left corner stays square: after the 45° rotation it is the tip.
    radii[0] = 0f
    radii[1] = 0f

    val path = Path()
    path.addRoundRect(
        RectF(
            -halfSize,
            -halfSize,
            halfSize,
            halfSize,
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
