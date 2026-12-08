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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.unit.dp
import com.hbcao.rcode.editor.ImeVisibility
import com.hbcao.rcode.icons.Apps
import com.hbcao.rcode.icons.Close
import com.hbcao.rcode.icons.Code
import com.hbcao.rcode.icons.ExitToApp
import com.hbcao.rcode.icons.File
import com.hbcao.rcode.icons.FileDownload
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

    IconButton(onClick = {
        focusManager.clearFocus()
        (context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)
            ?.hideSoftInputFromWindow(view.windowToken, 0)
        menuPending = true
    }) {
        Icon(
            imageVector = MoreVert,
            contentDescription = "更多选项",
        )
    }

    DropdownMenu(
        expanded = showMenu,
        onDismissRequest = { showMenu = false }, // 点击外部/菜单外区域时收起
        modifier = Modifier.width(IntrinsicSize.Max), // 菜单宽度适配内容
    ) {
        DropdownMenuItem(
            text = { Text("创建新文件") },
            onClick = {
                showMenu = false
                onNewTab()
            },
            trailingIcon = { Icon(File, contentDescription = null) },
        )
        DropdownMenuItem(
            text = { Text("保存") },
            enabled = saveEnabled,
            onClick = {
                showMenu = false
                onSave()
            },
            trailingIcon = { Icon(Save, contentDescription = null) },
        )
        DropdownMenuItem(
            text = { Text("另存为") },
            enabled = saveEnabled,
            onClick = {
                showMenu = false
                onSaveAs()
            },
            trailingIcon = { Icon(FileDownload, contentDescription = null) },
        )
        DropdownMenuItem(
            text = { Text("打开文件") },
            enabled = openEnabled,
            onClick = {
                showMenu = false
                onOpenFile()
            },
            trailingIcon = { Icon(FolderOpen, contentDescription = null) },
        )
        DropdownMenuItem(
            text = { Text("关闭文件") },
            onClick = { showMenu = false },
            trailingIcon = { Icon(Close, contentDescription = null) },
        )
        DropdownMenuItem(
            text = { Text("最近打开") },
            onClick = { showMenu = false },
            trailingIcon = { Icon(History, contentDescription = null) },
        )
        DropdownMenuItem(
            text = { Text("查找文件") },
            onClick = { showMenu = false },
            trailingIcon = { Icon(Search, contentDescription = null) },
        )
        DropdownMenuItem(
            text = { Text("控制台") },
            onClick = { showMenu = false },
            trailingIcon = { Icon(Code, contentDescription = null) },
        )
        DropdownMenuItem(
            text = { Text("终端") },
            onClick = { showMenu = false },
            trailingIcon = { Icon(Terminal2, contentDescription = null) },
        )
        DropdownMenuItem(
            text = { Text("正在运行中的进程") },
            onClick = { showMenu = false },
            trailingIcon = { Icon(Apps, contentDescription = null) },
        )

        HorizontalDivider()

        DropdownMenuItem(
            text = { Text("设置") },
            onClick = { showMenu = false },
            trailingIcon = { Icon(Settings, contentDescription = null) },
        )
        DropdownMenuItem(
            text = { Text("帮助") },
            onClick = { showMenu = false },
            trailingIcon = { Icon(Help, contentDescription = null) },
        )

        HorizontalDivider()

        DropdownMenuItem(
            text = { Text("退出") },
            onClick = { showMenu = false },
            trailingIcon = { Icon(ExitToApp, contentDescription = null) },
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
