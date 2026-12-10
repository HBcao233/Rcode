package com.hbcao.rcode.platform.document

import android.content.ContentResolver
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.util.Log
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
 * Production [DocumentIo] backed by [ContentResolver] (T-0012).
 *
 * Reads at most [sizeLimitBytes] into one `ByteArray` (Q-T11-2 decided on a single
 * `Vec<u8>` across the FFI, and Q-T12-3 caps it at 64 MiB), takes a persisted
 * read/write grant for the picked URI, and exposes the same URI as a
 * [SavableDocument] so T-0013 can save in place.
 *
 * The picker must request `FLAG_GRANT_READ_URI_PERMISSION or
 * FLAG_GRANT_WRITE_URI_PERMISSION` (see `MainScreen`); a provider that grants read
 * only still opens, with [ReadDocument.canWrite] `false`.
 *
 * T-0070: the grant is taken **before** the bytes are read and verified in
 * `persistedUriPermissions` ([PersistedGrantPolicy]), so a document that never loads
 * leaves no grant behind and a provider that refuses a persistent grant is reported
 * instead of being mistaken for a read-only one.
 */
class ContentResolverDocumentIo(
    private val resolver: ContentResolver,
    private val sizeLimitBytes: Long = DEFAULT_SIZE_LIMIT_BYTES,
) : DocumentIo {
    private val grants: UriGrantApi = ResolverGrantApi(resolver)

    override suspend fun open(key: DocumentKey): ReadDocument {
        val uri = Uri.parse(key.uri)
        // T-0070: persist the picker's grant before reading. The read is the part that
        // can fail (size limit, provider hiccup) and it must not be the reason a grant
        // the next process needs was never taken.
        val heldBefore = grants.held()
        val grant = persistGrant(key)
        val bytes =
            try {
                readCapped(uri)
            } catch (e: Exception) {
                // A document that never opened must not leak the grant this call created.
                releaseGrantAfterFailure(uri, grant, heldBefore)
                throw e
            }
        return ReadDocument(
            key = key,
            displayName = displayName(uri),
            path = documentPath(uri),
            bytes = bytes,
            canWrite = grant.canWrite,
            savable = ContentResolverDocument(resolver, uri),
        )
    }

    /**
     * Q-T13-4: the created document is adopted, not read.
     *
     * `ACTION_CREATE_DOCUMENT` grants read/write for the result; persisting it here
     * keeps the save-as target usable after the process restarts. Providers that
     * refuse a persistent grant fall back to read-only exactly like [open] does.
     */
    override suspend fun adopt(key: DocumentKey): WritableDocument {
        val uri = Uri.parse(key.uri)
        val grant = persistGrant(key)
        return WritableDocument(
            key = key,
            displayName = displayName(uri),
            path = documentPath(uri),
            canWrite = grant.canWrite,
            savable = ContentResolverDocument(resolver, uri),
        )
    }

    override suspend fun release(key: DocumentKey) {
        val uri = Uri.parse(key.uri)
        // `releasePersistableUriPermission` throws for a flag set that is not held, hence
        // the same fallback chain the take uses (T-0070).
        for (flags in PersistedGrantPolicy.ATTEMPTS) {
            if (releasePermission(uri, flags)) return
        }
    }

    /**
     * T-0069: `ContentResolver.persistedUriPermissions` is the only authoritative list
     * of grants that survived the process; a provider's answer for a revoked URI can be
     * an empty stream, which would look like an empty file.
     *
     * `file://` URIs and a resolver that refuses the query report `true`: the check is a
     * best-effort shortcut before the real read, never a new failure source.
     */
    override suspend fun holdsReadGrant(key: DocumentKey): Boolean {
        val uri = Uri.parse(key.uri)
        if (uri.scheme != ContentResolver.SCHEME_CONTENT) return true
        val held = grants.held() ?: return true
        return held.any { it.uri == key.uri && it.read }
    }

    private fun readCapped(uri: Uri): ByteArray {
        // Best effort: a provider that reports a size but streams no bytes is treated as
        // a failed read instead of a silently empty document (a revoked grant can look
        // like that). Providers that do not answer SIZE keep the plain read path.
        val reportedSize: Long? = querySize(uri)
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
                // Q-T12-3: refuse instead of loading a document we cannot hold.
                throw DocumentReadException.TooLarge(sizeLimitBytes)
            }
            output.write(chunk, 0, read)
        }
        return output.toByteArray()
    }

    /** `OpenableColumns.SIZE`, or `null` when the provider does not report it. */
    private fun querySize(uri: Uri): Long? =
        try {
            resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                val index = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (index >= 0 && cursor.moveToFirst() && !cursor.isNull(index)) {
                    cursor.getLong(index).takeIf { it >= 0L }
                } else {
                    null
                }
            }
        } catch (e: Exception) {
            // A provider that refuses the query is not a reason to fail the read.
            Log.w(LOG_TAG, "size query failed for $uri", e)
            null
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

    /**
     * Persists the picker's grant of [key] and records what survived (T-0070).
     *
     * Only `content://` URIs can carry a persisted grant; a `file://` URI keeps working on
     * the plain file permission and is never a candidate.
     *
     * These three outcomes are the whole diagnosis of "read-only, and why": only
     * [PersistedGrant.READ_WRITE] and [PersistedGrant.READ_ONLY] are in
     * `persistedUriPermissions`, so only they can be reopened from the session snapshot
     * after the process dies or the device restarts.
     */
    private fun persistGrant(key: DocumentKey): PersistedGrant {
        if (Uri.parse(key.uri).scheme != ContentResolver.SCHEME_CONTENT) return PersistedGrant.NONE
        val grant = PersistedGrantPolicy.take(grants, key.uri)
        logGrant(key, grant)
        return grant
    }

    /** One log line per open, so "no persisted grant" is not mistaken for "read-only file". */
    private fun logGrant(
        key: DocumentKey,
        grant: PersistedGrant,
    ) {
        when (grant) {
            PersistedGrant.READ_WRITE -> Log.i(LOG_TAG, "persisted read/write grant for ${key.uri}")
            PersistedGrant.READ_ONLY -> Log.i(LOG_TAG, "persisted read-only grant for ${key.uri}")
            PersistedGrant.NONE ->
                Log.w(
                    LOG_TAG,
                    "no persisted grant for ${key.uri}: no persistable permission was granted, " +
                        "so only the picker's transient grant is held and the document cannot " +
                        "be reopened after a reboot",
                )
        }
    }

    /** Drops the grant a failed open created; never one an earlier tab or session needs. */
    private fun releaseGrantAfterFailure(
        uri: Uri,
        grant: PersistedGrant,
        heldBefore: List<HeldGrant>?,
    ) {
        for (flags in PersistedGrantPolicy.releaseAfterFailure(grant, heldBefore, uri.toString())) {
            if (releasePermission(uri, flags)) return
        }
    }

    private fun releasePermission(
        uri: Uri,
        flags: Int,
    ): Boolean =
        try {
            resolver.releasePersistableUriPermission(uri, flags)
            true
        } catch (e: SecurityException) {
            Log.i(LOG_TAG, "nothing to release for $uri", e)
            false
        }

    companion object {
        /** Q-T12-3: hard read limit; larger documents are refused with [DocumentReadException.TooLarge]. */
        const val DEFAULT_SIZE_LIMIT_BYTES: Long = 64L * 1024 * 1024

        private const val READ_CHUNK_BYTES = 64 * 1024
    }
}

/** [UriGrantApi] over the real [ContentResolver] (T-0070). */
private class ResolverGrantApi(
    private val resolver: ContentResolver,
) : UriGrantApi {
    override fun take(
        uri: String,
        flags: Int,
    ) {
        resolver.takePersistableUriPermission(Uri.parse(uri), flags)
    }

    /**
     * T-0069: the only authoritative list of grants that survive the process.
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
