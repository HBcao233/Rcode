package com.hbcao.rcode.platform.workspace

/** Maximum entries returned by one directory query; the rest are truncated. */
const val MAX_DIRECTORY_ENTRIES: Int = 20_000

/** Maximum entries enumerated across one workspace tree per session. */
const val MAX_TOTAL_TREE_ENTRIES: Int = 200_000

/** Maximum directory depth (root is depth 0) the session enumerates. */
const val MAX_TREE_DEPTH: Int = 32

/** Maximum ignore file size read from SAF; larger files count as absent. */
const val MAX_IGNORE_FILE_BYTES: Int = 512 * 1024

/** Maximum entry/component name size passed to the classifier, in bytes. */
const val MAX_TREE_NAME_BYTES: Int = 4096

/** Whether a SAF directory entry is a file or a directory. */
enum class TreeEntryKind {
    /** A regular file or an entry whose provider MIME type is missing. */
    FILE,

    /** A directory that can be listed with the provider. */
    DIRECTORY,
}

/**
 * One child entry of a SAF directory.
 *
 * @property name provider display name (a single path component).
 * @property documentId provider document id, used only to build child URIs.
 * @property kind file or directory; a missing MIME type counts as [TreeEntryKind.FILE].
 * @property sizeBytes provider-reported size, or `null` when unavailable.
 * @property lastModifiedMillis provider-reported modification time, or `null`.
 */
data class TreeEntry(
    val name: String,
    val documentId: String,
    val kind: TreeEntryKind,
    val sizeBytes: Long? = null,
    val lastModifiedMillis: Long? = null,
)

/**
 * Raw bytes of one ignore file read from a workspace directory.
 *
 * @property name `.gitignore`, `.ignore` or `.git/info/exclude`.
 * @property contents original bytes, passed to the Rust matcher unchanged.
 */
class IgnoreSource(
    val name: String,
    val contents: ByteArray,
)

/**
 * A [TreeEntry] with its ignore decision and workspace-relative path.
 *
 * @property entry the original provider entry.
 * @property ignored `true` when matched by an active ignore source.
 * @property relativePath path from the workspace root using `/` separators.
 */
data class ClassifiedTreeEntry(
    val entry: TreeEntry,
    val ignored: Boolean,
    val relativePath: String,
)

/** Raw listing of one directory plus whether the provider returned more rows. */
data class DirectoryListing(
    val entries: List<TreeEntry>,
    val truncated: Boolean,
)

/** A classified directory listing with its address in the workspace tree. */
data class WorkspaceDirectory(
    val relativePath: String,
    val documentId: String,
    val entries: List<ClassifiedTreeEntry>,
    val truncated: Boolean,
    val depthLimited: Boolean = false,
)

/** Outcome of lazily listing one directory; failures affect only that subtree. */
sealed interface DirectoryListResult {
    /** The directory was listed (possibly partially, see [WorkspaceDirectory.truncated]). */
    data class Success(
        val directory: WorkspaceDirectory,
    ) : DirectoryListResult

    /** The provider could not list the directory or its grant is gone. */
    data class Failure(
        val error: TreeError,
    ) : DirectoryListResult
}

/** Provider/IO failures mapped from SAF queries and document reads. */
sealed class TreeError(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause) {
    /** The provider has no such document/directory. */
    class NotFound(
        cause: Throwable? = null,
    ) : TreeError("workspace directory not found", cause)

    /** The app does not hold a grant for this tree or the provider denied access. */
    class PermissionDenied(
        cause: Throwable? = null,
    ) : TreeError("workspace directory permission denied", cause)

    /** The provider does not support directory listing for this tree. */
    class UnsupportedProvider(
        cause: Throwable? = null,
    ) : TreeError("provider does not support directory listing", cause)

    /** Any other provider or I/O failure. */
    class Io(
        cause: Throwable? = null,
    ) : TreeError("workspace directory listing failed", cause)
}
