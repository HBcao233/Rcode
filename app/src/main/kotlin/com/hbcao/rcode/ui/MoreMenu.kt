package com.hbcao.rcode.ui

import android.content.Context
import android.graphics.Rect
import android.view.View
import android.view.inputmethod.InputMethodManager
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.hbcao.rcode.R
import com.hbcao.rcode.editor.ImeVisibility
import com.hbcao.rcode.icons.Apps
import com.hbcao.rcode.icons.Close
import com.hbcao.rcode.icons.Code
import com.hbcao.rcode.icons.ExitToApp
import com.hbcao.rcode.icons.FileDownload
import com.hbcao.rcode.icons.FileFilled
import com.hbcao.rcode.icons.FolderOpen
import com.hbcao.rcode.icons.Help
import com.hbcao.rcode.icons.History
import com.hbcao.rcode.icons.MoreVert
import com.hbcao.rcode.icons.Save
import com.hbcao.rcode.icons.Search
import com.hbcao.rcode.icons.Settings
import com.hbcao.rcode.icons.Terminal2
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

@Composable
fun MoreMenuButton(
    coreStatus: String,
    saveEnabled: Boolean,
    onNewTab: () -> Unit,
    onSave: () -> Unit,
    onSaveAs: () -> Unit,
    openEnabled: Boolean,
    onOpenFile: () -> Unit,
    closeEnabled: Boolean,
    onCloseFile: () -> Unit,
    onExit: () -> Unit,
    /** T-0049: opens the settings page; the default keeps older call sites/tests. */
    onSettings: () -> Unit = {},
) {
    var showMenu by remember { mutableStateOf(false) }
    var menuPending by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val view = LocalView.current

    // Q-T15-3 (follow-up): the dropdown is measured against the `adjustResize` window.
    // If it is created while the IME is still up it keeps the reduced height and clips
    // its last items even after the keyboard has hidden. Hide the IME first and open the
    // menu only once the keyboard is actually gone (with a timeout, so a stuck IME can
    // never make the button dead).
    LaunchedEffect(menuPending) {
        if (!menuPending) return@LaunchedEffect
        withTimeoutOrNull(IME_HIDE_TIMEOUT_MILLIS) {
            while (isImeVisible(view)) delay(IME_HIDE_POLL_MILLIS)
        }
        // Let the resized window settle before the popup measures its height.
        withFrameNanos { }
        withFrameNanos { }
        menuPending = false
        showMenu = true
    }

    IconButton(
        onClick = {
            focusManager.clearFocus()
            (context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)
                ?.hideSoftInputFromWindow(view.windowToken, 0)
            menuPending = true
        },
        modifier = Modifier.testTag(MORE_MENU_BUTTON_TAG),
    ) {
        Icon(
            imageVector = MoreVert,
            contentDescription = stringResource(R.string.menu_button),
        )
    }

    DropdownMenu(
        expanded = showMenu,
        onDismissRequest = { showMenu = false }, // 点击外部/菜单外区域时收起
        modifier = Modifier.width(IntrinsicSize.Max), // 菜单宽度适配内容
    ) {
        DropdownMenuItem(
            text = { Text(stringResource(R.string.menu_new_file)) },
            onClick = {
                showMenu = false
                onNewTab()
            },
            trailingIcon = { Icon(FileFilled, contentDescription = null) },
            modifier = Modifier.testTag(MORE_MENU_NEW_FILE_TAG),
        )
        DropdownMenuItem(
            text = { Text(stringResource(R.string.menu_save)) },
            enabled = saveEnabled,
            onClick = {
                showMenu = false
                onSave()
            },
            trailingIcon = { Icon(Save, contentDescription = null) },
            modifier = Modifier.testTag(MORE_MENU_SAVE_TAG),
        )
        DropdownMenuItem(
            text = { Text(stringResource(R.string.menu_save_as)) },
            enabled = saveEnabled,
            onClick = {
                showMenu = false
                onSaveAs()
            },
            trailingIcon = { Icon(FileDownload, contentDescription = null) },
            modifier = Modifier.testTag(MORE_MENU_SAVE_AS_TAG),
        )
        DropdownMenuItem(
            text = { Text(stringResource(R.string.menu_open)) },
            enabled = openEnabled,
            onClick = {
                showMenu = false
                onOpenFile()
            },
            trailingIcon = { Icon(FolderOpen, contentDescription = null) },
            modifier = Modifier.testTag(MORE_MENU_OPEN_TAG),
        )
        DropdownMenuItem(
            text = { Text(stringResource(R.string.menu_close)) },
            enabled = closeEnabled,
            onClick = {
                showMenu = false
                onCloseFile()
            },
            trailingIcon = { Icon(Close, contentDescription = null) },
            modifier = Modifier.testTag(MORE_MENU_CLOSE_TAG),
        )
        DropdownMenuItem(
            text = { Text(stringResource(R.string.menu_recent)) },
            onClick = { showMenu = false },
            trailingIcon = { Icon(History, contentDescription = null) },
            modifier = Modifier.testTag(MORE_MENU_RECENT_TAG),
        )
        DropdownMenuItem(
            text = { Text(stringResource(R.string.menu_find_file)) },
            onClick = { showMenu = false },
            trailingIcon = { Icon(Search, contentDescription = null) },
            modifier = Modifier.testTag(MORE_MENU_FIND_FILE_TAG),
        )
        DropdownMenuItem(
            text = { Text(stringResource(R.string.menu_console)) },
            onClick = { showMenu = false },
            trailingIcon = { Icon(Code, contentDescription = null) },
            modifier = Modifier.testTag(MORE_MENU_CONSOLE_TAG),
        )
        DropdownMenuItem(
            text = { Text(stringResource(R.string.menu_terminal)) },
            onClick = { showMenu = false },
            trailingIcon = { Icon(Terminal2, contentDescription = null) },
            modifier = Modifier.testTag(MORE_MENU_TERMINAL_TAG),
        )
        DropdownMenuItem(
            text = { Text(stringResource(R.string.menu_processes)) },
            onClick = { showMenu = false },
            trailingIcon = { Icon(Apps, contentDescription = null) },
            modifier = Modifier.testTag(MORE_MENU_PROCESSES_TAG),
        )

        HorizontalDivider()

        DropdownMenuItem(
            text = { Text(stringResource(R.string.menu_settings)) },
            onClick = {
                showMenu = false
                onSettings()
            },
            trailingIcon = { Icon(Settings, contentDescription = null) },
            modifier = Modifier.testTag(MORE_MENU_SETTINGS_TAG),
        )
        DropdownMenuItem(
            text = { Text(stringResource(R.string.menu_help)) },
            onClick = { showMenu = false },
            trailingIcon = { Icon(Help, contentDescription = null) },
            modifier = Modifier.testTag(MORE_MENU_HELP_TAG),
        )

        HorizontalDivider()

        DropdownMenuItem(
            text = { Text(stringResource(R.string.menu_exit)) },
            onClick = {
                showMenu = false
                onExit()
            },
            trailingIcon = { Icon(ExitToApp, contentDescription = null) },
            modifier = Modifier.testTag(MORE_MENU_EXIT_TAG),
        )

        DropdownMenuItem(
            text = {
                Text(
                    text = coreStatus,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, // rgb(73, 69, 79)
                    modifier = Modifier.padding(end = 8.dp),
                )
            },
            onClick = {},
            modifier = Modifier.testTag(MORE_MENU_CORE_STATUS_TAG),
        )
    }
}

/**
 * Q-T15-3: whether the soft keyboard currently covers the bottom of the display.
 *
 * The threshold itself lives in [ImeVisibility], which the editor also uses to decide
 * whether a keyboard may come back when the window regains focus.
 */
private fun isImeVisible(view: View): Boolean {
    val frame = Rect()
    view.getWindowVisibleDisplayFrame(frame)
    return ImeVisibility.isVisible(view.resources.displayMetrics.heightPixels, frame.bottom)
}

/** testTags for the T-0062 menu (Compose UI tests; independent of the device language). */
const val MORE_MENU_BUTTON_TAG: String = "more_menu_button"
const val MORE_MENU_NEW_FILE_TAG: String = "more_menu_new_file"
const val MORE_MENU_SAVE_TAG: String = "more_menu_save"
const val MORE_MENU_SAVE_AS_TAG: String = "more_menu_save_as"
const val MORE_MENU_OPEN_TAG: String = "more_menu_open"
const val MORE_MENU_CLOSE_TAG: String = "more_menu_close"
const val MORE_MENU_RECENT_TAG: String = "more_menu_recent"
const val MORE_MENU_FIND_FILE_TAG: String = "more_menu_find_file"
const val MORE_MENU_CONSOLE_TAG: String = "more_menu_console"
const val MORE_MENU_TERMINAL_TAG: String = "more_menu_terminal"
const val MORE_MENU_PROCESSES_TAG: String = "more_menu_processes"
const val MORE_MENU_SETTINGS_TAG: String = "more_menu_settings"
const val MORE_MENU_HELP_TAG: String = "more_menu_help"
const val MORE_MENU_EXIT_TAG: String = "more_menu_exit"
const val MORE_MENU_CORE_STATUS_TAG: String = "more_menu_core_status"
const val MORE_MENU_NEW_FILE_DIALOG_TAG: String = "more_menu_new_file_dialog"
const val MORE_MENU_NEW_FILE_INPUT_TAG: String = "more_menu_new_file_input"
const val MORE_MENU_NEW_FILE_CONFIRM_TAG: String = "more_menu_new_file_confirm"
const val MORE_MENU_NEW_FILE_CANCEL_TAG: String = "more_menu_new_file_cancel"
