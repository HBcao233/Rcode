package com.hbcao.rcode.state.workspace

import com.hbcao.rcode.platform.workspace.ClassifiedTreeEntry
import com.hbcao.rcode.platform.workspace.DirectoryListResult
import com.hbcao.rcode.platform.workspace.TreeEntryKind
import com.hbcao.rcode.platform.workspace.TreeError
import com.hbcao.rcode.platform.workspace.WorkspaceDirectory
import com.hbcao.rcode.platform.workspace.WorkspaceKey
import com.hbcao.rcode.platform.workspace.WorkspaceStore
import com.hbcao.rcode.state.WorkspaceUiState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Lazy file-tree state for the single active workspace.
 *
 * Responsibilities:
 * - lists the root on the first drawer open and children only when expanded;
 * - keeps listings only in memory with a [maxCachedEntries] cap;
 * - isolates per-directory failures and exposes loading/error/truncated/depth rows;
 * - cancels in-flight listing and closes the old session on workspace switch,
 *   unavailable workspace, refresh, or [close];
 * - persists the expanded-path set in the workspace store (empty fallback);
 * - keeps "hide ignored" session-only and resets it on restart/workspace switch.
 *
 * All provider calls happen inside [WorkspaceTreeSource] on its IO dispatcher; this
 * controller never calls SAF directly.
 */
internal class FileTreeController(
    private val scope: CoroutineScope,
    private val sessionFactory: ((WorkspaceKey) -> WorkspaceTreeSource)?,
    private val store: WorkspaceStore?,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val documentUriFor: ((WorkspaceKey, String) -> String)? = null,
    private val maxCachedEntries: Int = MAX_CACHED_TREE_ENTRIES,
    private val logger: (String, Throwable?) -> Unit = { _, _ -> },
) : AutoCloseable {
    private class LoadedDirectory(
        val directory: WorkspaceDirectory,
        val loadedSeq: Long,
    )

    private val _state = MutableStateFlow(FileTreeState())

    /** Published file-tree state. */
    val state: StateFlow<FileTreeState> = _state.asStateFlow()

    private var workspaceGeneration = 0L
    private var listingGeneration = 0L
    private var workspaceKey: WorkspaceKey? = null
    private var lastKnownKey: WorkspaceKey? = null
    private var session: WorkspaceTreeSource? = null
    private val directories = LinkedHashMap<String, LoadedDirectory>()
    private val expandedPaths = LinkedHashSet<String>()
    private val rememberedExpandedPaths = mutableMapOf<String, Set<String>>()
    private val loadingPaths = mutableSetOf<String>()
    private val errors = mutableMapOf<String, TreeError>()
    private val jobs = mutableMapOf<String, Job>()
    private val loadTokens = mutableMapOf<String, Long>()
    private val persistMutex = Mutex()
    private val documentUriCache = mutableMapOf<String, String>()
    private var loadTokenSeq = 0L
    private var cacheSeq = 0L
    private var activationJob: Job? = null
    private var persistJob: Job? = null
    private var hideIgnored = false
    private var activeDocumentUri: String? = null
    private var rootLoaded = false
    private var rootLoading = false
    private var rootError: TreeError? = null
    private var rootExpanded = true
    private var clipboard: WorkspaceClipboardEntry? = null
    private var operationInProgress = false

    /** Number of entries currently retained in memory; exposed for controller tests. */
    internal val cachedEntryCount: Int get() = directories.values.sumOf { it.directory.entries.size }

    /** Applies a workspace state change; switches reset memory and persisted expansion. */
    fun onWorkspaceState(state: WorkspaceUiState) {
        when (state) {
            is WorkspaceUiState.Active -> {
                if (state.failure == null) {
                    bindWorkspace(state.workspace.key)
                } else {
                    deactivate(state.workspace.key)
                }
            }
            WorkspaceUiState.None -> deactivate(null)
        }
    }

    /** Lists the root the first time the drawer opens for an active workspace. */
    fun onDrawerOpened() {
        val key = workspaceKey ?: return
        if (rootLoaded || rootLoading || rootError != null) return
        if (session == null) {
            session = createSession(key)
            if (session == null) {
                rootError = TreeError.Io()
                publish()
                return
            }
        }
        startRootLoad()
    }

    /** Expands or collapses the directory at [relativePath]. */
    fun toggleDirectory(relativePath: String) {
        if (relativePath == ROOT_PATH) {
            return toggleRoot()
        }
        if (workspaceKey == null) return

        val parentPath = parentRelativePath(relativePath)
        val parent = directories[parentPath]?.directory ?: return
        val entry = findDirectory(parent, relativePath) ?: return
        if (relativePath in expandedPaths) {
            collapse(relativePath)
            return
        }

        expandedPaths.add(relativePath)
        val restored = rememberedExpandedPaths.remove(relativePath)
        if (restored != null && restored.isNotEmpty()) {
            expandedPaths.addAll(restored)
        }
        errors.remove(relativePath)
        schedulePersistExpanded()
        if (relativePath in loadingPaths) {
            publish()
            return
        }
        startChildLoad(relativePath, parent, entry)
    }

    /** Retries a failed directory listing; the empty path retries the root. */
    fun retry(relativePath: String) {
        val key = workspaceKey ?: return
        if (relativePath.isEmpty()) {
            if (rootLoading) return
            rootError = null
            rootLoaded = false
            directories.remove(ROOT_PATH)
            if (session == null) {
                session = createSession(key)
                if (session == null) {
                    rootError = TreeError.Io()
                    publish()
                    return
                }
            }
            startRootLoad()
            return
        }
        val parentPath = parentRelativePath(relativePath)
        val parent = directories[parentPath]?.directory ?: return
        val entry = findDirectory(parent, relativePath) ?: return
        errors.remove(relativePath)
        if (expandedPaths.add(relativePath)) schedulePersistExpanded()
        if (relativePath in loadingPaths) {
            publish()
            return
        }
        startChildLoad(relativePath, parent, entry)
    }

    /** Session-only visibility toggle for ignored entries. */
    fun setHideIgnored(hide: Boolean) {
        if (hideIgnored == hide) return
        hideIgnored = hide
        publish()
    }

    /** Active tab document URI used for exact-match highlighting. */
    fun setActiveDocumentUri(uri: String?) {
        if (activeDocumentUri == uri) return
        activeDocumentUri = uri
        publish()
    }

    /** Stores the single in-memory clipboard entry for this workspace. */
    fun setClipboard(entry: WorkspaceClipboardEntry?) {
        if (clipboard == entry) return
        clipboard = entry
        publish()
    }

    /** Clears the in-memory clipboard entry. */
    fun clearClipboard() {
        setClipboard(null)
    }

    /** Publishes whether a file operation is currently running. */
    fun setOperationInProgress(inProgress: Boolean) {
        if (operationInProgress == inProgress) return
        operationInProgress = inProgress
        publish()
    }

    /**
     * Display names currently cached directly under [directoryPath], or `null` when
     * that directory has not been listed yet.
     */
    fun siblingNames(directoryPath: String): Set<String>? {
        val loaded = directories[directoryPath] ?: return null
        return loaded.directory.entries.mapTo(mutableSetOf()) { it.entry.name }
    }

    /** Reloads the directory after creating an entry inside it. */
    fun invalidateAfterCreate(parentPath: String) {
        reloadDirectory(parentPath)
    }

    /** Reloads the parent and drops the old subtree after a rename. */
    fun invalidateAfterRename(
        oldPath: String,
        newPath: String,
        isDirectory: Boolean,
    ) {
        val sourceParent = parentRelativePath(oldPath)
        if (isDirectory) pruneSubtree(oldPath)
        reloadDirectory(sourceParent)
        if (!isDirectory && newPath.isNotEmpty()) {
            // A file rename only changes the parent listing.
        }
    }

    /** Reloads both parents and drops the old subtree after moving an entry. */
    fun invalidateAfterMove(
        sourceParentPath: String,
        targetParentPath: String,
        sourcePath: String,
        targetPath: String,
        isDirectory: Boolean,
    ) {
        if (isDirectory) pruneSubtree(sourcePath)
        if (sourceParentPath == targetParentPath) {
            reloadDirectory(sourceParentPath)
        } else {
            reloadDirectory(sourceParentPath)
            reloadDirectory(targetParentPath)
        }
    }

    /** Reloads the parent and drops the deleted subtree. */
    fun invalidateAfterDelete(
        parentPath: String,
        deletedPath: String,
        isDirectory: Boolean,
    ) {
        if (isDirectory) pruneSubtree(deletedPath)
        reloadDirectory(parentPath)
    }

    /** Clears the clipboard and operation flag without touching the tree cache. */
    fun resetOperationState() {
        operationInProgress = false
        clipboard = null
        publish()
    }

    /**
     * Drops all cached listings, closes the enumeration session and lists the root
     * again, restoring the current expanded paths. An in-flight refresh is cancelled.
     */
    fun refresh() {
        val key = workspaceKey ?: return
        listingGeneration++
        cancelListingJobs()
        closeSession()
        directories.clear()
        loadingPaths.clear()
        errors.clear()
        loadTokens.clear()
        rootLoaded = false
        rootLoading = false
        rootError = null
        session = createSession(key)
        publish()
        if (session == null) {
            rootError = TreeError.Io()
            publish()
            return
        }
        startRootLoad()
    }

    /** Expands or collapses the workspace root, cancelling loads and expansion when collapsed. */
    fun toggleRoot() {
        val key = workspaceKey ?: return
        if (rootExpanded) {
            rootExpanded = false
            rememberedExpandedPaths[ROOT_PATH] = expandedPaths.toSet()
            if (expandedPaths.isNotEmpty()) {
                expandedPaths.clear()
                schedulePersistExpanded()
            }
            cancelListingJobs()
            directories.clear()
            loadingPaths.clear()
            errors.clear()
            loadTokens.clear()
            cancelRootLoad()
            rootError = null
            publish()
            return
        }

        rootExpanded = true
        rootError = null
        val restored = rememberedExpandedPaths.remove(ROOT_PATH)
        if (restored != null && restored.isNotEmpty()) {
            expandedPaths.addAll(restored)
            schedulePersistExpanded()
        }
        if (session == null) {
            session = createSession(key)
            if (session == null) {
                rootError = TreeError.Io()
                publish()
                return
            }
        }
        cancelRootLoad()
        rootLoaded = false
        startRootLoad()
    }

    /** Cancels in-flight root/child/restore listing and keeps already loaded rows. */
    fun cancelRefresh() {
        val hasLoads = rootLoading || loadingPaths.isNotEmpty() || jobs.values.any { it.isActive }
        if (!hasLoads) return
        listingGeneration++
        cancelListingJobs()
        loadTokens.clear()
        loadingPaths.clear()
        if (rootLoading) {
            rootLoading = false
            rootLoaded = false
            directories.clear()
            errors.clear()
        } else {
            val missing = expandedPaths.filter { !directories.containsKey(it) }.toSet()
            if (missing.isNotEmpty()) {
                expandedPaths.removeAll(missing)
                schedulePersistExpanded()
            }
        }
        publish()
    }

    override fun close() {
        workspaceGeneration++
        listingGeneration++
        cancelListingJobs()
        activationJob?.cancel()
        activationJob = null
        persistJob?.cancel()
        persistJob = null
        closeSession()
        directories.clear()
        expandedPaths.clear()
        loadingPaths.clear()
        errors.clear()
        loadTokens.clear()
        workspaceKey = null
        rootLoaded = false
        rootLoading = false
        rootError = null
        rootExpanded = true
        clipboard = null
        operationInProgress = false
        rememberedExpandedPaths.clear()
    }

    private fun bindWorkspace(key: WorkspaceKey) {
        if (workspaceKey == key) return
        val previous = lastKnownKey
        val switched = previous != null && previous != key
        teardownActive()
        workspaceKey = key
        lastKnownKey = key
        hideIgnored = false
        clipboard = null
        operationInProgress = false
        expandedPaths.clear()
        rememberedExpandedPaths.clear()
        publish()
        val wsGen = workspaceGeneration
        activationJob =
            scope.launch {
                persistMutex.withLock {
                    if (wsGen != workspaceGeneration) return@withLock
                    try {
                        if (switched) {
                            withContext(ioDispatcher) { store?.saveExpandedPaths(emptySet()) }
                        }
                        val restored =
                            try {
                                withContext(ioDispatcher) { store?.readExpandedPaths() }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                logger("workspace: reading expanded paths failed", e)
                                emptySet()
                            } ?: emptySet()
                        if (wsGen != workspaceGeneration) return@withLock
                        val sane =
                            restored
                                .filter { it.isNotEmpty() && isValidRelativeDirectory(it) }
                                .toSet()
                        expandedPaths.clear()
                        expandedPaths.addAll(sane)
                        publish()
                        if (rootLoaded && workspaceKey == key) {
                            session?.let { startRestoreExpanded(it) }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        logger("workspace: loading expanded paths failed", e)
                    }
                }
            }
    }

    private fun deactivate(knownKey: WorkspaceKey?) {
        if (knownKey != null) lastKnownKey = knownKey
        teardownActive()
        expandedPaths.clear()
        hideIgnored = false
        clipboard = null
        operationInProgress = false
        publish()
    }

    private fun teardownActive() {
        workspaceGeneration++
        listingGeneration++
        cancelListingJobs()
        activationJob?.cancel()
        activationJob = null
        persistJob?.cancel()
        persistJob = null
        closeSession()
        workspaceKey = null
        directories.clear()
        loadingPaths.clear()
        errors.clear()
        loadTokens.clear()
        documentUriCache.clear()
        rootLoaded = false
        rootLoading = false
        rootError = null
        rootExpanded = true
        clipboard = null
        operationInProgress = false
        rememberedExpandedPaths.clear()
    }

    private fun cancelRootLoad() {
        if (!rootLoading) return
        rootLoading = false
        rootLoaded = false
        loadTokens.remove(ROOT_PATH)
        jobs.remove(ROOT_PATH)?.cancel()
    }

    private fun createSession(key: WorkspaceKey): WorkspaceTreeSource? {
        val factory = sessionFactory ?: return null
        return try {
            factory(key)
        } catch (e: Exception) {
            logger("workspace: creating enumeration session failed", e)
            null
        }
    }

    private fun closeSession() {
        val current = session ?: return
        session = null
        try {
            current.close()
        } catch (e: Exception) {
            logger("workspace: closing enumeration session failed", e)
        }
    }

    private fun cancelListingJobs() {
        jobs.values.forEach { it.cancel() }
        jobs.clear()
    }

    private fun startRootLoad() {
        val currentSession = session ?: return
        if (rootLoading || rootLoaded) return
        val gen = listingGeneration
        val wsGen = workspaceGeneration
        val token = ++loadTokenSeq
        loadTokens[ROOT_PATH] = token
        rootLoading = true
        rootError = null
        publish()
        val job =
            scope.launch {
                val result =
                    try {
                        currentSession.listRoot()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        logger("workspace: listing root failed", e)
                        DirectoryListResult.Failure(TreeError.Io(e))
                    }
                if (gen != listingGeneration || wsGen != workspaceGeneration) return@launch
                if (loadTokens[ROOT_PATH] != token) return@launch
                loadTokens.remove(ROOT_PATH)
                jobs.remove(ROOT_PATH)
                rootLoading = false
                when (result) {
                    is DirectoryListResult.Success -> {
                        rootLoaded = true
                        rootError = null
                        errors.remove(ROOT_PATH)
                        putDirectory(ROOT_PATH, result.directory)
                        publish()
                        startRestoreExpanded(currentSession)
                    }

                    is DirectoryListResult.Failure -> {
                        rootError = result.error
                        publish()
                    }
                }
            }
        jobs[ROOT_PATH] = job
    }

    private fun startChildLoad(
        relativePath: String,
        parent: WorkspaceDirectory,
        entry: ClassifiedTreeEntry,
    ) {
        val currentSession = session ?: return
        val gen = listingGeneration
        val wsGen = workspaceGeneration
        val token = ++loadTokenSeq
        loadTokens[relativePath] = token
        loadingPaths.add(relativePath)
        errors.remove(relativePath)
        publish()
        val job =
            scope.launch {
                val result =
                    try {
                        currentSession.listChild(parent, entry)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        logger("workspace: listing $relativePath failed", e)
                        DirectoryListResult.Failure(TreeError.Io(e))
                    }
                if (gen != listingGeneration || wsGen != workspaceGeneration) return@launch
                if (loadTokens[relativePath] != token) return@launch
                loadTokens.remove(relativePath)
                jobs.remove(relativePath)
                loadingPaths.remove(relativePath)
                when (result) {
                    is DirectoryListResult.Success -> {
                        errors.remove(relativePath)
                        putDirectory(relativePath, result.directory)
                    }

                    is DirectoryListResult.Failure -> {
                        errors[relativePath] = result.error
                    }
                }
                publish()
                if (result is DirectoryListResult.Success &&
                    expandedPaths.any { it.startsWith("$relativePath/") }
                ) {
                    startRestoreExpanded(currentSession)
                }
            }
        jobs[relativePath] = job
    }

    private fun startRestoreExpanded(currentSession: WorkspaceTreeSource) {
        if (expandedPaths.isEmpty()) return
        if (jobs[RESTORE_KEY]?.isActive == true) return
        val gen = listingGeneration
        val wsGen = workspaceGeneration
        val job =
            scope.launch {
                val paths =
                    expandedPaths.toList().sortedWith(
                        compareBy<String> { path -> path.count { it == '/' } }
                            .thenBy { it },
                    )
                var changed = false
                for (path in paths) {
                    if (gen != listingGeneration || wsGen != workspaceGeneration) return@launch
                    if (path !in expandedPaths) continue
                    if (directories.containsKey(path)) continue
                    val parentPath = parentRelativePath(path)
                    val parent = directories[parentPath]?.directory
                    val entry = parent?.let { findDirectory(it, path) }
                    if (parent == null || entry == null) {
                        val removed =
                            expandedPaths.filter { it == path || it.startsWith("$path/") }.toSet()
                        if (removed.isNotEmpty()) {
                            expandedPaths.removeAll(removed)
                            changed = true
                        }
                        continue
                    }
                    if (path in loadingPaths) continue
                    val token = ++loadTokenSeq
                    loadTokens[path] = token
                    loadingPaths.add(path)
                    errors.remove(path)
                    publish()
                    val result =
                        try {
                            currentSession.listChild(parent, entry)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            logger("workspace: listing $path failed", e)
                            DirectoryListResult.Failure(TreeError.Io(e))
                        }
                    if (gen != listingGeneration || wsGen != workspaceGeneration) return@launch
                    if (loadTokens[path] != token) continue
                    loadTokens.remove(path)
                    loadingPaths.remove(path)
                    if (path in expandedPaths) {
                        when (result) {
                            is DirectoryListResult.Success -> {
                                errors.remove(path)
                                putDirectory(path, result.directory)
                            }

                            is DirectoryListResult.Failure -> {
                                errors[path] = result.error
                            }
                        }
                    } else if (result is DirectoryListResult.Success) {
                        putDirectory(path, result.directory)
                    }
                    publish()
                }
                jobs.remove(RESTORE_KEY)
                if (changed) schedulePersistExpanded()
            }
        jobs[RESTORE_KEY] = job
    }

    private fun collapse(relativePath: String) {
        val prefix = "$relativePath/"
        val removed =
            expandedPaths.filter { it == relativePath || it.startsWith(prefix) }.toSet()
        rememberedExpandedPaths[relativePath] = (removed - relativePath).toSet()
        if (removed.isNotEmpty()) {
            expandedPaths.removeAll(removed)
            schedulePersistExpanded()
        }
        for (path in removed) {
            loadingPaths.remove(path)
            errors.remove(path)
            loadTokens.remove(path)
            jobs.remove(path)?.cancel()
        }
        val cached =
            directories.keys.filter { it == relativePath || it.startsWith(prefix) }.toList()
        for (path in cached) {
            directories.remove(path)
            loadingPaths.remove(path)
            errors.remove(path)
            loadTokens.remove(path)
            jobs.remove(path)?.cancel()
        }
        publish()
    }

    private fun putDirectory(
        relativePath: String,
        directory: WorkspaceDirectory,
    ) {
        directories[relativePath] = LoadedDirectory(directory, ++cacheSeq)
        enforceCacheLimit()
    }

    private fun enforceCacheLimit() {
        var total = cachedEntryCount
        if (total <= maxCachedEntries) return
        val candidates =
            directories.keys
                .filter { it.isNotEmpty() && it !in loadingPaths && jobs[it]?.isActive != true }
                .sortedWith(
                    compareBy<String> { if (it in expandedPaths) 1 else 0 }
                        .thenBy { directories[it]?.loadedSeq ?: 0L },
                )
        var expansionChanged = false
        for (path in candidates) {
            if (total <= maxCachedEntries) break
            if (!directories.containsKey(path)) continue
            val prefix = "$path/"
            val removedExpanded =
                expandedPaths.filter { it == path || it.startsWith(prefix) }.toSet()
            if (removedExpanded.isNotEmpty()) {
                expandedPaths.removeAll(removedExpanded)
                expansionChanged = true
            }
            val cachePaths =
                directories.keys.filter { it == path || it.startsWith(prefix) }
            for (cachePath in cachePaths) {
                val loaded = directories.remove(cachePath) ?: continue
                total -= loaded.directory.entries.size
                loadingPaths.remove(cachePath)
                errors.remove(cachePath)
                loadTokens.remove(cachePath)
                jobs.remove(cachePath)?.cancel()
            }
        }
        if (expansionChanged) schedulePersistExpanded()
    }

    private fun reloadDirectory(relativePath: String) {
        if (workspaceKey == null) return
        if (relativePath.isEmpty()) {
            val key = workspaceKey ?: return
            if (session == null) {
                session = createSession(key)
                if (session == null) {
                    rootError = TreeError.Io()
                    publish()
                    return
                }
            }
            cancelRootLoad()
            rootLoaded = false
            rootError = null
            startRootLoad()
            return
        }
        val parentPath = parentRelativePath(relativePath)
        val parent = directories[parentPath]?.directory ?: return
        val entry = findDirectory(parent, relativePath) ?: return
        jobs[relativePath]?.cancel()
        jobs.remove(relativePath)
        loadingPaths.remove(relativePath)
        loadTokens.remove(relativePath)
        startChildLoad(relativePath, parent, entry)
    }

    private fun pruneSubtree(relativePath: String) {
        val prefix = "$relativePath/"
        rememberedExpandedPaths.keys
            .filter { it == relativePath || it.startsWith(prefix) }
            .forEach { rememberedExpandedPaths.remove(it) }
        for (key in rememberedExpandedPaths.keys.toList()) {
            val remaining =
                rememberedExpandedPaths[key]
                    .orEmpty()
                    .filterNot { it == relativePath || it.startsWith(prefix) }
                    .toSet()
            if (remaining.isEmpty()) {
                rememberedExpandedPaths.remove(key)
            } else {
                rememberedExpandedPaths[key] = remaining
            }
        }
        val expiredPaths =
            directories.keys.filter { it == relativePath || it.startsWith(prefix) }.toList()
        for (path in expiredPaths) {
            directories.remove(path)
            loadingPaths.remove(path)
            errors.remove(path)
            loadTokens.remove(path)
            jobs.remove(path)?.cancel()
        }
        val expiredExpanded =
            expandedPaths.filter { it == relativePath || it.startsWith(prefix) }.toSet()
        if (expiredExpanded.isNotEmpty()) {
            expandedPaths.removeAll(expiredExpanded)
            schedulePersistExpanded()
        }
    }

    private fun schedulePersistExpanded() {
        val targetStore = store ?: return
        val wsGen = workspaceGeneration
        val snapshot = expandedPaths.toSet()
        persistJob?.cancel()
        persistJob =
            scope.launch {
                persistMutex.withLock {
                    if (wsGen != workspaceGeneration) return@withLock
                    try {
                        withContext(ioDispatcher) { targetStore.saveExpandedPaths(snapshot) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        logger("workspace: saving expanded paths failed", e)
                    }
                }
            }
    }

    private fun publish() {
        val rows = buildRows()
        val next =
            FileTreeState(
                workspaceKey = workspaceKey,
                hideIgnored = hideIgnored,
                expandedPaths = expandedPaths.toSet(),
                rootLoaded = rootLoaded,
                rootLoading = rootLoading,
                rootError = rootError,
                rootExpanded = rootExpanded,
                rootDocumentId = directories[ROOT_PATH]?.directory?.documentId,
                rows = rows,
                activeDocumentUri = activeDocumentUri,
                clipboard = clipboard,
                operationInProgress = operationInProgress,
            )
        if (_state.value != next) _state.value = next
    }

    private fun buildRows(): List<FileTreeRow> {
        val key = workspaceKey ?: return emptyList()
        if (!rootExpanded) return emptyList()
        val rows = mutableListOf<FileTreeRow>()

        val rootFailure = rootError
        if (rootFailure != null) {
            rows +=
                FileTreeRow(
                    key = "error:$ROOT_PATH",
                    relativePath = ROOT_PATH,
                    depth = 1,
                    kind = FileTreeRowKind.ERROR,
                    error = rootFailure,
                )
            return rows
        }
        if (!rootLoaded) {
            if (rootLoading) {
                rows +=
                    FileTreeRow(
                        key = "loading:$ROOT_PATH",
                        relativePath = ROOT_PATH,
                        depth = 1,
                        kind = FileTreeRowKind.LOADING,
                    )
            }
            return rows
        }

        appendEntries(rows, key, ROOT_PATH, 1)

        val root = directories[ROOT_PATH]?.directory
        if (root?.truncated == true) {
            rows +=
                FileTreeRow(
                    key = "truncated:$ROOT_PATH",
                    relativePath = ROOT_PATH,
                    depth = 1,
                    kind = FileTreeRowKind.TRUNCATED,
                )
        }
        if (root?.depthLimited == true) {
            rows +=
                FileTreeRow(
                    key = "depth:$ROOT_PATH",
                    relativePath = ROOT_PATH,
                    depth = 1,
                    kind = FileTreeRowKind.DEPTH_LIMITED,
                )
        }

        return rows
    }

    private fun appendEntries(
        rows: MutableList<FileTreeRow>,
        workspaceKey: WorkspaceKey,
        directoryPath: String,
        depth: Int,
    ) {
        val loaded = directories[directoryPath] ?: return
        for (entry in loaded.directory.entries) {
            if (hideIgnored && entry.ignored) continue
            val path = entry.relativePath
            val isDirectory = entry.entry.kind == TreeEntryKind.DIRECTORY
            val expanded = isDirectory && path in expandedPaths
            val isActive =
                !isDirectory &&
                    activeDocumentUri != null &&
                    documentUriFor != null &&
                    documentUriFor(workspaceKey, entry.entry.documentId) == activeDocumentUri
            rows +=
                FileTreeRow(
                    key = "entry:$path",
                    relativePath = path,
                    depth = depth,
                    kind = FileTreeRowKind.ENTRY,
                    name = entry.entry.name,
                    documentId = entry.entry.documentId,
                    parentDocumentId = loaded.directory.documentId,
                    isDirectory = isDirectory,
                    ignored = entry.ignored,
                    expanded = expanded,
                    isActive = isActive,
                )
            if (!isDirectory || !expanded) continue
            val failure = errors[path]
            if (failure != null) {
                rows +=
                    FileTreeRow(
                        key = "error:$path",
                        relativePath = path,
                        depth = depth + 1,
                        kind = FileTreeRowKind.ERROR,
                        error = failure,
                    )
                continue
            }
            if (path in loadingPaths) {
                rows +=
                    FileTreeRow(
                        key = "loading:$path",
                        relativePath = path,
                        depth = depth + 1,
                        kind = FileTreeRowKind.LOADING,
                    )
                continue
            }
            val child = directories[path]
            if (child == null) {
                rows +=
                    FileTreeRow(
                        key = "loading:$path",
                        relativePath = path,
                        depth = depth + 1,
                        kind = FileTreeRowKind.LOADING,
                    )
                continue
            }
            appendEntries(rows, workspaceKey, path, depth + 1)
            if (child.directory.truncated) {
                rows +=
                    FileTreeRow(
                        key = "truncated:$path",
                        relativePath = path,
                        depth = depth + 1,
                        kind = FileTreeRowKind.TRUNCATED,
                    )
            }
            if (child.directory.depthLimited) {
                rows +=
                    FileTreeRow(
                        key = "depth:$path",
                        relativePath = path,
                        depth = depth + 1,
                        kind = FileTreeRowKind.DEPTH_LIMITED,
                    )
            }
        }
    }

    private fun findDirectory(
        parent: WorkspaceDirectory,
        relativePath: String,
    ): ClassifiedTreeEntry? =
        parent.entries.firstOrNull {
            it.relativePath == relativePath && it.entry.kind == TreeEntryKind.DIRECTORY
        }

    private companion object {
        const val ROOT_PATH = ""
        const val RESTORE_KEY = "@restore"
    }
}
