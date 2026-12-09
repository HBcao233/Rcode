package com.hbcao.rcode.state

import kotlinx.coroutines.flow.Flow

/**
 * Persisted user settings (T-0048).
 *
 * The repository is the only writer: every key has its own setter so a UI cannot
 * accidentally overwrite unrelated values with a stale snapshot of the whole object.
 * Implementations must keep all I/O off the main thread (`Flow` / `suspend`) and must
 * never throw for a missing, corrupt or type-mismatched preference: missing values map
 * to the defaults in [PersistedSettings].
 *
 * Applying these values to the editor is T-0049 (theme T-0050, Tab T-0064).
 */
interface SettingsRepository {
    /**
     * Current settings, re-emitted after every successful write.
     *
     * A read failure emits [PersistedSettings] defaults once instead of terminating the
     * caller's collector; a new collection reads again.
     */
    val settings: Flow<PersistedSettings>

    /** Stores a font size; values outside 8..32 sp are rounded and clamped. */
    suspend fun setTextSizeSp(textSizeSp: Int)

    /** Shows or hides the line-number gutter. */
    suspend fun setLineNumbers(enabled: Boolean)

    /** Turns soft wrap on or off. */
    suspend fun setSoftWrap(enabled: Boolean)

    /** Stores a font family; unknown families fall back to `monospace` (Q27). */
    suspend fun setFontFamily(fontFamily: String)

    /** Stores the tab width; values outside 1..8 are clamped (T-0064). */
    suspend fun setTabWidth(tabWidth: Int)

    /** Stores whether the Tab key inserts spaces (T-0064). */
    suspend fun setSoftTabs(enabled: Boolean)

    /** Stores the theme selection (T-0050). */
    suspend fun setThemeMode(mode: ThemeMode)
}
