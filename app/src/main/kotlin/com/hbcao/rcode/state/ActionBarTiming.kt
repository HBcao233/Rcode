package com.hbcao.rcode.state

/**
 * How long a bottom-bar button stays tinted after the interaction that lit it ends
 * (T-0032 for touch, T-0033 for hardware keys).
 *
 * 150 ms ≈ 9 frames at 60 Hz: long enough that a very short tap is seen, short
 * enough not to feel laggy. The state layer holds the single source of truth;
 * `ui/ActionBarFeedback.TINT_AFTER_RELEASE_MILLIS` aliases it for the touch tint.
 */
internal const val ACTION_BAR_TINT_MILLIS: Long = 150L
