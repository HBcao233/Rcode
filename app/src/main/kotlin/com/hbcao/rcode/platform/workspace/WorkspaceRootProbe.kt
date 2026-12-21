package com.hbcao.rcode.platform.workspace

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import java.io.FileNotFoundException

/** Performs the one root-listing query used to validate a workspace tree. */
interface WorkspaceRootProbe {
    /**
     * Confirms that [key] can be listed by the provider.
     *
     * Implementations perform one binder query and close the cursor immediately; they
     * must not enumerate children. Callers invoke this off the main thread.
     */
    fun probe(key: WorkspaceKey): RootCheck
}

/** Production [WorkspaceRootProbe] over `DocumentsContract` and `ContentResolver`. */
internal class ContentResolverWorkspaceRootProbe(
    private val resolver: ContentResolver,
    private val logger: (String, Throwable?) -> Unit = { _, _ -> },
) : WorkspaceRootProbe {
    override fun probe(key: WorkspaceKey): RootCheck {
        val uri = Uri.parse(key.treeUri)
        val treeDocumentId =
            try {
                DocumentsContract.getTreeDocumentId(uri)
            } catch (e: IllegalArgumentException) {
                logger("workspace: not a tree URI: ${key.treeUri}", e)
                return RootCheck(failure = WorkspaceFailure.UnsupportedProvider)
            }
        val childrenUri =
            try {
                DocumentsContract.buildChildDocumentsUriUsingTree(uri, treeDocumentId)
            } catch (e: IllegalArgumentException) {
                logger("workspace: cannot build children URI for ${key.treeUri}", e)
                return RootCheck(failure = WorkspaceFailure.UnsupportedProvider)
            }
        return try {
            val cursor =
                resolver.query(
                    childrenUri,
                    arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID),
                    null,
                    null,
                    null,
                )
            if (cursor == null) {
                RootCheck(failure = WorkspaceFailure.Io)
            } else {
                cursor.use { it.moveToFirst() }
                val name = workspaceDisplayName(treeDocumentId, key.treeUri)
                RootCheck(displayName = name)
            }
        } catch (e: FileNotFoundException) {
            RootCheck(failure = WorkspaceFailure.RootNotFound)
        } catch (e: SecurityException) {
            RootCheck(failure = WorkspaceFailure.PermissionDenied)
        } catch (e: IllegalArgumentException) {
            logger("workspace: provider rejected root query for ${key.treeUri}", e)
            RootCheck(failure = WorkspaceFailure.UnsupportedProvider)
        } catch (e: UnsupportedOperationException) {
            logger("workspace: provider does not support listing for ${key.treeUri}", e)
            RootCheck(failure = WorkspaceFailure.UnsupportedProvider)
        } catch (e: Exception) {
            logger("workspace: root query for ${key.treeUri} failed", e)
            RootCheck(failure = WorkspaceFailure.Io)
        }
    }
}

/**
 * Best-effort display name of a tree root.
 *
 * External-storage tree ids look like `primary:Projects/app`; the last path segment is
 * the folder name. Other providers keep their decoded last segment, falling back to the
 * URI itself when it has no usable segment.
 */
internal fun workspaceDisplayName(
    treeDocumentId: String,
    treeUri: String,
): String {
    val decodedId = (runCatching { Uri.decode(treeDocumentId) }.getOrNull() ?: treeDocumentId)
    val path = decodedId.substringAfter(':', decodedId).trimEnd('/')
    val fromId = path.substringAfterLast('/').trim()
    if (fromId.isNotEmpty()) return fromId
    val decodedUri = (runCatching { Uri.decode(treeUri) }.getOrNull() ?: treeUri).trimEnd('/')
    return decodedUri.substringAfterLast('/').ifEmpty { treeUri }
}
