package com.hbcao.rcode.state

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Session overrides keyed by `tabId` (ADR-0008 §1, T-0049/T-0066).
 *
 * The container is the only owner of per-tab session settings. It keeps a
 * [StateFlow] so the view model can re-merge the active tab whenever a value changes.
 * Nothing leaves memory: no DataStore write, no draft/snapshot field, and a process
 * restart drops every override.
 *
 * Closing a tab calls [clear] so a reused id (ids are never reused, but a restored tab
 * can be discarded) cannot inherit stale values; clearing a key lets that key fall back
 * to the global layer (T-0066 exposes the UI).
 */
class TabSettingsOverrides {
    private val _overrides = MutableStateFlow<Map<Long, SettingsOverrides>>(emptyMap())

    /** Current overrides; absent tabs have none. */
    val overrides: StateFlow<Map<Long, SettingsOverrides>> = _overrides.asStateFlow()

    /** Overrides of [tabId]; an empty value means "follow the global layer". */
    fun of(tabId: Long): SettingsOverrides = _overrides.value[tabId] ?: SettingsOverrides()

    /** Applies [transform] to [tabId], dropping the entry once it becomes empty. */
    fun update(
        tabId: Long,
        transform: (SettingsOverrides) -> SettingsOverrides,
    ) {
        _overrides.update { current ->
            val next = transform(current[tabId] ?: SettingsOverrides())
            if (next.isEmpty) current - tabId else current + (tabId to next)
        }
    }

    /** Overrides the font size of [tabId]; the value is normalized before it is stored. */
    fun setTextSizeSp(
        tabId: Long,
        textSizeSp: Int,
    ) = update(tabId) {
        it.copy(textSizeSp = PersistedSettings.normalizeTextSize(textSizeSp.toFloat()))
    }

    /** Overrides the line-number visibility of [tabId]. */
    fun setLineNumbers(
        tabId: Long,
        visible: Boolean,
    ) = update(tabId) { it.copy(lineNumbers = visible) }

    /** Overrides soft wrap of [tabId]. */
    fun setSoftWrap(
        tabId: Long,
        enabled: Boolean,
    ) = update(tabId) { it.copy(softWrap = enabled) }

    /** Overrides the tab width of [tabId]; the value is clamped to 1..8. */
    fun setTabWidth(
        tabId: Long,
        tabWidth: Int,
    ) = update(tabId) {
        it.copy(tabWidth = PersistedSettings.normalizeTabWidth(tabWidth))
    }

    /** Overrides the Tab-key policy of [tabId]. */
    fun setSoftTabs(
        tabId: Long,
        enabled: Boolean,
    ) = update(tabId) { it.copy(softTabs = enabled) }

    /** Removes [key] from [tabId], so it follows the global layer again. */
    fun clear(
        tabId: Long,
        key: SettingsOverrideKey,
    ) = update(tabId) { it.cleared(key) }

    /** Drops every override of [tabId]. */
    fun clear(tabId: Long) {
        _overrides.update { it - tabId }
    }
}
