package com.hbcao.rcode.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hbcao.rcode.R
import com.hbcao.rcode.icons.Edit
import com.hbcao.rcode.state.EditorViewSettings

/** Stepper row metrics: a 48 dp tap target and a small gap around the value. */
private const val MENU_ROW_MIN_HEIGHT_DP = 48
private const val MENU_ROW_PADDING_DP = 4
private const val MENU_VALUE_PADDING_DP = 8

/**
 * T-0021: the `Edit` top-bar button and its session-only view settings menu.
 *
 * The menu holds the line-number checkbox (Q-T21-2) and the font-size stepper
 * (Q-T21-1: `A−`, the current size in its own size, `A+`, step 1, disabled at the
 * bounds). It stays open while the stepper is used so the size can be adjusted
 * repeatedly; a touch outside, Back or a menu item that closes it dismisses it.
 *
 * The values live in the view model (Q-T21-5), so rotation keeps them; nothing is
 * written to disk.
 */
@Composable
fun EditorMenuButton(
    settings: EditorViewSettings,
    onDecreaseTextSize: () -> Unit,
    onIncreaseTextSize: () -> Unit,
    onLineNumbersChange: (Boolean) -> Unit,
    onSoftWrapChange: (Boolean) -> Unit,
) {
    // Saved state: the menu reopens after a rotation with the same settings visible.
    var showMenu by rememberSaveable { mutableStateOf(false) }
    val decreaseLabel = stringResource(R.string.settings_font_decrease)
    val increaseLabel = stringResource(R.string.settings_font_increase)
    IconButton(
        onClick = { showMenu = true },
        modifier = Modifier.testTag(EDIT_MENU_BUTTON_TAG),
    ) {
        Icon(
            imageVector = Edit,
            contentDescription = stringResource(R.string.action_bar_edit),
        )
    }

    DropdownMenu(
        expanded = showMenu,
        onDismissRequest = { showMenu = false },
        modifier =
            Modifier
                .width(IntrinsicSize.Max)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        DropdownMenuItem(
            text = { Text(stringResource(R.string.settings_line_numbers)) },
            trailingIcon = {
                Checkbox(
                    checked = settings.lineNumbers,
                    onCheckedChange = onLineNumbersChange,
                    modifier = Modifier.testTag(LINE_NUMBERS_CHECKBOX_TAG),
                )
            },
            onClick = { onLineNumbersChange(!settings.lineNumbers) },
            modifier = Modifier.testTag(LINE_NUMBERS_ITEM_TAG),
        )

        // T-0034 / Q-T34-6: while the Rust index rebuilds off the UI thread the box is
        // disabled, so the user cannot queue a second width.
        DropdownMenuItem(
            text = { Text(stringResource(R.string.settings_soft_wrap)) },
            trailingIcon = {
                Checkbox(
                    checked = settings.softWrap,
                    onCheckedChange = onSoftWrapChange,
                    enabled = !settings.wrapBuilding,
                    modifier = Modifier.testTag(SOFT_WRAP_CHECKBOX_TAG),
                )
            },
            onClick = { if (!settings.wrapBuilding) onSoftWrapChange(!settings.softWrap) },
            enabled = !settings.wrapBuilding,
            modifier = Modifier.testTag(SOFT_WRAP_ITEM_TAG),
        )

        DropdownMenuItem(
            text = { Text(stringResource(R.string.settings_font_size)) },
            onClick = {},
        )

        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = MENU_ROW_MIN_HEIGHT_DP.dp)
                    .padding(horizontal = MENU_ROW_PADDING_DP.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            TextButton(
                onClick = onDecreaseTextSize,
                enabled = settings.canDecreaseTextSize,
                modifier =
                    Modifier
                        .testTag(FONT_DECREASE_TAG)
                        .semantics { contentDescription = decreaseLabel },
            ) {
                Text(stringResource(R.string.settings_font_decrease_label))
            }
            Text(
                text = stringResource(R.string.settings_font_size_value, settings.textSizeSp),
                fontSize = settings.textSizeSp.sp,
                modifier =
                    Modifier
                        .testTag(FONT_VALUE_TAG)
                        .padding(horizontal = MENU_VALUE_PADDING_DP.dp),
            )
            TextButton(
                onClick = onIncreaseTextSize,
                enabled = settings.canIncreaseTextSize,
                modifier =
                    Modifier
                        .testTag(FONT_INCREASE_TAG)
                        .semantics { contentDescription = increaseLabel },
            ) {
                Text(stringResource(R.string.settings_font_increase_label))
            }
        }
    }
}
