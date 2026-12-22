package com.hbcao.rcode.state.workspace

import com.hbcao.rcode.platform.workspace.TreeError
import com.hbcao.rcode.platform.workspace.WorkspaceKey

/** Maximum entry rows kept in memory across loaded directories. */
internal const val MAX_CACHED_TREE_ENTRIES: Int = 50_000

/** Kind of one visible row of the workspace file tree. */
enum class FileTreeRowKind {
    /** A file or directory entry. */
    ENTRY,

    /** Placeholder shown while the directory is being listed. */
    LOADING,

    /** Failure row of one directory; other directories keep working. */
    ERROR,

    /** Hint that a directory listing was truncated by an entry limit. */
    TRUNCATED,

    /** Hint that a directory was not listed because the depth limit was reached. */
    DEPTH_LIMITED,
}

/**
 * Immutable snapshot of one visible file-tree row.
 *
 * @property key stable identity for lazy lists.
 * @property relativePath workspace-relative path using `/` separators; for loading,
 *   error and hint rows this is the directory they belong to (`""` for the root).
 * @property depth indentation level; root entries start at `1` under the root row.
 * @property kind row kind.
 * @property name display name of an entry row.
 * @property documentId provider document id of an entry row, used only to build its
 *   tree document URI when opening it.
 * @property parentDocumentId provider document id of the directory containing this
 *   entry; `null` for the root row.
 * @property isDirectory `true` for directory entries.
 * @property ignored `true` when the Rust classifier marked the entry ignored.
 * @property expanded `true` for an expanded directory entry.
 * @property isActive `true` for the file whose document URI matches the active tab.
 * @property error failure of an error row or of the root.
 */
data class FileTreeRow(
    val key: String,
    val relativePath: String,
    val depth: Int,
    val kind: FileTreeRowKind,
    val name: String = "",
    val documentId: String? = null,
    val parentDocumentId: String? = null,
    val isDirectory: Boolean = false,
    val ignored: Boolean = false,
    val expanded: Boolean = false,
    val isActive: Boolean = false,
    val error: TreeError? = null,
)

/**
 * UI state of the workspace file tree drawer.
 *
 * @property workspaceKey tree the rows belong to; `null` when no active workspace.
 * @property hideIgnored session-only "Hide ignored" switch; resets on restart/switch.
 * @property expandedPaths currently expanded workspace-relative paths.
 * @property rootLoaded root listing succeeded and is cached.
 * @property rootLoading root listing is in flight.
 * @property rootError root listing failure; retry via [FileTreeRow] root action.
 * @property rootExpanded whether the root row is expanded.
 * @property rootDocumentId provider document id of the workspace root, or `null`.
 * @property rows flattened visible rows in display order.
 * @property activeDocumentUri document URI of the active tab, or `null`.
 * @property clipboard in-memory workspace clipboard entry, or `null`.
 * @property operationInProgress `true` while a file-tree mutation is running.
 */
data class FileTreeState(
    val workspaceKey: WorkspaceKey? = null,
    val hideIgnored: Boolean = false,
    val expandedPaths: Set<String> = emptySet(),
    val rootLoaded: Boolean = false,
    val rootLoading: Boolean = false,
    val rootError: TreeError? = null,
    val rootExpanded: Boolean = true,
    val rootDocumentId: String? = null,
    val rows: List<FileTreeRow> = emptyList(),
    val activeDocumentUri: String? = null,
    val clipboard: WorkspaceClipboardEntry? = null,
    val operationInProgress: Boolean = false,
)
