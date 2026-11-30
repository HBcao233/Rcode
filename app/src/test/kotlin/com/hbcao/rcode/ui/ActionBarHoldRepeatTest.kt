package com.hbcao.rcode.ui

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * T-0033: the confirmed hold parameters (Q-T33-4) and their step schedule.
 *
 * The repeat loop itself waits on pointer events, so H7/H8 are verified by the
 * instrumented tests; this keeps the timing constants from drifting.
 */
class ActionBarHoldRepeatTest {
    @Test
    fun firstStepWaitsForTheHoldDelayThenFollowsTheInterval() {
        val hold = HoldRepeat()
        assertEquals(400L, hold.delayForStep(0))
        assertEquals(60L, hold.delayForStep(1))
        assertEquals(60L, hold.delayForStep(2))
        assertEquals(60L, hold.delayForStep(100))
    }

    @Test
    fun confirmedDefaultsAreTheQ33Values() {
        assertEquals(400L, HoldRepeat.START_DELAY_MILLIS)
        assertEquals(60L, HoldRepeat.INTERVAL_MILLIS)
    }

    @Test
    fun timingIsNotHardcodedInTheLoop() {
        val hold = HoldRepeat(startDelayMillis = 40, intervalMillis = 10)
        assertEquals(40L, hold.delayForStep(0))
        assertEquals(10L, hold.delayForStep(1))
    }
}
