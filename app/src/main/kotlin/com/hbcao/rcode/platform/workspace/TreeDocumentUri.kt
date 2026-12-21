package com.hbcao.rcode.platform.workspace

import android.net.Uri
import android.provider.DocumentsContract
import com.hbcao.rcode.platform.document.DocumentKey

/**
 * Builds the document URI of a child inside [tree] using `DocumentsContract`.
 *
 * The resulting URI keeps the tree URI as its prefix so `GrantSource.Tree` can be
 * derived from it; display paths are never used for I/O.
 */
internal fun treeDocumentKey(
    tree: WorkspaceKey,
    documentId: String,
): DocumentKey =
    DocumentKey(
        DocumentsContract
            .buildDocumentUriUsingTree(Uri.parse(tree.treeUri), documentId)
            .toString(),
    )
