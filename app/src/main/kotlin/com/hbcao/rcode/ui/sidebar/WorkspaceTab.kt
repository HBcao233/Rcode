package com.hbcao.rcode.ui.sidebar

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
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
 * the unavailable/no-workspace entry points, and the lazily loaded tree rows. The
 * composable performs no I/O; every action is delegated to callbacks backed by
 * `MainViewModel`.
 */
@Composable
internal fun WorkspaceTab(
    workspaceState: WorkspaceUiState,
    workspaceFailure: WorkspaceFailure?,
    treeState: FileTreeState,
    listState: LazyListState,
    onOpenFolder: () -> Unit,
    onReselect: () -> Unit,
    onToggleRoot: () -> Unit,
    onCancelRefresh: () -> Unit,
    onHideIgnoredChange: (Boolean) -> Unit,
    onToggleDirectory: (String) -> Unit,
    onOpenFile: (FileTreeRow) -> Unit,
    onRetry: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    when (workspaceState) {
        WorkspaceUiState.None ->
            NoWorkspaceDrawerContent(
                failure = workspaceFailure,
                onOpenFolder = onOpenFolder,
            )

        is WorkspaceUiState.Active ->
            ActiveWorkspaceDrawerContent(
                workspace = workspaceState,
                failure = workspaceFailure,
                treeState = treeState,
                listState = listState,
                onReselect = onReselect,
                onToggleRoot = onToggleRoot,
                onCancelRefresh = onCancelRefresh,
                onHideIgnoredChange = onHideIgnoredChange,
                onToggleDirectory = onToggleDirectory,
                onOpenFile = onOpenFile,
                onRetry = onRetry,
            )
    }
}

@Composable
private fun NoWorkspaceDrawerContent(
    failure: WorkspaceFailure?,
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
    listState: LazyListState,
    onReselect: () -> Unit,
    onToggleRoot: () -> Unit,
    onCancelRefresh: () -> Unit,
    onHideIgnoredChange: (Boolean) -> Unit,
    onToggleDirectory: (String) -> Unit,
    onOpenFile: (FileTreeRow) -> Unit,
    onRetry: (String) -> Unit,
) {
    Column(modifier = Modifier.fillMaxSize()) {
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
                                    isDirectory = true,
                                    ignored = false,
                                    expanded = treeState.rootExpanded,
                                    isActive = false,
                                ),
                            minWidth = viewportWidth,
                            onToggleDirectory = { onToggleRoot() },
                            onOpenFile = onOpenFile,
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
                            onToggleDirectory = onToggleDirectory,
                            onOpenFile = onOpenFile,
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

@Composable
private fun WorkspaceTreeRow(
    row: FileTreeRow,
    minWidth: Dp,
    onToggleDirectory: (String) -> Unit,
    onOpenFile: (FileTreeRow) -> Unit,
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

            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier =
                    Modifier
                        .widthIn(min = minWidth)
                        .background(background)
                        .clickable {
                            if (row.isDirectory) onToggleDirectory(row.relativePath) else onOpenFile(row)
                        }.testTag(workspaceTreeRowTag(row.relativePath))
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

internal fun workspaceTreeRowTag(relativePath: String): String = "tree_row_$relativePath"

internal fun workspaceTreeLoadingTag(relativePath: String): String = "tree_loading_$relativePath"

internal fun workspaceTreeErrorTag(relativePath: String): String = "tree_error_$relativePath"

internal fun workspaceTreeRetryTag(relativePath: String): String = "tree_retry_$relativePath"

internal fun workspaceTreeHintTag(
    relativePath: String,
    kind: String,
): String = "tree_hint_${kind}_$relativePath"
