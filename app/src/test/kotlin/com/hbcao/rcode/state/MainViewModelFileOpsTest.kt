package com.hbcao.rcode.state

import com.hbcao.rcode.bridge.CoreBridge
import com.hbcao.rcode.editor.FakeEditorSession
import com.hbcao.rcode.platform.document.DocumentKey
import com.hbcao.rcode.platform.document.GRANT_WRITE
import com.hbcao.rcode.platform.document.HeldGrant
import com.hbcao.rcode.platform.document.UriGrantApi
import com.hbcao.rcode.platform.workspace.ClassifiedTreeEntry
import com.hbcao.rcode.platform.workspace.DirectoryListResult
import com.hbcao.rcode.platform.workspace.RootCheck
import com.hbcao.rcode.platform.workspace.TreeEntry
import com.hbcao.rcode.platform.workspace.TreeEntryKind
import com.hbcao.rcode.platform.workspace.TreePermissions
import com.hbcao.rcode.platform.workspace.WorkspaceDirectory
import com.hbcao.rcode.platform.workspace.WorkspaceEntryRef
import com.hbcao.rcode.platform.workspace.WorkspaceFileOperations
import com.hbcao.rcode.platform.workspace.WorkspaceKey
import com.hbcao.rcode.platform.workspace.WorkspaceOperationError
import com.hbcao.rcode.platform.workspace.WorkspaceRootProbe
import com.hbcao.rcode.platform.workspace.WorkspaceState
import com.hbcao.rcode.platform.workspace.WorkspaceStore
import com.hbcao.rcode.state.workspace.WorkspaceTreeSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** View-model coordination of tree mutations, tabs, drafts and grants. */
@OptIn(ExperimentalCoroutinesApi::class)
class MainViewModelFileOpsTest {
    private class FakeBridge : CoreBridge {
        override fun ping(): String = "rcode-core 0.1.0"
    }

    private class FakeWorkspaceStore(
        initial: WorkspaceState? = null,
    ) : WorkspaceStore {
        private val flow = MutableStateFlow(initial)
        var cleared = false

        override val state: Flow<WorkspaceState?> = flow

        override suspend fun save(state: WorkspaceState) {
            flow.value = state
        }

        override suspend fun clear() {
            cleared = true
            flow.value = null
        }
    }

    private class FakeGrantApi : UriGrantApi {
        val persisted = mutableListOf<HeldGrant>()
        val released = mutableListOf<String>()

        override fun take(
            uri: String,
            flags: Int,
        ) {
            persisted += HeldGrant(uri, read = true, write = flags and GRANT_WRITE != 0)
        }

        override fun release(
            uri: String,
            flags: Int,
        ) {
            released += uri
            persisted.removeAll { it.uri == uri }
        }

        override fun held(): List<HeldGrant> = persisted.toList()
    }

    private class FakeRootProbe : WorkspaceRootProbe {
        override fun probe(key: WorkspaceKey): RootCheck = RootCheck(displayName = "Project")
    }

    private class FakeSource : WorkspaceTreeSource {
        private val rootEntries =
            mutableListOf(
                entry("src", "doc-src", TreeEntryKind.DIRECTORY),
                entry("a.txt", "doc-a", TreeEntryKind.FILE),
            )
        var root =
            DirectoryListResult.Success(
                WorkspaceDirectory(
                    relativePath = "",
                    documentId = "root",
                    entries = rootEntries.toList(),
                    truncated = false,
                ),
            )

        fun addRootEntry(
            relativePath: String,
            id: String,
            kind: TreeEntryKind,
        ) {
            rootEntries += entry(relativePath, id, kind)
            root =
                DirectoryListResult.Success(
                    WorkspaceDirectory(
                        relativePath = "",
                        documentId = "root",
                        entries = rootEntries.toList(),
                        truncated = false,
                    ),
                )
        }

        val children =
            mutableMapOf(
                "src" to
                    DirectoryListResult.Success(
                        WorkspaceDirectory(
                            relativePath = "src",
                            documentId = "doc-src",
                            entries =
                                listOf(
                                    entry("src/b.txt", "doc-b", TreeEntryKind.FILE, parent = "src"),
                                ),
                            truncated = false,
                        ),
                    ),
            )

        override suspend fun listRoot(): DirectoryListResult = root

        override suspend fun listChild(
            parent: WorkspaceDirectory,
            child: ClassifiedTreeEntry,
        ): DirectoryListResult = children[child.relativePath] ?: DirectoryListResult.Success(emptyDir(child.relativePath))

        override fun close() = Unit

        private fun emptyDir(path: String) =
            WorkspaceDirectory(
                relativePath = path,
                documentId = "doc-$path",
                entries = emptyList(),
                truncated = false,
            )

        private fun entry(
            relativePath: String,
            id: String,
            kind: TreeEntryKind,
            parent: String = "",
        ): ClassifiedTreeEntry =
            ClassifiedTreeEntry(
                entry = TreeEntry(name = relativePath.substringAfterLast('/'), documentId = id, kind = kind),
                ignored = false,
                relativePath = relativePath,
            )
    }

    private class FakeOps(
        private val io: FakeDocumentIo,
        private val keyFor: (WorkspaceKey, String) -> DocumentKey,
    ) : WorkspaceFileOperations {
        val calls = mutableListOf<String>()
        val namesByParent =
            mutableMapOf(
                "root" to mutableSetOf("src", "a.txt"),
                "doc-src" to mutableSetOf("b.txt"),
            )
        private var next = 1
        var renameError: WorkspaceOperationError? = null
        var deleteError: WorkspaceOperationError? = null

        fun newId(): String = "new${next++}"

        private fun register(
            tree: WorkspaceKey,
            id: String,
            name: String,
            kind: TreeEntryKind,
        ): WorkspaceEntryRef {
            val key = keyFor(tree, id)
            io.add(key, "", displayName = name)
            return WorkspaceEntryRef(id, key, name, kind)
        }

        override suspend fun create(
            tree: WorkspaceKey,
            parentDocumentId: String,
            name: String,
            kind: TreeEntryKind,
        ): WorkspaceEntryRef {
            calls += "create:$parentDocumentId:$name:$kind"
            namesByParent.getOrPut(parentDocumentId) { mutableSetOf() } += name
            return register(tree, newId(), name, kind)
        }

        override suspend fun rename(
            tree: WorkspaceKey,
            parentDocumentId: String,
            documentId: String,
            currentName: String,
            kind: TreeEntryKind,
            newName: String,
        ): WorkspaceEntryRef {
            calls += "rename:$documentId:$newName"
            renameError?.let { throw it }
            namesByParent.getOrPut(parentDocumentId) { mutableSetOf() }.apply {
                remove(currentName)
                add(newName)
            }
            return register(tree, newId(), newName, kind)
        }

        override suspend fun delete(
            tree: WorkspaceKey,
            documentId: String,
            kind: TreeEntryKind,
        ) {
            calls += "delete:$documentId"
            deleteError?.let { throw it }
            val key = keyFor(tree, documentId)
            namesByParent.values.forEach { it.remove(key.uri.substringAfterLast('/')) }
        }

        override suspend fun copy(
            tree: WorkspaceKey,
            sourceDocumentId: String,
            sourceName: String,
            sourceKind: TreeEntryKind,
            targetParentDocumentId: String,
            targetName: String,
        ): WorkspaceEntryRef {
            calls += "copy:$sourceDocumentId:$targetParentDocumentId:$targetName"
            namesByParent.getOrPut(targetParentDocumentId) { mutableSetOf() } += targetName
            return register(tree, newId(), targetName, sourceKind)
        }

        override suspend fun move(
            tree: WorkspaceKey,
            sourceParentDocumentId: String,
            sourceDocumentId: String,
            sourceName: String,
            sourceKind: TreeEntryKind,
            targetParentDocumentId: String,
            targetName: String,
        ): WorkspaceEntryRef {
            calls += "move:$sourceDocumentId:$targetParentDocumentId:$targetName"
            namesByParent.getOrPut(sourceParentDocumentId) { mutableSetOf() }.remove(sourceName)
            namesByParent.getOrPut(targetParentDocumentId) { mutableSetOf() } += targetName
            return register(tree, newId(), targetName, sourceKind)
        }

        override suspend fun entryNames(
            tree: WorkspaceKey,
            parentDocumentId: String,
        ): Set<String> = namesByParent[parentDocumentId]?.toSet() ?: emptySet()
    }

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private class Harness(
        val viewModel: MainViewModel,
        val io: FakeDocumentIo,
        val ops: FakeOps,
        val store: FakeWorkspaceStore,
        val grants: FakeGrantApi,
        val source: FakeSource,
    )

    private fun buildHarness(
        dispatcher: kotlinx.coroutines.CoroutineDispatcher,
        canWrite: Boolean,
        io: FakeDocumentIo = FakeDocumentIo(),
        grants: FakeGrantApi = FakeGrantApi(),
        source: FakeSource = FakeSource(),
    ): Harness {
        val store = FakeWorkspaceStore(WORKSPACE.copy(canWrite = canWrite))
        val keyFor = { key: WorkspaceKey, id: String -> DocumentKey("${key.treeUri}/document/$id") }
        io.add(DocumentKey("${TREE.treeUri}/document/doc-a"), "alpha", displayName = "a.txt")
        io.add(DocumentKey("${TREE.treeUri}/document/doc-b"), "beta", displayName = "b.txt")
        val ops = FakeOps(io, keyFor)
        if (!canWrite) {
            grants.persisted += HeldGrant(TREE.treeUri, read = true, write = false)
        } else {
            grants.persisted += HeldGrant(TREE.treeUri, read = true, write = true)
        }
        val viewModel =
            MainViewModel(
                bridge = FakeBridge(),
                sessionFactory = { FakeEditorSession() },
                documentIo = io,
                documentSaver = FakeDocumentSaver(),
                workDispatcher = dispatcher,
                ioDispatcher = dispatcher,
                logger = { _, _ -> },
                workspaceStore = store,
                treePermissions = TreePermissions(grants),
                workspaceRootProbe = FakeRootProbe(),
                workspaceTreeSessionFactory = { source },
                workspaceDocumentKeyBuilder = keyFor,
                workspaceFileOperations = ops,
            )
        return Harness(viewModel, io, ops, store, grants, source)
    }

    @Test
    fun `creating a file reloads the parent and opens it as a tab`() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val h = buildHarness(dispatcher, canWrite = true)
            advanceUntilIdle()
            h.viewModel.onFileTreeDrawerOpened()
            advanceUntilIdle()

            h.source.addRootEntry("new.txt", "new1", TreeEntryKind.FILE)
            h.viewModel.createTreeEntry("", "root", "new.txt", isDirectory = false)
            advanceUntilIdle()

            assertTrue(h.ops.calls.contains("create:root:new.txt:FILE"))
            val kit = h.viewModel.fileTreeState.value
            val active = kit.rows.firstOrNull { it.name == "new.txt" }
            assertTrue(active != null)
            val activeTab =
                h.viewModel.tabs.value
                    .single { it.tabId == h.viewModel.activeTabId.value }
            assertEquals("new.txt", activeTab.displayName)
            assertEquals(DocumentKey("${TREE.treeUri}/document/new1"), activeTab.documentKey)
        }

    @Test
    fun `creating a folder reloads the parent without opening a tab`() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val h = buildHarness(dispatcher, canWrite = true)
            advanceUntilIdle()
            h.viewModel.onFileTreeDrawerOpened()
            advanceUntilIdle()
            val tabCount = h.viewModel.tabs.value.size
            h.source.addRootEntry("newdir", "new1", TreeEntryKind.DIRECTORY)

            h.viewModel.createTreeEntry("", "root", "newdir", isDirectory = true)
            advanceUntilIdle()

            assertTrue(h.ops.calls.contains("create:root:newdir:DIRECTORY"))
            assertEquals(tabCount, h.viewModel.tabs.value.size)
            assertTrue(
                h.viewModel.fileTreeState.value.rows
                    .any { it.name == "newdir" },
            )
        }

    @Test
    fun `deleting an open file converts its tab into a dirty draft`() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val h = buildHarness(dispatcher, canWrite = true)
            advanceUntilIdle()
            h.viewModel.onFileTreeDrawerOpened()
            advanceUntilIdle()
            h.viewModel.openTreeDocument("doc-a", "a.txt")
            advanceUntilIdle()
            assertTrue(
                h.viewModel.tabs.value
                    .any { it.documentKey != null },
            )

            h.viewModel.deleteTreeEntry("a.txt", "doc-a", "root", "a.txt", isDirectory = false)
            advanceUntilIdle()

            assertTrue(h.ops.calls.contains("delete:doc-a"))
            val tab =
                h.viewModel.tabs.value
                    .single()
            assertNull(tab.documentKey)
            assertTrue(tab.dirty)
            assertEquals("a.txt", tab.displayName)
            assertEquals(1, h.viewModel.tabs.value.size)
            assertNull(h.viewModel.documentState.value.path)
            assertTrue(
                h.viewModel.documentState.value.fileName
                    .isNotEmpty(),
            )
        }

    @Test
    fun `renaming an open file updates its key handle name and keeps dirty text`() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val h = buildHarness(dispatcher, canWrite = true)
            h.io.addCreated(DocumentKey("${TREE.treeUri}/document/new1"), "renamed.txt")
            advanceUntilIdle()
            h.viewModel.onFileTreeDrawerOpened()
            advanceUntilIdle()
            h.viewModel.openTreeDocument("doc-a", "a.txt")
            advanceUntilIdle()
            h.viewModel.editorSession.insertText("!")
            h.viewModel.onDocumentVersionChanged(h.viewModel.editorSession.version())

            h.viewModel.renameTreeEntry("a.txt", "doc-a", "root", "a.txt", isDirectory = false, newName = "renamed.txt")
            advanceUntilIdle()

            val tab =
                h.viewModel.tabs.value
                    .single { it.tabId == h.viewModel.activeTabId.value }
            assertEquals(DocumentKey("${TREE.treeUri}/document/new1"), tab.documentKey)
            assertEquals("renamed.txt", tab.displayName)
            assertTrue(tab.dirty)
            assertTrue(
                h.viewModel.editorSession
                    .text()
                    .contains("!"),
            )
            assertTrue(h.ops.calls.contains("rename:doc-a:renamed.txt"))
        }

    @Test
    fun `copy paste appends a suffix and keeps the clipboard while cut clears it`() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val h = buildHarness(dispatcher, canWrite = true)
            advanceUntilIdle()
            h.viewModel.onFileTreeDrawerOpened()
            advanceUntilIdle()

            h.viewModel.copyTreeEntry("a.txt", "doc-a", "root", "a.txt", isDirectory = false)
            assertFalse(
                h.viewModel.fileTreeState.value.clipboard!!
                    .isCut,
            )
            h.viewModel.pasteTreeEntry("", "root")
            advanceUntilIdle()
            assertTrue(h.ops.calls.contains("copy:doc-a:root:a.txt (1)"))
            assertTrue(h.viewModel.fileTreeState.value.clipboard != null)

            h.viewModel.cutTreeEntry("a.txt", "doc-a", "src", "a.txt", isDirectory = false)
            assertTrue(
                h.viewModel.fileTreeState.value.clipboard!!
                    .isCut,
            )
            h.viewModel.pasteTreeEntry("", "root")
            advanceUntilIdle()
            assertTrue(h.ops.calls.contains("move:doc-a:root:a.txt (2)"))
            assertNull(h.viewModel.fileTreeState.value.clipboard)
        }

    @Test
    fun `same directory cut paste is a no-op`() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val h = buildHarness(dispatcher, canWrite = true)
            advanceUntilIdle()
            h.viewModel.onFileTreeDrawerOpened()
            advanceUntilIdle()
            h.viewModel.cutTreeEntry("a.txt", "doc-a", "root", "a.txt", isDirectory = false)

            h.viewModel.pasteTreeEntry("", "root")
            advanceUntilIdle()

            assertTrue(h.ops.calls.isEmpty())
            assertTrue(h.viewModel.fileTreeState.value.clipboard != null)
        }

    @Test
    fun `read only workspace rejects mutations but allows copying the reference`() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val h = buildHarness(dispatcher, canWrite = false)
            advanceUntilIdle()
            h.viewModel.onFileTreeDrawerOpened()
            advanceUntilIdle()

            h.viewModel.copyTreeEntry("a.txt", "doc-a", "root", "a.txt", isDirectory = false)
            assertTrue(h.viewModel.fileTreeState.value.clipboard != null)

            h.viewModel.createTreeEntry("", "root", "blocked", isDirectory = false)
            h.viewModel.cutTreeEntry("a.txt", "doc-a", "root", "a.txt", isDirectory = false)
            h.viewModel.deleteTreeEntry("a.txt", "doc-a", "root", "a.txt", isDirectory = false)
            advanceUntilIdle()

            assertTrue(h.ops.calls.isEmpty())
        }

    @Test
    fun `closing folder clears persistence converts tabs to drafts and releases the grant`() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val h = buildHarness(dispatcher, canWrite = true)
            advanceUntilIdle()
            h.viewModel.onFileTreeDrawerOpened()
            advanceUntilIdle()
            h.viewModel.openTreeDocument("doc-a", "a.txt")
            advanceUntilIdle()
            h.viewModel.editorSession.insertText("x")
            h.viewModel.onDocumentVersionChanged(h.viewModel.editorSession.version())

            h.viewModel.closeWorkspaceFolder()
            advanceUntilIdle()

            assertTrue(h.store.cleared)
            assertEquals(WorkspaceUiState.None, h.viewModel.workspaceUiState.value)
            assertTrue(h.grants.released.contains(TREE.treeUri))
            val tab =
                h.viewModel.tabs.value
                    .single()
            assertNull(tab.documentKey)
            assertTrue(tab.dirty)
            assertEquals("a.txt", tab.displayName)
            assertTrue(
                h.viewModel.fileTreeState.value.rows
                    .isEmpty(),
            )
            assertNull(h.viewModel.fileTreeState.value.clipboard)
        }

    @Test
    fun `folder rename asks before closing a dirty tab and cancel aborts the mutation`() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val h = buildHarness(dispatcher, canWrite = true)
            h.io.addCreated(DocumentKey("${TREE.treeUri}/document/new1"), "renamed")
            advanceUntilIdle()
            h.viewModel.onFileTreeDrawerOpened()
            advanceUntilIdle()
            h.viewModel.openTreeDocument("doc-b", "src/b.txt")
            advanceUntilIdle()
            h.viewModel.editorSession.insertText("dirty")
            h.viewModel.onDocumentVersionChanged(h.viewModel.editorSession.version())

            h.viewModel.renameTreeEntry("src", "doc-src", "root", "src", isDirectory = true, newName = "lib")
            advanceUntilIdle()
            val request = h.viewModel.closeRequest.value
            assertTrue(request != null)
            assertTrue(h.ops.calls.none { it.startsWith("rename:") })

            h.viewModel.resolveCloseRequest(CloseTabAction.Cancel)
            advanceUntilIdle()
            assertTrue(h.ops.calls.none { it.startsWith("rename:") })
            assertTrue(
                h.viewModel.tabs.value
                    .any { it.displayName == "b.txt" },
            )
        }

    @Test
    fun `folder rename proceeds after discarding affected dirty tabs`() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val h = buildHarness(dispatcher, canWrite = true)
            h.io.addCreated(DocumentKey("${TREE.treeUri}/document/new1"), "lib")
            advanceUntilIdle()
            h.viewModel.onFileTreeDrawerOpened()
            advanceUntilIdle()
            h.viewModel.openTreeDocument("doc-b", "src/b.txt")
            advanceUntilIdle()
            h.viewModel.editorSession.insertText("dirty")
            h.viewModel.onDocumentVersionChanged(h.viewModel.editorSession.version())

            h.viewModel.renameTreeEntry("src", "doc-src", "root", "src", isDirectory = true, newName = "lib")
            advanceUntilIdle()
            assertTrue(h.viewModel.closeRequest.value != null)
            h.viewModel.resolveCloseRequest(CloseTabAction.Discard)
            advanceUntilIdle()

            assertTrue(h.ops.calls.contains("rename:doc-src:lib"))
            assertTrue(
                h.viewModel.tabs.value
                    .none { it.displayName == "b.txt" },
            )
        }

    @Test
    fun `failed delete leaves tabs and files untouched and publishes a typed failure`() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val h = buildHarness(dispatcher, canWrite = true)
            h.ops.deleteError = WorkspaceOperationError.PermissionDenied()
            advanceUntilIdle()
            h.viewModel.onFileTreeDrawerOpened()
            advanceUntilIdle()
            h.viewModel.openTreeDocument("doc-a", "a.txt")
            advanceUntilIdle()

            h.viewModel.deleteTreeEntry("a.txt", "doc-a", "root", "a.txt", isDirectory = false)
            advanceUntilIdle()

            val notice = h.viewModel.fileOperationNotice.value
            assertTrue(notice is FileOperationNotice.Failure)
            assertTrue((notice as FileOperationNotice.Failure).error is WorkspaceOperationError.PermissionDenied)
            assertTrue(
                h.viewModel.tabs.value
                    .any { it.documentKey == DocumentKey("${TREE.treeUri}/document/doc-a") },
            )
        }

    private companion object {
        val TREE = WorkspaceKey("content://p/tree/primary%3AProject")
        val WORKSPACE = WorkspaceState(TREE, "Project", canWrite = true, addedAtMillis = 1L)
    }
}
