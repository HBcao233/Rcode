package com.hbcao.rcode.state.workspace

import com.hbcao.rcode.platform.workspace.ClassifiedTreeEntry
import com.hbcao.rcode.platform.workspace.DirectoryListResult
import com.hbcao.rcode.platform.workspace.TreeEntry
import com.hbcao.rcode.platform.workspace.TreeEntryKind
import com.hbcao.rcode.platform.workspace.WorkspaceDirectory
import com.hbcao.rcode.platform.workspace.WorkspaceKey
import com.hbcao.rcode.platform.workspace.WorkspaceState
import com.hbcao.rcode.platform.workspace.WorkspaceStore
import com.hbcao.rcode.state.WorkspaceUiState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Invalidation, clipboard and operation state of the file-tree controller. */
@OptIn(ExperimentalCoroutinesApi::class)
class FileTreeMutationTest {
    private class FakeStore(
        var expanded: Set<String> = emptySet(),
    ) : WorkspaceStore {
        private val flow = MutableStateFlow<WorkspaceState?>(WORKSPACE)
        val savedExpanded = mutableListOf<Set<String>>()

        override val state: Flow<WorkspaceState?> = flow

        override suspend fun save(state: WorkspaceState) {
            flow.value = state
        }

        override suspend fun clear() {
            flow.value = null
            expanded = emptySet()
        }

        override suspend fun readExpandedPaths(): Set<String> = expanded

        override suspend fun saveExpandedPaths(paths: Set<String>) {
            savedExpanded += paths
            expanded = paths
        }
    }

    private class FakeSource : WorkspaceTreeSource {
        val results = mutableMapOf<String, DirectoryListResult>()
        val calls = mutableListOf<String>()

        override suspend fun listRoot(): DirectoryListResult {
            calls += "root"
            return results.getValue("")
        }

        override suspend fun listChild(
            parent: WorkspaceDirectory,
            child: ClassifiedTreeEntry,
        ): DirectoryListResult {
            calls += child.relativePath
            return results[child.relativePath] ?: DirectoryListResult.Success(emptyDir(child.relativePath))
        }

        override fun close() = Unit
    }

    @Test
    fun `create invalidation reloads only the target directory`() =
        runTest {
            val source = FakeSource()
            source.results[""] =
                DirectoryListResult.Success(
                    directory("", entry("", "src", "doc-src", TreeEntryKind.DIRECTORY)),
                )
            source.results["src"] =
                DirectoryListResult.Success(
                    directory("src", entry("src", "a.txt", "doc-a", TreeEntryKind.FILE)),
                )
            val controller =
                FileTreeController(
                    scope = this,
                    sessionFactory = { source },
                    store = FakeStore(),
                    ioDispatcher = StandardTestDispatcher(testScheduler),
                    documentUriFor = { key, id -> "${key.treeUri}/document/$id" },
                )
            controller.onWorkspaceState(WorkspaceUiState.Active(WORKSPACE))
            advanceUntilIdle()
            controller.onDrawerOpened()
            advanceUntilIdle()
            controller.toggleDirectory("src")
            advanceUntilIdle()
            source.calls.clear()

            source.results["src"] =
                DirectoryListResult.Success(
                    directory(
                        "src",
                        entry("src", "a.txt", "doc-a", TreeEntryKind.FILE),
                        entry("src", "b.txt", "doc-b", TreeEntryKind.FILE),
                    ),
                )
            controller.invalidateAfterCreate("src")
            advanceUntilIdle()

            assertEquals(listOf("src"), source.calls)
            assertTrue(
                controller.state.value.rows
                    .any { it.name == "b.txt" },
            )
            assertEquals(
                "doc-src",
                controller.state.value.rows
                    .first { it.name == "src" }
                    .documentId,
            )
            assertEquals(
                "doc-",
                controller.state.value.rows
                    .first { it.name == "src" }
                    .parentDocumentId,
            )
            assertEquals("doc-", controller.state.value.rootDocumentId)
        }

    @Test
    fun `delete folder prunes its expanded subtree and persists the change`() =
        runTest {
            val store = FakeStore(expanded = setOf("src", "src/sub"))
            val source = FakeSource()
            source.results[""] =
                DirectoryListResult.Success(
                    directory("", entry("", "src", "doc-src", TreeEntryKind.DIRECTORY)),
                )
            source.results["src"] =
                DirectoryListResult.Success(
                    directory("src", entry("src", "sub", "doc-sub", TreeEntryKind.DIRECTORY)),
                )
            source.results["src/sub"] =
                DirectoryListResult.Success(
                    directory("src/sub", entry("src/sub", "a.txt", "doc-a", TreeEntryKind.FILE)),
                )
            val controller =
                FileTreeController(
                    scope = this,
                    sessionFactory = { source },
                    store = store,
                    ioDispatcher = StandardTestDispatcher(testScheduler),
                    documentUriFor = { key, id -> "${key.treeUri}/document/$id" },
                )
            controller.onWorkspaceState(WorkspaceUiState.Active(WORKSPACE))
            advanceUntilIdle()
            controller.onDrawerOpened()
            advanceUntilIdle()
            assertEquals(setOf("src", "src/sub"), controller.state.value.expandedPaths)
            source.results[""] = DirectoryListResult.Success(directory(""))
            source.calls.clear()

            controller.invalidateAfterDelete("", "src", isDirectory = true)
            advanceUntilIdle()

            assertTrue(source.calls.contains("root"))
            assertTrue(
                controller.state.value.expandedPaths
                    .isEmpty(),
            )
            assertTrue(store.savedExpanded.contains(emptySet<String>()))
            assertFalse(
                controller.state.value.rows
                    .any { it.name == "a.txt" },
            )
        }

    @Test
    fun `move reloads both parents and drops the source subtree`() =
        runTest {
            val source = FakeSource()
            source.results[""] =
                DirectoryListResult.Success(
                    directory(
                        "",
                        entry("", "a", "doc-a", TreeEntryKind.DIRECTORY),
                        entry("", "b", "doc-b", TreeEntryKind.DIRECTORY),
                    ),
                )
            source.results["a"] =
                DirectoryListResult.Success(
                    directory("a", entry("a", "x.txt", "doc-x", TreeEntryKind.FILE)),
                )
            source.results["b"] = DirectoryListResult.Success(directory("b"))
            val controller =
                FileTreeController(
                    scope = this,
                    sessionFactory = { source },
                    store = FakeStore(),
                    ioDispatcher = StandardTestDispatcher(testScheduler),
                    documentUriFor = { key, id -> "${key.treeUri}/document/$id" },
                )
            controller.onWorkspaceState(WorkspaceUiState.Active(WORKSPACE))
            advanceUntilIdle()
            controller.onDrawerOpened()
            advanceUntilIdle()
            controller.toggleDirectory("a")
            advanceUntilIdle()
            controller.toggleDirectory("b")
            advanceUntilIdle()
            source.calls.clear()
            source.results["a"] = DirectoryListResult.Success(directory("a"))
            source.results["b"] =
                DirectoryListResult.Success(
                    directory("b", entry("b", "x.txt", "doc-x", TreeEntryKind.FILE)),
                )

            controller.invalidateAfterMove("a", "b", "a/x.txt", "b/x.txt", isDirectory = false)
            advanceUntilIdle()

            assertEquals(listOf("a", "b"), source.calls)
            assertTrue(
                controller.state.value.rows
                    .any { it.relativePath == "b/x.txt" },
            )
            assertFalse(
                controller.state.value.rows
                    .any { it.relativePath == "a/x.txt" },
            )
            assertTrue(
                controller.state.value.expandedPaths
                    .contains("b"),
            )
        }

    @Test
    fun `clipboard and operation state publish and clear on workspace switch`() =
        runTest {
            val source = FakeSource()
            source.results[""] = DirectoryListResult.Success(directory(""))
            val controller =
                FileTreeController(
                    scope = this,
                    sessionFactory = { source },
                    store = FakeStore(),
                    ioDispatcher = StandardTestDispatcher(testScheduler),
                    documentUriFor = { key, id -> "${key.treeUri}/document/$id" },
                )
            controller.onWorkspaceState(WorkspaceUiState.Active(WORKSPACE))
            advanceUntilIdle()

            val entry =
                WorkspaceClipboardEntry(
                    treeKey = WORKSPACE.key,
                    documentId = "doc-a",
                    parentDocumentId = "doc-root",
                    relativePath = "a.txt",
                    name = "a.txt",
                    kind = TreeEntryKind.FILE,
                    isCut = true,
                )
            controller.setClipboard(entry)
            controller.setOperationInProgress(true)
            assertEquals(entry, controller.state.value.clipboard)
            assertTrue(controller.state.value.operationInProgress)

            controller.onWorkspaceState(WorkspaceUiState.None)
            advanceUntilIdle()
            assertNull(controller.state.value.clipboard)
            assertFalse(controller.state.value.operationInProgress)
        }

    @Test
    fun `name validation follows rules and paste suffixes duplicates`() {
        assertEquals(TreeNameError.EMPTY, validateTreeEntryName("  "))
        assertEquals(TreeNameError.INVALID_CHARACTERS, validateTreeEntryName("a/b"))
        assertEquals(TreeNameError.RESERVED, validateTreeEntryName(".."))
        assertEquals(TreeNameError.TOO_LONG, validateTreeEntryName("a".repeat(256)))
        assertEquals(TreeNameError.DUPLICATE, validateTreeEntryName("a.txt", setOf("a.txt")))
        assertNull(validateTreeEntryName("a.txt", setOf("a.txt"), excludeName = "a.txt"))
        assertEquals("a.txt (1)", uniquePastedName("a.txt", setOf("a.txt")))
        assertEquals("a.txt (2)", uniquePastedName("a.txt", setOf("a.txt", "a.txt (1)")))
    }

    private companion object {
        val WORKSPACE =
            WorkspaceState(
                key = WorkspaceKey("content://p/tree/primary%3AProject"),
                displayName = "Project",
                canWrite = true,
                addedAtMillis = 1L,
            )
    }
}

private fun entry(
    parent: String,
    name: String,
    id: String,
    kind: TreeEntryKind,
): ClassifiedTreeEntry =
    ClassifiedTreeEntry(
        entry = TreeEntry(name = name, documentId = id, kind = kind),
        ignored = false,
        relativePath = if (parent.isEmpty()) name else "$parent/$name",
    )

private fun directory(
    path: String,
    vararg entries: ClassifiedTreeEntry,
): WorkspaceDirectory =
    WorkspaceDirectory(
        relativePath = path,
        documentId = "doc-$path",
        entries = entries.toList(),
        truncated = false,
    )

private fun emptyDir(path: String): WorkspaceDirectory = directory(path)
