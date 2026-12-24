package com.hbcao.rcode

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsNodeInteractionsProvider
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.test.platform.app.InstrumentationRegistry
import com.hbcao.rcode.platform.settings.DataStoreSettingsRepository
import com.hbcao.rcode.platform.settings.SettingsDataStore
import com.hbcao.rcode.state.PersistedSettings
import com.hbcao.rcode.state.SettingsRepository
import com.hbcao.rcode.state.ThemeMode
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.TimeUnit

/**
 * Shared baseline for the instrumented settings tests.
 *
 * The settings file is process-wide (`SettingsDataStore`), so it survives between test
 * cases and between test classes: a class that asserts on a default, or steps away from
 * one, cannot trust whatever the previous class left behind. Both settings test classes
 * use this helper instead of keeping their own copy, so the reset cannot drift.
 */
object SettingsBaseline {
    /** More than enough for a DataStore round trip on a slow emulator. */
    val TIMEOUT_MILLIS: Long = TimeUnit.SECONDS.toMillis(10)

    /**
     * Resets the global layer to the code defaults and returns a repository bound to it.
     *
     * Runs from `@Before`, i.e. after the activity has already created its view model, so
     * the first composition shows the previous values; callers still have to wait for the
     * UI to show the defaults before asserting on them. This function only guarantees that
     * the store holds them by the time it returns, and fails with a clear message instead
     * of hanging when the write does not land.
     */
    fun resetGlobalSettings(): SettingsRepository {
        val context = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        val repository: SettingsRepository =
            DataStoreSettingsRepository(
                SettingsDataStore.get(context, { _, _ -> }),
                { _, _ -> },
            )
        runBlocking {
            repository.setTextSizeSp(PersistedSettings.DEFAULT_TEXT_SIZE_SP)
            repository.setLineNumbers(PersistedSettings.DEFAULT_LINE_NUMBERS)
            repository.setSoftWrap(PersistedSettings.DEFAULT_SOFT_WRAP)
            repository.setTabWidth(PersistedSettings.DEFAULT_TAB_WIDTH)
            repository.setSoftTabs(PersistedSettings.DEFAULT_SOFT_TABS)
            repository.setShowWhitespace(PersistedSettings.DEFAULT_SHOW_WHITESPACE)
            // The theme lives in the same global layer and changes every surface,
            // so a test that asserts on a palette must not inherit the previous one.
            repository.setThemeMode(PersistedSettings().themeMode)
            withTimeout(TIMEOUT_MILLIS) { repository.settings.first { hasDefaultValues(it) } }
        }
        return repository
    }

    /** `true` while every key [resetGlobalSettings] writes holds its default. */
    private fun hasDefaultValues(settings: PersistedSettings): Boolean =
        settings.textSizeSp == PersistedSettings.DEFAULT_TEXT_SIZE_SP &&
            settings.lineNumbers == PersistedSettings.DEFAULT_LINE_NUMBERS &&
            settings.softWrap == PersistedSettings.DEFAULT_SOFT_WRAP &&
            settings.tabWidth == PersistedSettings.DEFAULT_TAB_WIDTH &&
            settings.softTabs == PersistedSettings.DEFAULT_SOFT_TABS &&
            settings.showWhitespace == PersistedSettings.DEFAULT_SHOW_WHITESPACE &&
            settings.themeMode == ThemeMode.DEFAULT

    /**
     * Text of the single node with [tag], or `null` while it is not composed or carries
     * no text.
     */
    fun nodeText(
        nodes: SemanticsNodeInteractionsProvider,
        tag: String,
    ): String? {
        val config =
            nodes
                .onAllNodesWithTag(tag)
                .fetchSemanticsNodes()
                .firstOrNull()
                ?.config
                ?: return null
        if (SemanticsProperties.Text !in config) return null
        return config[SemanticsProperties.Text].joinToString(separator = "") { it.text }
    }

    /**
     * Selected state of the selectable node with [tag], or `null` while it is not
     * composed or carries no selection semantics.
     */
    fun isSelected(
        nodes: SemanticsNodeInteractionsProvider,
        tag: String,
    ): Boolean? {
        val config =
            nodes
                .onAllNodesWithTag(tag)
                .fetchSemanticsNodes()
                .firstOrNull()
                ?.config
                ?: return null
        if (SemanticsProperties.Selected !in config) return null
        return config[SemanticsProperties.Selected]
    }

    /**
     * Checked state of the toggleable node with [tag], or `null` while it is not composed,
     * carries no toggle state, or is indeterminate.
     */
    fun isToggleOn(
        nodes: SemanticsNodeInteractionsProvider,
        tag: String,
    ): Boolean? {
        val config =
            nodes
                .onAllNodesWithTag(tag, useUnmergedTree = true)
                .fetchSemanticsNodes()
                .firstOrNull()
                ?.config
                ?: return null
        if (SemanticsProperties.ToggleableState !in config) return null
        return when (config[SemanticsProperties.ToggleableState]) {
            ToggleableState.On -> true
            ToggleableState.Off -> false
            else -> null
        }
    }
}
