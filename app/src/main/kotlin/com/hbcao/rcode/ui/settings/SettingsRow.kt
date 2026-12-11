package com.hbcao.rcode.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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

/** 48 dp minimum touch target for every settings row. */
private val SETTINGS_ROW_MIN_HEIGHT = 48.dp

/** Vertical padding inside a settings row. */
internal val SETTINGS_ROW_VERTICAL_PADDING = 10.dp

/** Horizontal padding of the page and its rows. */
private val SETTINGS_PAGE_PADDING = 16.dp

/** Gap between the section headers and the rows. */
private val SETTINGS_SECTION_SPACING = 20.dp

/** Shared page frame: status-bar inset, 48 dp app bar and a scrolling body. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SettingsScaffold(
    title: String,
    onBack: () -> Unit,
    content: @Composable () -> Unit,
) {
    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
        topBar = {
            TopAppBar(
                colors =
                    TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainer,
                        scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                        titleContentColor = MaterialTheme.colorScheme.onSurface,
                        navigationIconContentColor = MaterialTheme.colorScheme.onSurface,
                        actionIconContentColor = MaterialTheme.colorScheme.onSurface,
                    ),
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
                    .verticalScroll(rememberScrollState()),
        ) {
            content()
        }
    }
}

/** Group title; the first header of a page gets no extra top gap. */
@Composable
internal fun SettingsSectionHeader(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(start = SETTINGS_PAGE_PADDING, end = SETTINGS_PAGE_PADDING, top = SETTINGS_SECTION_SPACING, bottom = 4.dp),
    )
}

/** A settings row */
@Composable
internal fun SettingsRow(
    title: String,
    summary: String,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit = {},
) {
    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .heightIn(min = SETTINGS_ROW_MIN_HEIGHT)
                .padding(horizontal = SETTINGS_PAGE_PADDING, vertical = SETTINGS_ROW_VERTICAL_PADDING),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SettingsRowText(
            title = title,
            summary = summary,
            enabled = enabled,
            modifier = Modifier.weight(1f),
        )
        content()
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

/** A row that opens another settings page; [onClick] must be reachable by TalkBack. */
@Composable
internal fun SettingsNavigationRow(
    title: String,
    summary: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    SettingsRow(
        title = title,
        summary = summary,
        modifier = Modifier.clickable(onClick = onClick),
    )
}

/** A reserved row: visible, but disabled so it cannot pretend to work (Q-T49-7). */
@Composable
internal fun SettingsPlaceholderRow(
    title: String,
    summary: String,
    modifier: Modifier = Modifier,
) {
    SettingsRow(
        title = title,
        summary = summary,
        enabled = false,
        modifier = modifier,
    )
}

/** A read-only row (font family in M2, Q-T49-2). */
@Composable
internal fun SettingsValueRow(
    title: String,
    summary: String,
    value: String,
    modifier: Modifier = Modifier,
) {
    SettingsRow(
        title = title,
        summary = summary,
        modifier = modifier,
    ) {
        Text(value)
    }
}

/** A labeled switch; the whole row toggles and carries the switch semantics. */
@Composable
internal fun SettingsSwitchRow(
    title: String,
    summary: String = "",
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    SettingsRow(
        title = title,
        summary = summary,
        modifier =
            modifier
                .toggleable(
                    value = checked,
                    role = Role.Switch,
                    onValueChange = onCheckedChange,
                ),
    ) {
        Switch(
            checked = checked,
            onCheckedChange = null,
        )
    }
}

/** `A− value A+` stepper row (reused by the font size and the tab width). */
@Composable
internal fun SettingsStepperRow(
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
    SettingsRow(
        title = title,
        summary = summary,
    ) {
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
internal fun SettingsRadioRow(
    title: String,
    summary: String,
    selected: Boolean,
    onSelect: () -> Unit,
    modifier: Modifier = Modifier,
) {
    SettingsRow(
        title = title,
        summary = summary,
        modifier =
            modifier
                .selectable(
                    selected = selected,
                    role = Role.RadioButton,
                    onClick = onSelect,
                ),
    ) {
        RadioButton(selected = selected, onClick = null)
    }
}

/** Opacity of a disabled placeholder row. */
private const val DISABLED_ALPHA = 0.38f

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
