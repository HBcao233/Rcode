package com.hbcao.rcode.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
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
internal fun WorkspaceDrawer(
    workspaceState: WorkspaceUiState,
    workspaceFailure: WorkspaceFailure?,
    treeState: FileTreeState,
    listState: LazyListState,
    onOpenFolder: () -> Unit,
    onReselect: () -> Unit,
    onRefresh: () -> Unit,
    onCancelRefresh: () -> Unit,
    onHideIgnoredChange: (Boolean) -> Unit,
    onToggleDirectory: (String) -> Unit,
    onOpenFile: (FileTreeRow) -> Unit,
    onRetry: (String) -> Unit,
) {
    ModalDrawerSheet(
        modifier =
            Modifier
                .fillMaxHeight()
                .testTag(WORKSPACE_DRAWER_TAG),
    ) {
        when (workspaceState) {
            WorkspaceUiState.None ->
                NoWorkspaceDrawerContent(
                    failure = workspaceFailure,
                    onOpenFolder = onOpenFolder,
                )

            is WorkspaceUiState.Unavailable ->
                UnavailableWorkspaceDrawerContent(
                    state = workspaceState,
                    failure = workspaceFailure,
                    onReselect = onReselect,
                )

            is WorkspaceUiState.Active ->
                ActiveWorkspaceDrawerContent(
                    workspace = workspaceState,
                    failure = workspaceFailure,
                    treeState = treeState,
                    listState = listState,
                    onRefresh = onRefresh,
                    onCancelRefresh = onCancelRefresh,
                    onHideIgnoredChange = onHideIgnoredChange,
                    onToggleDirectory = onToggleDirectory,
                    onOpenFile = onOpenFile,
                    onRetry = onRetry,
                )
        }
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
                .fillMaxWidth()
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
private fun UnavailableWorkspaceDrawerContent(
    state: WorkspaceUiState.Unavailable,
    failure: WorkspaceFailure?,
    onReselect: () -> Unit,
) {
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(16.dp),
    ) {
        Text(
            text = state.workspace.displayName,
            style = MaterialTheme.typography.titleMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.testTag(WORKSPACE_DRAWER_TITLE_TAG),
        )
        Text(
            text = workspaceFailureText(state.failure),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
            modifier =
                Modifier
                    .padding(top = 4.dp)
                    .testTag(WORKSPACE_DRAWER_FAILURE_TAG),
        )
        if (!state.workspace.canWrite) {
            ReadOnlyBadge(modifier = Modifier.padding(top = 8.dp))
        }
        if (failure != null && failure != state.failure) {
            Text(
                text = workspaceFailureText(failure),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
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
}

@Composable
private fun ActiveWorkspaceDrawerContent(
    workspace: WorkspaceUiState.Active,
    failure: WorkspaceFailure?,
    treeState: FileTreeState,
    listState: LazyListState,
    onRefresh: () -> Unit,
    onCancelRefresh: () -> Unit,
    onHideIgnoredChange: (Boolean) -> Unit,
    onToggleDirectory: (String) -> Unit,
    onOpenFile: (FileTreeRow) -> Unit,
    onRetry: (String) -> Unit,
) {
    Column(modifier = Modifier.fillMaxHeight().fillMaxWidth()) {
        Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = workspace.workspace.displayName,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier =
                        Modifier
                            .weight(1f)
                            .testTag(WORKSPACE_DRAWER_TITLE_TAG),
                )
                if (!workspace.workspace.canWrite) {
                    ReadOnlyBadge(modifier = Modifier.padding(start = 8.dp))
                }
            }
            if (failure != null) {
                Text(
                    text = workspaceFailureText(failure),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier =
                        Modifier
                            .padding(top = 4.dp)
                            .testTag(WORKSPACE_DRAWER_FAILURE_TAG),
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
            ) {
                TextButton(
                    onClick = onRefresh,
                    modifier = Modifier.testTag(WORKSPACE_DRAWER_REFRESH_TAG),
                ) {
                    Text(stringResource(R.string.workspace_refresh))
                }
                val loading = treeState.rootLoading || treeState.rows.any { it.kind == FileTreeRowKind.LOADING }
                if (loading) {
                    TextButton(
                        onClick = onCancelRefresh,
                        modifier = Modifier.testTag(WORKSPACE_DRAWER_CANCEL_REFRESH_TAG),
                    ) {
                        Text(stringResource(R.string.workspace_cancel_refresh))
                    }
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .toggleableRow(
                            value = treeState.hideIgnored,
                            onValueChange = onHideIgnoredChange,
                        ).testTag(WORKSPACE_HIDE_IGNORED_TAG)
                        .padding(vertical = 4.dp),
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
        HorizontalDivider()
        LazyColumn(
            state = listState,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .testTag(WORKSPACE_DRAWER_LIST_TAG),
        ) {
            items(treeState.rows, key = { it.key }) { row ->
                WorkspaceTreeRow(
                    row = row,
                    onToggleDirectory = onToggleDirectory,
                    onOpenFile = onOpenFile,
                    onRetry = onRetry,
                )
            }
        }
    }
}

@Composable
private fun ReadOnlyBadge(modifier: Modifier = Modifier) {
    Surface(
        color = MaterialTheme.colorScheme.tertiaryContainer,
        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
        shape = MaterialTheme.shapes.small,
        modifier = modifier.testTag(WORKSPACE_READ_ONLY_TAG),
    ) {
        Text(
            text = stringResource(R.string.workspace_read_only),
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

@Composable
private fun WorkspaceTreeRow(
    row: FileTreeRow,
    onToggleDirectory: (String) -> Unit,
    onOpenFile: (FileTreeRow) -> Unit,
    onRetry: (String) -> Unit,
) {
    val indent = (12 + row.depth * 16).dp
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
                        .fillMaxWidth()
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
                    modifier = Modifier.weight(1f),
                )
            }
        }

        FileTreeRowKind.LOADING -> {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier =
                    Modifier
                        .fillMaxWidth()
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
                        .fillMaxWidth()
                        .testTag(workspaceTreeErrorTag(row.relativePath))
                        .padding(start = indent, end = 4.dp, top = 4.dp, bottom = 4.dp),
            ) {
                Text(
                    text = treeErrorText(row.error),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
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
                        .fillMaxWidth()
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
                        .fillMaxWidth()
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
internal const val WORKSPACE_DRAWER_TAG: String = "workspace_drawer"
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
