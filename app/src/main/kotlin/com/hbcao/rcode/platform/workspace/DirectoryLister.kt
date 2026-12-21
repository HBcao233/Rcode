package com.hbcao.rcode.platform.workspace

import android.content.ContentResolver
import android.database.Cursor
import android.net.Uri
import android.provider.DocumentsContract
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.FileNotFoundException
import java.io.InputStream

/** Column projection used when listing one SAF child directory. */
internal val DIRECTORY_PROJECTION: Array<String> =
    arrayOf(
        DocumentsContract.Document.COLUMN_DOCUMENT_ID,
        DocumentsContract.Document.COLUMN_DISPLAY_NAME,
        DocumentsContract.Document.COLUMN_MIME_TYPE,
        DocumentsContract.Document.COLUMN_SIZE,
        DocumentsContract.Document.COLUMN_LAST_MODIFIED,
    )

/** Lists one child directory of a SAF tree. */
interface DirectoryLister {
    /**
     * Queries the direct children of [directoryDocumentId] in [tree].
     *
     * Production implementations run the query only on the injected IO dispatcher
     * and cancel at directory granularity. Provider failures are thrown as [TreeError].
     */
    @Throws(TreeError::class)
    suspend fun list(
        tree: WorkspaceKey,
        directoryDocumentId: String,
    ): DirectoryListing
}

/** Reads the raw bytes of one document inside a SAF tree, bounded by [maxBytes]. */
interface WorkspaceDocumentReader {
    /**
     * Reads at most [maxBytes] bytes of [documentDocumentId].
     *
     * Returns `null` when the document is missing, unreadable, or larger than
     * [maxBytes]; cancellation propagates. Used for optional ignore files, so
     * failures never abort a directory listing.
     */
    suspend fun read(
        tree: WorkspaceKey,
        documentDocumentId: String,
        maxBytes: Int,
    ): ByteArray?
}

/** Internal cursor seam so projection/row mapping can be tested without a device. */
internal interface DirectoryCursor {
    fun moveToNext(): Boolean

    fun columnIndex(column: String): Int

    fun stringOrNull(index: Int): String?

    fun longOrNull(index: Int): Long?

    fun close()
}

/**
 * Production [DirectoryLister] backed by `DocumentsContract` and `ContentResolver`.
 *
 * The adapter only wraps the cursor; testing uses a fake [DirectoryLister], while
 * this class's projection mapping and error mapping are covered through the
 * internal cursor/query seam.
 */
class ContentResolverDirectoryLister internal constructor(
    private val ioDispatcher: CoroutineDispatcher,
    private val openCursor: (treeUri: String, directoryDocumentId: String) -> DirectoryCursor?,
    private val logger: WorkspaceLogger = { _, _ -> },
    private val maxEntries: Int = MAX_DIRECTORY_ENTRIES,
) : DirectoryLister {
    constructor(
        resolver: ContentResolver,
        ioDispatcher: CoroutineDispatcher,
        logger: WorkspaceLogger = { _, _ -> },
    ) : this(
        ioDispatcher = ioDispatcher,
        openCursor = { treeUri, directoryDocumentId ->
            val tree = Uri.parse(treeUri)
            val childrenUri =
                DocumentsContract.buildChildDocumentsUriUsingTree(tree, directoryDocumentId)
            resolver.query(childrenUri, DIRECTORY_PROJECTION, null, null, null)?.let(::AndroidDirectoryCursor)
        },
        logger = logger,
    )

    override suspend fun list(
        tree: WorkspaceKey,
        directoryDocumentId: String,
    ): DirectoryListing =
        withContext(ioDispatcher) {
            currentCoroutineContext().ensureActive()
            val cursor =
                try {
                    openCursor(tree.treeUri, directoryDocumentId)
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    throw mapTreeException(error, logger)
                } ?: throw TreeError.Io()
            try {
                readDirectoryListing(cursor, maxEntries, logger)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                throw mapTreeException(error, logger)
            } finally {
                try {
                    cursor.close()
                } catch (error: Exception) {
                    logger("workspace: closing directory cursor failed", error)
                }
            }
        }
}

/**
 * Production [WorkspaceDocumentReader] for ignore files inside a SAF tree.
 *
 * Reads stream bytes incrementally, stopping as soon as [maxBytes] is exceeded so a
 * huge file never loads into memory. All resolver/open work runs on the injected IO
 * dispatcher.
 */
class ContentResolverWorkspaceDocumentReader internal constructor(
    private val ioDispatcher: CoroutineDispatcher,
    private val openStream: (treeUri: String, documentDocumentId: String) -> InputStream?,
    private val logger: WorkspaceLogger = { _, _ -> },
) : WorkspaceDocumentReader {
    constructor(
        resolver: ContentResolver,
        ioDispatcher: CoroutineDispatcher,
        logger: WorkspaceLogger = { _, _ -> },
    ) : this(
        ioDispatcher = ioDispatcher,
        openStream = { treeUri, documentDocumentId ->
            val tree = Uri.parse(treeUri)
            val uri = DocumentsContract.buildDocumentUriUsingTree(tree, documentDocumentId)
            resolver.openInputStream(uri)
        },
        logger = logger,
    )

    override suspend fun read(
        tree: WorkspaceKey,
        documentDocumentId: String,
        maxBytes: Int,
    ): ByteArray? {
        if (maxBytes < 0) return null
        return withContext(ioDispatcher) {
            currentCoroutineContext().ensureActive()
            try {
                val stream = openStream(tree.treeUri, documentDocumentId) ?: return@withContext null
                stream.use { input ->
                    val output = ByteArrayOutputStream(minOf(maxBytes + 1, BUFFER_BYTES))
                    val buffer = ByteArray(BUFFER_BYTES)
                    var total = 0
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        if (total + read > maxBytes) {
                            logger("workspace: ignore file exceeds $maxBytes bytes", null)
                            return@withContext null
                        }
                        output.write(buffer, 0, read)
                        total += read
                    }
                    output.toByteArray()
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                logger("workspace: reading document $documentDocumentId failed", error)
                null
            }
        }
    }

    private companion object {
        const val BUFFER_BYTES = 8 * 1024
    }
}

private class AndroidDirectoryCursor(
    private val cursor: Cursor,
) : DirectoryCursor {
    override fun moveToNext(): Boolean = cursor.moveToNext()

    override fun columnIndex(column: String): Int = cursor.getColumnIndex(column)

    override fun stringOrNull(index: Int): String? = if (index < 0 || cursor.isNull(index)) null else cursor.getString(index)

    override fun longOrNull(index: Int): Long? = if (index < 0 || cursor.isNull(index)) null else cursor.getLong(index)

    override fun close() {
        cursor.close()
    }
}

/** Maps provider exceptions to the four [TreeError] kinds. */
internal fun mapTreeException(
    error: Throwable,
    logger: WorkspaceLogger = { _, _ -> },
): TreeError {
    if (error is TreeError) return error
    val mapped =
        when (error) {
            is FileNotFoundException -> TreeError.NotFound(error)
            is SecurityException -> TreeError.PermissionDenied(error)
            is IllegalArgumentException, is UnsupportedOperationException ->
                TreeError.UnsupportedProvider(error)
            else -> TreeError.Io(error)
        }
    logger("workspace: provider query failed (${mapped.message})", error)
    return mapped
}

/**
 * Converts cursor rows into [TreeEntry] values, enforcing the per-directory cap.
 *
 * Missing projections are read as `null`; a missing document id skips the row, a
 * missing display name falls back to the document id's last segment, and a missing
 * MIME type counts as a file.
 */
internal fun readDirectoryListing(
    cursor: DirectoryCursor,
    maxEntries: Int = MAX_DIRECTORY_ENTRIES,
    logger: WorkspaceLogger = { _, _ -> },
): DirectoryListing {
    val idIndex = cursor.columnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
    val nameIndex = cursor.columnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
    val mimeIndex = cursor.columnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
    val sizeIndex = cursor.columnIndex(DocumentsContract.Document.COLUMN_SIZE)
    val modifiedIndex = cursor.columnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
    val entries = ArrayList<TreeEntry>(minOf(maxEntries, INITIAL_CAPACITY))
    var truncated = false
    while (cursor.moveToNext()) {
        if (entries.size >= maxEntries) {
            truncated = true
            break
        }
        val documentId = cursor.stringAt(idIndex)?.takeIf { it.isNotEmpty() }
        if (documentId == null) {
            logger("workspace: skipping directory row without document id", null)
            continue
        }
        val displayName =
            cursor.stringAt(nameIndex)?.takeIf { it.isNotEmpty() }
                ?: fallbackEntryName(documentId)
        val mimeType = cursor.stringAt(mimeIndex)
        val kind =
            if (mimeType == DocumentsContract.Document.MIME_TYPE_DIR) {
                TreeEntryKind.DIRECTORY
            } else {
                TreeEntryKind.FILE
            }
        val size = cursor.longAt(sizeIndex)?.takeIf { it >= 0L }
        val modified = cursor.longAt(modifiedIndex)
        entries +=
            TreeEntry(
                name = displayName,
                documentId = documentId,
                kind = kind,
                sizeBytes = size,
                lastModifiedMillis = modified,
            )
    }
    return DirectoryListing(entries = entries, truncated = truncated)
}

private fun DirectoryCursor.stringAt(index: Int): String? = if (index < 0) null else stringOrNull(index)

private fun DirectoryCursor.longAt(index: Int): Long? = if (index < 0) null else longOrNull(index)

/** Best-effort entry name when the provider omits `DISPLAY_NAME`. */
internal fun fallbackEntryName(documentId: String): String {
    val decoded = (runCatching { Uri.decode(documentId) }.getOrNull() ?: documentId).trimEnd('/')
    val afterVolume = decoded.substringAfterLast(':')
    val segment = afterVolume.substringAfterLast('/').trim()
    return segment.ifEmpty { decoded.ifEmpty { documentId } }
}

private const val INITIAL_CAPACITY = 256
