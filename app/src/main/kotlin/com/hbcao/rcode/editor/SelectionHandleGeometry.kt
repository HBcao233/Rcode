package com.hbcao.rcode.editor

/** Which drag handle a touch landed on (T-0031). */
internal enum class SelectionHandleKind {
    /** The teardrop below the caret; dragging it moves the caret. */
    CARET,

    /** The selection start handle; dragging it moves `startByte`. */
    START,

    /** The selection end handle; dragging it moves `endByte`. */
    END,
}

/**
 * Center of a drawn handle in content coordinates (px, padding included).
 *
 * The drawn shape is a 12 dp teardrop rotated 45° with its tip up; the view
 * translates its pre-built `Path` to this center. [lineBottom] is the bottom edge of
 * the line the handle belongs to: a touch above it lands on the text, not on the
 * teardrop, so tapping the lower part of a line never grabs the caret handle.
 */
internal data class SelectionHandleCenter(
    val kind: SelectionHandleKind,
    val x: Float,
    val y: Float,
    val lineBottom: Float,
)

/**
 * Pure placement and hit testing for the selection handles (T-0031, Q-T31-2).
 *
 * Keeping this out of `EditorView` lets the JVM tests cover the mirroring, the
 * touch radius and the viewport clamping without an Android `View`. All inputs and
 * outputs are content coordinates unless the name says "screen".
 */
internal object SelectionHandleGeometry {
    /**
     * Caret handle, hanging below the caret line.
     *
     * Q-T31-2: the drawn center is the line bottom plus a small gap.
     */
    fun caretCenter(
        caretX: Float,
        lineTop: Float,
        lineHeight: Float,
        gap: Float,
    ): SelectionHandleCenter =
        SelectionHandleCenter(
            kind = SelectionHandleKind.CARET,
            x = caretX,
            y = lineTop + lineHeight + gap,
            lineBottom = lineTop + lineHeight,
        )

    /**
     * The two selection handles: [START] at [startX] and [END] at [endX].
     *
     * Each handle hangs below the bottom of the line its endpoint is on.
     */
    fun selectionCenters(
        startX: Float,
        startLineTop: Float,
        endX: Float,
        endLineTop: Float,
        lineHeight: Float,
        gap: Float,
    ): List<SelectionHandleCenter> =
        listOf(
            SelectionHandleCenter(
                kind = SelectionHandleKind.START,
                x = startX,
                y = startLineTop + lineHeight + gap,
                lineBottom = startLineTop + lineHeight,
            ),
            SelectionHandleCenter(
                kind = SelectionHandleKind.END,
                x = endX,
                y = endLineTop + lineHeight + gap,
                lineBottom = endLineTop + lineHeight,
            ),
        )

    /**
     * Nearest handle to a screen point within [touchRadius], or `null`.
     *
     * [handles] are content coordinates and [scrollX]/[scrollY] convert them to
     * screen coordinates, the same space as the `MotionEvent`. Touches above the
     * handle's line bottom are ignored so the teardrop never steals a tap on text.
     */
    fun handleAt(
        handles: List<SelectionHandleCenter>,
        x: Float,
        y: Float,
        scrollX: Float,
        scrollY: Float,
        touchRadius: Float,
    ): SelectionHandleCenter? {
        if (touchRadius <= 0f) return null
        var best: SelectionHandleCenter? = null
        var bestDistance = touchRadius * touchRadius
        for (handle in handles) {
            if (y < handle.lineBottom - scrollY) continue
            val dx = handle.x - scrollX - x
            val dy = handle.y - scrollY - y
            val distance = dx * dx + dy * dy
            if (distance <= bestDistance) {
                bestDistance = distance
                best = handle
            }
        }
        return best
    }

    /** Clamps a handle center (content x) so the whole shape stays inside the view. */
    fun clampCenterX(
        centerX: Float,
        scrollX: Float,
        viewWidth: Int,
        halfSize: Float,
    ): Float {
        val min = scrollX + halfSize
        val max = scrollX + viewWidth - halfSize
        if (max < min) return scrollX + viewWidth / 2f
        return centerX.coerceIn(min, max)
    }
}
