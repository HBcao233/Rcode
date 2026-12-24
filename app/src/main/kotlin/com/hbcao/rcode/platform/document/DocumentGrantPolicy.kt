package com.hbcao.rcode.platform.document

import com.hbcao.rcode.platform.workspace.TreeGrant
import com.hbcao.rcode.platform.workspace.TreePermissions
import com.hbcao.rcode.platform.workspace.WorkspaceKey
import com.hbcao.rcode.platform.workspace.treeKeyOf

/**
 * Pure permission policy of [DocumentIo] for both grant sources.
 *
 * Kept separate from [ContentResolverDocumentIo] so the decision logic can be tested on
 * the JVM with a fake [UriGrantApi]. A [GrantSource.SingleFile] document takes and
 * releases its own persisted grant; a [GrantSource.Tree] document inherits the tree
 * root's prefix grant and never calls take/release for the child URI.
 */
internal class DocumentGrantPolicy(
    private val api: UriGrantApi,
    private val logger: (String, Throwable?) -> Unit = { _, _ -> },
) {
    val treePermissions: TreePermissions = TreePermissions(api, logger)

    /**
     * Acquires (or checks) the grant for [key] and returns whether it can be written.
     *
     * Single-file opens keep the best-effort behavior: no persisted grant still opens
     * read-only. A tree document whose tree grant is unavailable throws
     * [DocumentReadException.PermissionDenied] because its read access is gone too.
     */
    @Throws(DocumentReadException::class)
    fun canWriteFor(
        key: DocumentKey,
        source: GrantSource,
    ): Boolean {
        return when (source) {
            GrantSource.SingleFile -> {
                if (!isContentUri(key.uri)) return false
                val grant = PersistedGrantPolicy.take(api, key.uri)
                logGrant(key, grant)
                grant.canWrite
            }

            is GrantSource.Tree -> treeCanWrite(source.treeUri)
        }
    }

    private fun treeCanWrite(treeKey: WorkspaceKey): Boolean =
        when (treePermissions.check(treeKey)) {
            TreeGrant.READ_WRITE -> true
            TreeGrant.READ_ONLY -> false
            TreeGrant.UNAVAILABLE -> throw DocumentReadException.PermissionDenied(treeKey.treeUri)
            // A tree whose write grant cannot be verified must not look writable.
            null -> false
        }

    /**
     * Releases the single-document grant of [key]; tree documents are a no-op.
     *
     * `releasePersistableUriPermission` on a child URI of a tree would revoke or throw
     * unexpectedly, so tree documents must not reach it at all.
     */
    fun release(key: DocumentKey) {
        if (treeKeyOf(key) != null) return
        if (!isContentUri(key.uri)) return
        for (flags in PersistedGrantPolicy.releaseFlags(api.held(), key.uri)) {
            try {
                api.release(key.uri, flags)
                return
            } catch (e: SecurityException) {
                logger("document: releasing ${key.uri} with $flags failed", e)
            }
        }
    }

    /**
     * `true` when [source] still grants read access to [key] without taking or
     * releasing any per-document permission.
     *
     * A tree document checks the tree root's prefix grant; a single file checks its
     * own persisted grant. `file://` URIs and an unverifiable grant list stay
     * best-effort `true`.
     */
    fun hasReadAccess(source: GrantSource): Boolean =
        when (source) {
            // A single-file probe relies on the provider's own SecurityException; the
            // transient grant may still be valid without a persisted permission.
            GrantSource.SingleFile -> true
            is GrantSource.Tree -> treePermissions.check(source.treeUri) != TreeGrant.UNAVAILABLE
        }

    /**
     * `true` while a persisted read grant covers [key].
     *
     * Tree documents read the tree root's grant; single documents keep the exact URI
     * check. `file://` URIs and an unverifiable snapshot report `true` (best effort).
     */
    fun holdsReadGrant(key: DocumentKey): Boolean {
        val treeKey = treeKeyOf(key)
        if (treeKey != null) {
            val grant = treePermissions.check(treeKey) ?: return true
            return grant == TreeGrant.READ_WRITE || grant == TreeGrant.READ_ONLY
        }
        if (!isContentUri(key.uri)) return true
        val held = api.held() ?: return true
        return held.any { it.uri == key.uri && it.read }
    }

    private fun logGrant(
        key: DocumentKey,
        grant: PersistedGrant,
    ) {
        when (grant) {
            PersistedGrant.READ_WRITE -> logger("persisted read/write grant for ${key.uri}", null)
            PersistedGrant.READ_ONLY -> logger("persisted read-only grant for ${key.uri}", null)
            PersistedGrant.NONE -> logger("no persisted grant for ${key.uri}", null)
        }
    }

    private fun isContentUri(uri: String): Boolean = uri.startsWith("content://")
}
