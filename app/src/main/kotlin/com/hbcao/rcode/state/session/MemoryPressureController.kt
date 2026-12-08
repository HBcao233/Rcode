package com.hbcao.rcode.state.session

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 200 MiB / 180 MiB hysteresis soft hint for the total size of all open tabs
 * (ADR-0005 §6).
 *
 * The number is only a UX indicator: it compares `byteLength()` (decoded UTF-8 bytes)
 * summed over every tab, never blocks opening and never closes a tab. [pressure]
 * becomes `true` once the total reaches [thresholdBytes] and returns to `false` only
 * when it drops below [resetBytes], so the "many documents are open" prompt is shown
 * once instead of on every check. The UI for the prompt belongs to T-0038.
 *
 * Checks are cheap but `O(tabs)`; callers throttle them (after open/new/close/switch
 * and about every 2 s while editing), never per keystroke.
 */
class MemoryPressureController(
    /** All tabs in display order. */
    private val sessions: () -> List<DocumentSession>,
    private val thresholdBytes: Long = DEFAULT_THRESHOLD_BYTES,
    private val resetBytes: Long = DEFAULT_RESET_BYTES,
    /** Decoded size of one tab; overridable so tests do not allocate hundreds of MiB. */
    private val byteLength: (DocumentSession) -> Long = { it.byteLength.toLong() },
) {
    private val _pressure = MutableStateFlow(false)

    /** `true` while the soft hint should be offered to the user. */
    val pressure: StateFlow<Boolean> = _pressure.asStateFlow()

    /** Total decoded bytes of the last check; useful for logs and tests. */
    var lastTotalBytes: Long = 0L
        private set

    /** Recomputes the total and applies the hysteresis; returns [pressure]. */
    fun check(): Boolean {
        val total = sessions().sumOf { byteLength(it) }
        lastTotalBytes = total
        val next =
            when {
                !_pressure.value && total >= thresholdBytes -> true
                _pressure.value && total < resetBytes -> false
                else -> _pressure.value
            }
        if (_pressure.value != next) {
            _pressure.value = next
        }
        return next
    }

    companion object {
        /** ADR-0005 §6: first soft hint at 200 MiB. */
        const val DEFAULT_THRESHOLD_BYTES: Long = 200L * 1024 * 1024

        /** ADR-0005 §6: reset below 180 MiB (hysteresis). */
        const val DEFAULT_RESET_BYTES: Long = 180L * 1024 * 1024
    }
}
