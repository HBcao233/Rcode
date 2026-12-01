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
 * [lineIndex] is that line in document coordinates; a handle drag counts line
 * movement from it instead of from the row under the finger, because the teardrop
 * itself hangs below its line.
 */
internal data class SelectionHandleCenter(
    val kind: SelectionHandleKind,
    val x: Float,
    val y: Float,
    val lineBottom: Float,
    val lineIndex: Int,
)

/**
 * Pure placement and hit testing for the selection handles (T-0031, Q-T31-2).
 *
 * Keeping this out of `EditorView` lets the JVM tests cover the mirroring, the
 * touch radius and the viewport clamping without an Android `View`. All inputs and
 * outputs are content coordinates unless the name says "screen", and hit testing
 * uses [drawnCenterX] so the finger grabs exactly where the teardrop is painted.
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
        lineIndex: Int,
    ): SelectionHandleCenter =
        SelectionHandleCenter(
            kind = SelectionHandleKind.CARET,
            x = caretX,
            y = lineTop + lineHeight + gap,
            lineBottom = lineTop + lineHeight,
            lineIndex = lineIndex,
        )

    /**
     * The two selection handles: [START] at [startX] and [END] at [endX].
     *
     * Each handle hangs below the bottom of the line its endpoint is on.
     */
    fun selectionCenters(
        startX: Float,
        startLineTop: Float,
        startLineIndex: Int,
        endX: Float,
        endLineTop: Float,
        endLineIndex: Int,
        lineHeight: Float,
        gap: Float,
    ): List<SelectionHandleCenter> =
        listOf(
            SelectionHandleCenter(
                kind = SelectionHandleKind.START,
                x = startX,
                y = startLineTop + lineHeight + gap,
                lineBottom = startLineTop + lineHeight,
                lineIndex = startLineIndex,
            ),
            SelectionHandleCenter(
                kind = SelectionHandleKind.END,
                x = endX,
                y = endLineTop + lineHeight + gap,
                lineBottom = endLineTop + lineHeight,
                lineIndex = endLineIndex,
            ),
        )

    /**
     * Nearest handle to a screen point within [touchRadius], or `null`.
     *
     * [handles] are content coordinates and [scrollX]/[scrollY] convert them to
     * screen coordinates, the same space as the `MotionEvent`. The distance is
     * measured from [drawnCenterX], not from the raw endpoint, so a handle clamped
     * to a view edge is grabbed where it is painted. Touches above the handle's line
     * bottom are ignored so the teardrop never steals a tap on text.
     *
     * [leftLimitX] is the left edge of the text area in screen coordinates (0 with
     * the line-number gutter hidden), matching the drawn shape (T-0035).
     */
    @Suppress("LongParameterList")
    fun handleAt(
        handles: List<SelectionHandleCenter>,
        x: Float,
        y: Float,
        scrollX: Float,
        scrollY: Float,
        viewWidth: Int,
        halfSize: Float,
        touchRadius: Float,
        leftLimitX: Float = 0f,
    ): SelectionHandleCenter? {
        if (touchRadius <= 0f) return null
        var best: SelectionHandleCenter? = null
        var bestDistance = touchRadius * touchRadius
        for (handle in handles) {
            if (y < handle.lineBottom - scrollY) continue
            val screenX = drawnCenterX(handle.x, handle.kind, scrollX, viewWidth, halfSize, leftLimitX) - scrollX
            val dx = screenX - x
            val dy = handle.y - scrollY - y
            val distance = dx * dx + dy * dy
            if (distance <= bestDistance) {
                bestDistance = distance
                best = handle
            }
        }
        return best
    }

    /**
     * Horizontal shift of the drawn shape from its endpoint.
     *
     * The mirrored START/END teardrops sit just outside the selected text (Q-T31-2);
     * the caret teardrop stays centered under the caret (Q-T31-1).
     */
    fun centerOffset(
        kind: SelectionHandleKind,
        halfSize: Float,
    ): Float =
        when (kind) {
            SelectionHandleKind.START -> -halfSize
            SelectionHandleKind.END -> halfSize
            SelectionHandleKind.CARET -> 0f
        }

    /**
     * Content x of the shape center that is actually painted, so also the point the
     * finger must hit.
     *
     * The kind offset is applied before the viewport clamp: at the first or last
     * column of a scrolled line the endpoint can sit on, or past, the view edge, and
     * clamping only the painted copy left the visible teardrop outside the touch
     * target (a handle at either screen edge could not be grabbed). Clamping the
     * shifted center keeps the whole shape inside the view, and hit testing reuses
     * this value.
     */
    fun drawnCenterX(
        endpointContentX: Float,
        kind: SelectionHandleKind,
        scrollX: Float,
        viewWidth: Int,
        halfSize: Float,
        leftLimitX: Float = 0f,
    ): Float = clampCenterX(endpointContentX + centerOffset(kind, halfSize), scrollX, viewWidth, halfSize, leftLimitX)

    /**
     * Line reached by a handle drag that grabbed the handle on [grabLine].
     *
     * The handle hangs below its line, so counting the row under the finger would
     * start one line too low. Steps are counted from the grab point instead, in
     * content coordinates: the endpoint stays on the handle's own line until the
     * finger really travels a line, and auto-scrolling while the finger rests on an
     * edge still advances it. The result is clamped to the document, so the blank
     * area below the last line belongs to the last line.
     */
    fun lineForHandleDrag(
        grabLine: Int,
        grabContentY: Float,
        currentContentY: Float,
        lineHeight: Float,
        lineCount: Int,
    ): Int {
        val last = (lineCount - 1).coerceAtLeast(0)
        if (lineHeight <= 0f) return grabLine.coerceIn(0, last)
        val steps = ((currentContentY - grabContentY) / lineHeight).toInt()
        return (grabLine + steps).coerceIn(0, last)
    }

    /**
     * Clamps a handle center (content x) so the whole shape stays inside the view.
     *
     * [leftLimitX] narrows the allowed window to the right of a fixed strip: with the
     * line-number gutter visible it is the text area's left edge, so a teardrop pinned
     * to the left edge sits next to the gutter instead of half inside it (T-0035,
     * Q-T35-2). With `leftLimitX = 0` the result is exactly the pre-T-0035 behaviour.
     */
    fun clampCenterX(
        centerX: Float,
        scrollX: Float,
        viewWidth: Int,
        halfSize: Float,
        leftLimitX: Float = 0f,
    ): Float {
        val min = scrollX + leftLimitX + halfSize
        val max = scrollX + viewWidth - halfSize
        if (max < min) return scrollX + (leftLimitX + viewWidth) / 2f
        return centerX.coerceIn(min, max)
    }
}
