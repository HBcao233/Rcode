package com.hbcao.rcode.state

import androidx.compose.runtime.Immutable
import kotlin.math.roundToInt

/**
 * Session-only editor view settings (T-0021, Q8 / Q-T21-5; soft wrap T-0034).
 *
 * These values only change how [com.hbcao.rcode.editor.EditorView] lays out and paints
 * text: they never touch the Rust buffer, the document version, the undo stack or
 * `dirty`. They live in [MainViewModel], so a rotation or a trip to the background
 * keeps them and a process restart falls back to the defaults.
 *
 * @property textSizeSp body text size in sp, whole points between
 *   [MIN_TEXT_SIZE_SP] and [MAX_TEXT_SIZE_SP] (Q8, Q-T21-1).
 * @property lineNumbers whether the line-number gutter is shown ([DEFAULT_LINE_NUMBERS]);
 *   the persisted `PersistedSettings.DEFAULT_LINE_NUMBERS` uses the same constant.
 * @property softWrap whether long lines are wrapped (Q7: default off).
 * @property wrapColumns display columns per wrapped row the Rust document index is
 *   built with; `0` while soft wrap is off (ADR-0003 §5).
 * @property wrapBuilding `true` while a wrap-width rebuild runs off the UI thread; the
 *   menu disables the soft-wrap checkbox meanwhile (Q-T34-6).
 * @property tabWidth requested tab display width, 1..8 (ADR-0007). Only `\t` uses it;
 *   a space always counts one column. This is the global baseline T-0064 consumes.
 * @property softTabs `true` when the Tab key inserts `tabWidth` spaces, `false` when it
 *   inserts a `\t` (ADR-0007). It only affects future input.
 * @property installedTabWidth the width the active session's Rust visual index is
 *   built with. The editor lays out with this value, so its geometry cannot get ahead
 *   of a background rebuild; it becomes equal to [tabWidth] once the install finished.
 */
@Immutable
data class EditorViewSettings(
    val textSizeSp: Int = DEFAULT_TEXT_SIZE_SP,
    val lineNumbers: Boolean = DEFAULT_LINE_NUMBERS,
    val softWrap: Boolean = false,
    val wrapColumns: Int = 0,
    val wrapBuilding: Boolean = false,
    val tabWidth: Int = DEFAULT_TAB_WIDTH,
    val softTabs: Boolean = DEFAULT_SOFT_TABS,
    val installedTabWidth: Int = DEFAULT_TAB_WIDTH,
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

    /** Turns soft wrap on or off (Q7: off by default). */
    fun withSoftWrap(enabled: Boolean): EditorViewSettings = if (enabled == softWrap) this else copy(softWrap = enabled)

    /** Records the wrap width the Rust index installed (0 = off). */
    fun withWrapColumns(columns: Int): EditorViewSettings {
        val clamped = columns.coerceAtLeast(0)
        return if (clamped == wrapColumns) this else copy(wrapColumns = clamped)
    }

    /** Marks a wrap-width rebuild as running or finished (Q-T34-6). */
    fun withWrapBuilding(building: Boolean): EditorViewSettings = if (building == wrapBuilding) this else copy(wrapBuilding = building)

    /** Requests a tab display width, clamped to [MIN_TAB_WIDTH]..[MAX_TAB_WIDTH]. */
    fun withTabWidth(tabWidth: Int): EditorViewSettings {
        val normalized = normalizeTabWidth(tabWidth)
        return if (normalized == this.tabWidth) this else copy(tabWidth = normalized)
    }

    /** Chooses whether the Tab key inserts spaces or a `\t` (ADR-0007). */
    fun withSoftTabs(softTabs: Boolean): EditorViewSettings = if (softTabs == this.softTabs) this else copy(softTabs = softTabs)

    /** Records the tab width the active session's Rust index installed. */
    fun withInstalledTabWidth(tabWidth: Int): EditorViewSettings {
        val normalized = normalizeTabWidth(tabWidth)
        return if (normalized == installedTabWidth) this else copy(installedTabWidth = normalized)
    }

    companion object {
        /** Q8: default body text size in sp. */
        const val DEFAULT_TEXT_SIZE_SP = 14

        /** Q8 / T-0068: the line-number gutter is shown by default; the persisted layer follows it. */
        const val DEFAULT_LINE_NUMBERS = true

        /** Q8 lower bound; the `A−` menu item is disabled here. */
        const val MIN_TEXT_SIZE_SP = 8

        /** Q8 upper bound; the `A+` menu item is disabled here. */
        const val MAX_TEXT_SIZE_SP = 32

        /** ADR-0007: default tab width; the M1 behaviour and the old Rust constant. */
        const val DEFAULT_TAB_WIDTH = 4

        /** ADR-0007 lower bound of the tab width setting. */
        const val MIN_TAB_WIDTH = 1

        /** ADR-0007 upper bound of the tab width setting. */
        const val MAX_TAB_WIDTH = 8

        /** ADR-0007: the Tab key inserts spaces by default, as in M1. */
        const val DEFAULT_SOFT_TABS = true

        /** Clamps and rounds a requested size to a whole point in the supported range. */
        fun normalizeTextSize(textSizeSp: Float): Int =
            if (textSizeSp.isNaN()) {
                DEFAULT_TEXT_SIZE_SP
            } else {
                textSizeSp.roundToInt().coerceIn(MIN_TEXT_SIZE_SP, MAX_TEXT_SIZE_SP)
            }

        /** Clamps a requested tab width into the supported 1..8 range. */
        fun normalizeTabWidth(tabWidth: Int): Int = tabWidth.coerceIn(MIN_TAB_WIDTH, MAX_TAB_WIDTH)
    }
}
