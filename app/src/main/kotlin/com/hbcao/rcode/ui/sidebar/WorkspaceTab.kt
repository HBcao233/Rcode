package com.hbcao.rcode.ui.sidebar

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.scrollToIndex
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.hbcao.rcode.R
import com.hbcao.rcode.icons.File
import com.hbcao.rcode.icons.FileFilled
import com.hbcao.rcode.icons.Folder
import com.hbcao.rcode.icons.FolderFilled
import com.hbcao.rcode.icons.KeyboardArrowDown
import com.hbcao.rcode.icons.KeyboardArrowRight
import com.hbcao.rcode.platform.workspace.MAX_DIRECTORY_ENTRIES
import com.hbcao.rcode.platform.workspace.TreeError
import com.hbcao.rcode.platform.workspace.WorkspaceFailure
import com.hbcao.rcode.platform.workspace.WorkspaceOperationError
import com.hbcao.rcode.state.FileOperationKind
import com.hbcao.rcode.state.FileOperationNotice
import com.hbcao.rcode.state.WorkspaceUiState
import com.hbcao.rcode.state.workspace.FileTreeRow
import com.hbcao.rcode.state.workspace.FileTreeRowKind
import com.hbcao.rcode.state.workspace.FileTreeState
import kotlinx.coroutines.launch
import androidx.compose.foundation.selection.toggleable as toggleableRow

/**
 * Left navigation drawer of the workspace file tree.
 *
 * Shows the workspace header (name, read-only badge, refresh, hide-ignored switch),
 * the unavailable/no-workspace entry points, and the lazily loaded tree rows with
 * long-press context actions. The composable performs no I/O; every action is
 * delegated to callbacks backed by `MainViewModel`.
 */
@Composable
internal fun WorkspaceTab(
    workspaceState: WorkspaceUiState,
    workspaceFailure: WorkspaceFailure?,
    treeState: FileTreeState,
    operationNotice: FileOperationNotice?,
    listState: LazyListState,
    onOpenFolder: () -> Unit,
    onReselect: () -> Unit,
    onToggleRoot: () -> Unit,
    onRefresh: () -> Unit,
    onCancelRefresh: () -> Unit,
    onHideIgnoredChange: (Boolean) -> Unit,
    onToggleDirectory: (String) -> Unit,
    onOpenFile: (FileTreeRow) -> Unit,
    onRetry: (String) -> Unit,
    onCopyEntry: (FileTreeRow) -> Unit,
    onCutEntry: (FileTreeRow) -> Unit,
    onPasteInto: (FileTreeRow) -> Unit,
    onCreateFileIn: (FileTreeRow) -> Unit,
    onCreateFolderIn: (FileTreeRow) -> Unit,
    onRenameEntry: (FileTreeRow) -> Unit,
    onDeleteEntry: (FileTreeRow) -> Unit,
    onCloseFolder: () -> Unit,
    modifier: Modifier = Modifier,
) {
    when (workspaceState) {
        WorkspaceUiState.None ->
            NoWorkspaceDrawerContent(
                failure = workspaceFailure,
                operationNotice = operationNotice,
                onOpenFolder = onOpenFolder,
            )

        is WorkspaceUiState.Active ->
            ActiveWorkspaceDrawerContent(
                workspace = workspaceState,
                failure = workspaceFailure,
                treeState = treeState,
                operationNotice = operationNotice,
                listState = listState,
                onReselect = onReselect,
                onToggleRoot = onToggleRoot,
                onRefresh = onRefresh,
                onCancelRefresh = onCancelRefresh,
                onHideIgnoredChange = onHideIgnoredChange,
                onToggleDirectory = onToggleDirectory,
                onOpenFile = onOpenFile,
                onRetry = onRetry,
                onCopyEntry = onCopyEntry,
                onCutEntry = onCutEntry,
                onPasteInto = onPasteInto,
                onCreateFileIn = onCreateFileIn,
                onCreateFolderIn = onCreateFolderIn,
                onRenameEntry = onRenameEntry,
                onDeleteEntry = onDeleteEntry,
                onCloseFolder = onCloseFolder,
            )
    }
}

@Composable
private fun NoWorkspaceDrawerContent(
    failure: WorkspaceFailure?,
    operationNotice: FileOperationNotice?,
    onOpenFolder: () -> Unit,
) {
    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .padding(16.dp),
    ) {
        Text(
            text = stringResource(R.string.workspace_drawer_no_workspace),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
        )
        if (failure != null) {
            Text(
                text = workspaceFailureText(failure),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier =
                    Modifier
                        .padding(top = 8.dp)
                        .testTag(WORKSPACE_DRAWER_FAILURE_TAG),
            )
        }
        if (operationNotice != null) {
            Text(
                text = fileOperationNoticeText(operationNotice),
                style = MaterialTheme.typography.bodySmall,
                color =
                    if (operationNotice is FileOperationNotice.Failure) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.primary
                    },
                modifier =
                    Modifier
                        .padding(top = 8.dp)
                        .testTag(WORKSPACE_OPERATION_NOTICE_TAG),
            )
        }
        TextButton(
            onClick = onOpenFolder,
            modifier =
                Modifier
                    .padding(top = 8.dp)
                    .testTag(WORKSPACE_OPEN_FOLDER_TAG),
        ) {
            Text(stringResource(R.string.menu_open_folder))
        }
    }
}

@Composable
private fun ActiveWorkspaceDrawerContent(
    workspace: WorkspaceUiState.Active,
    failure: WorkspaceFailure?,
    treeState: FileTreeState,
    operationNotice: FileOperationNotice?,
    listState: LazyListState,
    onReselect: () -> Unit,
    onToggleRoot: () -> Unit,
    onRefresh: () -> Unit,
    onCancelRefresh: () -> Unit,
    onHideIgnoredChange: (Boolean) -> Unit,
    onToggleDirectory: (String) -> Unit,
    onOpenFile: (FileTreeRow) -> Unit,
    onRetry: (String) -> Unit,
    onCopyEntry: (FileTreeRow) -> Unit,
    onCutEntry: (FileTreeRow) -> Unit,
    onPasteInto: (FileTreeRow) -> Unit,
    onCreateFileIn: (FileTreeRow) -> Unit,
    onCreateFolderIn: (FileTreeRow) -> Unit,
    onRenameEntry: (FileTreeRow) -> Unit,
    onDeleteEntry: (FileTreeRow) -> Unit,
    onCloseFolder: () -> Unit,
) {
    val available = workspace.failure == null
    val writable = available && workspace.workspace.canWrite
    val actions =
        remember(
            available,
            writable,
            treeState.clipboard != null,
            treeState.operationInProgress,
        ) {
            TreeRowActions(
                available = available,
                writable = writable,
                clipboardAvailable = treeState.clipboard != null,
                operationInProgress = treeState.operationInProgress,
                onToggleDirectory = onToggleDirectory,
                onOpenFile = onOpenFile,
                onCopy = onCopyEntry,
                onCut = onCutEntry,
                onPaste = onPasteInto,
                onCreateFile = onCreateFileIn,
                onCreateFolder = onCreateFolderIn,
                onRename = onRenameEntry,
                onDelete = onDeleteEntry,
                onCloseFolder = onCloseFolder,
            )
        }
    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 4.dp),
        ) {
            Text(
                text = workspace.workspace.displayName,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier =
                    Modifier
                        .weight(1f)
                        .testTag(WORKSPACE_DRAWER_TITLE_TAG),
            )
            TextButton(
                onClick = onRefresh,
                modifier = Modifier.testTag(WORKSPACE_DRAWER_REFRESH_TAG),
            ) {
                Text(stringResource(R.string.workspace_refresh))
            }
            TextButton(
                onClick = onCancelRefresh,
                modifier = Modifier.testTag(WORKSPACE_DRAWER_CANCEL_REFRESH_TAG),
            ) {
                Text(stringResource(R.string.workspace_cancel_refresh))
            }
        }
        if (!workspace.workspace.canWrite) {
            Text(
                text = stringResource(R.string.workspace_read_only_reason),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier =
                    Modifier
                        .padding(horizontal = 16.dp)
                        .testTag(WORKSPACE_READ_ONLY_TAG),
            )
        }
        if (operationNotice != null) {
            Text(
                text = fileOperationNoticeText(operationNotice),
                style = MaterialTheme.typography.bodySmall,
                color =
                    if (operationNotice is FileOperationNotice.Failure) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.primary
                    },
                modifier =
                    Modifier
                        .padding(horizontal = 16.dp, vertical = 4.dp)
                        .testTag(WORKSPACE_OPERATION_NOTICE_TAG),
            )
        }

        BoxWithConstraints(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .weight(1f),
        ) {
            val viewportWidth = maxWidth
            val horizontalScrollState = rememberScrollState()
            val scope = rememberCoroutineScope()

            Box(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .clipToBounds()
                        .twoDimensionalScroll(
                            horizontalState = horizontalScrollState,
                            verticalState = listState,
                            scope = scope,
                        ),
            ) {
                LazyColumn(
                    state = listState,
                    userScrollEnabled = false,
                    modifier =
                        Modifier
                            .fillMaxHeight()
                            .horizontalScroll(horizontalScrollState, enabled = false)
                            .widthIn(min = viewportWidth)
                            .semantics {
                                scrollToIndex { index ->
                                    scope.launch { listState.scrollToItem(index) }
                                    true
                                }
                            }.testTag(WORKSPACE_DRAWER_LIST_TAG),
                ) {
                    item {
                        WorkspaceTreeRow(
                            row =
                                FileTreeRow(
                                    key = "root:",
                                    relativePath = "",
                                    depth = 0,
                                    kind = FileTreeRowKind.ENTRY,
                                    name = workspace.workspace.displayName,
                                    documentId = treeState.rootDocumentId,
                                    parentDocumentId = null,
                                    isDirectory = true,
                                    ignored = false,
                                    expanded = treeState.rootExpanded,
                                    isActive = false,
                                ),
                            minWidth = viewportWidth,
                            actions = actions,
                            onRetry = onRetry,
                        )
                    }

                    item {
                        Column(
                            modifier =
                                Modifier
                                    .widthIn(min = viewportWidth)
                                    .padding(horizontal = 16.dp),
                        ) {
                            if (workspace.failure != null) {
                                Text(
                                    text = workspaceFailureText(workspace.failure),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                    modifier =
                                        Modifier
                                            .padding(top = 4.dp)
                                            .testTag(WORKSPACE_DRAWER_FAILURE_TAG),
                                )
                                TextButton(
                                    onClick = onReselect,
                                    modifier =
                                        Modifier
                                            .padding(top = 8.dp)
                                            .testTag(WORKSPACE_RESELECT_TAG),
                                ) {
                                    Text(stringResource(R.string.workspace_reselect))
                                }
                            }

                            if (failure != null) {
                                Text(
                                    text = workspaceFailureText(failure),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.padding(top = 4.dp),
                                )
                            }
                        }
                    }

                    items(treeState.rows, key = { it.key }) { row ->
                        WorkspaceTreeRow(
                            row = row,
                            minWidth = viewportWidth,
                            actions = actions,
                            onRetry = onRetry,
                        )
                    }
                }
            }
        }

        HorizontalDivider()

        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .toggleableRow(
                        value = treeState.hideIgnored,
                        onValueChange = onHideIgnoredChange,
                    ).testTag(WORKSPACE_HIDE_IGNORED_TAG)
                    .padding(horizontal = 16.dp, vertical = 4.dp),
        ) {
            Text(
                text = stringResource(R.string.workspace_hide_ignored),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
            Switch(
                checked = treeState.hideIgnored,
                onCheckedChange = null,
            )
        }
    }
}

private class TreeRowActions(
    val available: Boolean,
    val writable: Boolean,
    val clipboardAvailable: Boolean,
    val operationInProgress: Boolean,
    val onToggleDirectory: (String) -> Unit,
    val onOpenFile: (FileTreeRow) -> Unit,
    val onCopy: (FileTreeRow) -> Unit,
    val onCut: (FileTreeRow) -> Unit,
    val onPaste: (FileTreeRow) -> Unit,
    val onCreateFile: (FileTreeRow) -> Unit,
    val onCreateFolder: (FileTreeRow) -> Unit,
    val onRename: (FileTreeRow) -> Unit,
    val onDelete: (FileTreeRow) -> Unit,
    val onCloseFolder: () -> Unit,
) {
    val writeEnabled: Boolean get() = available && writable && !operationInProgress
    val copyEnabled: Boolean get() = available && !operationInProgress
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun WorkspaceTreeRow(
    row: FileTreeRow,
    minWidth: Dp,
    actions: TreeRowActions,
    onRetry: (String) -> Unit,
) {
    val indent = (12 + row.depth * 16).dp
    val minWidth = minWidth + indent

    when (row.kind) {
        FileTreeRowKind.ENTRY -> {
            val typeDescription =
                if (row.isDirectory) {
                    stringResource(R.string.workspace_item_directory, row.name)
                } else {
                    stringResource(R.string.workspace_item_file, row.name)
                }
            val stateDescription =
                if (row.isDirectory) {
                    stringResource(
                        if (row.expanded) {
                            R.string.workspace_item_expanded
                        } else {
                            R.string.workspace_item_collapsed
                        },
                    )
                } else {
                    null
                }
            val contentColor =
                if (row.ignored) {
                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
                } else {
                    MaterialTheme.colorScheme.onSurface
                }
            val background =
                if (row.isActive) {
                    MaterialTheme.colorScheme.secondaryContainer
                } else {
                    Color.Transparent
                }
            val icon =
                when {
                    row.isDirectory && row.expanded -> Folder
                    row.isDirectory -> FolderFilled
                    row.isActive -> FileFilled
                    else -> File
                }
            val isRoot = row.relativePath.isEmpty()
            var menuOpen by remember { mutableStateOf(false) }

            Box {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier =
                        Modifier
                            .widthIn(min = minWidth)
                            .background(background)
                            .combinedClickable(
                                onClick = {
                                    if (row.isDirectory) {
                                        actions.onToggleDirectory(row.relativePath)
                                    } else {
                                        actions.onOpenFile(row)
                                    }
                                },
                                onLongClick = { menuOpen = true },
                            ).testTag(workspaceTreeRowTag(row.relativePath))
                            .semantics {
                                contentDescription = typeDescription
                                if (stateDescription != null) {
                                    this.stateDescription = stateDescription
                                }
                                if (!row.isDirectory) selected = row.isActive
                            }.padding(start = indent, end = 8.dp, top = 8.dp, bottom = 8.dp),
                ) {
                    if (row.isDirectory) {
                        Icon(
                            imageVector = if (row.expanded) KeyboardArrowDown else KeyboardArrowRight,
                            contentDescription = null,
                            tint = contentColor,
                            modifier = Modifier.size(18.dp),
                        )
                    } else {
                        Spacer(modifier = Modifier.width(18.dp))
                    }
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = contentColor,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))

                    Text(
                        text = row.name,
                        style = MaterialTheme.typography.bodyMedium,
                        color = contentColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                DropdownMenu(
                    expanded = menuOpen,
                    onDismissRequest = { menuOpen = false },
                ) {
                    if (isRoot) {
                        TreeMenuItem(
                            row = row,
                            action = "create_file",
                            label = stringResource(R.string.workspace_action_create_file),
                            enabled = actions.writeEnabled && row.documentId != null,
                            onClick = actions.onCreateFile,
                            onDismiss = { menuOpen = false },
                        )
                        TreeMenuItem(
                            row = row,
                            action = "create_folder",
                            label = stringResource(R.string.workspace_action_create_folder),
                            enabled = actions.writeEnabled && row.documentId != null,
                            onClick = actions.onCreateFolder,
                            onDismiss = { menuOpen = false },
                        )
                        TreeMenuItem(
                            row = row,
                            action = "paste",
                            label = stringResource(R.string.action_paste),
                            enabled = actions.writeEnabled && actions.clipboardAvailable && row.documentId != null,
                            onClick = actions.onPaste,
                            onDismiss = { menuOpen = false },
                        )
                        TreeMenuItem(
                            row = row,
                            action = "close_folder",
                            label = stringResource(R.string.workspace_action_close_folder),
                            enabled = !actions.operationInProgress,
                            onClick = { _, _ -> actions.onCloseFolder() },
                            onDismiss = { menuOpen = false },
                        )
                    } else if (row.isDirectory) {
                        TreeMenuItem(
                            row = row,
                            action = "paste",
                            label = stringResource(R.string.action_paste),
                            enabled = actions.writeEnabled && actions.clipboardAvailable,
                            onClick = actions.onPaste,
                            onDismiss = { menuOpen = false },
                        )
                        TreeMenuItem(
                            row = row,
                            action = "copy",
                            label = stringResource(R.string.action_copy),
                            enabled = actions.copyEnabled,
                            onClick = actions.onCopy,
                            onDismiss = { menuOpen = false },
                        )
                        TreeMenuItem(
                            row = row,
                            action = "cut",
                            label = stringResource(R.string.action_cut),
                            enabled = actions.writeEnabled,
                            onClick = actions.onCut,
                            onDismiss = { menuOpen = false },
                        )
                        TreeMenuItem(
                            row = row,
                            action = "create_file",
                            label = stringResource(R.string.workspace_action_create_file),
                            enabled = actions.writeEnabled,
                            onClick = actions.onCreateFile,
                            onDismiss = { menuOpen = false },
                        )
                        TreeMenuItem(
                            row = row,
                            action = "create_folder",
                            label = stringResource(R.string.workspace_action_create_folder),
                            enabled = actions.writeEnabled,
                            onClick = actions.onCreateFolder,
                            onDismiss = { menuOpen = false },
                        )
                        TreeMenuItem(
                            row = row,
                            action = "rename",
                            label = stringResource(R.string.workspace_action_rename),
                            enabled = actions.writeEnabled,
                            onClick = actions.onRename,
                            onDismiss = { menuOpen = false },
                        )
                        TreeMenuItem(
                            row = row,
                            action = "delete",
                            label = stringResource(R.string.workspace_action_delete),
                            enabled = actions.writeEnabled,
                            onClick = actions.onDelete,
                            onDismiss = { menuOpen = false },
                        )
                    } else {
                        TreeMenuItem(
                            row = row,
                            action = "copy",
                            label = stringResource(R.string.action_copy),
                            enabled = actions.copyEnabled,
                            onClick = actions.onCopy,
                            onDismiss = { menuOpen = false },
                        )
                        TreeMenuItem(
                            row = row,
                            action = "cut",
                            label = stringResource(R.string.action_cut),
                            enabled = actions.writeEnabled,
                            onClick = actions.onCut,
                            onDismiss = { menuOpen = false },
                        )
                        TreeMenuItem(
                            row = row,
                            action = "rename",
                            label = stringResource(R.string.workspace_action_rename),
                            enabled = actions.writeEnabled,
                            onClick = actions.onRename,
                            onDismiss = { menuOpen = false },
                        )
                        TreeMenuItem(
                            row = row,
                            action = "delete",
                            label = stringResource(R.string.workspace_action_delete),
                            enabled = actions.writeEnabled,
                            onClick = actions.onDelete,
                            onDismiss = { menuOpen = false },
                        )
                    }
                }
            }
        }

        FileTreeRowKind.LOADING -> {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier =
                    Modifier
                        .widthIn(min = minWidth)
                        .testTag(workspaceTreeLoadingTag(row.relativePath))
                        .padding(start = indent, end = 8.dp, top = 6.dp, bottom = 6.dp),
            ) {
                Text(
                    text = stringResource(R.string.workspace_tree_loading),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        FileTreeRowKind.ERROR -> {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier =
                    Modifier
                        .widthIn(min = minWidth)
                        .testTag(workspaceTreeErrorTag(row.relativePath))
                        .padding(start = indent, end = 4.dp, top = 4.dp, bottom = 4.dp),
            ) {
                Text(
                    text = treeErrorText(row.error),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                TextButton(
                    onClick = { onRetry(row.relativePath) },
                    modifier = Modifier.testTag(workspaceTreeRetryTag(row.relativePath)),
                ) {
                    Text(stringResource(R.string.workspace_tree_retry))
                }
            }
        }

        FileTreeRowKind.TRUNCATED -> {
            Box(
                modifier =
                    Modifier
                        .widthIn(min = minWidth)
                        .testTag(workspaceTreeHintTag(row.relativePath, "truncated"))
                        .padding(start = indent, end = 8.dp, top = 4.dp, bottom = 4.dp),
            ) {
                Text(
                    text = stringResource(R.string.workspace_tree_truncated, MAX_DIRECTORY_ENTRIES),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        FileTreeRowKind.DEPTH_LIMITED -> {
            Box(
                modifier =
                    Modifier
                        .widthIn(min = minWidth)
                        .testTag(workspaceTreeHintTag(row.relativePath, "depth"))
                        .padding(start = indent, end = 8.dp, top = 4.dp, bottom = 4.dp),
            ) {
                Text(
                    text = stringResource(R.string.workspace_tree_depth_limited),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun TreeMenuItem(
    row: FileTreeRow,
    action: String,
    label: String,
    enabled: Boolean,
    onClick: (FileTreeRow) -> Unit,
    onDismiss: () -> Unit,
) {
    DropdownMenuItem(
        text = { Text(label) },
        enabled = enabled,
        onClick = {
            onDismiss()
            onClick(row)
        },
        modifier = Modifier.testTag(workspaceTreeMenuItemTag(row.relativePath, action)),
    )
}

@Composable
private fun TreeMenuItem(
    row: FileTreeRow,
    action: String,
    label: String,
    enabled: Boolean,
    onClick: (FileTreeRow, String) -> Unit,
    onDismiss: () -> Unit,
) {
    DropdownMenuItem(
        text = { Text(label) },
        enabled = enabled,
        onClick = {
            onDismiss()
            onClick(row, action)
        },
        modifier = Modifier.testTag(workspaceTreeMenuItemTag(row.relativePath, action)),
    )
}

/** Wording of a tree failure; provider details stay in logcat. */
@Composable
internal fun treeErrorText(error: TreeError?): String =
    when (error) {
        is TreeError.PermissionDenied -> stringResource(R.string.workspace_unavailable_permission)
        is TreeError.NotFound -> stringResource(R.string.workspace_unavailable_not_found)
        is TreeError.UnsupportedProvider -> stringResource(R.string.workspace_unavailable_unsupported)
        is TreeError.Io, null -> stringResource(R.string.workspace_unavailable_io)
    }

/** Workspace state wording shared by the drawer header and selection failures. */
@Composable
internal fun workspaceFailureText(failure: WorkspaceFailure): String =
    when (failure) {
        WorkspaceFailure.PermissionDenied -> stringResource(R.string.workspace_unavailable_permission)
        WorkspaceFailure.RootNotFound -> stringResource(R.string.workspace_unavailable_not_found)
        WorkspaceFailure.UnsupportedProvider -> stringResource(R.string.workspace_unavailable_unsupported)
        WorkspaceFailure.Io -> stringResource(R.string.workspace_unavailable_io)
        WorkspaceFailure.Internal -> stringResource(R.string.workspace_unavailable_internal)
    }

/** User-facing result of a file-tree operation. */
@Composable
internal fun fileOperationNoticeText(notice: FileOperationNotice): String =
    when (notice) {
        is FileOperationNotice.Success ->
            when (notice.kind) {
                FileOperationKind.CREATE_FILE ->
                    stringResource(R.string.workspace_op_created_file, notice.name)
                FileOperationKind.CREATE_FOLDER ->
                    stringResource(R.string.workspace_op_created_folder, notice.name)
                FileOperationKind.RENAME ->
                    stringResource(R.string.workspace_op_renamed, notice.name)
                FileOperationKind.DELETE ->
                    stringResource(R.string.workspace_op_deleted, notice.name)
                FileOperationKind.COPY ->
                    stringResource(R.string.workspace_op_copied, notice.name)
                FileOperationKind.MOVE ->
                    stringResource(R.string.workspace_op_moved, notice.name)
                FileOperationKind.CLOSE_FOLDER ->
                    stringResource(R.string.workspace_op_folder_closed, notice.name)
            }

        is FileOperationNotice.Failure ->
            when (notice.error) {
                is WorkspaceOperationError.NotFound ->
                    stringResource(R.string.workspace_op_failed_not_found)
                is WorkspaceOperationError.PermissionDenied ->
                    stringResource(R.string.workspace_op_failed_permission)
                is WorkspaceOperationError.UnsupportedProvider ->
                    stringResource(R.string.workspace_op_failed_unsupported)
                is WorkspaceOperationError.Io ->
                    stringResource(R.string.workspace_op_failed_io)
            }
    }

/** Tree name validation error wording shared with the dialogs. */
@Composable
internal fun treeNameErrorText(error: com.hbcao.rcode.state.workspace.TreeNameError?): String =
    when (error) {
        com.hbcao.rcode.state.workspace.TreeNameError.EMPTY ->
            stringResource(R.string.workspace_name_error_empty)
        com.hbcao.rcode.state.workspace.TreeNameError.INVALID_CHARACTERS ->
            stringResource(R.string.workspace_name_error_invalid)
        com.hbcao.rcode.state.workspace.TreeNameError.TOO_LONG ->
            stringResource(R.string.workspace_name_error_too_long)
        com.hbcao.rcode.state.workspace.TreeNameError.RESERVED ->
            stringResource(R.string.workspace_name_error_reserved)
        com.hbcao.rcode.state.workspace.TreeNameError.DUPLICATE ->
            stringResource(R.string.workspace_name_error_duplicate)
        null -> ""
    }

/** Drawer header and action tags (Compose UI tests). */
internal const val WORKSPACE_DRAWER_TITLE_TAG: String = "workspace_drawer_title"
internal const val WORKSPACE_DRAWER_FAILURE_TAG: String = "workspace_drawer_failure"
internal const val WORKSPACE_DRAWER_REFRESH_TAG: String = "workspace_drawer_refresh"
internal const val WORKSPACE_DRAWER_CANCEL_REFRESH_TAG: String = "workspace_drawer_cancel_refresh"
internal const val WORKSPACE_HIDE_IGNORED_TAG: String = "workspace_hide_ignored"
internal const val WORKSPACE_OPEN_FOLDER_TAG: String = "workspace_open_folder"
internal const val WORKSPACE_DRAWER_LIST_TAG: String = "workspace_drawer_list"
internal const val WORKSPACE_READ_ONLY_TAG: String = "workspace_read_only"
internal const val WORKSPACE_RESELECT_TAG: String = "workspace_reselect"
internal const val WORKSPACE_OPERATION_NOTICE_TAG: String = "workspace_operation_notice"

internal fun workspaceTreeRowTag(relativePath: String): String = "tree_row_$relativePath"

internal fun workspaceTreeLoadingTag(relativePath: String): String = "tree_loading_$relativePath"

internal fun workspaceTreeErrorTag(relativePath: String): String = "tree_error_$relativePath"

internal fun workspaceTreeRetryTag(relativePath: String): String = "tree_retry_$relativePath"

internal fun workspaceTreeHintTag(
    relativePath: String,
    kind: String,
): String = "tree_hint_${kind}_$relativePath"

internal fun workspaceTreeMenuItemTag(
    relativePath: String,
    action: String,
): String = "tree_menu_${relativePath.ifEmpty { "root" }}_$action"
