package com.hbcao.rcode.platform.document

import android.content.ContentResolver
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.util.Log
import com.hbcao.rcode.platform.workspace.treeKeyOf
import kotlinx.coroutines.CancellationException
import java.io.ByteArrayOutputStream
import java.io.FileNotFoundException
import java.io.IOException

/** Wraps a URI returned by the SAF picker into a [DocumentKey]. */
fun Uri.toDocumentKey(): DocumentKey = DocumentKey(toString())

/** Volume prefix of the primary external storage in a documents-provider id. */
private const val PRIMARY_VOLUME = "primary"

private const val LOG_TAG = "rcode-document"

/** Removable-volume id in a documents-provider id, e.g. `1A2B-3C4D`. */
private val VOLUME_ID = Regex("\\A[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}\\z")

/**
 * Best-effort human-readable location for [uri], used as the header subtitle.
 *
 * `file://` URIs give the file path. Documents-provider URIs from the external-storage
 * provider give `<volume root>/<document path>`: the primary volume maps to
 * [primaryRoot] and a removable one to `/storage/<volume id>`. Other providers (and
 * document ids that cannot be mapped) keep the decoded URI, which is the only stable
 * address they expose.
 *
 * The result can be long; the UI front-ellipsizes it (`TextOverflow.StartEllipsis`).
 */
@Suppress("DEPRECATION") // Environment.getExternalStorageDirectory still names the primary volume.
internal fun documentPath(
    uri: Uri,
    primaryRoot: String = Environment.getExternalStorageDirectory().absolutePath,
): String {
    if (uri.scheme == ContentResolver.SCHEME_FILE) return uri.path ?: uri.toString()
    if (uri.scheme != ContentResolver.SCHEME_CONTENT) return uri.toString()

    val documentId =
        try {
            DocumentsContract.getDocumentId(uri)
        } catch (e: IllegalArgumentException) {
            // Not a documents-provider URI (downloads, third-party providers, ...).
            null
        } ?: return Uri.decode(uri.toString())
    val separator = documentId.indexOf(':')
    if (separator <= 0) return Uri.decode(uri.toString())
    val volume = documentId.substring(0, separator)
    val relative = documentId.substring(separator + 1)
    val root =
        when {
            volume == PRIMARY_VOLUME -> primaryRoot
            VOLUME_ID.matches(volume) -> "/storage/$volume"
            else -> return Uri.decode(uri.toString())
        }
    return if (relative.isEmpty()) root else "$root/$relative"
}

/**
 * Production [DocumentIo] backed by [ContentResolver].
 *
 * Reads at most [sizeLimitBytes] into one `ByteArray` (on a single
 * `Vec<u8>` across the FFI, and caps it at 64 MiB), resolves its write access from
 * the grant source, and exposes the same URI as a [SavableDocument] so can save in
 * place. A standalone document takes and releases its own persisted grant; a document
 * inside a tree inherits the tree root's prefix grant and never takes or releases a
 * per-document grant.
 *
 * The picker must request `FLAG_GRANT_READ_URI_PERMISSION or
 * FLAG_GRANT_WRITE_URI_PERMISSION` (see `MainScreen`); a provider that grants read
 * only still opens, with [ReadDocument.canWrite] `false`.
 *
 * The single-document grant is taken **before** the bytes are read and verified in
 * `persistedUriPermissions` ([PersistedGrantPolicy]), so a provider that refuses a
 * persistent grant is reported instead of being mistaken for a read-only one. This class
 * never releases a grant on its own: the caller owns its lifetime ([release]) because only
 * it knows whether another tab still needs the same URI.
 */
class ContentResolverDocumentIo internal constructor(
    private val resolver: ContentResolver,
    private val sizeLimitBytes: Long,
    private val grants: UriGrantApi,
) : DocumentIo {
    constructor(
        resolver: ContentResolver,
        sizeLimitBytes: Long = DEFAULT_SIZE_LIMIT_BYTES,
    ) : this(resolver, sizeLimitBytes, ResolverGrantApi(resolver))

    private val grantPolicy =
        DocumentGrantPolicy(grants) { message, error ->
            if (error != null) Log.w(LOG_TAG, message, error) else Log.i(LOG_TAG, message)
        }

    override suspend fun open(key: DocumentKey): ReadDocument = open(key, sourceFor(key))

    override suspend fun open(
        key: DocumentKey,
        source: GrantSource,
    ): ReadDocument {
        val uri = Uri.parse(key.uri)
        // persist the picker's grant before reading, not after. The read is the
        // part that can fail (size limit, provider hiccup) and it must not be the reason
        // a grant the next process needs was never taken. A failed read leaves the grant
        // to the caller, which knows whether a tab still holds the URI. A tree document
        // inherits its tree root's grant and never takes a per-document grant.
        val canWrite = grantPolicy.canWriteFor(key, source)
        val metadata = queryMetadata(uri)
        val bytes = readCapped(uri, metadata?.size)
        return ReadDocument(
            key = key,
            displayName = displayName(uri),
            path = documentPath(uri),
            bytes = bytes,
            canWrite = canWrite,
            savable = ContentResolverDocument(resolver, uri),
            baseline = DocumentBaseline.fromBytes(bytes, metadata?.lastModifiedMillis),
        )
    }

    /**
     * The created document is adopted, not read.
     *
     * `ACTION_CREATE_DOCUMENT` grants read/write for the result; persisting it here
     * keeps the save-as target usable after the process restarts. Providers that
     * refuse a persistent grant fall back to read-only exactly like [open] does.
     */
    override suspend fun adopt(key: DocumentKey): WritableDocument = adopt(key, sourceFor(key))

    override suspend fun adopt(
        key: DocumentKey,
        source: GrantSource,
    ): WritableDocument {
        val uri = Uri.parse(key.uri)
        val canWrite = grantPolicy.canWriteFor(key, source)
        return WritableDocument(
            key = key,
            displayName = displayName(uri),
            path = documentPath(uri),
            canWrite = canWrite,
            savable = ContentResolverDocument(resolver, uri),
        )
    }

    /**
     * Drops the persisted grant of [key]; a no-op when there is none or when [key] is a
     * document inside a tree (the tree grant belongs to the workspace, never to a child).
     *
     * The caller releases only when this was the last tab using the URI, so
     * this method never has to decide whether the grant is still needed. The flags come
     * from the platform's own list ([PersistedGrantPolicy.releaseFlags]) instead of a
     * "read+write then read" chain, because releasing a flag set that is not held throws.
     */
    override suspend fun release(key: DocumentKey) {
        grantPolicy.release(key)
    }

    /**
     * `ContentResolver.persistedUriPermissions` is the only authoritative list
     * of grants that survived the process; a provider's answer for a revoked URI can be
     * an empty stream, which would look like an empty file.
     *
     * Tree documents check their tree root's grant instead of a per-document grant.
     * `file://` URIs and a resolver that refuses the query report `true`: the check is a
     * best-effort shortcut before the real read, never a new failure source.
     */
    override suspend fun holdsReadGrant(key: DocumentKey): Boolean = grantPolicy.holdsReadGrant(key)

    override suspend fun probe(
        key: DocumentKey,
        source: GrantSource,
        baseline: DocumentBaseline?,
    ): DocumentProbeResult {
        if (baseline == null) return DocumentProbeResult.NoBaseline
        if (!grantPolicy.hasReadAccess(source)) {
            return DocumentProbeResult.Failed(DocumentProbeFailure.PermissionDenied)
        }
        val uri = Uri.parse(key.uri)
        val metadata = queryMetadataOrFailure(uri)
        if (metadata is MetadataLookup.Failure) {
            if (metadata.failure == DocumentProbeFailure.NotFound ||
                metadata.failure == DocumentProbeFailure.PermissionDenied
            ) {
                return DocumentProbeResult.Failed(metadata.failure)
            }
        }
        val metadataFailure = (metadata as? MetadataLookup.Failure)?.failure
        val values =
            when (metadata) {
                is MetadataLookup.Available -> metadata.metadata
                is MetadataLookup.Failure -> DocumentMetadata(size = null, lastModifiedMillis = null)
            }
        val decision = ExternalChangePolicy.compareMetadata(baseline, values)
        return ExternalChangePolicy.toProbeResult(decision) {
            when (val head = readHeadSha256(uri)) {
                is HeadLookup.Failure -> DocumentProbeResult.Failed(head.failure)
                is HeadLookup.Available ->
                    when (val compared = ExternalChangePolicy.compareHeadHash(baseline, values, head.hash)) {
                        is ExternalChangeDecision.Changed -> DocumentProbeResult.Changed(compared.fingerprint)
                        ExternalChangeDecision.Unchanged ->
                            if (metadataFailure != null) {
                                DocumentProbeResult.Failed(metadataFailure)
                            } else {
                                DocumentProbeResult.Unchanged
                            }
                        ExternalChangeDecision.NoBaseline -> DocumentProbeResult.NoBaseline
                        ExternalChangeDecision.NeedsHeadHash -> DocumentProbeResult.Unchanged
                    }
            }
        }
    }

    override suspend fun metadata(
        key: DocumentKey,
        source: GrantSource,
    ): DocumentMetadata? = queryMetadata(Uri.parse(key.uri))

    private fun readCapped(
        uri: Uri,
        reportedSize: Long? = queryMetadata(uri)?.size,
    ): ByteArray {
        // Best effort: a provider that reports a size but streams no bytes is treated as
        // a failed read instead of a silently empty document (a revoked grant can look
        // like that). Providers that do not answer SIZE keep the plain read path.
        val stream =
            try {
                resolver.openInputStream(uri)
            } catch (e: FileNotFoundException) {
                throw DocumentReadException.NotFound(uri.toString())
            } catch (e: SecurityException) {
                throw DocumentReadException.PermissionDenied(uri.toString())
            } catch (e: IOException) {
                throw DocumentReadException.Io(uri.toString(), e)
            } catch (e: RuntimeException) {
                throw DocumentReadException.Io(uri.toString(), e)
            } ?: throw DocumentReadException.NotFound(uri.toString())

        val bytes = stream.use { input -> readStream(uri, input) }
        if (bytes.isEmpty() && (reportedSize ?: 0L) > 0L) {
            throw DocumentReadException.Io(
                uri.toString(),
                IOException("the provider reported $reportedSize bytes but returned none"),
            )
        }
        return bytes
    }

    private fun readStream(
        uri: Uri,
        input: java.io.InputStream,
    ): ByteArray {
        val output = ByteArrayOutputStream()
        val chunk = ByteArray(READ_CHUNK_BYTES)
        while (true) {
            val read =
                try {
                    input.read(chunk)
                } catch (e: IOException) {
                    throw DocumentReadException.Io(uri.toString(), e)
                }
            if (read < 0) break
            if (output.size().toLong() + read > sizeLimitBytes) {
                // Refuse instead of loading a document we cannot hold.
                throw DocumentReadException.TooLarge(sizeLimitBytes)
            }
            output.write(chunk, 0, read)
        }
        return output.toByteArray()
    }

    /** Best-effort `SIZE` and `LAST_MODIFIED`; missing columns are `null`. */
    private fun queryMetadata(uri: Uri): DocumentMetadata? =
        when (val result = queryMetadataOrFailure(uri)) {
            is MetadataLookup.Available -> result.metadata
            is MetadataLookup.Failure -> null
        }

    private sealed interface MetadataLookup {
        class Available(
            val metadata: DocumentMetadata,
        ) : MetadataLookup

        class Failure(
            val failure: DocumentProbeFailure,
        ) : MetadataLookup
    }

    private sealed interface HeadLookup {
        class Available(
            val hash: String,
        ) : HeadLookup

        class Failure(
            val failure: DocumentProbeFailure,
        ) : HeadLookup
    }

    private fun queryMetadataOrFailure(uri: Uri): MetadataLookup =
        try {
            val projection =
                arrayOf(
                    OpenableColumns.SIZE,
                    DocumentsContract.Document.COLUMN_LAST_MODIFIED,
                )
            val result =
                resolver.query(uri, projection, null, null, null)?.use { cursor ->
                    if (!cursor.moveToFirst()) {
                        DocumentMetadata(size = null, lastModifiedMillis = null)
                    } else {
                        val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                        val modifiedIndex =
                            cursor.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
                        val size =
                            if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) {
                                cursor.getLong(sizeIndex).takeIf { it >= 0L }
                            } else {
                                null
                            }
                        val modified =
                            if (modifiedIndex >= 0 && !cursor.isNull(modifiedIndex)) {
                                cursor.getLong(modifiedIndex).takeIf { it >= 0L }
                            } else {
                                null
                            }
                        DocumentMetadata(size = size, lastModifiedMillis = modified)
                    }
                } ?: DocumentMetadata(size = null, lastModifiedMillis = null)
            MetadataLookup.Available(result)
        } catch (e: SecurityException) {
            Log.w(LOG_TAG, "metadata query denied for $uri", e)
            MetadataLookup.Failure(DocumentProbeFailure.PermissionDenied)
        } catch (e: FileNotFoundException) {
            MetadataLookup.Failure(DocumentProbeFailure.NotFound)
        } catch (e: UnsupportedOperationException) {
            Log.w(LOG_TAG, "combined metadata query unsupported for $uri; trying SIZE only", e)
            querySizeOnlyOrFailure(uri)
        } catch (e: IllegalArgumentException) {
            Log.w(LOG_TAG, "combined metadata query rejected for $uri; trying SIZE only", e)
            querySizeOnlyOrFailure(uri)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(LOG_TAG, "metadata query failed for $uri", e)
            MetadataLookup.Failure(DocumentProbeFailure.Io)
        }

    private fun querySizeOnlyOrFailure(uri: Uri): MetadataLookup =
        try {
            val size =
                resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                    if (!cursor.moveToFirst()) {
                        null
                    } else {
                        val index = cursor.getColumnIndex(OpenableColumns.SIZE)
                        if (index >= 0 && !cursor.isNull(index)) {
                            cursor.getLong(index).takeIf { it >= 0L }
                        } else {
                            null
                        }
                    }
                }
            MetadataLookup.Available(DocumentMetadata(size = size, lastModifiedMillis = null))
        } catch (e: SecurityException) {
            Log.w(LOG_TAG, "size query denied for $uri", e)
            MetadataLookup.Failure(DocumentProbeFailure.PermissionDenied)
        } catch (e: FileNotFoundException) {
            MetadataLookup.Failure(DocumentProbeFailure.NotFound)
        } catch (e: UnsupportedOperationException) {
            Log.w(LOG_TAG, "size query unsupported for $uri", e)
            MetadataLookup.Failure(DocumentProbeFailure.Unavailable)
        } catch (e: IllegalArgumentException) {
            Log.w(LOG_TAG, "size query rejected for $uri", e)
            MetadataLookup.Failure(DocumentProbeFailure.Unavailable)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(LOG_TAG, "size query failed for $uri", e)
            MetadataLookup.Failure(DocumentProbeFailure.Io)
        }

    /** Reads at most the first 128 KiB of [uri] and returns its SHA-256 hex digest. */
    private fun readHeadSha256(uri: Uri): HeadLookup =
        try {
            val stream =
                resolver.openInputStream(uri)
                    ?: return HeadLookup.Failure(DocumentProbeFailure.NotFound)
            val hash =
                stream.use { input ->
                    val buffer = ByteArray(DocumentBaseline.HEAD_BYTES)
                    var total = 0
                    while (total < buffer.size) {
                        val read = input.read(buffer, total, buffer.size - total)
                        if (read < 0) break
                        total += read
                    }
                    DocumentBaseline.sha256Hex(buffer, total)
                }
            HeadLookup.Available(hash)
        } catch (e: FileNotFoundException) {
            HeadLookup.Failure(DocumentProbeFailure.NotFound)
        } catch (e: SecurityException) {
            HeadLookup.Failure(DocumentProbeFailure.PermissionDenied)
        } catch (e: UnsupportedOperationException) {
            HeadLookup.Failure(DocumentProbeFailure.Unavailable)
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            Log.w(LOG_TAG, "head read failed for $uri", e)
            HeadLookup.Failure(DocumentProbeFailure.Io)
        } catch (e: RuntimeException) {
            Log.w(LOG_TAG, "head read failed for $uri", e)
            HeadLookup.Failure(DocumentProbeFailure.Io)
        }

    private fun displayName(uri: Uri): String =
        queryDisplayName(uri)
            ?: uri.lastPathSegment?.takeIf { it.isNotBlank() }
            ?: uri.toString()

    private fun queryDisplayName(uri: Uri): String? =
        try {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (index >= 0 && cursor.moveToFirst() && !cursor.isNull(index)) {
                    cursor.getString(index)?.takeIf { it.isNotBlank() }
                } else {
                    null
                }
            }
        } catch (e: Exception) {
            // Providers that do not answer OpenableColumns (and `file://` URIs) fall
            // back to the URI's last path segment; the open itself is unaffected.
            Log.w(LOG_TAG, "display name query failed for $uri", e)
            null
        }

    private fun sourceFor(key: DocumentKey): GrantSource = treeKeyOf(key)?.let { GrantSource.Tree(it) } ?: GrantSource.SingleFile

    companion object {
        /** Hard read limit; larger documents are refused with [DocumentReadException.TooLarge]. */
        const val DEFAULT_SIZE_LIMIT_BYTES: Long = 64L * 1024 * 1024

        private const val READ_CHUNK_BYTES = 64 * 1024
    }
}

/** [UriGrantApi] over the real [ContentResolver]. */
internal class ResolverGrantApi(
    private val resolver: ContentResolver,
) : UriGrantApi {
    override fun take(
        uri: String,
        flags: Int,
    ) {
        resolver.takePersistableUriPermission(Uri.parse(uri), flags)
    }

    override fun release(
        uri: String,
        flags: Int,
    ) {
        resolver.releasePersistableUriPermission(Uri.parse(uri), flags)
    }

    /**
     * the only authoritative list of grants that survive the process.
     *
     * A resolver that refuses the query reports `null`, never an empty list, so callers
     * can tell "no grants" from "cannot ask" and stay best effort in the second case.
     */
    override fun held(): List<HeldGrant>? =
        try {
            resolver.persistedUriPermissions.map {
                HeldGrant(
                    uri = it.uri.toString(),
                    read = it.isReadPermission,
                    write = it.isWritePermission,
                )
            }
        } catch (e: Exception) {
            Log.w(LOG_TAG, "persisted grants unavailable", e)
            null
        }
}
