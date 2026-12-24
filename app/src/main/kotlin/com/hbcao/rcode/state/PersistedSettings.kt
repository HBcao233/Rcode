package com.hbcao.rcode.state

import androidx.compose.runtime.Immutable

/**
 * Settings that survive a process restart.
 *
 * The storage layer owns these values; nothing applies them to the editor yet.
 * Every field has a default so a missing or
 * corrupt preference file degrades to the M1 behaviour instead of failing startup.
 *
 * The font size range and rounding come from [EditorViewSettings.normalizeTextSize] on
 * purpose: one set of bounds for the session state (`A−`/`A+`) and the persisted value.
 *
 * @property textSizeSp body text size in sp, whole points between
 *   [EditorViewSettings.MIN_TEXT_SIZE_SP] and [EditorViewSettings.MAX_TEXT_SIZE_SP].
 * @property lineNumbers whether the line-number gutter is shown (default on, the same
 *   [EditorViewSettings.DEFAULT_LINE_NUMBERS] the session layer uses).
 * @property softWrap whether long lines are wrapped (Q7: default off).
 * @property fontFamily font family id; M2 only ships [DEFAULT_FONT_FAMILY] (Q27).
 * @property tabWidth display columns per tab character, 1..8.
 * @property softTabs whether the Tab key inserts spaces instead of `\t`.
 * @property showWhitespace whether spaces, Tabs, trailing whitespace and line breaks
 *   are marked (default off). Control and invisible characters are always substituted.
 * @property themeMode light/dark/system selection.
 * @property settingsVersion stored format version, reserved for future migrations.
 */
@Immutable
data class PersistedSettings(
    val textSizeSp: Int = DEFAULT_TEXT_SIZE_SP,
    val lineNumbers: Boolean = DEFAULT_LINE_NUMBERS,
    val softWrap: Boolean = DEFAULT_SOFT_WRAP,
    val fontFamily: String = DEFAULT_FONT_FAMILY,
    val tabWidth: Int = DEFAULT_TAB_WIDTH,
    val softTabs: Boolean = DEFAULT_SOFT_TABS,
    val showWhitespace: Boolean = DEFAULT_SHOW_WHITESPACE,
    val themeMode: ThemeMode = ThemeMode.DEFAULT,
    val settingsVersion: Int = SETTINGS_VERSION,
) {
    /** Rounds and clamps a requested font size (reuses the session-state rules). */
    fun withTextSize(textSizeSp: Float): PersistedSettings {
        val normalized = normalizeTextSize(textSizeSp)
        return if (normalized == this.textSizeSp) this else copy(textSizeSp = normalized)
    }

    /** Clamps a requested tab width to [MIN_TAB_WIDTH]..[MAX_TAB_WIDTH]. */
    fun withTabWidth(tabWidth: Int): PersistedSettings {
        val normalized = normalizeTabWidth(tabWidth)
        return if (normalized == this.tabWidth) this else copy(tabWidth = normalized)
    }

    /** Falls back to [DEFAULT_FONT_FAMILY] for any family M2 does not ship. */
    fun withFontFamily(fontFamily: String?): PersistedSettings {
        val normalized = normalizeFontFamily(fontFamily)
        return if (normalized == this.fontFamily) this else copy(fontFamily = normalized)
    }

    companion object {
        /** Same default as the session-only settings ([EditorViewSettings]). */
        const val DEFAULT_TEXT_SIZE_SP = EditorViewSettings.DEFAULT_TEXT_SIZE_SP

        /** The session default, so the two layers cannot drift apart. */
        const val DEFAULT_LINE_NUMBERS = EditorViewSettings.DEFAULT_LINE_NUMBERS

        /** Soft wrap is off by default. */
        const val DEFAULT_SOFT_WRAP = false

        /** Font family is monospace by default. */
        const val DEFAULT_FONT_FAMILY = "monospace"

        /** Default tab width, also `EditorViewSettings.DEFAULT_TAB_WIDTH` and Rust. */
        const val DEFAULT_TAB_WIDTH = EditorViewSettings.DEFAULT_TAB_WIDTH

        /** Lower bound of the tab width setting. */
        const val MIN_TAB_WIDTH = EditorViewSettings.MIN_TAB_WIDTH

        /** Upper bound of the tab width setting. */
        const val MAX_TAB_WIDTH = EditorViewSettings.MAX_TAB_WIDTH

        /** Current Tab key behaviour inserts spaces. */
        const val DEFAULT_SOFT_TABS = EditorViewSettings.DEFAULT_SOFT_TABS

        /** Whitespace marks are off by default. */
        const val DEFAULT_SHOW_WHITESPACE = EditorViewSettings.DEFAULT_SHOW_WHITESPACE

        /** First stored format; not written as a bulk default. */
        const val SETTINGS_VERSION = 1

        /** Reuses [EditorViewSettings.normalizeTextSize] so both layers share one rule. */
        fun normalizeTextSize(textSizeSp: Float): Int = EditorViewSettings.normalizeTextSize(textSizeSp)

        /** Clamps a tab width into the supported range; `0` and `9` become the bounds. */
        fun normalizeTabWidth(tabWidth: Int): Int = EditorViewSettings.normalizeTabWidth(tabWidth)

        /** Fonts bundled with M2; add a family here when it ships (Q27). */
        private val SUPPORTED_FONT_FAMILIES = setOf(DEFAULT_FONT_FAMILY)

        /** Only [SUPPORTED_FONT_FAMILIES] are accepted; anything else falls back (Q27). */
        fun normalizeFontFamily(fontFamily: String?): String =
            if (fontFamily != null && fontFamily in SUPPORTED_FONT_FAMILIES) fontFamily else DEFAULT_FONT_FAMILY
    }
}

/**
 * Persisted theme selection: a string on disk so an unknown future
 * value degrades instead of crashing.
 *
 * @property wireValue value stored in the preference file; never rename it.
 */
enum class ThemeMode(
    val wireValue: String,
) {
    /** Follow the system light/dark setting (Q28 default). */
    SYSTEM("system"),

    /** Always use the light palette. */
    LIGHT("light"),

    /** Always use the dark palette. */
    DARK("dark"),
    ;

    companion object {
        /** Default when the key is missing or holds an unknown value. */
        val DEFAULT: ThemeMode = SYSTEM

        /** Maps a stored string to a mode; unknown or missing values become [DEFAULT]. */
        fun fromWire(value: String?): ThemeMode = entries.firstOrNull { it.wireValue == value } ?: DEFAULT
    }
}
