package com.hbcao.rcode.platform.workspace

import com.hbcao.rcode.platform.document.HeldGrant
import com.hbcao.rcode.platform.document.PersistedGrant
import com.hbcao.rcode.platform.document.PersistedGrantPolicy
import com.hbcao.rcode.platform.document.UriGrantApi

/** Access level obtained for a workspace tree root. */
enum class TreeGrant {
    /** Persisted read+write grant, verified in `persistedUriPermissions`. */
    READ_WRITE,

    /** Persisted read grant, verified in `persistedUriPermissions`: read-only workspace. */
    READ_ONLY,

    /** No usable persisted grant; the workspace is unavailable. */
    UNAVAILABLE,
    ;

    val canWrite: Boolean get() = this == READ_WRITE
}

/**
 * Persists and verifies the prefix grant of a SAF directory tree.
 *
 * The picker result of `ACTION_OPEN_DOCUMENT_TREE` carries a persistable prefix grant
 * for the tree root. [take] persists it with the same read+write then read fallback as
 * a single document and verifies the result in `persistedUriPermissions`, so a
 * provider that refuses a persistent grant cannot look like a read-only workspace.
 *
 * Subtree documents inherit this grant: callers must never take or release a
 * per-document grant for a document URI inside the tree. [release] releases the tree
 * root with the exact flags the platform lists, and is only called after the last open
 * tab referencing the tree is gone.
 */
class TreePermissions internal constructor(
    private val api: UriGrantApi,
    private val logger: (String, Throwable?) -> Unit = { _, _ -> },
) {
    /**
     * Persists the picker's grant for [key] and returns what survived.
     *
     * Read+write is tried first; read only is the fallback. A grant that the platform
     * accepted but does not list is reported as [TreeGrant.UNAVAILABLE].
     */
    fun take(key: WorkspaceKey): TreeGrant =
        when (PersistedGrantPolicy.take(api, key.treeUri)) {
            PersistedGrant.READ_WRITE -> TreeGrant.READ_WRITE
            PersistedGrant.READ_ONLY -> TreeGrant.READ_ONLY
            PersistedGrant.NONE -> TreeGrant.UNAVAILABLE
        }

    /**
     * Checks the persisted grant of [key] without taking anything.
     *
     * Returns `null` when the platform refuses to list persisted grants (best effort:
     * the caller keeps the stored access level), [TreeGrant.UNAVAILABLE] when no read
     * grant covers the tree, otherwise the exact verified level.
     */
    fun check(key: WorkspaceKey): TreeGrant? {
        val held = api.held() ?: return null
        return levelOf(held, key.treeUri)
    }

    /**
     * Releases the persisted grant of [key] with the exact flag set the platform lists.
     *
     * A snapshot that lists no grant for the tree is a no-op, so closing a tab whose
     * grant was already revoked does not throw. When the snapshot is unavailable the
     * fallback chain is tried; a `SecurityException` from a stale flag set is logged.
     */
    fun release(key: WorkspaceKey) {
        val held = api.held()
        for (flags in PersistedGrantPolicy.releaseFlags(held, key.treeUri)) {
            try {
                api.release(key.treeUri, flags)
                return
            } catch (e: SecurityException) {
                logger("workspace: releasing tree grant ${key.treeUri} with $flags failed", e)
            }
        }
        if (held != null && held.none { it.uri == key.treeUri }) {
            logger("workspace: no persisted tree grant to release for ${key.treeUri}", null)
        }
    }

    private fun levelOf(
        held: List<HeldGrant>,
        treeUri: String,
    ): TreeGrant {
        val entry = held.firstOrNull { it.uri == treeUri } ?: return TreeGrant.UNAVAILABLE
        return when {
            entry.read && entry.write -> TreeGrant.READ_WRITE
            entry.read -> TreeGrant.READ_ONLY
            else -> TreeGrant.UNAVAILABLE
        }
    }
}
