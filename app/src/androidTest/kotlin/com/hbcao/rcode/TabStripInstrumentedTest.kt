package com.hbcao.rcode

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.width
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
import com.hbcao.rcode.state.MainViewModel
import com.hbcao.rcode.state.session.TabUiState
import com.hbcao.rcode.ui.MainScreen
import com.hbcao.rcode.ui.TABS_CLOSE_CANCEL_TAG
import com.hbcao.rcode.ui.TABS_CLOSE_DISCARD_TAG
import com.hbcao.rcode.ui.TABS_MANAGE_LIST_TAG
import com.hbcao.rcode.ui.TABS_MEMORY_MANAGE_TAG
import com.hbcao.rcode.ui.TAB_NEW_TAG
import com.hbcao.rcode.ui.TAB_STRIP_TAG
import com.hbcao.rcode.ui.TabStrip
import com.hbcao.rcode.ui.manageCloseTag
import com.hbcao.rcode.ui.manageTabTag
import com.hbcao.rcode.ui.tabCloseTag
import com.hbcao.rcode.ui.tabDirtyTag
import com.hbcao.rcode.ui.tabTag
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.TimeUnit

/**
 * T-0038 on a device: the tab strip, its active/dirty state, the dirty-close dialog and
 * the 200 MiB "manage tabs" sheet, driven through `MainScreen` with a real Rust session
 * per tab (`instrumentedSessionFactory`).
 *
 * The strip is addressed only by `testTag`, so the assertions do not depend on the
 * device language (V1, V2, V6, V8).
 */
@RunWith(AndroidJUnit4::class)
class TabStripInstrumentedTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var viewModel: MainViewModel
    private lateinit var session: UniffiEditorSession

    @Before
    fun setUp() {
        session = UniffiEditorSession()
        viewModel = newViewModel(memoryThresholdBytes = Long.MAX_VALUE / 4)
    }

    @After
    fun tearDown() {
        session.close()
    }

    private fun newViewModel(memoryThresholdBytes: Long): MainViewModel =
        MainViewModel(
            bridge = UniffiCoreBridge(),
            sessionFactory = instrumentedSessionFactory(session),
            documentIo = UnusedIo,
            documentSaver = UnusedSaver,
            // The hint must not appear in the strip tests; the memory test sets it to 0.
            memoryPressureThresholdBytes = memoryThresholdBytes,
            memoryPressureResetBytes = 0L,
        )

    private fun showScreen(vm: MainViewModel = viewModel) {
        composeRule.setContent {
            MaterialTheme {
                Surface {
                    MainScreen(vm)
                }
            }
        }
    }

    /** Mirrors what the editor view reports after an edit. */
    private fun edit(text: String) {
        viewModel.editorSession.insertText(text)
        viewModel.onDocumentVersionChanged(viewModel.editorSession.version())
    }

    @Test
    fun theStripShowsOneSelectedTabOnStart() {
        showScreen()

        composeRule.onNodeWithTag(TAB_STRIP_TAG).assertIsDisplayed()
        composeRule.onNodeWithTag(tabTag(1L)).assertIsDisplayed()
        composeRule.onNodeWithTag(tabTag(1L)).assertIsSelected()
        composeRule.onNodeWithTag(TAB_NEW_TAG).assertIsDisplayed()
    }

    @Test
    fun theNewTabButtonAppendsAndActivates() {
        showScreen()

        composeRule.onNodeWithTag(TAB_NEW_TAG).performClick()

        composeRule.onNodeWithTag(tabTag(2L)).assertIsSelected()
        composeRule.onNodeWithTag(tabTag(1L)).assertIsNotSelected()
        composeRule.runOnIdle {
            assertEquals(2, viewModel.tabs.value.size)
            assertEquals(2L, viewModel.activeTabId.value)
        }
    }

    @Test
    fun tappingATabActivatesIt() {
        showScreen()
        composeRule.onNodeWithTag(TAB_NEW_TAG).performClick()

        composeRule.onNodeWithTag(tabTag(1L)).performClick()

        composeRule.onNodeWithTag(tabTag(1L)).assertIsSelected()
        composeRule.runOnIdle { assertEquals(1L, viewModel.activeTabId.value) }
    }

    @Test
    fun closingACleanTabRemovesItAndKeepsTheNeighbour() {
        showScreen()
        composeRule.onNodeWithTag(TAB_NEW_TAG).performClick()

        composeRule.onNodeWithTag(tabCloseTag(2L)).performClick()

        composeRule.onNodeWithTag(tabTag(2L)).assertDoesNotExist()
        composeRule.onNodeWithTag(tabTag(1L)).assertIsSelected()
    }

    @Test
    fun closingTheLastTabLeavesAFreshUntitledTab() {
        showScreen()

        composeRule.onNodeWithTag(tabCloseTag(1L)).performClick()

        composeRule.onNodeWithTag(tabTag(1L)).assertDoesNotExist()
        // The host creates a new tab with the next id.
        composeRule.onNodeWithTag(tabTag(2L)).assertIsSelected()
    }

    @Test
    fun aDirtyTabShowsADotAndTheDialogCancelKeepsIt() {
        showScreen()
        composeRule.runOnIdle { edit("x") }

        composeRule.onNodeWithTag(tabDirtyTag(1L)).assertExists()

        composeRule.onNodeWithTag(tabCloseTag(1L)).performClick()
        composeRule.onNodeWithTag(TABS_CLOSE_CANCEL_TAG).performClick()

        composeRule.onNodeWithTag(tabTag(1L)).assertExists()
        composeRule.runOnIdle { assertTrue(viewModel.dirty.value) }
    }

    @Test
    fun discardingADirtyTabClosesIt() {
        showScreen()
        composeRule.runOnIdle { edit("x") }
        composeRule.onNodeWithTag(tabCloseTag(1L)).performClick()

        composeRule.onNodeWithTag(TABS_CLOSE_DISCARD_TAG).performClick()

        composeRule.onNodeWithTag(tabTag(1L)).assertDoesNotExist()
        composeRule.onNodeWithTag(tabTag(2L)).assertIsSelected()
    }

    @Test
    fun aLongNameIsElidedByTheTabMaximumWidth() {
        val longName = "a-very-long-file-name-that-never-fits-in-a-tab.txt"
        composeRule.setContent {
            MaterialTheme {
                Surface {
                    TabStrip(
                        tabs = listOf(TabUiState(1L, 0L, longName, dirty = false, documentKey = null)),
                        activeTabId = 1L,
                        enabled = true,
                        onSelect = {},
                        onClose = {},
                    )
                }
            }
        }

        // Bounded width is what makes the long name elide instead of pushing tabs
        // off the strip (TextOverflow.Ellipsis with maxLines = 1).
        val bounds = composeRule.onNodeWithTag(tabTag(1L)).getUnclippedBoundsInRoot()
        assertTrue(
            "tab width ${bounds.width} must stay within $TAB_MAX_WIDTH_ASSERTION",
            bounds.width <= TAB_MAX_WIDTH_ASSERTION,
        )
    }

    @Test
    fun activatingAnOffscreenTabScrollsItIntoView() {
        showScreen()
        repeat(OFFSCREEN_TAB_COUNT) { composeRule.onNodeWithTag(TAB_NEW_TAG).performClick() }
        // The strip followed the newest tab, so the first one is out of the viewport.
        composeRule.runOnIdle { viewModel.requestActivateTab(1L) }

        composeRule.waitUntil(SCROLL_TIMEOUT_MILLIS) {
            composeRule.onAllNodesWithTag(tabTag(1L)).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag(tabTag(1L)).assertIsDisplayed()
    }

    @Test
    fun theMemoryHintOffersTheManageSheet() {
        val pressureViewModel = newViewModel(memoryThresholdBytes = 0L)
        showScreen(pressureViewModel)

        composeRule.onNodeWithTag(TABS_MEMORY_MANAGE_TAG).performClick()
        composeRule.onNodeWithTag(TABS_MANAGE_LIST_TAG).assertExists()
        composeRule.onNodeWithTag(manageTabTag(1L)).assertExists()

        // Closing from the sheet takes the same close path as the strip.
        composeRule.onNodeWithTag(manageCloseTag(1L)).performClick()
        composeRule.waitUntil(SCROLL_TIMEOUT_MILLIS) {
            composeRule.onAllNodesWithTag(tabTag(1L)).fetchSemanticsNodes().isEmpty()
        }
        composeRule.runOnIdle { assertEquals(1, pressureViewModel.tabs.value.size) }
    }

    private companion object {
        /** Same value as `TAB_MAX_WIDTH` in `TabStrip.kt`, in dp. */
        val TAB_MAX_WIDTH_ASSERTION = 220.dp

        const val OFFSCREEN_TAB_COUNT = 8
        val SCROLL_TIMEOUT_MILLIS = TimeUnit.SECONDS.toMillis(5)
    }
}

/** No file is opened by these tests; the strip never reads one. */
private object UnusedIo : DocumentIo {
    override suspend fun open(key: DocumentKey): ReadDocument = throw UnsupportedOperationException()

    override suspend fun adopt(key: DocumentKey): WritableDocument = throw UnsupportedOperationException()

    override suspend fun release(key: DocumentKey) = Unit

    override suspend fun holdsReadGrant(key: DocumentKey): Boolean = true
}

/** Unused as well: closing a clean tab never writes. */
private object UnusedSaver : DocumentSaver {
    override suspend fun save(
        document: SavableDocument,
        bytes: ByteArray,
    ): SaveResult = SaveResult.Success
}
