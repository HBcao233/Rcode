package com.hbcao.rcode.state

import com.hbcao.rcode.bridge.CoreBridge
import com.hbcao.rcode.editor.FakeEditorSession
import com.hbcao.rcode.platform.document.DocumentKey
import com.hbcao.rcode.platform.document.GRANT_READ
import com.hbcao.rcode.platform.document.GRANT_WRITE
import com.hbcao.rcode.platform.document.HeldGrant
import com.hbcao.rcode.platform.document.UriGrantApi
import com.hbcao.rcode.platform.workspace.RootCheck
import com.hbcao.rcode.platform.workspace.TreePermissions
import com.hbcao.rcode.platform.workspace.WorkspaceFailure
import com.hbcao.rcode.platform.workspace.WorkspaceKey
import com.hbcao.rcode.platform.workspace.WorkspaceRootProbe
import com.hbcao.rcode.platform.workspace.WorkspaceState
import com.hbcao.rcode.platform.workspace.WorkspaceStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Workspace selection, persistence, restore fallback and grant reference counting. */
@OptIn(ExperimentalCoroutinesApi::class)
class MainViewModelWorkspaceTest {
    private class FakeBridge : CoreBridge {
        override fun ping(): String = "rcode-core 0.1.0"
    }

    private class FakeWorkspaceStore(
        initial: WorkspaceState? = null,
    ) : WorkspaceStore {
        private val flow = MutableStateFlow(initial)
        val saved = mutableListOf<WorkspaceState>()

        override val state: StateFlow<WorkspaceState?> = flow

        override suspend fun save(state: WorkspaceState) {
            saved += state
            flow.value = state
        }

        override suspend fun clear() {
            flow.value = null
        }
    }

    private class GatedWorkspaceStore(
        private val initial: WorkspaceState,
    ) : WorkspaceStore {
        val gate = CompletableDeferred<Unit>()
        val saved = mutableListOf<WorkspaceState>()

        override val state: Flow<WorkspaceState?> =
            flow {
                gate.await()
                emit(initial)
            }

        override suspend fun save(state: WorkspaceState) {
            saved += state
        }

        override suspend fun clear() = Unit
    }

    private class CancellingSaveStore : WorkspaceStore {
        override val state: Flow<WorkspaceState?> = flowOf(null)

        override suspend fun save(state: WorkspaceState): Nothing = throw CancellationException("selection cancelled")

        override suspend fun clear() = Unit
    }

    private class FakeRootProbe(
        private val results: MutableMap<WorkspaceKey, RootCheck> = mutableMapOf(),
    ) : WorkspaceRootProbe {
        val probed = mutableListOf<WorkspaceKey>()

        fun set(
            key: WorkspaceKey,
            check: RootCheck,
        ) {
            results[key] = check
        }

        override fun probe(key: WorkspaceKey): RootCheck {
            probed += key
            return results[key] ?: RootCheck(failure = WorkspaceFailure.RootNotFound)
        }
    }

    private class FakeGrantApi(
        private val granted: Set<Int> = setOf(GRANT_READ or GRANT_WRITE),
        preloaded: List<HeldGrant> = emptyList(),
    ) : UriGrantApi {
        val takes = mutableListOf<Pair<String, Int>>()
        val releases = mutableListOf<Pair<String, Int>>()
        val persisted = preloaded.toMutableList()

        override fun take(
            uri: String,
            flags: Int,
        ) {
            takes += uri to flags
            if (flags !in granted) throw SecurityException("no persistable grant for $flags")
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
            releases += uri to flags
            val entry = persisted.firstOrNull { it.uri == uri } ?: throw SecurityException("no grant")
            val held = (if (entry.read) GRANT_READ else 0) or (if (entry.write) GRANT_WRITE else 0)
            if (flags != held) throw SecurityException("wrong flags")
            persisted.remove(entry)
        }

        override fun held(): List<HeldGrant>? = persisted.toList()
    }

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun TestScope.newViewModel(
        store: WorkspaceStore = FakeWorkspaceStore(),
        api: FakeGrantApi = FakeGrantApi(),
        probe: FakeRootProbe = FakeRootProbe(),
        io: FakeDocumentIo = FakeDocumentIo(),
    ): MainViewModel {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        return MainViewModel(
            bridge = FakeBridge(),
            sessionFactory = { FakeEditorSession() },
            documentIo = io,
            documentSaver = FakeDocumentSaver(),
            workDispatcher = dispatcher,
            ioDispatcher = dispatcher,
            logger = { _, _ -> },
            workspaceStore = store,
            treePermissions = TreePermissions(api),
            workspaceRootProbe = probe,
        )
    }

    @Test
    fun openingAFolderPersistsAndPublishesTheVerifiedWorkspace() =
        runTest {
            val store = FakeWorkspaceStore()
            val api = FakeGrantApi()
            val probe = FakeRootProbe().apply { set(TREE_1, RootCheck(displayName = "Project")) }
            val viewModel = newViewModel(store, api, probe)
            advanceUntilIdle()

            viewModel.openWorkspace(TREE_1)
            advanceUntilIdle()

            val saved = store.saved.last()
            assertEquals(TREE_1, saved.key)
            assertEquals("Project", saved.displayName)
            assertTrue(saved.canWrite)
            val active = viewModel.workspaceUiState.value as WorkspaceUiState.Active
            assertEquals(saved, active.workspace)
            assertEquals(listOf(TREE_1.treeUri to (GRANT_READ or GRANT_WRITE)), api.takes)
            assertEquals(listOf(TREE_1), probe.probed)
        }

    @Test
    fun readOnlyFolderFallsBackToReadAndStaysReadOnly() =
        runTest {
            val store = FakeWorkspaceStore()
            val api = FakeGrantApi(granted = setOf(GRANT_READ))
            val probe = FakeRootProbe().apply { set(TREE_1, RootCheck(displayName = "Project")) }
            val viewModel = newViewModel(store, api, probe)
            advanceUntilIdle()

            viewModel.openWorkspace(TREE_1)
            advanceUntilIdle()

            assertFalse(store.saved.last().canWrite)
            val active = viewModel.workspaceUiState.value as WorkspaceUiState.Active
            assertFalse(active.workspace.canWrite)
            assertEquals(
                listOf(
                    TREE_1.treeUri to (GRANT_READ or GRANT_WRITE),
                    TREE_1.treeUri to GRANT_READ,
                ),
                api.takes,
            )
        }

    @Test
    fun failedSwitchKeepsTheOldWorkspaceAndReleasesTheNewTemporaryGrant() =
        runTest {
            val store = FakeWorkspaceStore()
            val api = FakeGrantApi()
            val probe =
                FakeRootProbe().apply {
                    set(TREE_1, RootCheck(displayName = "One"))
                    set(TREE_2, RootCheck(failure = WorkspaceFailure.RootNotFound))
                }
            val viewModel = newViewModel(store, api, probe)
            viewModel.openWorkspace(TREE_1)
            advanceUntilIdle()
            val old = viewModel.workspaceUiState.value

            viewModel.openWorkspace(TREE_2)
            advanceUntilIdle()

            assertEquals(old, viewModel.workspaceUiState.value)
            assertEquals(listOf(TREE_1), store.saved.map { it.key })
            assertEquals(WorkspaceFailure.RootNotFound, viewModel.workspaceFailure.value)
            assertTrue(api.releases.any { it.first == TREE_2.treeUri })
            assertTrue(api.persisted.any { it.uri == TREE_1.treeUri })
            assertFalse(api.persisted.any { it.uri == TREE_2.treeUri })
        }

    @Test
    fun startupRestoreDowngradesARestoredFolderToReadOnly() =
        runTest {
            val stored = WorkspaceState(TREE_1, "Project", canWrite = true, addedAtMillis = 5L)
            val store = FakeWorkspaceStore(stored)
            val api = FakeGrantApi(preloaded = listOf(HeldGrant(TREE_1.treeUri, read = true, write = false)))
            val probe = FakeRootProbe().apply { set(TREE_1, RootCheck(displayName = "Project")) }
            val viewModel = newViewModel(store, api, probe)
            advanceUntilIdle()

            val active = viewModel.workspaceUiState.value as WorkspaceUiState.Active
            assertFalse(active.workspace.canWrite)
            assertEquals(false, store.saved.last().canWrite)
        }

    @Test
    fun startupRestoreOfALostGrantIsUnavailableWithoutProbingTheRoot() =
        runTest {
            val stored = WorkspaceState(TREE_1, "Project", canWrite = true, addedAtMillis = 5L)
            val store = FakeWorkspaceStore(stored)
            val api = FakeGrantApi()
            val probe = FakeRootProbe()
            val viewModel = newViewModel(store, api, probe)
            advanceUntilIdle()

            val unavailable = viewModel.workspaceUiState.value as WorkspaceUiState.Unavailable
            assertEquals(WorkspaceFailure.PermissionDenied, unavailable.failure)
            assertEquals("Project", unavailable.workspace.displayName)
            assertTrue(probe.probed.isEmpty())
            assertTrue(store.saved.isEmpty())
        }

    @Test
    fun oldTreeGrantStaysUntilTheLastOpenTabCloses() =
        runTest {
            val store = FakeWorkspaceStore()
            val api = FakeGrantApi()
            val probe =
                FakeRootProbe().apply {
                    set(TREE_1, RootCheck(displayName = "One"))
                    set(TREE_2, RootCheck(displayName = "Two"))
                }
            val treeDocument = DocumentKey("${TREE_1.treeUri}/document/1")
            val io = FakeDocumentIo().apply { add(treeDocument, "alpha", displayName = "a.txt") }
            val viewModel = newViewModel(store, api, probe, io)
            viewModel.openWorkspace(TREE_1)
            advanceUntilIdle()
            viewModel.openDocument(treeDocument)
            advanceUntilIdle()

            viewModel.openWorkspace(TREE_2)
            advanceUntilIdle()

            // The old tree has an open tab, so its grant is retained.
            assertTrue(api.persisted.any { it.uri == TREE_1.treeUri })
            assertTrue(api.persisted.any { it.uri == TREE_2.treeUri })
            assertTrue(api.releases.none { it.first == TREE_1.treeUri })

            viewModel.closeTab(1L)
            advanceUntilIdle()

            assertEquals(
                listOf(TREE_1.treeUri to (GRANT_READ or GRANT_WRITE)),
                api.releases.filter { it.first == TREE_1.treeUri },
            )
            assertFalse(api.persisted.any { it.uri == TREE_1.treeUri })
            assertTrue(api.persisted.any { it.uri == TREE_2.treeUri })
        }

    @Test
    fun selectingDuringStartupRestoreWinsWithoutStaleRestoreOverwritingIt() =
        runTest {
            val stored = WorkspaceState(TREE_1, "One", canWrite = true, addedAtMillis = 1L)
            val store = GatedWorkspaceStore(stored)
            val api = FakeGrantApi(preloaded = listOf(HeldGrant(TREE_1.treeUri, read = true, write = true)))
            val probe =
                FakeRootProbe().apply {
                    set(TREE_1, RootCheck(displayName = "One"))
                    set(TREE_2, RootCheck(displayName = "Two"))
                }
            val viewModel = newViewModel(store, api, probe)

            viewModel.openWorkspace(TREE_2)
            store.gate.complete(Unit)
            advanceUntilIdle()

            val active = viewModel.workspaceUiState.value as WorkspaceUiState.Active
            assertEquals(TREE_2, active.workspace.key)
            assertEquals(listOf(TREE_2), store.saved.map { it.key })
            assertTrue(api.persisted.any { it.uri == TREE_2.treeUri })
            assertFalse(api.persisted.any { it.uri == TREE_1.treeUri })
            assertTrue(api.releases.any { it.first == TREE_1.treeUri })
        }

    @Test
    fun closingATabFromAnUntrackedOldTreeReleasesItsGrant() =
        runTest {
            val stored = WorkspaceState(TREE_2, "Two", canWrite = true, addedAtMillis = 2L)
            val store = FakeWorkspaceStore(stored)
            val api =
                FakeGrantApi(
                    preloaded =
                        listOf(
                            HeldGrant(TREE_1.treeUri, read = true, write = true),
                            HeldGrant(TREE_2.treeUri, read = true, write = true),
                        ),
                )
            val probe = FakeRootProbe().apply { set(TREE_2, RootCheck(displayName = "Two")) }
            val treeDocument = DocumentKey("${TREE_1.treeUri}/document/1")
            val io = FakeDocumentIo().apply { add(treeDocument, "alpha", displayName = "a.txt") }
            val viewModel = newViewModel(store, api, probe, io)
            advanceUntilIdle()
            viewModel.openDocument(treeDocument)
            advanceUntilIdle()

            viewModel.closeTab(
                viewModel.tabs.value
                    .first()
                    .tabId,
            )
            advanceUntilIdle()

            assertTrue(api.releases.any { it.first == TREE_1.treeUri })
            assertFalse(api.persisted.any { it.uri == TREE_1.treeUri })
            assertTrue(api.persisted.any { it.uri == TREE_2.treeUri })
        }

    @Test
    fun cancelledSelectionReleasesTheTemporaryTreeGrant() =
        runTest {
            val store = CancellingSaveStore()
            val api = FakeGrantApi()
            val probe = FakeRootProbe().apply { set(TREE_1, RootCheck(displayName = "Project")) }
            val viewModel = newViewModel(store, api, probe)
            advanceUntilIdle()

            viewModel.openWorkspace(TREE_1)
            advanceUntilIdle()

            assertTrue(api.releases.any { it.first == TREE_1.treeUri })
            assertFalse(api.persisted.any { it.uri == TREE_1.treeUri })
            assertEquals(WorkspaceUiState.None, viewModel.workspaceUiState.value)
        }

    private companion object {
        val TREE_1 = WorkspaceKey("content://p/tree/primary%3AOne")
        val TREE_2 = WorkspaceKey("content://p/tree/primary%3ATwo")
    }
}
