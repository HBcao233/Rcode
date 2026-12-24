package com.hbcao.rcode.platform.settings

import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey

/**
 * Preference keys of the settings file.
 *
 * The names are stored on disk: never rename a key without a settings-format version
 * bump and a migration. Workspace state uses its own DataStore file and must
 * not add keys here.
 */
object PreferenceKeys {
    /** File name passed to DataStore; the actual file is `datastore/rcode_settings.preferences_pb`. */
    const val FILE_NAME = "rcode_settings"

    /** Log tag used by the settings provider and repository (matches `rcode-*` style). */
    const val LOG_TAG = "rcode-settings"

    /** Body text size in sp (Q8: 8..32, default 14). */
    val TEXT_SIZE_SP: Preferences.Key<Int> = intPreferencesKey("text_size_sp")

    /** Line-number gutter visibility (default on). */
    val LINE_NUMBERS: Preferences.Key<Boolean> = booleanPreferencesKey("line_numbers")

    /** Soft wrap (default off). */
    val SOFT_WRAP: Preferences.Key<Boolean> = booleanPreferencesKey("soft_wrap")

    /** Font family id; M2 only accepts `monospace`. */
    val FONT_FAMILY: Preferences.Key<String> = stringPreferencesKey("font_family")

    /** Tab display width in columns (1..8, default 4). */
    val TAB_WIDTH: Preferences.Key<Int> = intPreferencesKey("tab_width")

    /** `true` when Tab inserts spaces instead of `\t`. */
    val SOFT_TABS: Preferences.Key<Boolean> = booleanPreferencesKey("soft_tabs")

    /** Theme selection: `system` / `light` / `dark`. */
    val THEME_MODE: Preferences.Key<String> = stringPreferencesKey("theme_mode")

    /** Show space, Tab, trailing-whitespace and line-break markers (default off). */
    val SHOW_WHITESPACE: Preferences.Key<Boolean> = booleanPreferencesKey("show_whitespace")

    /** Stored settings format version, reserved for migrations. */
    val SETTINGS_VERSION: Preferences.Key<Int> = intPreferencesKey("settings_version")
}
