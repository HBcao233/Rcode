package com.hbcao.rcode.state

/**
 * Pure merge of the settings layers.
 *
 * `effective = merge(defaults, global, tabOverrides)`: a non-null session override
 * wins, otherwise the global value is used, otherwise the code defaults. The function is
 * total: out-of-range numbers and unknown font families are normalized with the
 * [PersistedSettings] rules, so a corrupt or hand-written value can never reach the
 * editor.
 *
 * The result is the **persisted subset** plus the keys that have no session override
 * (font family, theme). Apply it to [EditorViewSettings] with [applyTo], which keeps
 * the runtime-only fields (`wrapColumns`, `wrapBuilding`, `installedTabWidth`) because
 * they describe the state of the active tab, not a user preference.
 */
object SettingsMerge {
    /**
     * Resolves the effective settings of one tab.
     *
     * @param defaults code defaults, used as the whole base while the global layer has
     *   not emitted yet (`global == null`); `PersistedSettings` has a value for every
     *   key, so there is no per-field fallback below it.
     * @param global global layer, or `null` while storage has not emitted yet.
     * @param overrides session layer of the tab, or `null`/empty when it has none.
     */
    fun merge(
        defaults: PersistedSettings = PersistedSettings(),
        global: PersistedSettings? = null,
        overrides: SettingsOverrides? = null,
    ): PersistedSettings {
        val base = global ?: defaults
        val session = overrides ?: SettingsOverrides()
        return base.copy(
            textSizeSp =
                PersistedSettings.normalizeTextSize(
                    (session.textSizeSp ?: base.textSizeSp).toFloat(),
                ),
            lineNumbers = session.lineNumbers ?: base.lineNumbers,
            softWrap = session.softWrap ?: base.softWrap,
            fontFamily = PersistedSettings.normalizeFontFamily(base.fontFamily),
            tabWidth = PersistedSettings.normalizeTabWidth(session.tabWidth ?: base.tabWidth),
            softTabs = session.softTabs ?: base.softTabs,
            showWhitespace = base.showWhitespace,
        )
    }

    /**
     * Projects [merged] onto [settings], keeping the runtime fields.
     *
     * The caller decides whether the change needs a visual-index rebuild: this function
     * only computes the state (see `MainViewModel.applyEffectiveSettings`).
     */
    fun applyTo(
        settings: EditorViewSettings,
        merged: PersistedSettings,
    ): EditorViewSettings =
        settings
            .withTextSize(merged.textSizeSp.toFloat())
            .withLineNumbers(merged.lineNumbers)
            .withSoftWrap(merged.softWrap)
            .withTabWidth(merged.tabWidth)
            .withSoftTabs(merged.softTabs)
            .withShowWhitespace(merged.showWhitespace)
}
