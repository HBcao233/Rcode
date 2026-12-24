package com.hbcao.rcode.platform.settings

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import com.hbcao.rcode.state.PersistedSettings
import com.hbcao.rcode.state.SettingsRepository
import com.hbcao.rcode.state.ThemeMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map

/**
 * [SettingsRepository] backed by the DataStore instance from [SettingsDataStore].
 *
 * Reads map every key independently through [Preferences.asMap], so a missing key, a
 * value of the wrong type or an unknown enum string becomes that key's default instead
 * of throwing. Stored numbers are clamped again on read, in case an older or foreign
 * writer left an out-of-range value behind.
 *
 * Each setter opens its own `edit` transaction: a write touches only its key (plus the
 * version marker) and cannot overwrite values another setter changed in between. The
 * `settings` flow catches read failures, logs once and emits [PersistedSettings]
 * defaults so a broken file does not terminate a collector; the next collection (or
 * write) reads again.
 *
 * @param dataStore the process-wide store, or a test store opened on a temporary file.
 * @param logger receives read failures and corruption events (corruption is reported by
 *   the provider's handler, so it is not duplicated here).
 */
class DataStoreSettingsRepository(
    private val dataStore: DataStore<Preferences>,
    private val logger: SettingsLogger = { _, _ -> },
) : SettingsRepository {
    override val settings: Flow<PersistedSettings> =
        dataStore.data
            .map { preferences -> preferences.toPersistedSettings() }
            .catch { cause ->
                logger("settings: reading preferences failed, using defaults", cause)
                emit(PersistedSettings())
            }

    override suspend fun setTextSizeSp(textSizeSp: Int) {
        edit { preferences ->
            preferences[PreferenceKeys.TEXT_SIZE_SP] =
                PersistedSettings.normalizeTextSize(textSizeSp.toFloat())
        }
    }

    override suspend fun setLineNumbers(enabled: Boolean) {
        edit { preferences -> preferences[PreferenceKeys.LINE_NUMBERS] = enabled }
    }

    override suspend fun setSoftWrap(enabled: Boolean) {
        edit { preferences -> preferences[PreferenceKeys.SOFT_WRAP] = enabled }
    }

    override suspend fun setFontFamily(fontFamily: String) {
        edit { preferences ->
            preferences[PreferenceKeys.FONT_FAMILY] = PersistedSettings.normalizeFontFamily(fontFamily)
        }
    }

    override suspend fun setTabWidth(tabWidth: Int) {
        edit { preferences ->
            preferences[PreferenceKeys.TAB_WIDTH] = PersistedSettings.normalizeTabWidth(tabWidth)
        }
    }

    override suspend fun setSoftTabs(enabled: Boolean) {
        edit { preferences -> preferences[PreferenceKeys.SOFT_TABS] = enabled }
    }

    override suspend fun setShowWhitespace(enabled: Boolean) {
        edit { preferences -> preferences[PreferenceKeys.SHOW_WHITESPACE] = enabled }
    }

    override suspend fun setThemeMode(mode: ThemeMode) {
        edit { preferences -> preferences[PreferenceKeys.THEME_MODE] = mode.wireValue }
    }

    /** Applies [block] in its own transaction and records the settings format version. */
    private suspend fun edit(block: (MutablePreferences) -> Unit) {
        dataStore.edit { preferences ->
            block(preferences)
            preferences[PreferenceKeys.SETTINGS_VERSION] = PersistedSettings.SETTINGS_VERSION
        }
    }
}

/**
 * Maps a preferences snapshot to [PersistedSettings], key by key.
 *
 * [Preferences.asMap] is used instead of typed lookups because a typed lookup of a key
 * whose stored value has another type throws `ClassCastException`; here it simply does
 * not match and the default wins (V2).
 */
internal fun Preferences.toPersistedSettings(): PersistedSettings {
    val values = asMap()
    val textSize = values[PreferenceKeys.TEXT_SIZE_SP] as? Int
    val tabWidth = values[PreferenceKeys.TAB_WIDTH] as? Int
    val settingsVersion = values[PreferenceKeys.SETTINGS_VERSION] as? Int
    return PersistedSettings(
        textSizeSp =
            if (textSize == null) {
                PersistedSettings.DEFAULT_TEXT_SIZE_SP
            } else {
                PersistedSettings.normalizeTextSize(textSize.toFloat())
            },
        lineNumbers = values[PreferenceKeys.LINE_NUMBERS] as? Boolean ?: PersistedSettings.DEFAULT_LINE_NUMBERS,
        softWrap = values[PreferenceKeys.SOFT_WRAP] as? Boolean ?: PersistedSettings.DEFAULT_SOFT_WRAP,
        fontFamily = PersistedSettings.normalizeFontFamily(values[PreferenceKeys.FONT_FAMILY] as? String),
        tabWidth =
            if (tabWidth == null) {
                PersistedSettings.DEFAULT_TAB_WIDTH
            } else {
                PersistedSettings.normalizeTabWidth(tabWidth)
            },
        softTabs = values[PreferenceKeys.SOFT_TABS] as? Boolean ?: PersistedSettings.DEFAULT_SOFT_TABS,
        showWhitespace = values[PreferenceKeys.SHOW_WHITESPACE] as? Boolean ?: PersistedSettings.DEFAULT_SHOW_WHITESPACE,
        themeMode = ThemeMode.fromWire(values[PreferenceKeys.THEME_MODE] as? String),
        settingsVersion = settingsVersion ?: PersistedSettings.SETTINGS_VERSION,
    )
}
