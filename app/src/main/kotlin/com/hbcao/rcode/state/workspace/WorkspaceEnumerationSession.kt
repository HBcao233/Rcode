package com.hbcao.rcode.state.workspace

import com.hbcao.rcode.platform.workspace.ClassifiedTreeEntry
import com.hbcao.rcode.platform.workspace.DirectoryListResult
import com.hbcao.rcode.platform.workspace.DirectoryLister
import com.hbcao.rcode.platform.workspace.IgnoreSource
import com.hbcao.rcode.platform.workspace.MAX_DIRECTORY_ENTRIES
import com.hbcao.rcode.platform.workspace.MAX_TOTAL_TREE_ENTRIES
import com.hbcao.rcode.platform.workspace.MAX_TREE_DEPTH
import com.hbcao.rcode.platform.workspace.MAX_TREE_NAME_BYTES
import com.hbcao.rcode.platform.workspace.TreeEntry
import com.hbcao.rcode.platform.workspace.TreeEntryKind
import com.hbcao.rcode.platform.workspace.TreeError
import com.hbcao.rcode.platform.workspace.WorkspaceClassifierApi
import com.hbcao.rcode.platform.workspace.WorkspaceDirectory
import com.hbcao.rcode.platform.workspace.WorkspaceDocumentReader
import com.hbcao.rcode.platform.workspace.WorkspaceIgnoreLoader
import com.hbcao.rcode.platform.workspace.WorkspaceKey
import com.hbcao.rcode.platform.workspace.WorkspaceLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Lazy, cancelable directory enumerator for one SAF workspace tree.
 *
 * Each `listRoot` / `listChild` / `listDirectory` call performs at most one provider
 * query (plus optional reads of `.gitignore`, `.ignore` and the root
 * `.git/info/exclude`) on the injected IO dispatcher, then pushes the classifier
 * scopes from the root to the listed directory, classifies and sorts the entries,
 * and pops the scopes again. The session keeps only the ignore sources of listed
 * directories (needed to rebuild the scope chain for later children) and never
 * persists or caches entry listings; callers decide what to retain.
 *
 * Guard limits: per-directory truncation is enforced by the lister, total entries
 * (default [MAX_TOTAL_TREE_ENTRIES]) and depth (default [MAX_TREE_DEPTH]) here.
 * Re-listing a directory replaces its contribution to the total entry budget, so
 * refreshing a directory neither accumulates stale counts nor fails spuriously.
 * A provider failure is returned as [DirectoryListResult.Failure] for that subtree
 * and never aborts the rest of the tree. `.git` directories are returned by the
 * classifier as ordinary entries but this session refuses to descend into them.
 *
 * @param rootDocumentId tree-root document id (from `DocumentsContract.getTreeDocumentId`).
 * @param classifierFactory creates the Rust-backed classifier; tests inject a fake.
 */
internal class WorkspaceEnumerationSession(
    private val tree: WorkspaceKey,
    private val rootDocumentId: String,
    private val lister: DirectoryLister,
    private val reader: WorkspaceDocumentReader,
    private val classifierFactory: () -> WorkspaceClassifierApi,
    private val ioDispatcher: CoroutineDispatcher,
    private val maxEntriesPerDirectory: Int = MAX_DIRECTORY_ENTRIES,
    private val maxTotalEntries: Int = MAX_TOTAL_TREE_ENTRIES,
    private val maxDepth: Int = MAX_TREE_DEPTH,
    private val logger: WorkspaceLogger = { _, _ -> },
) : WorkspaceTreeSource {
    private val mutex = Mutex()
    private val classifier: WorkspaceClassifierApi = classifierFactory()
    private val ignoreLoader = WorkspaceIgnoreLoader(lister, reader, logger)
    private val ignoreSourcesByDirectory = mutableMapOf<String, List<IgnoreSource>>()
    private val countedEntriesByDirectory = mutableMapOf<String, Int>()
    private var totalEntries = 0
    private val closed = AtomicBoolean(false)
    private val classifierClosed = AtomicBoolean(false)

    /** Lists the workspace root with one provider query. */
    override suspend fun listRoot(): DirectoryListResult = listDirectory("", rootDocumentId)

    /**
     * Lists the child directory [child] of an already listed [parent].
     *
     * Refuses non-directories and `.git` (returns an empty directory without a
     * query). All ignore rules of the ancestors are replayed around the
     * classification so nested ignore files keep their precedence.
     */
    override suspend fun listChild(
        parent: WorkspaceDirectory,
        child: ClassifiedTreeEntry,
    ): DirectoryListResult {
        if (closed.get()) {
            logger("workspace: session is closed", null)
            return DirectoryListResult.Failure(TreeError.Io())
        }
        if (child.entry.kind != TreeEntryKind.DIRECTORY) {
            logger("workspace: refusing to list non-directory ${child.relativePath}", null)
            return DirectoryListResult.Failure(TreeError.Io())
        }
        val relativePath = joinRelativePath(parent.relativePath, child.entry.name)
        if (child.entry.name == GIT_DIRECTORY) {
            logger("workspace: skipping .git traversal at $relativePath", null)
            return DirectoryListResult.Success(
                WorkspaceDirectory(
                    relativePath = relativePath,
                    documentId = child.entry.documentId,
                    entries = emptyList(),
                    truncated = false,
                ),
            )
        }
        return listDirectoryInternal(relativePath, child.entry.documentId)
    }

    /**
     * Lists [relativeDirectory] (workspace-relative, `""` for the root).
     *
     * The parent directories must have been listed with this session first so
     * their ignore sources are known; otherwise the call fails with
     * [TreeError.NotFound] without querying the provider.
     */
    suspend fun listDirectory(
        relativeDirectory: String,
        documentId: String,
    ): DirectoryListResult = listDirectoryInternal(relativeDirectory, documentId)

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        // If a listing is in flight, its finally block closes the classifier once
        // it observes the closed flag, so native teardown never races with use.
        if (mutex.tryLock()) {
            try {
                closeClassifierOnce()
            } finally {
                mutex.unlock()
            }
        }
    }

    private fun closeClassifierOnce() {
        if (classifierClosed.compareAndSet(false, true)) {
            try {
                classifier.close()
            } catch (error: Exception) {
                logger("workspace: closing classifier failed", error)
            }
        }
    }

    private suspend fun listDirectoryInternal(
        relativeDirectory: String,
        documentId: String,
    ): DirectoryListResult {
        if (closed.get()) {
            logger("workspace: session is closed", null)
            return DirectoryListResult.Failure(TreeError.Io())
        }
        if (!isValidRelativeDirectory(relativeDirectory)) {
            logger("workspace: invalid relative directory $relativeDirectory", null)
            return DirectoryListResult.Failure(TreeError.Io())
        }
        if (relativeDirectory.split('/').any { it == GIT_DIRECTORY }) {
            logger("workspace: skipping .git traversal at $relativeDirectory", null)
            return DirectoryListResult.Success(
                WorkspaceDirectory(
                    relativePath = relativeDirectory,
                    documentId = documentId,
                    entries = emptyList(),
                    truncated = false,
                ),
            )
        }
        return mutex.withLock {
            try {
                if (closed.get()) {
                    logger("workspace: session is closed", null)
                    return@withLock DirectoryListResult.Failure(TreeError.Io())
                }
                if (depthOf(relativeDirectory) > maxDepth) {
                    logger("workspace: depth limit $maxDepth at $relativeDirectory", null)
                    return@withLock DirectoryListResult.Success(
                        WorkspaceDirectory(
                            relativePath = relativeDirectory,
                            documentId = documentId,
                            entries = emptyList(),
                            truncated = false,
                            depthLimited = true,
                        ),
                    )
                }
                val previouslyCounted = countedEntriesByDirectory[relativeDirectory] ?: 0
                val entriesOutsideDirectory = totalEntries - previouslyCounted
                if (entriesOutsideDirectory >= maxTotalEntries) {
                    logger("workspace: total entry limit $maxTotalEntries reached", null)
                    return@withLock DirectoryListResult.Success(
                        WorkspaceDirectory(
                            relativePath = relativeDirectory,
                            documentId = documentId,
                            entries = emptyList(),
                            truncated = true,
                        ),
                    )
                }
                val missingAncestor = missingAncestorDirectory(relativeDirectory)
                if (missingAncestor != null) {
                    logger("workspace: parent directory $missingAncestor was not listed", null)
                    return@withLock DirectoryListResult.Failure(TreeError.NotFound())
                }
                withContext(ioDispatcher) {
                    currentCoroutineContext().ensureActive()
                    val listing =
                        try {
                            lister.list(tree, documentId)
                        } catch (error: CancellationException) {
                            throw error
                        } catch (error: TreeError) {
                            return@withContext DirectoryListResult.Failure(error)
                        } catch (error: Exception) {
                            logger("workspace: listing $relativeDirectory failed", error)
                            return@withContext DirectoryListResult.Failure(TreeError.Io(error))
                        }
                    if (closed.get()) {
                        logger("workspace: session is closed", null)
                        return@withContext DirectoryListResult.Failure(TreeError.Io())
                    }
                    val loadedSources = loadIgnoreSources(relativeDirectory, listing.entries)
                    ignoreSourcesByDirectory[relativeDirectory] = loadedSources
                    if (closed.get()) {
                        logger("workspace: session is closed", null)
                        return@withContext DirectoryListResult.Failure(TreeError.Io())
                    }
                    val perDirectoryTruncated = listing.entries.size > maxEntriesPerDirectory
                    val afterPerDirectory =
                        if (perDirectoryTruncated) {
                            listing.entries.take(maxEntriesPerDirectory)
                        } else {
                            listing.entries
                        }
                    val remaining = (maxTotalEntries - entriesOutsideDirectory).coerceAtLeast(0)
                    val truncatedByTotal = afterPerDirectory.size > remaining
                    val entriesToClassify =
                        if (truncatedByTotal) {
                            afterPerDirectory.take(remaining)
                        } else {
                            afterPerDirectory
                        }
                    val classified = classifyEntries(relativeDirectory, entriesToClassify)
                    if (classified == null) {
                        return@withContext DirectoryListResult.Failure(TreeError.Io())
                    }
                    totalEntries = entriesOutsideDirectory + entriesToClassify.size
                    countedEntriesByDirectory[relativeDirectory] = entriesToClassify.size
                    DirectoryListResult.Success(
                        WorkspaceDirectory(
                            relativePath = relativeDirectory,
                            documentId = documentId,
                            entries = classified,
                            truncated = listing.truncated || perDirectoryTruncated || truncatedByTotal,
                        ),
                    )
                }
            } finally {
                if (closed.get()) closeClassifierOnce()
            }
        }
    }

    private suspend fun loadIgnoreSources(
        relativeDirectory: String,
        entries: List<TreeEntry>,
    ): List<IgnoreSource> =
        try {
            ignoreLoader.load(tree, relativeDirectory, entries)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            logger("workspace: reading ignore files of $relativeDirectory failed", error)
            emptyList()
        }

    private fun classifyEntries(
        relativeDirectory: String,
        entries: List<TreeEntry>,
    ): List<ClassifiedTreeEntry>? {
        val pushed = ArrayDeque<String>()
        return try {
            pushScope(pushed, "")
            var prefix = ""
            for (component in relativeDirectory.split('/')) {
                if (component.isEmpty()) continue
                prefix = if (prefix.isEmpty()) component else "$prefix/$component"
                pushScope(pushed, prefix)
            }
            classifier.classify(entries)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            logger("workspace: classifier failed for $relativeDirectory", error)
            null
        } finally {
            while (pushed.isNotEmpty()) {
                val scope = pushed.removeLast()
                try {
                    classifier.popScope()
                } catch (error: Exception) {
                    logger("workspace: popping classifier scope $scope failed", error)
                }
            }
        }
    }

    private fun pushScope(
        pushed: ArrayDeque<String>,
        relativeDirectory: String,
    ) {
        classifier.pushScope(
            relativeDirectory,
            ignoreSourcesByDirectory[relativeDirectory] ?: emptyList(),
        )
        pushed.addLast(relativeDirectory)
    }

    private fun missingAncestorDirectory(relativeDirectory: String): String? {
        if (relativeDirectory.isEmpty()) return null
        if (!ignoreSourcesByDirectory.containsKey("")) return ""
        val components = relativeDirectory.split('/')
        var prefix = ""
        for (index in 0 until components.size - 1) {
            prefix = if (prefix.isEmpty()) components[index] else "$prefix/${components[index]}"
            if (!ignoreSourcesByDirectory.containsKey(prefix)) return prefix
        }
        return null
    }

    private companion object {
        const val GIT_DIRECTORY = ".git"
    }
}

private fun depthOf(relativeDirectory: String): Int = if (relativeDirectory.isEmpty()) 0 else relativeDirectory.count { it == '/' } + 1

private fun joinRelativePath(
    parent: String,
    name: String,
): String = if (parent.isEmpty()) name else "$parent/$name"

internal fun isValidRelativeDirectory(relativeDirectory: String): Boolean {
    if (relativeDirectory.isEmpty()) return true
    if (relativeDirectory.startsWith("/") || relativeDirectory.endsWith("/")) return false
    return relativeDirectory.split('/').all { component ->
        component.isNotEmpty() &&
            component != "." &&
            component != ".." &&
            component.toByteArray(Charsets.UTF_8).size <= MAX_TREE_NAME_BYTES &&
            !component.contains('\u0000')
    }
}
