package com.hbcao.rcode.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hbcao.rcode.R
import com.hbcao.rcode.icons.KeyboardArrowLeft
import com.hbcao.rcode.icons.Search
import com.hbcao.rcode.state.EditorViewSettings
import com.hbcao.rcode.state.PersistedSettings
import com.hbcao.rcode.state.ThemeMode

/** 48 dp minimum touch target for every settings row. */
private val SETTINGS_ROW_MIN_HEIGHT = 48.dp

/** Vertical padding inside a settings row. */
private val SETTINGS_ROW_VERTICAL_PADDING = 10.dp

/** Horizontal padding of the page and its rows. */
private val SETTINGS_PAGE_PADDING = 16.dp

/** Gap between the section headers and the rows. */
private val SETTINGS_SECTION_SPACING = 20.dp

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

/** Shared page frame: status-bar inset, 48 dp app bar and a scrolling body. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsScaffold(
    title: String,
    onBack: () -> Unit,
    content: @Composable () -> Unit,
) {
    Box(modifier = Modifier.fillMaxSize().testTag(SETTINGS_ROOT_TAG)) {
        // Sits behind the page and is therefore hit only where the page has no pointer
        // input of its own, so a tap on empty space cannot reach the editor underneath.
        // The page (including its scroll container) wins the hit test everywhere else,
        // which keeps scrolling and row taps untouched.
        Box(modifier = Modifier.matchParentSize().consumeUnhandledTouches())
        Surface(modifier = Modifier.fillMaxSize()) {
            Scaffold(
                topBar = {
                    TopAppBar(
                        title = { Text(title) },
                        navigationIcon = {
                            IconButton(
                                onClick = onBack,
                                modifier = Modifier.testTag(SETTINGS_BACK_TAG),
                            ) {
                                Icon(
                                    imageVector = KeyboardArrowLeft,
                                    contentDescription = stringResource(R.string.settings_back),
                                )
                            }
                        },
                        actions = {
                            // Q-T49-7: search is reserved for a later task; the disabled
                            // button shows the planned placement without a dead interaction.
                            IconButton(onClick = {}, enabled = false) {
                                Icon(
                                    imageVector = Search,
                                    contentDescription = stringResource(R.string.settings_search),
                                )
                            }
                        },
                        expandedHeight = 48.dp,
                        windowInsets = WindowInsets.statusBars.only(WindowInsetsSides.Top),
                    )
                },
            ) { innerPadding ->
                Column(
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .padding(innerPadding)
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = SETTINGS_PAGE_PADDING),
                ) {
                    content()
                }
            }
        }
    }
}

/** Group title; the first header of a page gets no extra top gap. */
@Composable
private fun SettingsSectionHeader(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(top = SETTINGS_SECTION_SPACING, bottom = 4.dp),
    )
}

/** A row that opens another settings page; [onClick] must be reachable by TalkBack. */
@Composable
private fun SettingsNavigationRow(
    title: String,
    summary: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .heightIn(min = SETTINGS_ROW_MIN_HEIGHT)
                .clickable(onClick = onClick)
                .padding(vertical = SETTINGS_ROW_VERTICAL_PADDING),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SettingsRowText(
            title = title,
            summary = summary,
            enabled = true,
        )
    }
}

/** A reserved row: visible, but disabled so it cannot pretend to work (Q-T49-7). */
@Composable
private fun SettingsPlaceholderRow(
    title: String,
    summary: String,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .heightIn(min = SETTINGS_ROW_MIN_HEIGHT)
                .padding(vertical = SETTINGS_ROW_VERTICAL_PADDING),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SettingsRowText(title = title, summary = summary, enabled = false)
    }
}

/** A read-only row (font family in M2, Q-T49-2). */
@Composable
private fun SettingsValueRow(
    title: String,
    summary: String,
    value: String,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .heightIn(min = SETTINGS_ROW_MIN_HEIGHT)
                .padding(vertical = SETTINGS_ROW_VERTICAL_PADDING),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SettingsRowText(
            title = title,
            summary = summary,
            enabled = true,
            modifier = Modifier.weight(1f),
        )
        Text(value)
    }
}

@Composable
private fun SettingsRowText(
    title: String,
    summary: String,
    enabled: Boolean,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyLarge,
            color =
                if (enabled) {
                    MaterialTheme.colorScheme.onSurface
                } else {
                    MaterialTheme.colorScheme.onSurface.copy(alpha = DISABLED_ALPHA)
                },
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (summary.isNotEmpty()) {
            Text(
                text = summary,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (enabled) 1f else DISABLED_ALPHA),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** A labeled switch; the whole row toggles and carries the switch semantics. */
@Composable
private fun SettingsSwitchRow(
    title: String,
    summary: String = "",
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .heightIn(min = SETTINGS_ROW_MIN_HEIGHT)
                .toggleable(
                    value = checked,
                    role = Role.Switch,
                    onValueChange = onCheckedChange,
                ).padding(vertical = SETTINGS_ROW_VERTICAL_PADDING),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SettingsRowText(
            title = title,
            summary = summary,
            enabled = true,
            modifier = Modifier.weight(1f),
        )
        Switch(
            checked = checked,
            onCheckedChange = null,
        )
    }
}

/** `A− value A+` stepper row (reused by the font size and the tab width). */
@Composable
private fun SettingsStepperRow(
    title: String,
    summary: String = "",
    value: String,
    valueFontSize: Int?,
    decreaseEnabled: Boolean,
    increaseEnabled: Boolean,
    onDecrease: () -> Unit,
    onIncrease: () -> Unit,
    decreaseLabel: String,
    increaseLabel: String,
    decreaseText: String,
    increaseText: String,
    decreaseTag: String,
    valueTag: String,
    increaseTag: String,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = SETTINGS_ROW_MIN_HEIGHT)
                .padding(vertical = SETTINGS_ROW_VERTICAL_PADDING),
    ) {
        SettingsRowText(
            title = title,
            summary = summary,
            enabled = true,
            modifier = Modifier.weight(1f),
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            TextButton(
                onClick = onDecrease,
                enabled = decreaseEnabled,
                modifier =
                    Modifier
                        .width(48.dp)
                        .testTag(decreaseTag)
                        .semantics { contentDescription = decreaseLabel },
            ) {
                Text(decreaseText)
            }

            Text(
                text = value,
                fontSize = valueFontSize?.sp ?: MaterialTheme.typography.bodyLarge.fontSize,
                modifier =
                    Modifier
                        .testTag(valueTag)
                        .padding(horizontal = 4.dp),
            )

            TextButton(
                onClick = onIncrease,
                enabled = increaseEnabled,
                modifier =
                    Modifier
                        .width(48.dp)
                        .testTag(increaseTag)
                        .semantics { contentDescription = increaseLabel },
            ) {
                Text(increaseText)
            }
        }
    }
}

/** A labeled radio row; the whole row selects and carries the radio semantics. */
@Composable
private fun SettingsRadioRow(
    title: String,
    summary: String,
    selected: Boolean,
    onSelect: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .heightIn(min = SETTINGS_ROW_MIN_HEIGHT)
                .selectable(
                    selected = selected,
                    role = Role.RadioButton,
                    onClick = onSelect,
                ).padding(vertical = SETTINGS_ROW_VERTICAL_PADDING),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SettingsRowText(
            title = title,
            summary = summary,
            enabled = true,
            modifier = Modifier.weight(1f),
        )
        RadioButton(selected = selected, onClick = null)
    }
}

/** Opacity of a disabled placeholder row. */
private const val DISABLED_ALPHA = 0.38f

/**
 * Consumes touches that reach this node, so they cannot continue to a lower sibling.
 *
 * Used by the settings overlay's background box: the page content is hit first, so
 * scrolling and row gestures never reach this node; only taps on empty space do.
 */
private fun Modifier.consumeUnhandledTouches(): Modifier =
    pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) {
                awaitPointerEvent().changes.forEach { it.consume() }
            }
        }
    }

/** testTags for the T-0049 settings page (Compose UI tests; language independent). */
const val SETTINGS_ROOT_TAG: String = "settings_root"
const val SETTINGS_BACK_TAG: String = "settings_back"
const val SETTINGS_HOME_EDITOR_TAG: String = "settings_home_editor"
const val SETTINGS_HOME_THEME_TAG: String = "settings_home_theme"
const val SETTINGS_THEME_SYSTEM_TAG: String = "settings_theme_system"
const val SETTINGS_THEME_LIGHT_TAG: String = "settings_theme_light"
const val SETTINGS_THEME_DARK_TAG: String = "settings_theme_dark"
const val SETTINGS_THEME_CUSTOM_TAG: String = "settings_theme_custom"
const val SETTINGS_TEMPORARY_OVERRIDES_TAG: String = "settings_temporary_overrides"
const val SETTINGS_FONT_ROW_TAG: String = "settings_font_row"
const val SETTINGS_FONT_DECREASE_TAG: String = "settings_font_decrease"
const val SETTINGS_FONT_VALUE_TAG: String = "settings_font_value"
const val SETTINGS_FONT_INCREASE_TAG: String = "settings_font_increase"
const val SETTINGS_SOFT_WRAP_TAG: String = "settings_soft_wrap"
const val SETTINGS_SOFT_TABS_TAG: String = "settings_soft_tabs"
const val SETTINGS_TAB_WIDTH_DECREASE_TAG: String = "settings_tab_width_decrease"
const val SETTINGS_TAB_WIDTH_VALUE_TAG: String = "settings_tab_width_value"
const val SETTINGS_TAB_WIDTH_INCREASE_TAG: String = "settings_tab_width_increase"
const val SETTINGS_LINE_NUMBERS_TAG: String = "settings_line_numbers"
const val SETTINGS_RAINBOW_BRACKETS_TAG: String = "settings_rainbow_brackets"
