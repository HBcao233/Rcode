package com.hbcao.rcode.ui.settings

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.hbcao.rcode.R
import com.hbcao.rcode.state.EditorViewSettings
import com.hbcao.rcode.state.PersistedSettings

/**
 * The editor settings page (Q-T49-7).
 *
 * The page is bound to the **global** layer (ADR-0008 §2): [settings] is never the
 * effective value of the active tab. When [hasSessionOverrides] is true, the page
 * shows the temporary-change hint but still edits the global values.
 *
 * @param settings global values from `SettingsRepository.settings`.
 * @param hasSessionOverrides whether the active tab overrides at least one key; the
 *   hint is informational in T-0049 (clearing belongs to T-0066).
 * @param onFontSizeStep one step of the font-size stepper (+1 / -1); the view model
 *   applies it to the stored global value so fast taps cannot drop a step.
 * @param onLineNumbersChange global line-number visibility.
 * @param onSoftWrapChange global soft-wrap flag.
 * @param onTabWidthStep one step of the tab-width stepper, same rules as the font size.
 * @param onSoftTabsChange global Tab-key policy.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditorSettingsScreen(
    settings: PersistedSettings,
    hasSessionOverrides: Boolean,
    onBack: () -> Unit,
    onFontSizeStep: (Int) -> Unit,
    onLineNumbersChange: (Boolean) -> Unit,
    onSoftWrapChange: (Boolean) -> Unit,
    onTabWidthStep: (Int) -> Unit,
    onSoftTabsChange: (Boolean) -> Unit,
) {
    SettingsScaffold(title = stringResource(R.string.settings_editor_title), onBack = onBack) {
        if (hasSessionOverrides) {
            Text(
                text = stringResource(R.string.settings_temporary_overrides),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(vertical = SETTINGS_ROW_VERTICAL_PADDING)
                        .testTag(SETTINGS_TEMPORARY_OVERRIDES_TAG),
            )
        }

        SettingsSectionHeader(stringResource(R.string.settings_group_text_layout))
        SettingsValueRow(
            title = stringResource(R.string.settings_font),
            summary = stringResource(R.string.settings_font_summary),
            value = stringResource(R.string.settings_font_monospace),
            modifier = Modifier.testTag(SETTINGS_FONT_ROW_TAG),
        )
        SettingsStepperRow(
            title = stringResource(R.string.settings_font_size),
            summary = stringResource(R.string.settings_font_size_summary),
            value = stringResource(R.string.settings_font_size_value, settings.textSizeSp),
            valueFontSize = settings.textSizeSp,
            decreaseEnabled = settings.textSizeSp > EditorViewSettings.MIN_TEXT_SIZE_SP,
            increaseEnabled = settings.textSizeSp < EditorViewSettings.MAX_TEXT_SIZE_SP,
            onDecrease = { onFontSizeStep(-1) },
            onIncrease = { onFontSizeStep(+1) },
            decreaseLabel = stringResource(R.string.settings_font_decrease),
            increaseLabel = stringResource(R.string.settings_font_increase),
            decreaseText = stringResource(R.string.settings_font_decrease_label),
            increaseText = stringResource(R.string.settings_font_increase_label),
            decreaseTag = SETTINGS_FONT_DECREASE_TAG,
            valueTag = SETTINGS_FONT_VALUE_TAG,
            increaseTag = SETTINGS_FONT_INCREASE_TAG,
        )
        SettingsPlaceholderRow(
            title = stringResource(R.string.settings_line_height),
            summary = stringResource(R.string.settings_line_height_summary),
        )
        SettingsSwitchRow(
            title = stringResource(R.string.settings_soft_wrap),
            summary = stringResource(R.string.settings_soft_wrap_summary),
            checked = settings.softWrap,
            onCheckedChange = onSoftWrapChange,
            modifier = Modifier.testTag(SETTINGS_SOFT_WRAP_TAG),
        )

        SettingsSectionHeader(stringResource(R.string.settings_group_editing))
        SettingsSwitchRow(
            title = stringResource(R.string.settings_soft_tabs),
            summary = stringResource(R.string.settings_soft_tabs_summary),
            checked = settings.softTabs,
            onCheckedChange = onSoftTabsChange,
            modifier = Modifier.testTag(SETTINGS_SOFT_TABS_TAG),
        )
        SettingsStepperRow(
            title = stringResource(R.string.settings_tab_width),
            summary = stringResource(R.string.settings_tab_width_summary),
            value = settings.tabWidth.toString(),
            valueFontSize = null,
            decreaseEnabled = settings.tabWidth > PersistedSettings.MIN_TAB_WIDTH,
            increaseEnabled = settings.tabWidth < PersistedSettings.MAX_TAB_WIDTH,
            onDecrease = { onTabWidthStep(-1) },
            onIncrease = { onTabWidthStep(+1) },
            decreaseLabel = stringResource(R.string.settings_tab_width_decrease),
            increaseLabel = stringResource(R.string.settings_tab_width_increase),
            decreaseText = stringResource(R.string.settings_decrease_label),
            increaseText = stringResource(R.string.settings_increase_label),
            decreaseTag = SETTINGS_TAB_WIDTH_DECREASE_TAG,
            valueTag = SETTINGS_TAB_WIDTH_VALUE_TAG,
            increaseTag = SETTINGS_TAB_WIDTH_INCREASE_TAG,
        )
        SettingsPlaceholderRow(
            title = stringResource(R.string.settings_format_on_save),
            summary = stringResource(R.string.settings_format_on_save_summary),
        )

        SettingsSectionHeader(stringResource(R.string.settings_group_markers))
        SettingsSwitchRow(
            title = stringResource(R.string.settings_line_numbers),
            summary = stringResource(R.string.settings_line_numbers_summary),
            checked = settings.lineNumbers,
            onCheckedChange = onLineNumbersChange,
            modifier = Modifier.testTag(SETTINGS_LINE_NUMBERS_TAG),
        )
        SettingsPlaceholderRow(
            title = stringResource(R.string.settings_relative_line_numbers),
            summary = stringResource(R.string.settings_relative_line_numbers_summary),
        )
        SettingsPlaceholderRow(
            title = stringResource(R.string.settings_show_whitespace),
            summary = stringResource(R.string.settings_show_whitespace_summary),
        )
        SettingsPlaceholderRow(
            title = stringResource(R.string.settings_indent_guides),
            summary = stringResource(R.string.settings_indent_guides_summary),
        )
        SettingsPlaceholderRow(
            title = stringResource(R.string.settings_rainbow_brackets),
            summary = stringResource(R.string.settings_rainbow_brackets_summary),
            modifier = Modifier.testTag(SETTINGS_RAINBOW_BRACKETS_TAG),
        )
    }
}
