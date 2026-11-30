package com.hbcao.rcode.ui

import com.hbcao.rcode.state.ACTION_BAR_TINT_MILLIS

/**
 * Press-tint timing for the bottom action bar (T-0028 / T-0032).
 *
 * A short tap can deliver `PressInteraction.Press` and `Release` before the next
 * frame, so a tint derived from `collectIsPressedAsState()` loses the tap entirely:
 * composition only ever observes `pressed == false` and no highlight is drawn.
 * The timing therefore lives here as plain data, fed from the raw interaction
 * stream.
 *
 * The countdown starts at **the last release** (Q-T32-4): a long press as well as
 * a quick second tap keeps the tint for [visibleAfterReleaseMillis] after the
 * finger is lifted, so every interaction ends with a visible flash instead of
 * vanishing the moment the finger leaves.
 */
internal class PressTint(
    private val visibleAfterReleaseMillis: Long = ActionBarFeedback.TINT_AFTER_RELEASE_MILLIS,
) {
    /** Timestamp until which the tint must stay visible; 0 before the first press. */
    private var visibleUntilMillis: Long = 0L

    /**
     * Records a press at [nowMillis]. While the finger is down the caller keeps the
     * tint on its own (no timer), so a press only clears the previous deadline.
     */
    fun onPress(nowMillis: Long) {
        visibleUntilMillis = nowMillis
    }

    /** Records the release at [nowMillis]: the full window starts from here. */
    fun onRelease(nowMillis: Long) {
        visibleUntilMillis = nowMillis + visibleAfterReleaseMillis
    }

    /**
     * Milliseconds the tint still has to stay after [nowMillis], called right after
     * [onRelease]. `0` only happens when the caller asks late.
     */
    fun remainingMillis(nowMillis: Long): Long = (visibleUntilMillis - nowMillis).coerceAtLeast(0L)
}

/** Shared constants for the bottom bar's momentary press feedback. */
internal object ActionBarFeedback {
    /**
     * How long the press tint stays visible after the last release (Q-T32-4):
     * 150 ms ≈ 9 frames at 60 Hz, long enough to be seen and short enough not to
     * feel laggy. Single source: [ACTION_BAR_TINT_MILLIS] (also used by the hardware
     * key highlight, T-0033).
     */
    const val TINT_AFTER_RELEASE_MILLIS: Long = ACTION_BAR_TINT_MILLIS
}
