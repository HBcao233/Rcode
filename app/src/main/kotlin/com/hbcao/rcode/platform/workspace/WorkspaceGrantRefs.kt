package com.hbcao.rcode.platform.workspace

import com.hbcao.rcode.platform.document.DocumentKey

/**
 * Tracks retained SAF tree grants and the open tabs that still reference them.
 *
 * Only one workspace is active, but when the user switches workspaces the old tree
 * grant must stay alive while a tab opened from that tree is still open. Grants are
 * matched to open document URIs by tree-prefix (the longest matching tree wins for
 * nested trees). An inactive grant with no references is released immediately; an
 * active grant is kept even with zero references.
 *
 * At most [maxGrants] tree grants are kept alive at once. When that limit is exceeded
 * only the oldest *unreferenced* inactive grant is dropped; grants still referenced by
 * open tabs are never released, even if that temporarily leaves more than the limit
 * (a warning is logged instead).
 */
internal class WorkspaceGrantRefs(
    private val maxGrants: Int = MAX_RETAINED_TREE_GRANTS,
    private val logger: (String, Throwable?) -> Unit = { _, _ -> },
) {
    private data class Grant(
        val key: WorkspaceKey,
        var addedAtMillis: Long,
        var active: Boolean,
    )

    private val grants = LinkedHashMap<WorkspaceKey, Grant>()
    private var references: Map<WorkspaceKey, Int> = emptyMap()

    /** Keys whose persisted grants are currently tracked, oldest first. */
    fun trackedKeys(): List<WorkspaceKey> = grants.keys.toList()

    /** The active workspace grant, or `null` before any workspace is registered. */
    fun activeKey(): WorkspaceKey? = grants.values.firstOrNull { it.active }?.key

    /** `true` while [key] is still tracked (active or retained for open tabs). */
    fun isTracked(key: WorkspaceKey): Boolean = grants.containsKey(key)

    /** Number of open documents currently matching [key]'s tree prefix. */
    fun referenceCount(key: WorkspaceKey): Int = references[key] ?: 0

    /**
     * Registers the restored active workspace grant at startup.
     *
     * Any previously tracked grant becomes inactive; callers reconcile references with
     * [syncReferences] afterwards.
     */
    fun addActive(
        key: WorkspaceKey,
        addedAtMillis: Long,
    ) {
        val existing = grants[key]
        if (existing == null) {
            grants[key] = Grant(key, addedAtMillis, active = true)
        } else {
            existing.active = true
            existing.addedAtMillis = addedAtMillis
        }
        grants.values.forEach { if (it.key != key) it.active = false }
    }

    /**
     * Marks [documentUris] as the complete set of open documents and releases inactive
     * grants that lost their last reference.
     *
     * @return keys whose persisted tree grant must be released now, oldest first.
     */
    fun syncReferences(documentUris: Collection<String>): List<WorkspaceKey> {
        retainReferencedTrees(documentUris)
        updateReferences(documentUris)
        val release = unreferencedInactive()
        release.forEach { grants.remove(it) }
        if (release.isNotEmpty()) {
            logger("workspace: releasing ${release.size} unreferenced tree grant(s)", null)
        }
        return release
    }

    /**
     * Switches the active workspace to [newKey] and reconciles references in one step.
     *
     * The previous active grant becomes inactive; if no open document references it, it
     * is released immediately together with any other unreferenced inactive grant.
     * Enforces the [maxGrants] cap by dropping the oldest unreferenced inactive grants;
     * if referenced grants alone exceed the cap they are kept and a warning is logged.
     *
     * @return keys whose persisted tree grant must be released now (does not include
     *   the new active key).
     */
    fun switchTo(
        newKey: WorkspaceKey,
        addedAtMillis: Long,
        documentUris: Collection<String>,
    ): List<WorkspaceKey> {
        if (grants[newKey]?.active == true) {
            return syncReferences(documentUris)
        }
        val existing = grants[newKey]
        if (existing == null) {
            grants[newKey] = Grant(newKey, addedAtMillis, active = true)
        } else {
            existing.active = true
            if (existing.addedAtMillis == SEEDED_ADDED_AT_MILLIS) {
                existing.addedAtMillis = addedAtMillis
            }
        }
        grants.values.forEach { if (it.key != newKey) it.active = false }
        retainReferencedTrees(documentUris)
        updateReferences(documentUris)

        val released = mutableListOf<WorkspaceKey>()
        val immediately = unreferencedInactive()
        immediately.forEach { grants.remove(it) }
        released += immediately
        while (grants.size > maxGrants) {
            val candidate =
                grants.values
                    .filter { !it.active && (references[it.key] ?: 0) == 0 }
                    .minByOrNull { it.addedAtMillis }
            if (candidate == null) {
                logger("workspace: ${grants.size} tree grants retained; all referenced, keeping them", null)
                break
            }
            grants.remove(candidate.key)
            released += candidate.key
        }
        if (released.isNotEmpty()) {
            logger("workspace: releasing ${released.size} tree grant(s) after workspace switch", null)
        }
        return released
    }

    /**
     * Clears the active workspace while keeping grants referenced by open tabs.
     *
     * @return keys whose persisted tree grant must be released now, oldest first.
     */
    fun deactivate(documentUris: Collection<String>): List<WorkspaceKey> {
        retainReferencedTrees(documentUris)
        updateReferences(documentUris)
        grants.values.forEach { it.active = false }
        val released = mutableListOf<WorkspaceKey>()
        val immediately = unreferencedInactive()
        immediately.forEach { grants.remove(it) }
        released += immediately
        while (grants.size > maxGrants) {
            val candidate =
                grants.values
                    .filter { (references[it.key] ?: 0) == 0 }
                    .minByOrNull { it.addedAtMillis }
                    ?: break
            grants.remove(candidate.key)
            released += candidate.key
        }
        if (released.isNotEmpty()) {
            logger("workspace: releasing ${released.size} tree grant(s) after closing workspace", null)
        }
        return released
    }

    private fun unreferencedInactive(): List<WorkspaceKey> =
        grants.values
            .filter { !it.active && (references[it.key] ?: 0) == 0 }
            .sortedBy { it.addedAtMillis }
            .map { it.key }

    private fun retainReferencedTrees(documentUris: Collection<String>) {
        for (uri in documentUris) {
            val key = treeKeyOf(DocumentKey(uri)) ?: continue
            if (!grants.containsKey(key)) {
                grants[key] = Grant(key, SEEDED_ADDED_AT_MILLIS, active = false)
            }
        }
    }

    private fun updateReferences(documentUris: Collection<String>) {
        val counts = mutableMapOf<WorkspaceKey, Int>()
        for (uri in documentUris) {
            val owner =
                grants.keys
                    .filter { it.containsDocument(uri) }
                    .maxByOrNull { it.treeUri.length }
                    ?: continue
            counts[owner] = (counts[owner] ?: 0) + 1
        }
        references = counts
    }

    private companion object {
        /** Old grants rediscovered from restored tabs sort before any recorded workspace. */
        const val SEEDED_ADDED_AT_MILLIS: Long = 0L
    }
}
