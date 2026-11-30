package com.hbcao.rcode.ui

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * T-0032: the tint window starts at the last release (Q-T32-4), and it must survive
 * a tap whose press and release arrive in the same millisecond (the reason
 * `collectIsPressedAsState()` lost short taps).
 */
class ActionBarFeedbackTest {
    @Test
    fun shortTapStillShowsTheFullWindowAfterRelease() {
        val tint = PressTint()
        tint.onPress(nowMillis = 1_000L)
        tint.onRelease(nowMillis = 1_010L)

        assertEquals(150L, tint.remainingMillis(nowMillis = 1_010L))
        assertEquals(1L, tint.remainingMillis(nowMillis = 1_159L))
        assertEquals(0L, tint.remainingMillis(nowMillis = 1_160L))
    }

    @Test
    fun longPressIsExtendedToo() {
        val tint = PressTint()
        tint.onPress(nowMillis = 1_000L)
        tint.onRelease(nowMillis = 5_000L)

        assertEquals(150L, tint.remainingMillis(nowMillis = 5_000L))
        assertEquals(0L, tint.remainingMillis(nowMillis = 5_150L))
    }

    @Test
    fun theLastReleaseWinsForARapidSecondTap() {
        val tint = PressTint()
        tint.onPress(nowMillis = 1_000L)
        tint.onRelease(nowMillis = 1_050L)

        // Second tap inside the first window: the new release extends past it.
        tint.onPress(nowMillis = 1_100L)
        tint.onRelease(nowMillis = 1_200L)

        assertEquals(150L, tint.remainingMillis(nowMillis = 1_200L))
        assertEquals(50L, tint.remainingMillis(nowMillis = 1_300L))
        assertEquals(0L, tint.remainingMillis(nowMillis = 1_350L))
    }

    @Test
    fun theWindowCanBeTunedForFasterFeedback() {
        val tint = PressTint(visibleAfterReleaseMillis = 40L)
        tint.onPress(nowMillis = 1_000L)
        tint.onRelease(nowMillis = 1_010L)

        assertEquals(40L, tint.remainingMillis(nowMillis = 1_010L))
        assertEquals(0L, tint.remainingMillis(nowMillis = 1_050L))
    }
}
