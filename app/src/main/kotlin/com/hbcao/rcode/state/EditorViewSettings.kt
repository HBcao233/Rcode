package com.hbcao.rcode.state

import androidx.compose.runtime.Immutable
import kotlin.math.roundToInt

/**
 * Session-only editor view settings (T-0021, Q8 / Q-T21-5).
 *
 * These values only change how [com.hbcao.rcode.editor.EditorView] lays out and paints
 * text: they never touch the Rust buffer, the document version, the undo stack or
 * `dirty`. They live in [MainViewModel], so a rotation or a trip to the background
 * keeps them and a process restart falls back to the defaults.
 *
 * @property textSizeSp body text size in sp, whole points between
 *   [MIN_TEXT_SIZE_SP] and [MAX_TEXT_SIZE_SP] (Q8, Q-T21-1).
 * @property lineNumbers whether the line-number gutter is shown (default off).
 */
@Immutable
data class EditorViewSettings(
    val textSizeSp: Int = DEFAULT_TEXT_SIZE_SP,
    val lineNumbers: Boolean = false,
) {
    /** `true` while the font size can still shrink; the menu disables `A−` otherwise. */
    val canDecreaseTextSize: Boolean get() = textSizeSp > MIN_TEXT_SIZE_SP

    /** `true` while the font size can still grow; the menu disables `A+` otherwise. */
    val canIncreaseTextSize: Boolean get() = textSizeSp < MAX_TEXT_SIZE_SP

    /** One step down, clamped at [MIN_TEXT_SIZE_SP] (Q-T21-1 step 1). */
    fun decreasedTextSize(): EditorViewSettings = withTextSize(textSizeSp - 1f)

    /** One step up, clamped at [MAX_TEXT_SIZE_SP]. */
    fun increasedTextSize(): EditorViewSettings = withTextSize(textSizeSp + 1f)

    /**
     * Sets the font size from an arbitrary value: fractions round to the nearest
     * point and the result is clamped to [MIN_TEXT_SIZE_SP]..[MAX_TEXT_SIZE_SP].
     */
    fun withTextSize(textSizeSp: Float): EditorViewSettings {
        val normalized = normalizeTextSize(textSizeSp)
        if (normalized == this.textSizeSp) return this
        return copy(textSizeSp = normalized)
    }

    /** Shows or hides the line-number gutter. */
    fun withLineNumbers(visible: Boolean): EditorViewSettings = if (visible == lineNumbers) this else copy(lineNumbers = visible)

    companion object {
        /** Q8: default body text size in sp. */
        const val DEFAULT_TEXT_SIZE_SP = 14

        /** Q8 lower bound; the `A−` menu item is disabled here. */
        const val MIN_TEXT_SIZE_SP = 8

        /** Q8 upper bound; the `A+` menu item is disabled here. */
        const val MAX_TEXT_SIZE_SP = 32

        /** Clamps and rounds a requested size to a whole point in the supported range. */
        fun normalizeTextSize(textSizeSp: Float): Int =
            if (textSizeSp.isNaN()) {
                DEFAULT_TEXT_SIZE_SP
            } else {
                textSizeSp.roundToInt().coerceIn(MIN_TEXT_SIZE_SP, MAX_TEXT_SIZE_SP)
            }
    }
}
