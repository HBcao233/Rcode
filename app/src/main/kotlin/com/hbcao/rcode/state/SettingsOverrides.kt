package com.hbcao.rcode.state

import androidx.compose.runtime.Immutable

/**
 * Session-layer settings of one tab (ADR-0008 §1, T-0049/T-0066).
 *
 * Every field is nullable on purpose: `null` means "this tab does not override the
 * key", so the effective value falls through to the global layer. A non-null value was
 * set from the `Edit` menu and lives **in memory only**; the settings page never reads
 * or writes it, and it is not stored in DataStore, a draft or the session snapshot.
 *
 * Only the keys the editor can change at runtime are overridable. Font family and the
 * theme come from the global layer only (T-0050).
 *
 * @property textSizeSp body font size in sp, normalized when it is stored.
 * @property lineNumbers whether the line-number gutter is shown.
 * @property softWrap whether long lines are wrapped.
 * @property tabWidth display columns per `\t`, 1..8.
 * @property softTabs whether the Tab key inserts spaces instead of a `\t`.
 */
@Immutable
data class SettingsOverrides(
    val textSizeSp: Int? = null,
    val lineNumbers: Boolean? = null,
    val softWrap: Boolean? = null,
    val tabWidth: Int? = null,
    val softTabs: Boolean? = null,
) {
    /** `true` when this tab does not override any key and therefore follows the global layer. */
    val isEmpty: Boolean
        get() =
            textSizeSp == null &&
                lineNumbers == null &&
                softWrap == null &&
                tabWidth == null &&
                softTabs == null

    /** `true` when [key] has a session value for this tab. */
    fun isOverridden(key: SettingsOverrideKey): Boolean =
        when (key) {
            SettingsOverrideKey.TEXT_SIZE_SP -> textSizeSp != null
            SettingsOverrideKey.LINE_NUMBERS -> lineNumbers != null
            SettingsOverrideKey.SOFT_WRAP -> softWrap != null
            SettingsOverrideKey.TAB_WIDTH -> tabWidth != null
            SettingsOverrideKey.SOFT_TABS -> softTabs != null
        }

    /** Drops [key] so the next merge falls back to the global value (T-0066 uses this). */
    fun cleared(key: SettingsOverrideKey): SettingsOverrides =
        when (key) {
            SettingsOverrideKey.TEXT_SIZE_SP -> copy(textSizeSp = null)
            SettingsOverrideKey.LINE_NUMBERS -> copy(lineNumbers = null)
            SettingsOverrideKey.SOFT_WRAP -> copy(softWrap = null)
            SettingsOverrideKey.TAB_WIDTH -> copy(tabWidth = null)
            SettingsOverrideKey.SOFT_TABS -> copy(softTabs = null)
        }
}

/** Persisted keys the session layer may override per tab (ADR-0008 §2). */
enum class SettingsOverrideKey {
    TEXT_SIZE_SP,
    LINE_NUMBERS,
    SOFT_WRAP,
    TAB_WIDTH,
    SOFT_TABS,
}
