package com.hbcao.rcode.state

import androidx.compose.runtime.Immutable

/**
 * Physical Ctrl/Shift state reported by the editor view (T-0029, Q-T29-5).
 *
 * Kept separate from [ActionBarState] because the two sources must not overwrite
 * each other: the bottom-bar toggles belong to touch, this one mirrors a held
 * hardware key, and the UI shows a button as active when either source says so.
 * Releasing a physical key therefore restores the touch toggle instead of
 * clearing it.
 */
@Immutable
data class HardwareModifiersState(
    val ctrl: Boolean = false,
    val shift: Boolean = false,
)
