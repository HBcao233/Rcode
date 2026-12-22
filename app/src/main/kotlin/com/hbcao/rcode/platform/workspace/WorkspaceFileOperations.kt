package com.hbcao.rcode.platform.workspace

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import com.hbcao.rcode.platform.document.DocumentKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** Typed failures of workspace file mutations; platform exceptions never reach the UI. */
sealed class WorkspaceOperationError(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause) {
    /** The source/target document no longer exists. */
    class NotFound(
        cause: Throwable? = null,
    ) : WorkspaceOperationError("workspace entry not found", cause)

    /** The app has no write grant or the provider denied the operation. */
    class PermissionDenied(
        cause: Throwable? = null,
    ) : WorkspaceOperationError("workspace entry permission denied", cause)

    /** The provider does not implement the requested mutation. */
    class UnsupportedProvider(
        cause: Throwable? = null,
    ) : WorkspaceOperationError("provider does not support this operation", cause)

    /** Any other provider or stream failure. */
    class Io(
        cause: Throwable? = null,
    ) : WorkspaceOperationError("workspace entry operation failed", cause)
}

/**
 * One created, renamed or moved entry returned by a workspace mutation.
 *
 * @property documentId provider document id inside the tree.
 * @property key stable document URI built from the tree and [documentId].
 * @property name display name after the operation.
 * @property kind file or directory.
 */
data class WorkspaceEntryRef(
    val documentId: String,
    val key: DocumentKey,
    val name: String,
    val kind: TreeEntryKind,
)

/** SAF file-tree mutations for one workspace tree. */
interface WorkspaceFileOperations {
    /** Creates an empty file or directory under [parentDocumentId]. */
    suspend fun create(
        tree: WorkspaceKey,
        parentDocumentId: String,
        name: String,
        kind: TreeEntryKind,
    ): WorkspaceEntryRef

    /** Renames a file or directory; falls back to copy plus delete when unsupported. */
    suspend fun rename(
        tree: WorkspaceKey,
        parentDocumentId: String,
        documentId: String,
        currentName: String,
        kind: TreeEntryKind,
        newName: String,
    ): WorkspaceEntryRef

    /** Deletes a file or directory, recursively when a non-empty directory refuses deletion. */
    suspend fun delete(
        tree: WorkspaceKey,
        documentId: String,
        kind: TreeEntryKind,
    )

    /** Copies a file or directory (recursively) to [targetParentDocumentId]. */
    suspend fun copy(
        tree: WorkspaceKey,
        sourceDocumentId: String,
        sourceName: String,
        sourceKind: TreeEntryKind,
        targetParentDocumentId: String,
        targetName: String,
    ): WorkspaceEntryRef

    /** Moves a file or directory, falling back to copy plus delete when unsupported. */
    suspend fun move(
        tree: WorkspaceKey,
        sourceParentDocumentId: String,
        sourceDocumentId: String,
        sourceName: String,
        sourceKind: TreeEntryKind,
        targetParentDocumentId: String,
        targetName: String,
    ): WorkspaceEntryRef

    /** Lists the display names directly under [parentDocumentId]. */
    suspend fun entryNames(
        tree: WorkspaceKey,
        parentDocumentId: String,
    ): Set<String>
}

/** Internal provider seam for workspace mutations; tests replace it with a fake. */
internal interface WorkspaceFileProviderApi {
    fun createDocument(
        treeUri: String,
        parentDocumentId: String,
        mimeType: String,
        displayName: String,
    ): String?

    fun renameDocument(
        treeUri: String,
        documentId: String,
        displayName: String,
    ): String?

    fun deleteDocument(
        treeUri: String,
        documentId: String,
    ): Boolean

    fun moveDocument(
        treeUri: String,
        sourceDocumentId: String,
        sourceParentDocumentId: String,
        targetParentDocumentId: String,
    ): String?

    fun openInput(
        treeUri: String,
        documentId: String,
    ): InputStream?

    fun openOutput(
        treeUri: String,
        documentId: String,
    ): OutputStream?
}

/** [WorkspaceFileProviderApi] backed by `DocumentsContract` and `ContentResolver`. */
internal class ContentResolverFileProviderApi(
    private val resolver: ContentResolver,
) : WorkspaceFileProviderApi {
    override fun createDocument(
        treeUri: String,
        parentDocumentId: String,
        mimeType: String,
        displayName: String,
    ): String? {
        val tree = Uri.parse(treeUri)
        val parent = DocumentsContract.buildDocumentUriUsingTree(tree, parentDocumentId)
        val created = DocumentsContract.createDocument(resolver, parent, mimeType, displayName) ?: return null
        return DocumentsContract.getDocumentId(created)
    }

    override fun renameDocument(
        treeUri: String,
        documentId: String,
        displayName: String,
    ): String? {
        val tree = Uri.parse(treeUri)
        val uri = DocumentsContract.buildDocumentUriUsingTree(tree, documentId)
        val renamed = DocumentsContract.renameDocument(resolver, uri, displayName) ?: return null
        return DocumentsContract.getDocumentId(renamed)
    }

    override fun deleteDocument(
        treeUri: String,
        documentId: String,
    ): Boolean {
        val tree = Uri.parse(treeUri)
        val uri = DocumentsContract.buildDocumentUriUsingTree(tree, documentId)
        return DocumentsContract.deleteDocument(resolver, uri)
    }

    override fun moveDocument(
        treeUri: String,
        sourceDocumentId: String,
        sourceParentDocumentId: String,
        targetParentDocumentId: String,
    ): String? {
        val tree = Uri.parse(treeUri)
        val source = DocumentsContract.buildDocumentUriUsingTree(tree, sourceDocumentId)
        val sourceParent = DocumentsContract.buildDocumentUriUsingTree(tree, sourceParentDocumentId)
        val targetParent = DocumentsContract.buildDocumentUriUsingTree(tree, targetParentDocumentId)
        val moved = DocumentsContract.moveDocument(resolver, source, sourceParent, targetParent) ?: return null
        return DocumentsContract.getDocumentId(moved)
    }

    override fun openInput(
        treeUri: String,
        documentId: String,
    ): InputStream? {
        val tree = Uri.parse(treeUri)
        val uri = DocumentsContract.buildDocumentUriUsingTree(tree, documentId)
        return resolver.openInputStream(uri)
    }

    override fun openOutput(
        treeUri: String,
        documentId: String,
    ): OutputStream? {
        val tree = Uri.parse(treeUri)
        val uri = DocumentsContract.buildDocumentUriUsingTree(tree, documentId)
        return resolver.openOutputStream(uri, "wt")
    }
}

/**
 * SAF-backed [WorkspaceFileOperations].
 *
 * All provider and stream work runs on [ioDispatcher]. Unsupported rename/move/delete
 * capabilities degrade to streaming copy plus recursive delete while preserving the
 * source until the replacement exists; half-created targets are cleaned up on failure
 * or cancellation.
 */
class ContentResolverWorkspaceFileOperations internal constructor(
    private val api: WorkspaceFileProviderApi,
    private val lister: DirectoryLister,
    private val ioDispatcher: CoroutineDispatcher,
    private val documentKeyFor: (WorkspaceKey, String) -> DocumentKey = ::treeDocumentKey,
    private val logger: WorkspaceLogger = { _, _ -> },
    private val maxDepth: Int = MAX_TREE_DEPTH,
    private val maxEntries: Int = MAX_TOTAL_TREE_ENTRIES,
) : WorkspaceFileOperations {
    constructor(
        resolver: ContentResolver,
        lister: DirectoryLister =
            ContentResolverDirectoryLister(resolver, Dispatchers.IO),
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
        logger: WorkspaceLogger = { _, _ -> },
    ) : this(
        api = ContentResolverFileProviderApi(resolver),
        lister = lister,
        ioDispatcher = ioDispatcher,
        logger = logger,
    )

    override suspend fun create(
        tree: WorkspaceKey,
        parentDocumentId: String,
        name: String,
        kind: TreeEntryKind,
    ): WorkspaceEntryRef =
        withContext(ioDispatcher) {
            currentCoroutineContext().ensureActive()
            val mime =
                if (kind == TreeEntryKind.DIRECTORY) {
                    DocumentsContract.Document.MIME_TYPE_DIR
                } else {
                    DEFAULT_FILE_MIME
                }
            val id =
                callProvider("create $name") {
                    api.createDocument(tree.treeUri, parentDocumentId, mime, name)
                } ?: throw WorkspaceOperationError.UnsupportedProvider()
            WorkspaceEntryRef(id, documentKeyFor(tree, id), name, kind)
        }

    override suspend fun rename(
        tree: WorkspaceKey,
        parentDocumentId: String,
        documentId: String,
        currentName: String,
        kind: TreeEntryKind,
        newName: String,
    ): WorkspaceEntryRef =
        withContext(ioDispatcher) {
            currentCoroutineContext().ensureActive()
            val renamedId =
                tryRename(
                    tree = tree,
                    documentId = documentId,
                    newName = newName,
                )
            if (renamedId != null) {
                return@withContext WorkspaceEntryRef(
                    documentId = renamedId,
                    key = documentKeyFor(tree, renamedId),
                    name = newName,
                    kind = kind,
                )
            }
            val copied =
                copyInternal(
                    tree = tree,
                    sourceDocumentId = documentId,
                    sourceName = currentName,
                    sourceKind = kind,
                    targetParentDocumentId = parentDocumentId,
                    targetName = newName,
                    depth = 0,
                    counter = CopyCounter(),
                )
            deleteOriginalAfterCopy(tree, documentId, kind)
            WorkspaceEntryRef(copied, documentKeyFor(tree, copied), newName, kind)
        }

    override suspend fun delete(
        tree: WorkspaceKey,
        documentId: String,
        kind: TreeEntryKind,
    ) {
        withContext(ioDispatcher) {
            currentCoroutineContext().ensureActive()
            deleteInternal(tree, documentId, kind, deleteCounter = DeleteCounter())
        }
    }

    override suspend fun copy(
        tree: WorkspaceKey,
        sourceDocumentId: String,
        sourceName: String,
        sourceKind: TreeEntryKind,
        targetParentDocumentId: String,
        targetName: String,
    ): WorkspaceEntryRef =
        withContext(ioDispatcher) {
            currentCoroutineContext().ensureActive()
            val id =
                copyInternal(
                    tree = tree,
                    sourceDocumentId = sourceDocumentId,
                    sourceName = sourceName,
                    sourceKind = sourceKind,
                    targetParentDocumentId = targetParentDocumentId,
                    targetName = targetName,
                    depth = 0,
                    counter = CopyCounter(),
                )
            WorkspaceEntryRef(id, documentKeyFor(tree, id), targetName, sourceKind)
        }

    override suspend fun move(
        tree: WorkspaceKey,
        sourceParentDocumentId: String,
        sourceDocumentId: String,
        sourceName: String,
        sourceKind: TreeEntryKind,
        targetParentDocumentId: String,
        targetName: String,
    ): WorkspaceEntryRef =
        withContext(ioDispatcher) {
            currentCoroutineContext().ensureActive()
            if (sourceParentDocumentId == targetParentDocumentId && sourceName == targetName) {
                return@withContext WorkspaceEntryRef(
                    documentId = sourceDocumentId,
                    key = documentKeyFor(tree, sourceDocumentId),
                    name = targetName,
                    kind = sourceKind,
                )
            }
            if (sourceName == targetName) {
                val movedId =
                    tryMove(
                        tree = tree,
                        sourceDocumentId = sourceDocumentId,
                        sourceParentDocumentId = sourceParentDocumentId,
                        targetParentDocumentId = targetParentDocumentId,
                    )
                if (movedId != null) {
                    return@withContext WorkspaceEntryRef(
                        documentId = movedId,
                        key = documentKeyFor(tree, movedId),
                        name = targetName,
                        kind = sourceKind,
                    )
                }
            }
            val copied =
                copyInternal(
                    tree = tree,
                    sourceDocumentId = sourceDocumentId,
                    sourceName = sourceName,
                    sourceKind = sourceKind,
                    targetParentDocumentId = targetParentDocumentId,
                    targetName = targetName,
                    depth = 0,
                    counter = CopyCounter(),
                )
            deleteOriginalAfterCopy(tree, sourceDocumentId, sourceKind)
            WorkspaceEntryRef(copied, documentKeyFor(tree, copied), targetName, sourceKind)
        }

    override suspend fun entryNames(
        tree: WorkspaceKey,
        parentDocumentId: String,
    ): Set<String> =
        withContext(ioDispatcher) {
            currentCoroutineContext().ensureActive()
            val listing =
                try {
                    lister.list(tree, parentDocumentId)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    throw mapOperationException(e, logger)
                }
            listing.entries.mapTo(mutableSetOf()) { it.name }
        }

    private suspend fun tryRename(
        tree: WorkspaceKey,
        documentId: String,
        newName: String,
    ): String? =
        try {
            api.renameDocument(tree.treeUri, documentId, newName)
        } catch (e: CancellationException) {
            throw e
        } catch (e: UnsupportedOperationException) {
            null
        } catch (e: IllegalArgumentException) {
            null
        } catch (e: Exception) {
            throw mapOperationException(e, logger)
        }

    private suspend fun tryMove(
        tree: WorkspaceKey,
        sourceDocumentId: String,
        sourceParentDocumentId: String,
        targetParentDocumentId: String,
    ): String? =
        try {
            api.moveDocument(
                tree.treeUri,
                sourceDocumentId,
                sourceParentDocumentId,
                targetParentDocumentId,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: UnsupportedOperationException) {
            null
        } catch (e: IllegalArgumentException) {
            null
        } catch (e: Exception) {
            throw mapOperationException(e, logger)
        }

    private suspend fun copyInternal(
        tree: WorkspaceKey,
        sourceDocumentId: String,
        sourceName: String,
        sourceKind: TreeEntryKind,
        targetParentDocumentId: String,
        targetName: String,
        depth: Int,
        counter: CopyCounter,
    ): String {
        currentCoroutineContext().ensureActive()
        if (depth > maxDepth) {
            logger("workspace: copy depth limit $maxDepth reached at $sourceName", null)
            throw WorkspaceOperationError.Io()
        }
        counter.entries += 1
        if (counter.entries > maxEntries) {
            logger("workspace: copy entry limit $maxEntries reached", null)
            throw WorkspaceOperationError.Io()
        }
        val mime =
            if (sourceKind == TreeEntryKind.DIRECTORY) {
                DocumentsContract.Document.MIME_TYPE_DIR
            } else {
                DEFAULT_FILE_MIME
            }
        val createdId =
            callProvider("copy $sourceName") {
                api.createDocument(tree.treeUri, targetParentDocumentId, mime, targetName)
            } ?: throw WorkspaceOperationError.UnsupportedProvider()
        try {
            if (sourceKind == TreeEntryKind.DIRECTORY) {
                val listing =
                    try {
                        lister.list(tree, sourceDocumentId)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        throw mapOperationException(e, logger)
                    }
                for (entry in listing.entries) {
                    copyInternal(
                        tree = tree,
                        sourceDocumentId = entry.documentId,
                        sourceName = entry.name,
                        sourceKind = entry.kind,
                        targetParentDocumentId = createdId,
                        targetName = entry.name,
                        depth = depth + 1,
                        counter = counter,
                    )
                }
            } else {
                copyBytes(tree, sourceDocumentId, createdId)
            }
        } catch (e: CancellationException) {
            cleanupCreated(tree, createdId, sourceKind, depth)
            throw e
        } catch (e: Exception) {
            cleanupCreated(tree, createdId, sourceKind, depth)
            throw e
        }
        return createdId
    }

    private suspend fun copyBytes(
        tree: WorkspaceKey,
        sourceDocumentId: String,
        targetDocumentId: String,
    ) {
        val input =
            try {
                api.openInput(tree.treeUri, sourceDocumentId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                throw mapOperationException(e, logger)
            } ?: throw WorkspaceOperationError.NotFound()
        val output =
            try {
                api.openOutput(tree.treeUri, targetDocumentId)
            } catch (e: CancellationException) {
                input.closeQuietly()
                throw e
            } catch (e: Exception) {
                input.closeQuietly()
                throw mapOperationException(e, logger)
            } ?: run {
                input.closeQuietly()
                throw WorkspaceOperationError.Io()
            }
        try {
            input.use { source ->
                output.use { target ->
                    val buffer = ByteArray(COPY_BUFFER_BYTES)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read =
                            try {
                                source.read(buffer)
                            } catch (e: IOException) {
                                throw WorkspaceOperationError.Io(e)
                            }
                        if (read < 0) break
                        if (read > 0) {
                            try {
                                target.write(buffer, 0, read)
                            } catch (e: IOException) {
                                throw WorkspaceOperationError.Io(e)
                            }
                        }
                    }
                    try {
                        target.flush()
                    } catch (e: IOException) {
                        throw WorkspaceOperationError.Io(e)
                    }
                }
            }
        } catch (e: WorkspaceOperationError) {
            throw e
        } catch (e: IllegalArgumentException) {
            throw WorkspaceOperationError.Io(e)
        }
    }

    private suspend fun deleteInternal(
        tree: WorkspaceKey,
        documentId: String,
        kind: TreeEntryKind,
        deleteCounter: DeleteCounter,
    ) {
        currentCoroutineContext().ensureActive()
        deleteCounter.entries += 1
        if (deleteCounter.entries > maxEntries) {
            logger("workspace: delete entry limit $maxEntries reached", null)
            throw WorkspaceOperationError.Io()
        }
        if (kind == TreeEntryKind.FILE) {
            val deleted = callDelete(tree, documentId)
            if (!deleted) throw WorkspaceOperationError.Io()
            return
        }
        var deletedDirectly = false
        var unsupported = false
        try {
            deletedDirectly = api.deleteDocument(tree.treeUri, documentId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: UnsupportedOperationException) {
            unsupported = true
        } catch (e: IllegalArgumentException) {
            unsupported = true
        } catch (e: Exception) {
            throw mapOperationException(e, logger)
        }
        if (deletedDirectly) return
        if (!unsupported) {
            logger("workspace: directory delete refused, deleting children first", null)
        }
        val listing =
            try {
                lister.list(tree, documentId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                throw mapOperationException(e, logger)
            }
        for (entry in listing.entries) {
            deleteInternal(tree, entry.documentId, entry.kind, deleteCounter)
        }
        val deleted = callDelete(tree, documentId)
        if (!deleted) throw WorkspaceOperationError.Io()
    }

    private suspend fun callDelete(
        tree: WorkspaceKey,
        documentId: String,
    ): Boolean =
        try {
            api.deleteDocument(tree.treeUri, documentId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw mapOperationException(e, logger)
        }

    private suspend fun deleteOriginalAfterCopy(
        tree: WorkspaceKey,
        documentId: String,
        kind: TreeEntryKind,
    ) {
        try {
            withContext(NonCancellable) {
                deleteInternal(tree, documentId, kind, DeleteCounter())
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger("workspace: copy succeeded but deleting the original failed", e)
            throw WorkspaceOperationError.Io(e)
        }
    }

    private suspend fun cleanupCreated(
        tree: WorkspaceKey,
        documentId: String,
        kind: TreeEntryKind,
        depth: Int,
    ) {
        withContext(NonCancellable) {
            try {
                if (kind == TreeEntryKind.DIRECTORY && depth <= maxDepth) {
                    val listing =
                        try {
                            lister.list(tree, documentId)
                        } catch (e: Exception) {
                            null
                        }
                    if (listing != null) {
                        for (entry in listing.entries) {
                            cleanupCreated(tree, entry.documentId, entry.kind, depth + 1)
                        }
                    }
                }
                api.deleteDocument(tree.treeUri, documentId)
            } catch (e: Exception) {
                logger("workspace: cleaning up partial copy $documentId failed", e)
            }
        }
    }

    private suspend fun <T> callProvider(
        action: String,
        block: () -> T?,
    ): T? =
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger("workspace: $action failed", e)
            throw mapOperationException(e, logger)
        }

    private class CopyCounter {
        var entries: Int = 0
    }

    private class DeleteCounter {
        var entries: Int = 0
    }

    private companion object {
        const val DEFAULT_FILE_MIME = "text/plain"
        const val COPY_BUFFER_BYTES = 64 * 1024
    }
}

private fun InputStream.closeQuietly() {
    try {
        close()
    } catch (_: Exception) {
    }
}

/** Maps provider/stream exceptions to the four typed operation failures. */
internal fun mapOperationException(
    error: Throwable,
    logger: WorkspaceLogger = { _, _ -> },
): WorkspaceOperationError {
    if (error is WorkspaceOperationError) return error
    if (error is TreeError) {
        return when (error) {
            is TreeError.NotFound -> WorkspaceOperationError.NotFound(error)
            is TreeError.PermissionDenied -> WorkspaceOperationError.PermissionDenied(error)
            is TreeError.UnsupportedProvider -> WorkspaceOperationError.UnsupportedProvider(error)
            is TreeError.Io -> WorkspaceOperationError.Io(error)
        }
    }
    val mapped =
        when (error) {
            is FileNotFoundException -> WorkspaceOperationError.NotFound(error)
            is SecurityException -> WorkspaceOperationError.PermissionDenied(error)
            is UnsupportedOperationException, is IllegalArgumentException ->
                WorkspaceOperationError.UnsupportedProvider(error)
            else -> WorkspaceOperationError.Io(error)
        }
    logger("workspace: file operation failed (${mapped.message})", error)
    return mapped
}
