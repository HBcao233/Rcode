package com.hbcao.rcode.state

import androidx.compose.runtime.Immutable

/**
 * Modifier keys shown by the bottom action bar (T-0028).
 *
 * Ctrl and Shift are independent toggles (Q-T28-1). Pressing any other bottom-bar
 * button releases both (Q-T28-2); editor input releases only Ctrl (Q-T28-7), because
 * Shift keeps its anchor while the user types. Search and More keep no state: their
 * highlight lasts only while the button is pressed (Q-T28-4).
 *
 * Immutable on purpose: the view model publishes a new value on every change and the
 * composables read it as ordinary state.
 */
@Immutable
data class ActionBarState(
    val ctrlActive: Boolean = false,
    val shiftActive: Boolean = false,
) {
    /** Flips Ctrl and leaves Shift alone. */
    fun toggledCtrl(): ActionBarState = copy(ctrlActive = !ctrlActive)

    /** Flips Shift and leaves Ctrl alone, so Ctrl+Shift can be reached (Q-T28-1). */
    fun toggledShift(): ActionBarState = copy(shiftActive = !shiftActive)

    /** A non-modifier bottom-bar button was pressed: both modifiers are released. */
    fun otherButtonPressed(): ActionBarState = if (!ctrlActive && !shiftActive) this else copy(ctrlActive = false, shiftActive = false)

    /** The editor received IME or hardware-key input: only Ctrl is released. */
    fun editorInputReceived(): ActionBarState = if (!ctrlActive) this else copy(ctrlActive = false)
}
