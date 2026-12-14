package com.hbcao.rcode.ui

/** How a held bottom-bar press ended. */
internal enum class PressEnd { Released, Cancelled }

/** What one press did: how it ended and whether it repeated. */
internal data class HoldOutcome(
    val end: PressEnd,
    /** `true` once at least one repeat step ran (no click then). */
    val stepped: Boolean,
)

/**
 * Timing of a held bottom-bar button.
 *
 * `ActionBarButton` owns the gesture itself (one `pointerInput`) because a
 * held arrow has to keep stepping while the pointer is down; this class only says how
 * long each wait lasts so the confirmed parameters live in one place and stay
 * unit-testable. The step loop itself runs against pointer events and is covered by
 * the instrumented tests (H7, H8).
 */
internal class HoldRepeat(
    private val startDelayMillis: Long = START_DELAY_MILLIS,
    private val intervalMillis: Long = INTERVAL_MILLIS,
) {
    /**
     * How long to wait for the pointer before running step number [step]:
     * [START_DELAY_MILLIS] for the first one (below that the press is a tap), then
     * [INTERVAL_MILLIS] between steps.
     */
    fun delayForStep(step: Int): Long = if (step == 0) startDelayMillis else intervalMillis

    companion object {
        /** Below this a press is still a plain tap. */
        const val START_DELAY_MILLIS: Long = 400L

        /** About 16 steps per second once the hold starts repeating. */
        const val INTERVAL_MILLIS: Long = 60L
    }
}
