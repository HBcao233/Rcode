package com.hbcao.rcode.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for the mouse rules of T-0030: which button an event carries and how a wheel
 * axis value becomes a pixel scroll delta.
 *
 * `MouseInput` deliberately avoids `android.view` types, so the classification and the
 * step size rules (Q-T30-1, Q-T30-6, Q-T30-7) are checked without a device; the Android
 * side only extracts the raw ints and axis values from a `MotionEvent`.
 */
class MouseInputTest {
    // region button classification (Q-T30-1)

    @Test
    fun primaryButtonStateIsTheLeftButton() {
        assertEquals(MouseInput.Button.PRIMARY, MouseInput.buttonFor(MouseInput.BUTTON_PRIMARY, 0))
    }

    @Test
    fun secondaryButtonStateIsTheRightButton() {
        assertEquals(MouseInput.Button.SECONDARY, MouseInput.buttonFor(MouseInput.BUTTON_SECONDARY, 0))
    }

    @Test
    fun noButtonsMeansNoButton() {
        assertEquals(MouseInput.Button.NONE, MouseInput.buttonFor(0, 0))
    }

    @Test
    fun actionButtonAndButtonStateAgree() {
        // ACTION_BUTTON_PRESS/RELEASE carry the button separately from the state; some
        // devices only report it there, so both sources must classify identically.
        assertEquals(MouseInput.Button.PRIMARY, MouseInput.buttonFor(0, MouseInput.BUTTON_PRIMARY))
        assertEquals(MouseInput.Button.SECONDARY, MouseInput.buttonFor(0, MouseInput.BUTTON_SECONDARY))
        assertEquals(
            MouseInput.Button.SECONDARY,
            MouseInput.buttonFor(MouseInput.BUTTON_SECONDARY, MouseInput.BUTTON_SECONDARY),
        )
    }

    @Test
    fun secondaryWinsWhenBothButtonsAreReported() {
        assertEquals(
            MouseInput.Button.SECONDARY,
            MouseInput.buttonFor(MouseInput.BUTTON_PRIMARY or MouseInput.BUTTON_SECONDARY, 0),
        )
    }

    @Test
    fun middleAndSideButtonsStayWithThePlatform() {
        assertEquals(MouseInput.Button.NONE, MouseInput.buttonFor(BUTTON_TERTIARY, 0))
        assertEquals(MouseInput.Button.NONE, MouseInput.buttonFor(BUTTON_BACK, 0))
        assertEquals(MouseInput.Button.NONE, MouseInput.buttonFor(BUTTON_FORWARD, 0))
        assertEquals(MouseInput.Button.NONE, MouseInput.buttonFor(BUTTON_STYLUS_PRIMARY, 0))
        assertEquals(MouseInput.Button.NONE, MouseInput.buttonFor(0, BUTTON_TERTIARY))
    }

    @Test
    fun aMouseIsRecognisedByItsSourceOrItsToolType() {
        assertTrue(MouseInput.isMouse(MouseInput.SOURCE_MOUSE, TOOL_TYPE_FINGER))
        assertTrue(MouseInput.isMouse(SOURCE_TOUCHSCREEN, MouseInput.TOOL_TYPE_MOUSE))
        assertFalse(MouseInput.isMouse(SOURCE_TOUCHSCREEN, TOOL_TYPE_FINGER))
        assertFalse(MouseInput.isMouse(SOURCE_JOYSTICK, TOOL_TYPE_UNKNOWN))
    }

    @Test
    fun theConstantsMatchThePlatformValues() {
        // Mirrored so `MouseInput` can stay free of `android.view` imports; a platform
        // change would silently break the dispatch, so pin the values here.
        assertEquals(0x00002002, MouseInput.SOURCE_MOUSE)
        assertEquals(3, MouseInput.TOOL_TYPE_MOUSE)
        assertEquals(1, MouseInput.BUTTON_PRIMARY)
        assertEquals(2, MouseInput.BUTTON_SECONDARY)
    }

    // endregion

    // region wheel scrolling (Q-T30-6, Q-T30-7)

    @Test
    fun turningTheWheelDownScrollsDown() {
        val wheel = MouseInput.Wheel()

        // The axis value is the wheel movement, not an offset: turning the wheel down
        // reports a negative axis value and must increase the vertical offset.
        assertEquals(-60f, wheel.consume(1f, 0f, shift = false, lineHeightPx = 20f, horizontalNotchPx = 96f).dy, 0f)
        assertEquals(60f, wheel.consume(-1f, 0f, shift = false, lineHeightPx = 20f, horizontalNotchPx = 96f).dy, 0f)
    }

    @Test
    fun verticalNotchDoesNotScrollSideways() {
        val delta = MouseInput.Wheel().consume(-1f, 0f, shift = false, lineHeightPx = 20f, horizontalNotchPx = 96f)

        assertEquals(0f, delta.dx, 0f)
        assertFalse(delta.isZero)
    }

    @Test
    fun shiftTurnsAVerticalNotchIntoAHorizontalScroll() {
        val wheel = MouseInput.Wheel()

        // Wheel down with Shift must scroll to the right.
        val down = wheel.consume(-1f, 0f, shift = true, lineHeightPx = 20f, horizontalNotchPx = 96f)
        assertEquals(96f, down.dx, 0f)
        assertEquals("Shift+wheel must not scroll vertically", 0f, down.dy, 0f)

        val up = wheel.consume(1f, 0f, shift = true, lineHeightPx = 20f, horizontalNotchPx = 96f)
        assertEquals(-96f, up.dx, 0f)
    }

    @Test
    fun theNativeHorizontalAxisScrollsOneNotchPerStep() {
        val wheel = MouseInput.Wheel()

        // A trackpad swipe left scrolls the content to the right (negative axis).
        assertEquals(96f, wheel.consume(0f, -1f, shift = false, lineHeightPx = 20f, horizontalNotchPx = 96f).dx, 0f)
        assertEquals(-96f, wheel.consume(0f, 1f, shift = false, lineHeightPx = 20f, horizontalNotchPx = 96f).dx, 0f)
    }

    @Test
    fun theHorizontalAxisWinsAndShiftDoesNotConvertItAgain() {
        val wheel = MouseInput.Wheel()

        val both = wheel.consume(-1f, -1f, shift = true, lineHeightPx = 20f, horizontalNotchPx = 96f)

        assertEquals(96f, both.dx, 0f)
        assertEquals("the vertical axis is ignored when H is present", 0f, both.dy, 0f)
        // The ignored vertical value must not be banked for a later event either.
        val next = wheel.consume(-1f, 0f, shift = false, lineHeightPx = 20f, horizontalNotchPx = 96f)
        assertEquals(60f, next.dy, 0f)
    }

    @Test
    fun fractionalAxisValuesAccumulateIntoWholeNotches() {
        val wheel = MouseInput.Wheel()

        assertEquals(0f, wheel.consume(-0.5f, 0f, shift = false, lineHeightPx = 20f, horizontalNotchPx = 96f).dy, 0f)
        val half = wheel.consume(-0.5f, 0f, shift = false, lineHeightPx = 20f, horizontalNotchPx = 96f)
        assertEquals(60f, half.dy, 0f)

        // Three thirds are one notch, not zero and not three.
        val horizontal = MouseInput.Wheel()
        horizontal.consume(0f, -1f / 3f, shift = false, lineHeightPx = 20f, horizontalNotchPx = 96f)
        horizontal.consume(0f, -1f / 3f, shift = false, lineHeightPx = 20f, horizontalNotchPx = 96f)
        assertEquals(96f, horizontal.consume(0f, -1f / 3f, shift = false, lineHeightPx = 20f, horizontalNotchPx = 96f).dx, 0f)
    }

    @Test
    fun aZeroAxisProducesNoScroll() {
        val wheel = MouseInput.Wheel()

        val delta = wheel.consume(0f, 0f, shift = true, lineHeightPx = 20f, horizontalNotchPx = 96f)

        assertTrue(delta.isZero)
    }

    @Test
    fun aLargerStepKeepsTheRemainderForTheNextEvent() {
        val wheel = MouseInput.Wheel()

        // A fast wheel tick reports 2.5 notches: two now, half banked.
        assertEquals(120f, wheel.consume(-2.5f, 0f, shift = false, lineHeightPx = 20f, horizontalNotchPx = 96f).dy, 0f)
        assertEquals(60f, wheel.consume(-0.5f, 0f, shift = false, lineHeightPx = 20f, horizontalNotchPx = 96f).dy, 0f)
    }

    @Test
    fun theStepSizeUsesTheCurrentLineHeight() {
        // Q-T30-6: the step is computed from the live font metrics, never cached, so a
        // font-size change (T-0021) applies to the next notch.
        val wheel = MouseInput.Wheel()

        assertEquals(60f, wheel.consume(-1f, 0f, shift = false, lineHeightPx = 20f, horizontalNotchPx = 96f).dy, 0f)
        assertEquals(120f, wheel.consume(-1f, 0f, shift = false, lineHeightPx = 40f, horizontalNotchPx = 96f).dy, 0f)
    }

    @Test
    fun anInvalidLineHeightDoesNotScroll() {
        assertEquals(
            0f,
            MouseInput.Wheel().consume(-1f, 0f, shift = false, lineHeightPx = 0f, horizontalNotchPx = 96f).dy,
            0f,
        )
    }

    @Test
    fun resetDropsTheBankedFraction() {
        val wheel = MouseInput.Wheel()
        wheel.consume(-0.5f, 0f, shift = false, lineHeightPx = 20f, horizontalNotchPx = 96f)

        wheel.reset()

        assertEquals(0f, wheel.consume(-0.5f, 0f, shift = false, lineHeightPx = 20f, horizontalNotchPx = 96f).dy, 0f)
    }

    // endregion

    private companion object {
        // Values from `android.view.MotionEvent` / `android.view.InputDevice`.
        const val BUTTON_TERTIARY = 4
        const val BUTTON_BACK = 8
        const val BUTTON_FORWARD = 16
        const val BUTTON_STYLUS_PRIMARY = 32
        const val SOURCE_TOUCHSCREEN = 0x00001002
        const val SOURCE_JOYSTICK = 0x01000010
        const val TOOL_TYPE_FINGER = 1
        const val TOOL_TYPE_UNKNOWN = 0
    }
}
