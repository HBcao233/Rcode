package com.hbcao.rcode.editor

/**
 * Mouse rules for the editor (T-0030): which button an event carries, whether a stream
 * comes from a mouse at all, and how wheel axis values become a pixel scroll delta.
 *
 * This object is pure Kotlin on purpose: `EditorView` extracts the raw ints and float
 * axis values from `MotionEvent`, so the rules that are easy to get wrong (Q-T30-1,
 * Q-T30-6, Q-T30-7) are JVM-testable and the Android side only dispatches. The
 * platform constants are mirrored instead of imported to keep the file free of
 * `android.view`; `MouseInputTest` pins their values.
 */
internal object MouseInput {
    /** `InputDevice.SOURCE_MOUSE`. */
    const val SOURCE_MOUSE: Int = 0x00002002

    /** `MotionEvent.TOOL_TYPE_MOUSE`. */
    const val TOOL_TYPE_MOUSE: Int = 3

    /** `MotionEvent.BUTTON_PRIMARY` (left button). */
    const val BUTTON_PRIMARY: Int = 1

    /** `MotionEvent.BUTTON_SECONDARY` (right button). */
    const val BUTTON_SECONDARY: Int = 2

    /** Q-T30-6: one wheel notch scrolls this many lines vertically. */
    const val LINES_PER_NOTCH: Float = 3f

    /** Q-T30-6: one wheel notch scrolls this many dp horizontally. */
    const val HORIZONTAL_NOTCH_DP: Float = 48f

    /** Mouse button an event acts on, as far as the editor cares. */
    enum class Button {
        /** No button, or a button the editor leaves to the platform (middle/side). */
        NONE,
        PRIMARY,
        SECONDARY,
    }

    /** `true` when the event stream belongs to a mouse (or trackpad/DeX pointer). */
    fun isMouse(
        source: Int,
        toolType: Int,
    ): Boolean = source == SOURCE_MOUSE || toolType == TOOL_TYPE_MOUSE

    /**
     * Button for an event, from either source the platform offers (Q-T30-1).
     *
     * `ACTION_BUTTON_PRESS` / `ACTION_BUTTON_RELEASE` report the button through
     * [actionButton] only, while some devices send a plain `ACTION_DOWN` /
     * `ACTION_UP` and put it in [buttons] (`MotionEvent.getButtonState()`). Both are
     * accepted, and the right button wins when both are set so a right click is never
     * treated as a caret move.
     */
    fun buttonFor(
        buttons: Int,
        actionButton: Int,
    ): Button =
        when {
            actionButton == BUTTON_PRIMARY -> Button.PRIMARY
            actionButton == BUTTON_SECONDARY -> Button.SECONDARY
            buttons and BUTTON_SECONDARY != 0 -> Button.SECONDARY
            buttons and BUTTON_PRIMARY != 0 -> Button.PRIMARY
            else -> Button.NONE
        }

    /** A wheel step already converted to pixels; both values may be zero. */
    data class ScrollDelta(
        val dx: Float,
        val dy: Float,
    ) {
        val isZero: Boolean get() = dx == 0f && dy == 0f
    }

    /**
     * Turns mouse wheel axis values into scroll deltas, banking the fraction.
     *
     * A high-resolution wheel or a trackpad reports fractions of a notch (0.1, 0.3, …);
     * adding them up and emitting only whole notches keeps the scrolling smooth without
     * losing the small movements. The banked fraction is a fraction of a notch, never of
     * a pixel, so a font-size change applies to the next notch with the new
     * [lineHeightPx] (Q-T30-6).
     *
     * Rules, from Q-T30-6 / Q-T30-7:
     * - vertical notch: [LINES_PER_NOTCH] lines;
     * - `Shift` + vertical: horizontal, one [HORIZONTAL_NOTCH_DP] step per notch;
     * - native horizontal axis (`AXIS_HSCROLL`): same step size;
     * - when both axes are present, the horizontal one wins and the vertical value is
     *   dropped (not banked) so `Shift` does not convert it a second time.
     *
     * The axis values are **not** scroll offsets: the platform reports the wheel
     * movement, so the sign is inverted (a wheel turned down yields a negative
     * `AXIS_VSCROLL`, like Compose's `calculateMouseWheelScroll`). Scrolling down and to
     * the right therefore increases the returned `dy` / `dx`, which is what
     * `EditorView` adds to its offsets.
     */
    class Wheel {
        private var pendingVertical = 0f
        private var pendingHorizontal = 0f

        /**
         * Advances the accumulator with one event and returns the whole notches it
         * completed, in pixels.
         *
         * @param verticalAxis `MotionEvent.AXIS_VSCROLL` for this event.
         * @param horizontalAxis `MotionEvent.AXIS_HSCROLL` for this event.
         * @param shift whether a physical Shift is held.
         * @param lineHeightPx current line height, read per event (never cached).
         * @param horizontalNotchPx one horizontal notch in px (48 dp).
         */
        fun consume(
            verticalAxis: Float,
            horizontalAxis: Float,
            shift: Boolean,
            lineHeightPx: Float,
            horizontalNotchPx: Float,
        ): ScrollDelta {
            if (lineHeightPx <= 0f || horizontalNotchPx <= 0f) return ScrollDelta(0f, 0f)
            if (horizontalAxis != 0f) {
                pendingHorizontal += horizontalAxis
                val notches = pendingHorizontal.toInt()
                pendingHorizontal -= notches
                return ScrollDelta(dx = -notches * horizontalNotchPx, dy = 0f)
            }
            if (verticalAxis == 0f) return ScrollDelta(0f, 0f)
            pendingVertical += verticalAxis
            val notches = pendingVertical.toInt()
            pendingVertical -= notches
            if (notches == 0) return ScrollDelta(0f, 0f)
            return if (shift) {
                ScrollDelta(dx = -notches * horizontalNotchPx, dy = 0f)
            } else {
                ScrollDelta(dx = 0f, dy = -notches * LINES_PER_NOTCH * lineHeightPx)
            }
        }

        /** Drops the banked fraction, e.g. after the document or the font changed. */
        fun reset() {
            pendingVertical = 0f
            pendingHorizontal = 0f
        }
    }
}
