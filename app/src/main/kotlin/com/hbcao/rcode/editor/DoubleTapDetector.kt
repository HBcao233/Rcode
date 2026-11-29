package com.hbcao.rcode.editor

/**
 * Minimal double-tap detector for [EditorView] (T-0031).
 *
 * `GestureDetector.setOnDoubleTapListener` cannot be used here: it marks the second
 * press as "double tapping" and routes every `ACTION_MOVE` to `onDoubleTapEvent`
 * instead of `onScroll`, so a drag that starts right after a tap stops scrolling
 * (the T-0015 regression). This detector only looks at completed taps (the
 * `onSingleTapUp` stream), which leaves the drag/fling state machine untouched.
 *
 * The timing and distance rules mirror `GestureDetector.isConsideredDoubleTap`; the
 * caller passes `ViewConfiguration.getDoubleTapTimeout()`,
 * `ViewConfiguration.getDoubleTapMinTime()` and the scaled double-tap slop in px so
 * this class stays a plain JVM-testable function.
 *
 * @property timeoutMillis largest interval between two taps.
 * @property minTimeMillis smallest interval; two taps faster than this are noise.
 * @property slopPx largest distance between the two taps.
 */
internal class DoubleTapDetector(
    private val timeoutMillis: Long,
    private val minTimeMillis: Long,
    private val slopPx: Float,
) {
    private var lastTapTime: Long = 0L
    private var lastTapX: Float = 0f
    private var lastTapY: Float = 0f

    /**
     * Records a completed tap and returns `true` when it forms a double tap.
     *
     * A double tap clears the state, so a third quick tap starts a new sequence
     * instead of selecting again.
     */
    fun onTap(
        eventTime: Long,
        x: Float,
        y: Float,
    ): Boolean {
        val isDoubleTap =
            if (lastTapTime == 0L) {
                false
            } else {
                val elapsed = eventTime - lastTapTime
                val dx = x - lastTapX
                val dy = y - lastTapY
                elapsed in minTimeMillis..timeoutMillis && dx * dx + dy * dy <= slopPx * slopPx
            }
        if (isDoubleTap) {
            reset()
        } else {
            lastTapTime = eventTime
            lastTapX = x
            lastTapY = y
        }
        return isDoubleTap
    }

    /** Forgets the pending tap; called when a scroll, long press or handle drag starts. */
    fun reset() {
        lastTapTime = 0L
    }
}
