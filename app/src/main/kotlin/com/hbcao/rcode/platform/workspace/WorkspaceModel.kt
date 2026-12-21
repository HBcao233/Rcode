package com.hbcao.rcode.platform.workspace

import com.hbcao.rcode.platform.document.DocumentKey
import com.hbcao.rcode.platform.document.GrantSource

/** Maximum number of persisted tree grants kept at the same time. */
internal const val MAX_RETAINED_TREE_GRANTS: Int = 4

/**
 * Opaque identifier of a SAF directory tree.
 *
 * A tree URI names a directory that can be listed (`.../tree/<id>`), while a
 * [DocumentKey] names a document that can be read or written. They are distinct types
 * so a document URI can never be passed where a tree URI is required (or vice versa)
 * without an explicit conversion at the SAF boundary.
 */
@JvmInline
value class WorkspaceKey(
    val treeUri: String,
)

/**
 * The one current workspace of the app.
 *
 * `addedAtMillis` is the time the workspace was first accepted; it orders retained old
 * tree grants when the four-grant limit needs to release the oldest unreferenced one.
 */
data class WorkspaceState(
    val key: WorkspaceKey,
    val displayName: String,
    val canWrite: Boolean,
    val addedAtMillis: Long,
)

/** Why a workspace cannot currently be listed or written. */
enum class WorkspaceFailure {
    /** The persisted tree grant is gone or only read was refused. */
    PermissionDenied,

    /** The root directory no longer exists (deleted, moved or offline). */
    RootNotFound,

    /** The provider does not support directory listing. */
    UnsupportedProvider,

    /** Any other provider/IO failure; details stay in logcat. */
    Io,

    /** Local storage or another internal failure. */
    Internal,
}

/**
 * Result of the one-shot root check a new or restored workspace performs.
 *
 * `failure == null` means the root directory answered a list query; `displayName` is
 * the best-effort name shown for the workspace. No child entries are read.
 */
data class RootCheck(
    val displayName: String = "",
    val failure: WorkspaceFailure? = null,
) {
    val ok: Boolean get() = failure == null
}

/**
 * `true` when [documentUri] is the tree URI itself or a document inside that tree.
 *
 * Document URIs built with `DocumentsContract.buildDocumentUriUsingTree` keep the tree
 * URI verbatim as a prefix followed by `/document/...`; this is why the grant of the
 * root tree covers every descendant without a per-document grant.
 */
internal fun WorkspaceKey.containsDocument(documentUri: String): Boolean {
    val base = treeUri.trimEnd('/')
    if (base.isEmpty()) return false
    return documentUri == base || documentUri.startsWith("$base/")
}

/**
 * Extracts the tree URI from a document URI created inside a tree, or `null` for a
 * single-file URI.
 *
 * A tree document URI has the shape
 * `content://<authority>/tree/<treeDocId>/document/<docId>`. The workspace identity is
 * the prefix up to the document segment, which is what the persisted grid grant names.
 */
internal fun treeKeyOf(key: DocumentKey): WorkspaceKey? {
    val uri = key.uri
    val marker = "/tree/"
    val markerIndex = uri.indexOf(marker)
    if (markerIndex < 0) return null
    val idStart = markerIndex + marker.length
    val separator = uri.indexOf('/', idStart)
    if (separator <= idStart) return null
    if (!uri.startsWith("document/", separator + 1)) return null
    return WorkspaceKey(uri.substring(0, separator))
}

/** The grant source a document URI needs: tree inheritance or a single-file grant. */
internal fun grantSourceFor(key: DocumentKey): GrantSource = treeKeyOf(key)?.let { GrantSource.Tree(it) } ?: GrantSource.SingleFile
