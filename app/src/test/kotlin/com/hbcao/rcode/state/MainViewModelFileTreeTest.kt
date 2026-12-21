package com.hbcao.rcode.state

import com.hbcao.rcode.bridge.CoreBridge
import com.hbcao.rcode.editor.FakeEditorSession
import com.hbcao.rcode.platform.document.DocumentIo
import com.hbcao.rcode.platform.document.DocumentKey
import com.hbcao.rcode.platform.document.DocumentReadException
import com.hbcao.rcode.platform.document.GRANT_READ
import com.hbcao.rcode.platform.document.GRANT_WRITE
import com.hbcao.rcode.platform.document.GrantSource
import com.hbcao.rcode.platform.document.HeldGrant
import com.hbcao.rcode.platform.document.ReadDocument
import com.hbcao.rcode.platform.document.UriGrantApi
import com.hbcao.rcode.platform.document.WritableDocument
import com.hbcao.rcode.platform.workspace.ClassifiedTreeEntry
import com.hbcao.rcode.platform.workspace.DirectoryListResult
import com.hbcao.rcode.platform.workspace.RootCheck
import com.hbcao.rcode.platform.workspace.TreeEntry
import com.hbcao.rcode.platform.workspace.TreeEntryKind
import com.hbcao.rcode.platform.workspace.TreePermissions
import com.hbcao.rcode.platform.workspace.WorkspaceDirectory
import com.hbcao.rcode.platform.workspace.WorkspaceKey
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** File-tree wiring in the view model: tree URI opening, grant source and switching. */
@OptIn(ExperimentalCoroutinesApi::class)
class MainViewModelFileTreeTest {
    private class FakeBridge : CoreBridge {
        override fun ping(): String = "rcode-core 0.1.0"
    }

    private class FakeWorkspaceStore : WorkspaceStore {
        private val flow = MutableStateFlow<WorkspaceState?>(null)
        var expanded: Set<String> = emptySet()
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

    private class FakeGrantApi : UriGrantApi {
        private val persisted = mutableListOf<HeldGrant>()

        override fun take(
            uri: String,
            flags: Int,
        ) {
            persisted +=
                HeldGrant(
                    uri = uri,
                    read = flags and GRANT_READ != 0,
                    write = flags and GRANT_WRITE != 0,
                )
        }

        override fun release(
            uri: String,
            flags: Int,
        ) {
            val entry = persisted.firstOrNull { it.uri == uri }
            persisted.remove(entry)
        }

        override fun held(): List<HeldGrant> = persisted.toList()
    }

    private class FakeRootProbe : WorkspaceRootProbe {
        override fun probe(key: WorkspaceKey): RootCheck = RootCheck(displayName = if (key == TREE_1) "One" else "Two")
    }

    private class RecordingDocumentIo(
        private val text: String,
    ) : DocumentIo {
        val opened = mutableListOf<Pair<DocumentKey, GrantSource>>()

        override suspend fun open(key: DocumentKey): ReadDocument = open(key, GrantSource.SingleFile)

        override suspend fun open(
            key: DocumentKey,
            source: GrantSource,
        ): ReadDocument {
            opened += key to source
            return ReadDocument(
                key = key,
                displayName = key.uri.substringAfterLast('/'),
                path = key.uri,
                bytes = text.encodeToByteArray(),
                canWrite = true,
                savable = FakeSavableDocument(key.uri, writable = true),
            )
        }

        override suspend fun adopt(key: DocumentKey): WritableDocument =
            throw DocumentReadException.Io(key.uri, IllegalStateException("unused"))

        override suspend fun release(key: DocumentKey) = Unit

        override suspend fun holdsReadGrant(key: DocumentKey): Boolean = true
    }

    private class FakeSource(
        private val root: DirectoryListResult,
        private val children: Map<String, DirectoryListResult> = emptyMap(),
    ) : WorkspaceTreeSource {
        var closed = false

        override suspend fun listRoot(): DirectoryListResult = root

        override suspend fun listChild(
            parent: WorkspaceDirectory,
            child: ClassifiedTreeEntry,
        ): DirectoryListResult = children[child.relativePath] ?: DirectoryListResult.Success(emptyDirectory(child.relativePath))

        override fun close() {
            closed = true
        }
    }

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `opening a tree file builds the document URI and uses the tree grant`() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val io = RecordingDocumentIo("hello")
            val store = FakeWorkspaceStore()
            val root =
                DirectoryListResult.Success(
                    WorkspaceDirectory(
                        relativePath = "",
                        documentId = "root",
                        entries =
                            listOf(
                                ClassifiedTreeEntry(
                                    entry =
                                        TreeEntry(
                                            name = "a.txt",
                                            documentId = "doc-a",
                                            kind = TreeEntryKind.FILE,
                                        ),
                                    ignored = false,
                                    relativePath = "a.txt",
                                ),
                            ),
                        truncated = false,
                    ),
                )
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
                    treePermissions = TreePermissions(FakeGrantApi()),
                    workspaceRootProbe = FakeRootProbe(),
                    workspaceTreeSessionFactory = { FakeSource(root) },
                    workspaceDocumentKeyBuilder = { key, id -> DocumentKey("${key.treeUri}/document/$id") },
                )
            advanceUntilIdle()
            viewModel.openWorkspace(TREE_1)
            advanceUntilIdle()
            viewModel.onFileTreeDrawerOpened()
            advanceUntilIdle()
            assertEquals(
                listOf("a.txt"),
                viewModel.fileTreeState.value.rows
                    .map { it.name },
            )

            viewModel.openTreeDocument("doc-a")
            advanceUntilIdle()

            val expected = DocumentKey("${TREE_1.treeUri}/document/doc-a")
            assertEquals(listOf(expected to GrantSource.Tree(TREE_1)), io.opened)
            assertEquals(
                expected,
                viewModel.tabs.value
                    .single { it.tabId == viewModel.activeTabId.value }
                    .documentKey,
            )
            assertEquals(expected.uri, viewModel.fileTreeState.value.activeDocumentUri)
            assertTrue(
                viewModel.fileTreeState.value.rows
                    .single { it.name == "a.txt" }
                    .isActive,
            )
        }

    @Test
    fun `switching workspace clears persisted expansion and the tree state`() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val store = FakeWorkspaceStore()
            val root =
                DirectoryListResult.Success(
                    WorkspaceDirectory(
                        relativePath = "",
                        documentId = "root",
                        entries =
                            listOf(
                                ClassifiedTreeEntry(
                                    entry =
                                        TreeEntry(
                                            name = "src",
                                            documentId = "doc-src",
                                            kind = TreeEntryKind.DIRECTORY,
                                        ),
                                    ignored = false,
                                    relativePath = "src",
                                ),
                            ),
                        truncated = false,
                    ),
                )
            val child =
                DirectoryListResult.Success(
                    WorkspaceDirectory(
                        relativePath = "src",
                        documentId = "doc-src",
                        entries = emptyList(),
                        truncated = false,
                    ),
                )
            val viewModel =
                MainViewModel(
                    bridge = FakeBridge(),
                    sessionFactory = { FakeEditorSession() },
                    documentIo = FakeDocumentIo(),
                    documentSaver = FakeDocumentSaver(),
                    workDispatcher = dispatcher,
                    ioDispatcher = dispatcher,
                    logger = { _, _ -> },
                    workspaceStore = store,
                    treePermissions = TreePermissions(FakeGrantApi()),
                    workspaceRootProbe = FakeRootProbe(),
                    workspaceTreeSessionFactory = { key ->
                        FakeSource(root, if (key == TREE_1) mapOf("src" to child) else emptyMap())
                    },
                    workspaceDocumentKeyBuilder = { key, id -> DocumentKey("${key.treeUri}/document/$id") },
                )
            advanceUntilIdle()
            viewModel.openWorkspace(TREE_1)
            advanceUntilIdle()
            viewModel.onFileTreeDrawerOpened()
            advanceUntilIdle()
            viewModel.toggleFileTreeDirectory("src")
            advanceUntilIdle()
            assertEquals(setOf("src"), store.expanded)

            viewModel.openWorkspace(TREE_2)
            advanceUntilIdle()

            assertEquals(emptySet<String>(), store.expanded)
            assertEquals(TREE_2, viewModel.fileTreeState.value.workspaceKey)
            assertTrue(
                viewModel.fileTreeState.value.rows
                    .isEmpty(),
            )
            assertTrue(
                viewModel.fileTreeState.value.expandedPaths
                    .isEmpty(),
            )
        }

    private companion object {
        val TREE_1 = WorkspaceKey("content://p/tree/primary%3AOne")
        val TREE_2 = WorkspaceKey("content://p/tree/primary%3ATwo")

        fun emptyDirectory(path: String): WorkspaceDirectory =
            WorkspaceDirectory(
                relativePath = path,
                documentId = "doc-$path",
                entries = emptyList(),
                truncated = false,
            )
    }
}
