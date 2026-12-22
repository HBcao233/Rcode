package com.hbcao.rcode

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hbcao.rcode.bridge.UniffiCoreBridge
import com.hbcao.rcode.bridge.UniffiEditorSession
import com.hbcao.rcode.platform.document.DocumentIo
import com.hbcao.rcode.platform.document.DocumentKey
import com.hbcao.rcode.platform.document.DocumentSaver
import com.hbcao.rcode.platform.document.GRANT_READ
import com.hbcao.rcode.platform.document.GRANT_WRITE
import com.hbcao.rcode.platform.document.HeldGrant
import com.hbcao.rcode.platform.document.ReadDocument
import com.hbcao.rcode.platform.document.SavableDocument
import com.hbcao.rcode.platform.document.SaveResult
import com.hbcao.rcode.platform.document.UriGrantApi
import com.hbcao.rcode.platform.document.WritableDocument
import com.hbcao.rcode.platform.workspace.ClassifiedTreeEntry
import com.hbcao.rcode.platform.workspace.DirectoryListResult
import com.hbcao.rcode.platform.workspace.RootCheck
import com.hbcao.rcode.platform.workspace.TreeEntry
import com.hbcao.rcode.platform.workspace.TreeEntryKind
import com.hbcao.rcode.platform.workspace.TreeError
import com.hbcao.rcode.platform.workspace.TreePermissions
import com.hbcao.rcode.platform.workspace.WorkspaceDirectory
import com.hbcao.rcode.platform.workspace.WorkspaceKey
import com.hbcao.rcode.platform.workspace.WorkspaceRootProbe
import com.hbcao.rcode.platform.workspace.WorkspaceState
import com.hbcao.rcode.platform.workspace.WorkspaceStore
import com.hbcao.rcode.state.MainViewModel
import com.hbcao.rcode.state.workspace.WorkspaceTreeSource
import com.hbcao.rcode.ui.MainScreen
import com.hbcao.rcode.ui.WORKSPACE_DELETE_CANCEL_TAG
import com.hbcao.rcode.ui.WORKSPACE_DELETE_DIALOG_TAG
import com.hbcao.rcode.ui.WORKSPACE_DRAWER_OPEN_TAG
import com.hbcao.rcode.ui.WORKSPACE_NAME_CANCEL_TAG
import com.hbcao.rcode.ui.WORKSPACE_NAME_CONFIRM_TAG
import com.hbcao.rcode.ui.WORKSPACE_NAME_DIALOG_TAG
import com.hbcao.rcode.ui.WORKSPACE_NAME_ERROR_TAG
import com.hbcao.rcode.ui.WORKSPACE_NAME_INPUT_TAG
import com.hbcao.rcode.ui.sidebar.WORKSPACE_DRAWER_LIST_TAG
import com.hbcao.rcode.ui.sidebar.WORKSPACE_DRAWER_REFRESH_TAG
import com.hbcao.rcode.ui.sidebar.WORKSPACE_DRAWER_TITLE_TAG
import com.hbcao.rcode.ui.sidebar.WORKSPACE_HIDE_IGNORED_TAG
import com.hbcao.rcode.ui.sidebar.WORKSPACE_OPEN_FOLDER_TAG
import com.hbcao.rcode.ui.sidebar.WORKSPACE_READ_ONLY_TAG
import com.hbcao.rcode.ui.sidebar.workspaceTreeErrorTag
import com.hbcao.rcode.ui.sidebar.workspaceTreeMenuItemTag
import com.hbcao.rcode.ui.sidebar.workspaceTreeRetryTag
import com.hbcao.rcode.ui.sidebar.workspaceTreeRowTag
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.TimeUnit

/** Compose UI coverage of the workspace file-tree drawer. */
@RunWith(AndroidJUnit4::class)
class WorkspaceDrawerInstrumentedTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var session: UniffiEditorSession
    private lateinit var source: DrawerSource
    private lateinit var viewModel: MainViewModel

    @Before
    fun setUp() {
        session = UniffiEditorSession()
        source =
            DrawerSource(
                DirectoryListResult.Success(
                    directory("", entry("src", "doc-src", TreeEntryKind.DIRECTORY)),
                ),
            )
        viewModel = newViewModel(canWrite = true)
    }

    @After
    fun tearDown() {
        session.close()
    }

    private fun newViewModel(
        canWrite: Boolean,
        withWorkspace: Boolean = true,
    ): MainViewModel =
        MainViewModel(
            bridge = UniffiCoreBridge(),
            sessionFactory = instrumentedSessionFactory(session),
            documentIo = DrawerDocumentIo,
            documentSaver = DrawerDocumentSaver,
            memoryPressureThresholdBytes = Long.MAX_VALUE / 4,
            memoryPressureResetBytes = 0L,
            workspaceStore =
                if (withWorkspace) {
                    DrawerWorkspaceStore(
                        WorkspaceState(
                            key = TREE,
                            displayName = "Project",
                            canWrite = canWrite,
                            addedAtMillis = 1L,
                        ),
                    )
                } else {
                    null
                },
            treePermissions =
                if (withWorkspace) {
                    TreePermissions(DrawerGrantApi(readOnly = !canWrite))
                } else {
                    null
                },
            workspaceRootProbe = if (withWorkspace) DrawerRootProbe else null,
            workspaceTreeSessionFactory = { source },
            workspaceDocumentKeyBuilder = { key, id -> DocumentKey("${key.treeUri}/document/$id") },
        )

    private fun showScreen() {
        composeRule.setContent {
            MaterialTheme {
                Surface {
                    MainScreen(viewModel)
                }
            }
        }
        composeRule.waitUntil(TIMEOUT_MILLIS) {
            composeRule.onAllNodesWithTag(WORKSPACE_DRAWER_OPEN_TAG).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun openDrawer() {
        composeRule.onNodeWithTag(WORKSPACE_DRAWER_OPEN_TAG).performClick()
        composeRule.waitUntil(TIMEOUT_MILLIS) {
            composeRule.onAllNodesWithTag(WORKSPACE_DRAWER_TITLE_TAG).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun rootRowsExpandAndCollapseLazily() {
        source.childResults["src"] =
            DirectoryListResult.Success(
                directory("src", entry("nested.txt", "doc-nested", TreeEntryKind.FILE)),
            )
        showScreen()
        openDrawer()

        composeRule.onNodeWithTag(workspaceTreeRowTag("src")).assertExists()
        composeRule.onNodeWithTag(workspaceTreeRowTag("src")).performClick()
        composeRule.waitUntil(TIMEOUT_MILLIS) {
            composeRule
                .onAllNodesWithTag(workspaceTreeRowTag("src/nested.txt"))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.onNodeWithTag(workspaceTreeRowTag("src/nested.txt")).assertExists()

        composeRule.onNodeWithTag(workspaceTreeRowTag("src")).performClick()
        composeRule.waitUntil(TIMEOUT_MILLIS) {
            composeRule
                .onAllNodesWithTag(workspaceTreeRowTag("src/nested.txt"))
                .fetchSemanticsNodes()
                .isEmpty()
        }
    }

    @Test
    fun clickingAFileOpensATabClosesTheDrawerAndHighlightsIt() {
        source.rootResultRef[0] =
            DirectoryListResult.Success(
                directory("", entry("a.txt", "doc-a", TreeEntryKind.FILE)),
            )
        showScreen()
        openDrawer()

        composeRule.onNodeWithTag(workspaceTreeRowTag("a.txt")).performClick()
        composeRule.waitUntil(TIMEOUT_MILLIS) {
            viewModel.tabs.value.any {
                it.documentKey == DocumentKey("${TREE.treeUri}/document/doc-a")
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(WORKSPACE_DRAWER_TITLE_TAG).assertIsNotDisplayed()

        openDrawer()
        composeRule.onNodeWithTag(workspaceTreeRowTag("a.txt")).assertExists()
    }

    @Test
    fun ignoredRowsAreShownByDefaultAndHiddenByTheSwitch() {
        source.rootResultRef[0] =
            DirectoryListResult.Success(
                directory(
                    "",
                    entry("a.log", "doc-log", TreeEntryKind.FILE, ignored = true),
                    entry("b.txt", "doc-b", TreeEntryKind.FILE),
                ),
            )
        showScreen()
        openDrawer()

        composeRule.onNodeWithTag(workspaceTreeRowTag("a.log")).assertExists()
        composeRule.onNodeWithTag(workspaceTreeRowTag("b.txt")).assertExists()
        composeRule.onNodeWithTag(WORKSPACE_HIDE_IGNORED_TAG).performClick()
        composeRule.waitUntil(TIMEOUT_MILLIS) {
            composeRule
                .onAllNodesWithTag(workspaceTreeRowTag("a.log"))
                .fetchSemanticsNodes()
                .isEmpty()
        }
        composeRule.onNodeWithTag(workspaceTreeRowTag("b.txt")).assertExists()

        composeRule.onNodeWithTag(WORKSPACE_HIDE_IGNORED_TAG).performClick()
        composeRule.waitUntil(TIMEOUT_MILLIS) {
            composeRule
                .onAllNodesWithTag(workspaceTreeRowTag("a.log"))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
    }

    @Test
    fun directoryErrorShowsRetryAndRecovers() {
        source.childFailures["src"] = TreeError.PermissionDenied()
        source.childResults["src"] =
            DirectoryListResult.Success(
                directory("src", entry("ok.txt", "doc-ok", TreeEntryKind.FILE)),
            )
        showScreen()
        openDrawer()

        composeRule.onNodeWithTag(workspaceTreeRowTag("src")).performClick()
        composeRule.waitUntil(TIMEOUT_MILLIS) {
            composeRule
                .onAllNodesWithTag(workspaceTreeErrorTag("src"))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.onNodeWithTag(workspaceTreeRetryTag("src")).performClick()
        composeRule.waitUntil(TIMEOUT_MILLIS) {
            composeRule
                .onAllNodesWithTag(workspaceTreeRowTag("src/ok.txt"))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
    }

    @Test
    fun readOnlyWorkspaceShowsBadgeAndRefreshReloadsRows() {
        source.rootResultRef[0] =
            DirectoryListResult.Success(
                directory("", entry("old.txt", "doc-old", TreeEntryKind.FILE)),
            )
        val readOnlyViewModel = newViewModel(canWrite = false)
        composeRule.setContent {
            MaterialTheme {
                Surface {
                    MainScreen(readOnlyViewModel)
                }
            }
        }
        composeRule.waitUntil(TIMEOUT_MILLIS) {
            composeRule.onAllNodesWithTag(WORKSPACE_DRAWER_OPEN_TAG).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag(WORKSPACE_DRAWER_OPEN_TAG).performClick()
        composeRule.waitUntil(TIMEOUT_MILLIS) {
            composeRule.onAllNodesWithTag(WORKSPACE_DRAWER_TITLE_TAG).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag(WORKSPACE_READ_ONLY_TAG).assertExists()
        composeRule.onNodeWithTag(workspaceTreeRowTag("old.txt")).assertExists()

        source.rootResultRef[0] =
            DirectoryListResult.Success(
                directory("", entry("new.txt", "doc-new", TreeEntryKind.FILE)),
            )
        composeRule.onNodeWithTag(WORKSPACE_DRAWER_REFRESH_TAG).performClick()
        composeRule.waitUntil(TIMEOUT_MILLIS) {
            composeRule
                .onAllNodesWithTag(workspaceTreeRowTag("new.txt"))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        assertEquals(0, composeRule.onAllNodesWithTag(workspaceTreeRowTag("old.txt")).fetchSemanticsNodes().size)
    }

    @Test
    fun openingWorkspaceWhileDrawerIsOpenLoadsRootRows() {
        val emptyStore = DrawerWorkspaceStore(null)
        val emptyViewModel =
            MainViewModel(
                bridge = UniffiCoreBridge(),
                sessionFactory = instrumentedSessionFactory(session),
                documentIo = DrawerDocumentIo,
                documentSaver = DrawerDocumentSaver,
                memoryPressureThresholdBytes = Long.MAX_VALUE / 4,
                memoryPressureResetBytes = 0L,
                workspaceStore = emptyStore,
                treePermissions = TreePermissions(DrawerGrantApi(readOnly = false)),
                workspaceRootProbe = DrawerRootProbe,
                workspaceTreeSessionFactory = { source },
                workspaceDocumentKeyBuilder = { key, id -> DocumentKey("${key.treeUri}/document/$id") },
            )
        composeRule.setContent {
            MaterialTheme {
                Surface {
                    MainScreen(emptyViewModel, onPickWorkspace = { emptyViewModel.openWorkspace(TREE) })
                }
            }
        }
        composeRule.waitUntil(TIMEOUT_MILLIS) {
            composeRule.onAllNodesWithTag(WORKSPACE_DRAWER_OPEN_TAG).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag(WORKSPACE_DRAWER_OPEN_TAG).performClick()
        composeRule.waitUntil(TIMEOUT_MILLIS) {
            composeRule.onAllNodesWithTag(WORKSPACE_OPEN_FOLDER_TAG).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag(WORKSPACE_OPEN_FOLDER_TAG).performClick()
        composeRule.waitUntil(TIMEOUT_MILLIS) {
            composeRule
                .onAllNodesWithTag(workspaceTreeRowTag("src"))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.onNodeWithTag(workspaceTreeRowTag("src")).assertExists()
    }

    @Test
    fun noWorkspaceShowsTheOpenFolderEntry() {
        var openRequests = 0
        val emptyViewModel = newViewModel(canWrite = true, withWorkspace = false)
        composeRule.setContent {
            MaterialTheme {
                Surface {
                    MainScreen(emptyViewModel, onPickWorkspace = { openRequests++ })
                }
            }
        }
        composeRule.waitUntil(TIMEOUT_MILLIS) {
            composeRule.onAllNodesWithTag(WORKSPACE_DRAWER_OPEN_TAG).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag(WORKSPACE_DRAWER_OPEN_TAG).performClick()
        composeRule.waitUntil(TIMEOUT_MILLIS) {
            composeRule.onAllNodesWithTag(WORKSPACE_OPEN_FOLDER_TAG).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag(WORKSPACE_OPEN_FOLDER_TAG).performClick()
        composeRule.runOnIdle { assertEquals(1, openRequests) }
    }

    @Test
    fun drawerKeepsScrollPositionAcrossCloseAndReopen() {
        source.rootResultRef[0] =
            DirectoryListResult.Success(
                directory(
                    "",
                    *(0 until 45)
                        .map { index ->
                            val name = "f%02d.txt".format(index)
                            entry(name, "doc-$index", TreeEntryKind.FILE)
                        }.toTypedArray(),
                ),
            )
        showScreen()
        openDrawer()

        composeRule.onNodeWithTag(WORKSPACE_DRAWER_LIST_TAG).performScrollToIndex(39)
        composeRule.onNodeWithTag(workspaceTreeRowTag("f39.txt")).assertIsDisplayed().performClick()
        composeRule.waitUntil(TIMEOUT_MILLIS) {
            viewModel.tabs.value.any {
                it.documentKey == DocumentKey("${TREE.treeUri}/document/doc-39")
            }
        }
        composeRule.waitForIdle()
        openDrawer()
        composeRule.onNodeWithTag(workspaceTreeRowTag("f39.txt")).assertIsDisplayed()
        assertTrue(viewModel.tabs.value.isNotEmpty())
    }

    @Test
    fun fileAndFolderLongPressMenusExposeTheConfirmedActions() {
        source.rootResultRef[0] =
            DirectoryListResult.Success(
                directory(
                    "",
                    entry("src", "doc-src", TreeEntryKind.DIRECTORY),
                    entry("a.txt", "doc-a", TreeEntryKind.FILE),
                ),
            )
        showScreen()
        openDrawer()

        composeRule.onNodeWithTag(workspaceTreeRowTag("a.txt")).performTouchInput { longClick() }
        composeRule.waitUntil(TIMEOUT_MILLIS) {
            composeRule
                .onAllNodesWithTag(workspaceTreeMenuItemTag("a.txt", "copy"))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.onNodeWithTag(workspaceTreeMenuItemTag("a.txt", "copy")).assertIsEnabled()
        composeRule.onNodeWithTag(workspaceTreeMenuItemTag("a.txt", "rename")).assertIsEnabled()
        composeRule.onNodeWithTag(workspaceTreeMenuItemTag("a.txt", "delete")).assertIsEnabled()
        composeRule.onNodeWithTag(workspaceTreeMenuItemTag("a.txt", "copy")).performClick()
        composeRule.waitUntil(TIMEOUT_MILLIS) {
            viewModel.fileTreeState.value.clipboard != null
        }

        composeRule.onNodeWithTag(workspaceTreeRowTag("src")).performTouchInput { longClick() }
        composeRule.waitUntil(TIMEOUT_MILLIS) {
            composeRule
                .onAllNodesWithTag(workspaceTreeMenuItemTag("src", "paste"))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.onNodeWithTag(workspaceTreeMenuItemTag("src", "paste")).assertIsEnabled()
        composeRule.onNodeWithTag(workspaceTreeMenuItemTag("src", "create_file")).assertIsEnabled()
        composeRule.onNodeWithTag(workspaceTreeMenuItemTag("src", "create_folder")).assertIsEnabled()
        composeRule.onNodeWithTag(workspaceTreeMenuItemTag("src", "rename")).assertIsEnabled()
        composeRule.onNodeWithTag(workspaceTreeMenuItemTag("src", "delete")).assertIsEnabled()
        composeRule.onNodeWithTag(workspaceTreeMenuItemTag("src", "copy")).assertIsEnabled()
        composeRule.onNodeWithTag(workspaceTreeMenuItemTag("src", "cut")).assertIsEnabled()
    }

    @Test
    fun rootLongPressShowsCreateDialogAndInlineDuplicateError() {
        source.rootResultRef[0] =
            DirectoryListResult.Success(
                directory("", entry("src", "doc-src", TreeEntryKind.DIRECTORY)),
            )
        showScreen()
        openDrawer()

        composeRule.onNodeWithTag(workspaceTreeRowTag("")).performTouchInput { longClick() }
        composeRule.waitUntil(TIMEOUT_MILLIS) {
            composeRule
                .onAllNodesWithTag(workspaceTreeMenuItemTag("", "create_file"))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.onNodeWithTag(workspaceTreeMenuItemTag("", "create_folder")).assertExists()
        composeRule.onNodeWithTag(workspaceTreeMenuItemTag("", "paste")).assertIsNotEnabled()
        composeRule.onNodeWithTag(workspaceTreeMenuItemTag("", "close_folder")).assertIsEnabled()
        composeRule.onNodeWithTag(workspaceTreeMenuItemTag("", "create_file")).performClick()
        composeRule.waitUntil(TIMEOUT_MILLIS) {
            composeRule
                .onAllNodesWithTag(WORKSPACE_NAME_DIALOG_TAG)
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.onNodeWithTag(WORKSPACE_NAME_INPUT_TAG).performTextInput("src")
        composeRule.waitUntil(TIMEOUT_MILLIS) {
            composeRule
                .onAllNodesWithTag(WORKSPACE_NAME_ERROR_TAG)
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.onNodeWithTag(WORKSPACE_NAME_CONFIRM_TAG).assertIsNotEnabled()
        composeRule.onNodeWithTag(WORKSPACE_NAME_CANCEL_TAG).performClick()
        composeRule.waitUntil(TIMEOUT_MILLIS) {
            composeRule
                .onAllNodesWithTag(WORKSPACE_NAME_DIALOG_TAG)
                .fetchSemanticsNodes()
                .isEmpty()
        }
    }

    @Test
    fun deleteNeedsConfirmationAndCancelKeepsTheRow() {
        source.rootResultRef[0] =
            DirectoryListResult.Success(
                directory("", entry("a.txt", "doc-a", TreeEntryKind.FILE)),
            )
        showScreen()
        openDrawer()

        composeRule.onNodeWithTag(workspaceTreeRowTag("a.txt")).performTouchInput { longClick() }
        composeRule.waitUntil(TIMEOUT_MILLIS) {
            composeRule
                .onAllNodesWithTag(workspaceTreeMenuItemTag("a.txt", "delete"))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.onNodeWithTag(workspaceTreeMenuItemTag("a.txt", "delete")).performClick()
        composeRule.waitUntil(TIMEOUT_MILLIS) {
            composeRule
                .onAllNodesWithTag(WORKSPACE_DELETE_DIALOG_TAG)
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.onNodeWithTag(WORKSPACE_DELETE_CANCEL_TAG).performClick()
        composeRule.waitUntil(TIMEOUT_MILLIS) {
            composeRule
                .onAllNodesWithTag(WORKSPACE_DELETE_DIALOG_TAG)
                .fetchSemanticsNodes()
                .isEmpty()
        }
        composeRule.onNodeWithTag(workspaceTreeRowTag("a.txt")).assertExists()
    }

    @Test
    fun readOnlyWorkspaceDisablesWriteMenuItemsButKeepsCopy() {
        source.rootResultRef[0] =
            DirectoryListResult.Success(
                directory("", entry("a.txt", "doc-a", TreeEntryKind.FILE)),
            )
        val readOnlyViewModel = newViewModel(canWrite = false)
        composeRule.setContent {
            MaterialTheme {
                Surface {
                    MainScreen(readOnlyViewModel)
                }
            }
        }
        composeRule.waitUntil(TIMEOUT_MILLIS) {
            composeRule.onAllNodesWithTag(WORKSPACE_DRAWER_OPEN_TAG).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag(WORKSPACE_DRAWER_OPEN_TAG).performClick()
        composeRule.waitUntil(TIMEOUT_MILLIS) {
            composeRule
                .onAllNodesWithTag(workspaceTreeRowTag("a.txt"))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.onNodeWithTag(workspaceTreeRowTag("a.txt")).performTouchInput { longClick() }
        composeRule.waitUntil(TIMEOUT_MILLIS) {
            composeRule
                .onAllNodesWithTag(workspaceTreeMenuItemTag("a.txt", "copy"))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.onNodeWithTag(workspaceTreeMenuItemTag("a.txt", "copy")).assertIsEnabled()
        composeRule.onNodeWithTag(workspaceTreeMenuItemTag("a.txt", "rename")).assertIsNotEnabled()
        composeRule.onNodeWithTag(workspaceTreeMenuItemTag("a.txt", "delete")).assertIsNotEnabled()
        composeRule.onNodeWithTag(workspaceTreeMenuItemTag("a.txt", "cut")).assertIsNotEnabled()
    }

    private companion object {
        val TIMEOUT_MILLIS = TimeUnit.SECONDS.toMillis(5)
        val TREE = WorkspaceKey("content://p/tree/primary%3AProject")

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
                truncated = false,
            )
    }
}

private class DrawerSource(
    root: DirectoryListResult,
) : WorkspaceTreeSource {
    val rootResultRef = arrayOf(root)
    val childResults = mutableMapOf<String, DirectoryListResult>()
    val childFailures = mutableMapOf<String, TreeError>()
    var closed = false

    override suspend fun listRoot(): DirectoryListResult = rootResultRef[0]

    override suspend fun listChild(
        parent: WorkspaceDirectory,
        child: ClassifiedTreeEntry,
    ): DirectoryListResult {
        val path = child.relativePath
        childFailures.remove(path)?.let { return DirectoryListResult.Failure(it) }
        return childResults[path]
            ?: DirectoryListResult.Success(
                WorkspaceDirectory(
                    relativePath = path,
                    documentId = child.entry.documentId,
                    entries = emptyList(),
                    truncated = false,
                ),
            )
    }

    override fun close() {
        closed = true
    }
}

private class DrawerWorkspaceStore(
    state: WorkspaceState?,
) : WorkspaceStore {
    private val flow = MutableStateFlow<WorkspaceState?>(state)
    private var expanded: Set<String> = emptySet()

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
        expanded = paths
    }
}

private class DrawerGrantApi(
    private val readOnly: Boolean,
) : UriGrantApi {
    private val held = mutableListOf<HeldGrant>()

    init {
        held +=
            HeldGrant(
                uri = "content://p/tree/primary%3AProject",
                read = true,
                write = !readOnly,
            )
    }

    override fun take(
        uri: String,
        flags: Int,
    ) {
        held +=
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
        held.removeAll { it.uri == uri }
    }

    override fun held(): List<HeldGrant> = held.toList()
}

private object DrawerRootProbe : WorkspaceRootProbe {
    override fun probe(key: WorkspaceKey): RootCheck = RootCheck(displayName = "Project")
}

private object DrawerDocumentIo : DocumentIo {
    override suspend fun open(key: DocumentKey): ReadDocument =
        ReadDocument(
            key = key,
            displayName = key.uri.substringAfterLast('/') + ".txt",
            path = key.uri,
            bytes = "hello\n".toByteArray(),
            canWrite = true,
            savable = DrawerSavable(key.uri),
        )

    override suspend fun adopt(key: DocumentKey): WritableDocument = throw UnsupportedOperationException("unused")

    override suspend fun release(key: DocumentKey) = Unit

    override suspend fun holdsReadGrant(key: DocumentKey): Boolean = true
}

private class DrawerSavable(
    override val description: String,
) : SavableDocument {
    override fun openRead(): InputStream = ByteArrayInputStream(ByteArray(0))

    override fun openWrite(): OutputStream = OutputStream.nullOutputStream()
}

private object DrawerDocumentSaver : DocumentSaver {
    override suspend fun save(
        document: SavableDocument,
        bytes: ByteArray,
    ): SaveResult = SaveResult.Success
}
