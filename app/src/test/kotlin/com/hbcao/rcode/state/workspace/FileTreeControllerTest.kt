package com.hbcao.rcode.state.workspace

import com.hbcao.rcode.platform.workspace.ClassifiedTreeEntry
import com.hbcao.rcode.platform.workspace.DirectoryListResult
import com.hbcao.rcode.platform.workspace.TreeEntry
import com.hbcao.rcode.platform.workspace.TreeEntryKind
import com.hbcao.rcode.platform.workspace.TreeError
import com.hbcao.rcode.platform.workspace.WorkspaceDirectory
import com.hbcao.rcode.platform.workspace.WorkspaceKey
import com.hbcao.rcode.platform.workspace.WorkspaceState
import com.hbcao.rcode.platform.workspace.WorkspaceStore
import com.hbcao.rcode.state.WorkspaceUiState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Lazy file-tree controller behavior against fake sessions and stores. */
@OptIn(ExperimentalCoroutinesApi::class)
class FileTreeControllerTest {
    private class FakeStore(
        private var workspace: WorkspaceState? = WORKSPACE_1,
        var expanded: Set<String> = emptySet(),
    ) : WorkspaceStore {
        private val flow = MutableStateFlow(workspace)
        val savedExpanded = mutableListOf<Set<String>>()
        var readFailed = false
        var readGate: CompletableDeferred<Unit>? = null

        override val state: Flow<WorkspaceState?> = flow

        override suspend fun save(state: WorkspaceState) {
            workspace = state
            flow.value = state
        }

        override suspend fun clear() {
            workspace = null
            flow.value = null
            expanded = emptySet()
        }

        override suspend fun readExpandedPaths(): Set<String> {
            readGate?.await()
            if (readFailed) throw IllegalStateException("corrupt expanded paths")
            return expanded
        }

        override suspend fun saveExpandedPaths(paths: Set<String>) {
            savedExpanded += paths
            expanded = paths
        }
    }

    private class FakeSource(
        val rootResult: DirectoryListResult = DirectoryListResult.Success(directory("")),
    ) : WorkspaceTreeSource {
        val rootResultRef = arrayOf(rootResult)
        val childResults = mutableMapOf<String, DirectoryListResult>()
        val childFailures = mutableMapOf<String, TreeError>()
        var rootGate = CompletableDeferred<Unit>().apply { complete(Unit) }
        val childGates = mutableMapOf<String, CompletableDeferred<Unit>>()
        val calls = mutableListOf<String>()
        val listedParents = mutableListOf<String>()
        var closed = false

        override suspend fun listRoot(): DirectoryListResult {
            calls += "root"
            rootGate.await()
            return rootResultRef[0]
        }

        override suspend fun listChild(
            parent: WorkspaceDirectory,
            child: ClassifiedTreeEntry,
        ): DirectoryListResult {
            val path = child.relativePath
            calls += path
            listedParents += parent.relativePath
            childGates[path]?.await()
            childFailures[path]?.let { return DirectoryListResult.Failure(it) }
            return childResults[path] ?: DirectoryListResult.Success(directory(path))
        }

        override fun close() {
            closed = true
        }
    }

    private fun TestScope.controller(
        source: WorkspaceTreeSource,
        store: WorkspaceStore? = FakeStore(),
        ioDispatcher: CoroutineDispatcher = StandardTestDispatcher(testScheduler),
        documentUriFor: ((WorkspaceKey, String) -> String)? = { key, id -> "${key.treeUri}/document/$id" },
        maxCachedEntries: Int = MAX_CACHED_TREE_ENTRIES,
    ): FileTreeController =
        FileTreeController(
            scope = this,
            sessionFactory = { source },
            store = store,
            ioDispatcher = ioDispatcher,
            documentUriFor = documentUriFor,
            maxCachedEntries = maxCachedEntries,
        )

    private fun TestScope.activate(
        controller: FileTreeController,
        workspace: WorkspaceState = WORKSPACE_1,
    ) {
        controller.onWorkspaceState(WorkspaceUiState.Active(workspace))
        advanceUntilIdle()
    }

    @Test
    fun `root is listed lazily on drawer open and children only when expanded`() =
        runTest {
            val src =
                FakeSource(
                    DirectoryListResult.Success(
                        directory(
                            "",
                            entry("src", "doc-src", TreeEntryKind.DIRECTORY),
                            entry("a.txt", "doc-a", TreeEntryKind.FILE),
                        ),
                    ),
                )
            src.childResults["src"] =
                DirectoryListResult.Success(
                    directory(
                        "src",
                        entry("b.kt", "doc-b", TreeEntryKind.FILE),
                    ),
                )
            val controller = controller(src)
            activate(controller)
            assertTrue(src.calls.isEmpty())

            controller.onDrawerOpened()
            advanceUntilIdle()
            assertEquals(listOf("root"), src.calls)
            assertEquals(
                listOf("src", "a.txt"),
                controller.state.value.rows
                    .map { it.name },
            )

            controller.toggleDirectory("src")
            advanceUntilIdle()
            assertEquals(listOf("root", "src"), src.calls)
            val rows = controller.state.value.rows
            assertEquals(listOf("src", "b.kt", "a.txt"), rows.map { it.name })
            assertEquals(2, rows.first { it.name == "b.kt" }.depth)
            assertTrue(rows.first { it.name == "src" }.expanded)

            controller.toggleDirectory("src")
            advanceUntilIdle()
            assertEquals(
                listOf("src", "a.txt"),
                controller.state.value.rows
                    .map { it.name },
            )
            assertFalse(
                controller.state.value.expandedPaths
                    .contains("src"),
            )
        }

    @Test
    fun `directory failure is isolated and retry recovers only that subtree`() =
        runTest {
            val src =
                FakeSource(
                    DirectoryListResult.Success(
                        directory(
                            "",
                            entry("bad", "doc-bad", TreeEntryKind.DIRECTORY),
                            entry("good", "doc-good", TreeEntryKind.DIRECTORY),
                        ),
                    ),
                )
            src.childFailures["bad"] = TreeError.PermissionDenied()
            src.childResults["good"] =
                DirectoryListResult.Success(
                    directory("good", entry("ok.txt", "doc-ok", TreeEntryKind.FILE)),
                )
            val controller = controller(src)
            activate(controller)
            controller.onDrawerOpened()
            advanceUntilIdle()

            controller.toggleDirectory("bad")
            advanceUntilIdle()
            controller.toggleDirectory("good")
            advanceUntilIdle()
            val failedRows = controller.state.value.rows
            assertTrue(failedRows.any { it.kind == FileTreeRowKind.ERROR && it.relativePath == "bad" })
            assertTrue(failedRows.any { it.name == "ok.txt" })
            val error = failedRows.first { it.kind == FileTreeRowKind.ERROR }.error
            assertTrue(error is TreeError.PermissionDenied)

            src.childFailures.remove("bad")
            src.childResults["bad"] =
                DirectoryListResult.Success(
                    directory("bad", entry("fixed.txt", "doc-fixed", TreeEntryKind.FILE)),
                )
            controller.retry("bad")
            advanceUntilIdle()
            val rows = controller.state.value.rows
            assertFalse(rows.any { it.kind == FileTreeRowKind.ERROR })
            assertTrue(rows.any { it.name == "fixed.txt" })
            assertTrue(rows.any { it.name == "ok.txt" })
        }

    @Test
    fun `truncated and depth flags produce hint rows under their directory`() =
        runTest {
            val src =
                FakeSource(
                    DirectoryListResult.Success(
                        directory(
                            "",
                            entry("big", "doc-big", TreeEntryKind.DIRECTORY),
                            entry("deep", "doc-deep", TreeEntryKind.DIRECTORY),
                        ),
                    ),
                )
            src.childResults["big"] =
                DirectoryListResult.Success(
                    directory("big", entry("one.txt", "doc-1", TreeEntryKind.FILE), truncated = true),
                )
            src.childResults["deep"] =
                DirectoryListResult.Success(
                    directory("deep", depthLimited = true),
                )
            val controller = controller(src)
            activate(controller)
            controller.onDrawerOpened()
            advanceUntilIdle()
            controller.toggleDirectory("big")
            controller.toggleDirectory("deep")
            advanceUntilIdle()

            val rows = controller.state.value.rows
            assertTrue(rows.any { it.kind == FileTreeRowKind.TRUNCATED && it.relativePath == "big" })
            assertTrue(rows.any { it.kind == FileTreeRowKind.DEPTH_LIMITED && it.relativePath == "deep" })
        }

    @Test
    fun `ignored entries are dimmed by default and filter is session only`() =
        runTest {
            val src =
                FakeSource(
                    DirectoryListResult.Success(
                        directory(
                            "",
                            entry("a.log", "doc-log", TreeEntryKind.FILE, ignored = true),
                            entry("b.txt", "doc-b", TreeEntryKind.FILE),
                        ),
                    ),
                )
            val controller = controller(src)
            activate(controller)
            controller.onDrawerOpened()
            advanceUntilIdle()

            val rows = controller.state.value.rows
            assertEquals(listOf("a.log", "b.txt"), rows.map { it.name })
            assertTrue(rows.first { it.name == "a.log" }.ignored)
            assertFalse(controller.state.value.hideIgnored)

            controller.setHideIgnored(true)
            assertEquals(
                listOf("b.txt"),
                controller.state.value.rows
                    .map { it.name },
            )
            assertTrue(controller.state.value.hideIgnored)

            controller.onWorkspaceState(
                WorkspaceUiState.Active(WORKSPACE_2),
            )
            advanceUntilIdle()
            assertFalse(controller.state.value.hideIgnored)
        }

    @Test
    fun `workspace switch cancels in-flight listing, closes session and clears state`() =
        runTest {
            val first = FakeSource()
            first.rootGate.complete(Unit)
            first.childGates["src"] = CompletableDeferred()
            first.rootResultRef[0] =
                DirectoryListResult.Success(
                    directory("", entry("src", "doc-src", TreeEntryKind.DIRECTORY)),
                )
            val second =
                FakeSource(
                    DirectoryListResult.Success(
                        directory("", entry("other.txt", "doc-other", TreeEntryKind.FILE)),
                    ),
                )
            val sources = ArrayDeque(listOf(first, second))
            val store = FakeStore()
            val controller =
                FileTreeController(
                    scope = this,
                    sessionFactory = { sources.removeFirst() },
                    store = store,
                    ioDispatcher = StandardTestDispatcher(testScheduler),
                    documentUriFor = { key, id -> "${key.treeUri}/document/$id" },
                )
            activate(controller)
            controller.onDrawerOpened()
            advanceUntilIdle()
            controller.toggleDirectory("src")
            advanceUntilIdle()
            assertTrue(
                controller.state.value.rows
                    .any { it.kind == FileTreeRowKind.LOADING },
            )
            val expansionBefore = store.savedExpanded.toList()

            controller.onWorkspaceState(WorkspaceUiState.Active(WORKSPACE_2))
            advanceUntilIdle()
            first.childGates.getValue("src").complete(Unit)
            advanceUntilIdle()

            assertTrue(first.closed)
            assertEquals(WORKSPACE_2.key, controller.state.value.workspaceKey)
            assertTrue(
                controller.state.value.rows
                    .isEmpty(),
            )
            assertTrue(
                controller.state.value.expandedPaths
                    .isEmpty(),
            )
            assertTrue(store.savedExpanded.drop(expansionBefore.size).contains(emptySet()))

            controller.onDrawerOpened()
            advanceUntilIdle()
            assertEquals(listOf("root"), second.calls)
            assertEquals(
                listOf("other.txt"),
                controller.state.value.rows
                    .map { it.name },
            )
        }

    @Test
    fun `stale root result from a refreshed session does not overwrite new rows`() =
        runTest {
            val first = FakeSource()
            first.rootGate = CompletableDeferred()
            val second =
                FakeSource(
                    DirectoryListResult.Success(
                        directory("", entry("new.txt", "doc-new", TreeEntryKind.FILE)),
                    ),
                )
            val sources = ArrayDeque(listOf(first, second))
            val controller =
                FileTreeController(
                    scope = this,
                    sessionFactory = { sources.removeFirst() },
                    store = FakeStore(),
                    ioDispatcher = StandardTestDispatcher(testScheduler),
                    documentUriFor = { key, id -> "${key.treeUri}/document/$id" },
                )
            activate(controller)
            controller.onDrawerOpened()
            advanceUntilIdle()
            controller.refresh()
            advanceUntilIdle()
            assertEquals(
                listOf("new.txt"),
                controller.state.value.rows
                    .map { it.name },
            )
            assertTrue(first.closed)

            first.rootGate.complete(Unit)
            advanceUntilIdle()
            assertEquals(
                listOf("new.txt"),
                controller.state.value.rows
                    .map { it.name },
            )
        }

    @Test
    fun `refresh reloads expanded directories and preserves expansion`() =
        runTest {
            val first =
                FakeSource(
                    DirectoryListResult.Success(
                        directory("", entry("src", "doc-src", TreeEntryKind.DIRECTORY)),
                    ),
                )
            first.rootGate.complete(Unit)
            first.childResults["src"] =
                DirectoryListResult.Success(
                    directory("src", entry("old.txt", "doc-old", TreeEntryKind.FILE)),
                )
            val second =
                FakeSource(
                    DirectoryListResult.Success(
                        directory("", entry("src", "doc-src", TreeEntryKind.DIRECTORY)),
                    ),
                )
            second.rootGate.complete(Unit)
            second.childResults["src"] =
                DirectoryListResult.Success(
                    directory("src", entry("fresh.txt", "doc-fresh", TreeEntryKind.FILE)),
                )
            val sources = ArrayDeque(listOf(first, second))
            val controller =
                FileTreeController(
                    scope = this,
                    sessionFactory = { sources.removeFirst() },
                    store = FakeStore(),
                    ioDispatcher = StandardTestDispatcher(testScheduler),
                    documentUriFor = { key, id -> "${key.treeUri}/document/$id" },
                )
            activate(controller)
            controller.onDrawerOpened()
            advanceUntilIdle()
            controller.toggleDirectory("src")
            advanceUntilIdle()
            assertTrue(
                controller.state.value.rows
                    .any { it.name == "old.txt" },
            )

            controller.refresh()
            advanceUntilIdle()

            assertTrue(first.closed)
            assertEquals(listOf("root", "src"), second.calls)
            assertEquals(setOf("src"), controller.state.value.expandedPaths)
            val rows = controller.state.value.rows
            assertTrue(rows.any { it.name == "fresh.txt" })
            assertFalse(rows.any { it.name == "old.txt" })
            assertTrue(rows.first { it.name == "src" }.expanded)
        }

    @Test
    fun `cache limit evicts oldest unexpanded directory and reloads it lazily`() =
        runTest {
            val src =
                FakeSource(
                    DirectoryListResult.Success(
                        directory(
                            "",
                            entry("a", "doc-a", TreeEntryKind.DIRECTORY),
                            entry("b", "doc-b", TreeEntryKind.DIRECTORY),
                        ),
                    ),
                )
            src.childResults["a"] =
                DirectoryListResult.Success(
                    directory(
                        "a",
                        entry("a1.txt", "doc-a1", TreeEntryKind.FILE),
                        entry("a2.txt", "doc-a2", TreeEntryKind.FILE),
                    ),
                )
            src.childResults["b"] =
                DirectoryListResult.Success(
                    directory(
                        "b",
                        entry("b1.txt", "doc-b1", TreeEntryKind.FILE),
                        entry("b2.txt", "doc-b2", TreeEntryKind.FILE),
                    ),
                )
            val controller = controller(src, maxCachedEntries = 4)
            activate(controller)
            controller.onDrawerOpened()
            advanceUntilIdle()
            controller.toggleDirectory("a")
            advanceUntilIdle()
            controller.toggleDirectory("a")
            advanceUntilIdle()
            controller.toggleDirectory("b")
            advanceUntilIdle()

            assertTrue(controller.cachedEntryCount <= 4)
            assertEquals(1, src.calls.count { it == "a" })
            assertFalse(
                controller.state.value.expandedPaths
                    .contains("a"),
            )

            controller.toggleDirectory("a")
            advanceUntilIdle()
            assertEquals(2, src.calls.count { it == "a" })
        }

    @Test
    fun `persisted expanded paths are restored on first root load`() =
        runTest {
            val store = FakeStore(expanded = setOf("src"))
            val src =
                FakeSource(
                    DirectoryListResult.Success(
                        directory("", entry("src", "doc-src", TreeEntryKind.DIRECTORY)),
                    ),
                )
            src.rootGate.complete(Unit)
            src.childResults["src"] =
                DirectoryListResult.Success(
                    directory("src", entry("inside.txt", "doc-in", TreeEntryKind.FILE)),
                )
            val controller = controller(src, store = store)
            activate(controller)
            controller.onDrawerOpened()
            advanceUntilIdle()

            assertEquals(setOf("src"), controller.state.value.expandedPaths)
            assertTrue(
                controller.state.value.rows
                    .any { it.name == "inside.txt" },
            )
            assertEquals(listOf("root", "src"), src.calls)
        }

    @Test
    fun `expanded paths read failure falls back to empty workspace still loads`() =
        runTest {
            val store = FakeStore(expanded = setOf("src")).apply { readFailed = true }
            val src =
                FakeSource(
                    DirectoryListResult.Success(
                        directory("", entry("src", "doc-src", TreeEntryKind.DIRECTORY)),
                    ),
                )
            src.rootGate.complete(Unit)
            val controller = controller(src, store = store)
            activate(controller)
            controller.onDrawerOpened()
            advanceUntilIdle()

            assertTrue(
                controller.state.value.expandedPaths
                    .isEmpty(),
            )
            assertEquals(listOf("root"), src.calls)
            assertTrue(
                controller.state.value.rows
                    .any { it.name == "src" },
            )
        }

    @Test
    fun `collapse and expand persist the expanded path set`() =
        runTest {
            val store = FakeStore()
            val src =
                FakeSource(
                    DirectoryListResult.Success(
                        directory("", entry("src", "doc-src", TreeEntryKind.DIRECTORY)),
                    ),
                )
            src.rootGate.complete(Unit)
            val controller = controller(src, store = store)
            activate(controller)
            controller.onDrawerOpened()
            advanceUntilIdle()

            controller.toggleDirectory("src")
            advanceUntilIdle()
            assertEquals(setOf("src"), store.savedExpanded.last())

            controller.toggleDirectory("src")
            advanceUntilIdle()
            assertEquals(emptySet<String>(), store.savedExpanded.last())
        }

    @Test
    fun `active file highlight matches the exact document URI`() =
        runTest {
            val src =
                FakeSource(
                    DirectoryListResult.Success(
                        directory(
                            "",
                            entry("a.txt", "doc-a", TreeEntryKind.FILE),
                            entry("b.txt", "doc-b", TreeEntryKind.FILE),
                        ),
                    ),
                )
            val controller = controller(src)
            activate(controller)
            controller.onDrawerOpened()
            advanceUntilIdle()

            controller.setActiveDocumentUri("${WORKSPACE_1.key.treeUri}/document/doc-b")
            val rows = controller.state.value.rows
            assertFalse(rows.first { it.name == "a.txt" }.isActive)
            assertTrue(rows.first { it.name == "b.txt" }.isActive)

            controller.setActiveDocumentUri("content://other/tree/root/document/doc-b")
            assertTrue(
                controller.state.value.rows
                    .none { it.isActive },
            )
        }

    @Test
    fun `cancelRefresh aborts an in-flight reload and keeps loaded rows`() =
        runTest {
            val first =
                FakeSource(
                    DirectoryListResult.Success(
                        directory("", entry("src", "doc-src", TreeEntryKind.DIRECTORY)),
                    ),
                )
            first.rootGate.complete(Unit)
            first.childResults["src"] =
                DirectoryListResult.Success(
                    directory("src", entry("old.txt", "doc-old", TreeEntryKind.FILE)),
                )
            val second = FakeSource()
            second.rootGate = CompletableDeferred()
            val sources = ArrayDeque(listOf(first, second))
            val controller =
                FileTreeController(
                    scope = this,
                    sessionFactory = { sources.removeFirst() },
                    store = FakeStore(),
                    ioDispatcher = StandardTestDispatcher(testScheduler),
                    documentUriFor = { key, id -> "${key.treeUri}/document/$id" },
                )
            activate(controller)
            controller.onDrawerOpened()
            advanceUntilIdle()
            controller.toggleDirectory("src")
            advanceUntilIdle()
            assertTrue(
                controller.state.value.rows
                    .any { it.name == "old.txt" },
            )

            controller.refresh()
            advanceUntilIdle()
            assertTrue(controller.state.value.rootLoading)
            controller.cancelRefresh()
            advanceUntilIdle()

            assertFalse(controller.state.value.rootLoading)
            assertTrue(
                controller.state.value.rows
                    .isEmpty(),
            )
            assertTrue(first.closed)
            assertFalse(second.closed)
        }

    @Test
    fun `close releases the session and clears workspace state`() =
        runTest {
            val src = FakeSource()
            val controller = controller(src)
            activate(controller)
            controller.onDrawerOpened()
            advanceUntilIdle()
            controller.close()
            assertTrue(src.closed)
            assertTrue(
                controller.state.value.rows
                    .isEmpty(),
            )
        }

    @Test
    fun `root toggle collapses before loading and expands lazily`() =
        runTest {
            val src =
                FakeSource(
                    DirectoryListResult.Success(
                        directory("", entry("a.txt", "doc-a", TreeEntryKind.FILE)),
                    ),
                )
            val controller = controller(src)
            activate(controller)
            assertTrue(controller.state.value.rootExpanded)

            controller.toggleRoot()
            assertFalse(controller.state.value.rootExpanded)
            assertTrue(
                controller.state.value.rows
                    .isEmpty(),
            )
            assertTrue(src.calls.isEmpty())

            controller.toggleRoot()
            assertTrue(controller.state.value.rootExpanded)
            advanceUntilIdle()
            assertEquals(listOf("root"), src.calls)
            assertEquals(
                listOf("a.txt"),
                controller.state.value.rows
                    .map { it.name },
            )
        }

    @Test
    fun `collapsing and expanding a folder reloads its current entries`() =
        runTest {
            val src =
                FakeSource(
                    DirectoryListResult.Success(
                        directory("", entry("src", "doc-src", TreeEntryKind.DIRECTORY)),
                    ),
                )
            src.childResults["src"] =
                DirectoryListResult.Success(
                    directory("src", entry("old.txt", "doc-old", TreeEntryKind.FILE)),
                )
            val controller = controller(src)
            activate(controller)
            controller.onDrawerOpened()
            advanceUntilIdle()
            controller.toggleDirectory("src")
            advanceUntilIdle()
            assertTrue(
                controller.state.value.rows
                    .any { it.name == "old.txt" },
            )

            src.childResults["src"] =
                DirectoryListResult.Success(
                    directory(
                        "src",
                        entry("old.txt", "doc-old", TreeEntryKind.FILE),
                        entry("new.txt", "doc-new", TreeEntryKind.FILE),
                    ),
                )
            controller.toggleDirectory("src")
            advanceUntilIdle()
            controller.toggleDirectory("src")
            advanceUntilIdle()

            assertEquals(2, src.calls.count { it == "src" })
            val rows = controller.state.value.rows
            assertTrue(rows.any { it.name == "new.txt" })
            assertTrue(rows.any { it.name == "old.txt" })

            src.childResults["src"] =
                DirectoryListResult.Success(
                    directory("src", entry("new.txt", "doc-new", TreeEntryKind.FILE)),
                )
            controller.toggleDirectory("src")
            advanceUntilIdle()
            controller.toggleDirectory("src")
            advanceUntilIdle()

            assertEquals(3, src.calls.count { it == "src" })
            assertFalse(
                controller.state.value.rows
                    .any { it.name == "old.txt" },
            )
        }

    @Test
    fun `collapsing and expanding a folder restores previously expanded subfolders`() =
        runTest {
            val src =
                FakeSource(
                    DirectoryListResult.Success(
                        directory("", entry("src", "doc-src", TreeEntryKind.DIRECTORY)),
                    ),
                )
            src.childResults["src"] =
                DirectoryListResult.Success(
                    directory("src", entry("sub", "doc-sub", TreeEntryKind.DIRECTORY)),
                )
            src.childResults["src/sub"] =
                DirectoryListResult.Success(
                    directory("src/sub", entry("inside.txt", "doc-in", TreeEntryKind.FILE)),
                )
            val controller = controller(src)
            activate(controller)
            controller.onDrawerOpened()
            advanceUntilIdle()
            controller.toggleDirectory("src")
            advanceUntilIdle()
            controller.toggleDirectory("src/sub")
            advanceUntilIdle()
            assertTrue(
                controller.state.value.rows
                    .any { it.name == "inside.txt" },
            )

            controller.toggleDirectory("src")
            advanceUntilIdle()
            assertFalse(
                controller.state.value.rows
                    .any { it.name == "sub" },
            )

            src.childResults["src/sub"] =
                DirectoryListResult.Success(
                    directory("src/sub", entry("fresh.txt", "doc-fresh", TreeEntryKind.FILE)),
                )
            controller.toggleDirectory("src")
            advanceUntilIdle()

            assertEquals(setOf("src", "src/sub"), controller.state.value.expandedPaths)
            val rows = controller.state.value.rows
            assertTrue(rows.any { it.name == "sub" && it.expanded })
            assertTrue(rows.any { it.name == "fresh.txt" })
            assertFalse(rows.any { it.name == "inside.txt" })
            assertEquals(2, src.calls.count { it == "src" })
            assertEquals(2, src.calls.count { it == "src/sub" })
        }

    @Test
    fun `collapsing root hides rows and restores expanded subfolders on expand`() =
        runTest {
            val store = FakeStore()
            val src =
                FakeSource(
                    DirectoryListResult.Success(
                        directory(
                            "",
                            entry("src", "doc-src", TreeEntryKind.DIRECTORY),
                            entry("a.txt", "doc-a", TreeEntryKind.FILE),
                        ),
                    ),
                )
            src.childResults["src"] =
                DirectoryListResult.Success(
                    directory("src", entry("b.kt", "doc-b", TreeEntryKind.FILE)),
                )
            val controller = controller(src, store = store)
            activate(controller)
            controller.onDrawerOpened()
            advanceUntilIdle()
            controller.toggleDirectory("src")
            advanceUntilIdle()
            assertEquals(
                listOf("src", "b.kt", "a.txt"),
                controller.state.value.rows
                    .map { it.name },
            )

            controller.toggleRoot()
            advanceUntilIdle()

            assertFalse(controller.state.value.rootExpanded)
            assertTrue(
                controller.state.value.rows
                    .isEmpty(),
            )
            assertTrue(
                controller.state.value.expandedPaths
                    .isEmpty(),
            )
            assertEquals(emptySet<String>(), store.savedExpanded.last())

            src.rootResultRef[0] =
                DirectoryListResult.Success(
                    directory(
                        "",
                        entry("src", "doc-src", TreeEntryKind.DIRECTORY),
                        entry("fresh.txt", "doc-fresh", TreeEntryKind.FILE),
                    ),
                )
            controller.toggleRoot()
            advanceUntilIdle()

            assertTrue(controller.state.value.rootExpanded)
            assertEquals(
                listOf("src", "b.kt", "fresh.txt"),
                controller.state.value.rows
                    .map { it.name },
            )
            assertEquals(setOf("src"), controller.state.value.expandedPaths)
            assertEquals(listOf("root", "src", "root", "src"), src.calls)
        }

    @Test
    fun `collapsing root during root load cancels it and expanding reloads`() =
        runTest {
            val src = FakeSource()
            src.rootGate = CompletableDeferred()
            src.rootResultRef[0] =
                DirectoryListResult.Success(
                    directory("", entry("a.txt", "doc-a", TreeEntryKind.FILE)),
                )
            val controller = controller(src)
            activate(controller)
            controller.onDrawerOpened()
            advanceUntilIdle()
            assertTrue(controller.state.value.rootLoading)

            controller.toggleRoot()
            advanceUntilIdle()
            assertFalse(controller.state.value.rootLoading)
            assertFalse(controller.state.value.rootExpanded)
            assertTrue(
                controller.state.value.rows
                    .isEmpty(),
            )

            src.rootGate.complete(Unit)
            controller.toggleRoot()
            advanceUntilIdle()
            assertTrue(controller.state.value.rootLoaded)
            assertEquals(listOf("root", "root"), src.calls)
            assertEquals(
                listOf("a.txt"),
                controller.state.value.rows
                    .map { it.name },
            )
        }

    @Test
    fun `unavailable workspace cancels and closes the session without listing`() =
        runTest {
            val src = FakeSource()
            val controller = controller(src)
            activate(controller)
            controller.onDrawerOpened()
            advanceUntilIdle()
            assertTrue(src.calls.isNotEmpty())

            controller.onWorkspaceState(
                WorkspaceUiState.Active(
                    WORKSPACE_1,
                    com.hbcao.rcode.platform.workspace.WorkspaceFailure.PermissionDenied,
                ),
            )
            advanceUntilIdle()

            assertTrue(src.closed)
            assertTrue(
                controller.state.value.rows
                    .isEmpty(),
            )
            assertEquals(null, controller.state.value.workspaceKey)
        }

    private companion object {
        val WORKSPACE_1 =
            WorkspaceState(
                key = WorkspaceKey("content://p/tree/primary%3AOne"),
                displayName = "One",
                canWrite = true,
                addedAtMillis = 1L,
            )
        val WORKSPACE_2 =
            WorkspaceState(
                key = WorkspaceKey("content://p/tree/primary%3ATwo"),
                displayName = "Two",
                canWrite = true,
                addedAtMillis = 2L,
            )

        fun entry(
            name: String,
            documentId: String,
            kind: TreeEntryKind,
            ignored: Boolean = false,
        ): ClassifiedTreeEntry =
            ClassifiedTreeEntry(
                entry =
                    TreeEntry(
                        name = name,
                        documentId = documentId,
                        kind = kind,
                    ),
                ignored = ignored,
                relativePath = name,
            )

        fun directory(
            path: String,
            vararg entries: ClassifiedTreeEntry,
            truncated: Boolean = false,
            depthLimited: Boolean = false,
        ): WorkspaceDirectory =
            WorkspaceDirectory(
                relativePath = path,
                documentId = "doc-$path",
                entries =
                    entries.map { item ->
                        if (path.isEmpty() || item.relativePath.startsWith("$path/")) {
                            item
                        } else {
                            item.copy(relativePath = "$path/${item.relativePath}")
                        }
                    },
                truncated = truncated,
                depthLimited = depthLimited,
            )
    }
}
