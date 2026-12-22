package com.hbcao.rcode

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hbcao.rcode.bridge.UniffiCoreBridge
import com.hbcao.rcode.bridge.UniffiEditorSession
import com.hbcao.rcode.platform.document.DocumentIo
import com.hbcao.rcode.platform.document.DocumentKey
import com.hbcao.rcode.platform.document.DocumentSaver
import com.hbcao.rcode.platform.document.ReadDocument
import com.hbcao.rcode.platform.document.SavableDocument
import com.hbcao.rcode.platform.document.SaveResult
import com.hbcao.rcode.platform.document.WritableDocument
import com.hbcao.rcode.platform.workspace.WorkspaceKey
import com.hbcao.rcode.platform.workspace.WorkspaceState
import com.hbcao.rcode.platform.workspace.WorkspaceStore
import com.hbcao.rcode.state.MainViewModel
import com.hbcao.rcode.ui.MainScreen
import com.hbcao.rcode.ui.WORKSPACE_DRAWER_OPEN_TAG
import com.hbcao.rcode.ui.sidebar.WORKSPACE_DRAWER_FAILURE_TAG
import com.hbcao.rcode.ui.sidebar.WORKSPACE_DRAWER_TAG
import com.hbcao.rcode.ui.sidebar.WORKSPACE_DRAWER_TITLE_TAG
import com.hbcao.rcode.ui.sidebar.WORKSPACE_RESELECT_TAG
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.TimeUnit

/**
 * The workspace drawer: a stored workspace whose grant is missing is visible inside the
 * drawer and offers the reselect action without touching the open tabs.
 */
@RunWith(AndroidJUnit4::class)
class WorkspaceBannerInstrumentedTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var session: UniffiEditorSession
    private lateinit var viewModel: MainViewModel

    @Before
    fun setUp() {
        session = UniffiEditorSession()
        viewModel =
            MainViewModel(
                bridge = UniffiCoreBridge(),
                sessionFactory = instrumentedSessionFactory(session),
                documentIo = BannerUnusedIo,
                documentSaver = BannerUnusedSaver,
                memoryPressureThresholdBytes = Long.MAX_VALUE / 4,
                memoryPressureResetBytes = 0L,
                workspaceStore =
                    StoredWorkspace(
                        WorkspaceState(
                            key = WorkspaceKey("content://p/tree/primary%3AProject"),
                            displayName = "Project",
                            canWrite = true,
                            addedAtMillis = 1L,
                        ),
                    ),
            )
    }

    @After
    fun tearDown() {
        session.close()
    }

    @Test
    fun anUnavailableWorkspaceShowsInsideTheDrawerWithReselectAction() {
        var reselectRequests = 0
        composeRule.setContent {
            MaterialTheme {
                Surface {
                    MainScreen(viewModel, onPickWorkspace = { reselectRequests++ })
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

        composeRule.onNodeWithTag(WORKSPACE_DRAWER_TAG).assertExists()
        composeRule.onNodeWithTag(WORKSPACE_DRAWER_TITLE_TAG).assertExists()
        composeRule.onNodeWithTag(WORKSPACE_DRAWER_FAILURE_TAG).assertExists()
        composeRule.onNodeWithText("Project").assertExists()
        composeRule
            .onNodeWithTag(WORKSPACE_RESELECT_TAG)
            .assertExists()
            .assertIsEnabled()
            .performClick()
        composeRule.runOnIdle {
            assertEquals(1, reselectRequests)
            // The drawer lives beside the editor; the tab set is untouched.
            assert(viewModel.tabs.value.isNotEmpty())
        }
    }

    private companion object {
        val TIMEOUT_MILLIS = TimeUnit.SECONDS.toMillis(5)
    }
}

private class StoredWorkspace(
    private val value: WorkspaceState,
) : WorkspaceStore {
    override val state: Flow<WorkspaceState?> = flowOf(value)

    override suspend fun save(state: WorkspaceState) = Unit

    override suspend fun clear() = Unit
}

private object BannerUnusedIo : DocumentIo {
    override suspend fun open(key: DocumentKey): ReadDocument = throw UnsupportedOperationException()

    override suspend fun adopt(key: DocumentKey): WritableDocument = throw UnsupportedOperationException()

    override suspend fun release(key: DocumentKey) = Unit

    override suspend fun holdsReadGrant(key: DocumentKey): Boolean = true
}

private object BannerUnusedSaver : DocumentSaver {
    override suspend fun save(
        document: SavableDocument,
        bytes: ByteArray,
    ): SaveResult = SaveResult.Success
}
