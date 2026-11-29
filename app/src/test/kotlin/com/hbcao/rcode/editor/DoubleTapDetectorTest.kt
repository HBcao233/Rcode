package com.hbcao.rcode.editor

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** JVM tests for the manual double-tap detection used for word selection (T-0031). */
class DoubleTapDetectorTest {
    private val detector = DoubleTapDetector(timeoutMillis = 300, minTimeMillis = 40, slopPx = 100f)

    @Test
    fun `two close taps within the timeout form a double tap`() {
        assertFalse(detector.onTap(eventTime = 1_000, x = 50f, y = 50f))
        assertTrue(detector.onTap(eventTime = 1_180, x = 52f, y = 51f))
    }

    @Test
    fun `a second tap after the timeout is a new single tap`() {
        assertFalse(detector.onTap(eventTime = 1_000, x = 50f, y = 50f))
        assertFalse(detector.onTap(eventTime = 1_301, x = 50f, y = 50f))
        // The late tap became the new first tap, so the next one can be a double tap.
        assertTrue(detector.onTap(eventTime = 1_450, x = 50f, y = 50f))
    }

    @Test
    fun `taps faster than the minimum interval are not a double tap`() {
        assertFalse(detector.onTap(eventTime = 1_000, x = 50f, y = 50f))
        assertFalse(detector.onTap(eventTime = 1_020, x = 50f, y = 50f))
    }

    @Test
    fun `taps too far apart on screen are not a double tap`() {
        assertFalse(detector.onTap(eventTime = 1_000, x = 50f, y = 50f))
        assertFalse(detector.onTap(eventTime = 1_100, x = 400f, y = 50f))
    }

    @Test
    fun `a double tap clears the state so a third tap is single`() {
        assertFalse(detector.onTap(eventTime = 1_000, x = 0f, y = 0f))
        assertTrue(detector.onTap(eventTime = 1_100, x = 0f, y = 0f))
        assertFalse(detector.onTap(eventTime = 1_150, x = 0f, y = 0f))
    }

    @Test
    fun `reset forgets the pending tap`() {
        assertFalse(detector.onTap(eventTime = 1_000, x = 0f, y = 0f))
        detector.reset()
        assertFalse(detector.onTap(eventTime = 1_100, x = 0f, y = 0f))
    }
}
