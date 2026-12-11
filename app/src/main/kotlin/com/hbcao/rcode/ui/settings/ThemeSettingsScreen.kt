package com.hbcao.rcode.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.hbcao.rcode.R
import com.hbcao.rcode.state.PersistedSettings
import com.hbcao.rcode.state.ThemeMode

/**
 * T-0050: the theme page (Q-T50-2).
 *
 * Three mutually exclusive choices bound to the **global** layer (ADR-0008 §2): the
 * selection shows the stored value, never a session override (there is none for the
 * theme). Each tap writes exactly one key through `MainViewModel.setGlobalThemeMode`;
 * the page never applies the theme optimistically, the Flow drives the repaint.
 *
 * @param settings global values from `SettingsRepository.settings`.
 * @param onBack returns to the settings landing page.
 * @param onThemeModeChange stores the selected mode (system/light/dark).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ThemeSettingsScreen(
    settings: PersistedSettings,
    onBack: () -> Unit,
    onThemeModeChange: (ThemeMode) -> Unit,
) {
    SettingsScaffold(title = stringResource(R.string.settings_theme_title), onBack = onBack) {
        Column(modifier = Modifier.selectableGroup()) {
            SettingsRadioRow(
                title = stringResource(R.string.settings_theme_system),
                summary = stringResource(R.string.settings_theme_system_summary),
                selected = settings.themeMode == ThemeMode.SYSTEM,
                onSelect = { onThemeModeChange(ThemeMode.SYSTEM) },
                modifier = Modifier.testTag(SETTINGS_THEME_SYSTEM_TAG),
            )
            SettingsRadioRow(
                title = stringResource(R.string.settings_theme_light),
                summary = stringResource(R.string.settings_theme_light_summary),
                selected = settings.themeMode == ThemeMode.LIGHT,
                onSelect = { onThemeModeChange(ThemeMode.LIGHT) },
                modifier = Modifier.testTag(SETTINGS_THEME_LIGHT_TAG),
            )
            SettingsRadioRow(
                title = stringResource(R.string.settings_theme_dark),
                summary = stringResource(R.string.settings_theme_dark_summary),
                selected = settings.themeMode == ThemeMode.DARK,
                onSelect = { onThemeModeChange(ThemeMode.DARK) },
                modifier = Modifier.testTag(SETTINGS_THEME_DARK_TAG),
            )
        }

        // Q-T50-2: custom colours and contrast stay a visible but disabled placeholder.
        SettingsSectionHeader(stringResource(R.string.settings_section_custom))
        SettingsPlaceholderRow(
            title = stringResource(R.string.settings_theme_custom),
            summary = stringResource(R.string.settings_theme_custom_summary),
            modifier = Modifier.testTag(SETTINGS_THEME_CUSTOM_TAG),
        )
    }
}
