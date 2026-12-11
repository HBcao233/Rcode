package com.hbcao.rcode.ui.settings

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.hbcao.rcode.R

/**
 * T-0049: settings landing page (Q-T49-7).
 *
 * The editor and theme pages are functional; the remaining rows are visibly disabled
 * placeholders for later tasks (app settings, backup and `settings.toml` editing: M3,
 * reset defaults: follow-up) so the page shows no interaction that would silently do
 * nothing.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsHomeScreen(
    coreStatus: String,
    onBack: () -> Unit,
    onOpenEditorSettings: () -> Unit,
    onOpenTheme: () -> Unit,
) {
    SettingsScaffold(title = stringResource(R.string.settings_title), onBack = onBack) {
        SettingsSectionHeader(stringResource(R.string.settings_section_core))
        SettingsPlaceholderRow(
            title = stringResource(R.string.settings_app_settings),
            summary = stringResource(R.string.settings_app_settings_summary),
        )
        HorizontalDivider(
            thickness = 1.dp,
            color = MaterialTheme.colorScheme.outlineVariant,
        )
        SettingsNavigationRow(
            title = stringResource(R.string.settings_editor_settings),
            summary = stringResource(R.string.settings_editor_settings_summary),
            onClick = onOpenEditorSettings,
            modifier = Modifier.testTag(SETTINGS_HOME_EDITOR_TAG),
        )

        SettingsSectionHeader(stringResource(R.string.settings_section_custom))
        SettingsNavigationRow(
            title = stringResource(R.string.settings_theme),
            summary = stringResource(R.string.settings_theme_summary),
            onClick = onOpenTheme,
            modifier = Modifier.testTag(SETTINGS_HOME_THEME_TAG),
        )

        SettingsSectionHeader(stringResource(R.string.settings_section_about))
        SettingsNavigationRow(
            title = stringResource(R.string.settings_about),
            summary = stringResource(R.string.settings_about_summary, coreStatus),
            onClick = {},
        )

        SettingsSectionHeader(stringResource(R.string.settings_section_maintenance))
        SettingsPlaceholderRow(
            title = stringResource(R.string.settings_backup),
            summary = stringResource(R.string.settings_backup_summary),
        )
        SettingsPlaceholderRow(
            title = stringResource(R.string.settings_edit_toml),
            summary = stringResource(R.string.settings_edit_toml_summary),
        )
        SettingsPlaceholderRow(
            title = stringResource(R.string.settings_reset),
            summary = stringResource(R.string.settings_reset_summary),
        )
    }
}
