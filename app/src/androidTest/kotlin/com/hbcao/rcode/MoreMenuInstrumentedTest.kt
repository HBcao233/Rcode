package com.hbcao.rcode

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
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
import com.hbcao.rcode.ui.MORE_MENU_BUTTON_TAG
import com.hbcao.rcode.ui.MORE_MENU_CLOSE_TAG
import com.hbcao.rcode.ui.MORE_MENU_CONSOLE_TAG
import com.hbcao.rcode.ui.MORE_MENU_EXIT_TAG
import com.hbcao.rcode.ui.MORE_MENU_FIND_FILE_TAG
import com.hbcao.rcode.ui.MORE_MENU_HELP_TAG
import com.hbcao.rcode.ui.MORE_MENU_NEW_FILE_CANCEL_TAG
import com.hbcao.rcode.ui.MORE_MENU_NEW_FILE_CONFIRM_TAG
import com.hbcao.rcode.ui.MORE_MENU_NEW_FILE_DIALOG_TAG
import com.hbcao.rcode.ui.MORE_MENU_NEW_FILE_INPUT_TAG
import com.hbcao.rcode.ui.MORE_MENU_NEW_FILE_TAG
import com.hbcao.rcode.ui.MORE_MENU_OPEN_FOLDER_TAG
import com.hbcao.rcode.ui.MORE_MENU_OPEN_TAG
import com.hbcao.rcode.ui.MORE_MENU_PROCESSES_TAG
import com.hbcao.rcode.ui.MORE_MENU_RECENT_TAG
import com.hbcao.rcode.ui.MORE_MENU_SAVE_AS_TAG
import com.hbcao.rcode.ui.MORE_MENU_SAVE_TAG
import com.hbcao.rcode.ui.MORE_MENU_SETTINGS_TAG
import com.hbcao.rcode.ui.MORE_MENU_TERMINAL_TAG
import com.hbcao.rcode.ui.MainScreen
import com.hbcao.rcode.ui.TABS_CLOSE_CANCEL_TAG
import com.hbcao.rcode.ui.TAB_NEW_TAG
import com.hbcao.rcode.ui.tabTag
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.TimeUnit

/**
 * The "More options" menu of the real screen, its named new-file
 * dialog, "Close file" and "Exit".
 *
 * Every node is addressed by `testTag`, so the assertions do not depend on the device
 * language (V1, V2, V3, V4, V6). The menu is read from a real Rust session per tab
 * (`instrumentedSessionFactory`).
 */
@RunWith(AndroidJUnit4::class)
class MoreMenuInstrumentedTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var viewModel: MainViewModel
    private lateinit var session: UniffiEditorSession

    /** Set by the "Exit" item through `MainScreen(onExit = …)`. */
    private var exited = false

    @Before
    fun setUp() {
        session = UniffiEditorSession()
        viewModel =
            MainViewModel(
                bridge = UniffiCoreBridge(),
                sessionFactory = instrumentedSessionFactory(session),
                documentIo = MoreMenuUnusedIo,
                documentSaver = MoreMenuUnusedSaver,
                // Keep the 200 MiB hint out of these tests.
                memoryPressureThresholdBytes = Long.MAX_VALUE / 4,
                memoryPressureResetBytes = 0L,
            )
    }

    @After
    fun tearDown() {
        session.close()
    }

    private fun showScreen() {
        composeRule.setContent {
            MaterialTheme {
                Surface {
                    MainScreen(viewModel, onExit = { exited = true })
                }
            }
        }
    }

    private fun openMenu() {
        composeRule.onNodeWithTag(MORE_MENU_BUTTON_TAG).performClick()
        composeRule.waitUntil(MENU_TIMEOUT_MILLIS) {
            composeRule.onAllNodesWithTag(MORE_MENU_NEW_FILE_TAG).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun openNewFileDialog() {
        openMenu()
        composeRule.onNodeWithTag(MORE_MENU_NEW_FILE_TAG).performClick()
        composeRule.waitUntil(MENU_TIMEOUT_MILLIS) {
            composeRule.onAllNodesWithTag(MORE_MENU_NEW_FILE_DIALOG_TAG).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun theMenuShowsEveryItem() {
        showScreen()

        openMenu()

        listOf(
            MORE_MENU_NEW_FILE_TAG,
            MORE_MENU_SAVE_TAG,
            MORE_MENU_SAVE_AS_TAG,
            MORE_MENU_OPEN_TAG,
            MORE_MENU_OPEN_FOLDER_TAG,
            MORE_MENU_CLOSE_TAG,
            MORE_MENU_RECENT_TAG,
            MORE_MENU_FIND_FILE_TAG,
            MORE_MENU_CONSOLE_TAG,
            MORE_MENU_TERMINAL_TAG,
            MORE_MENU_PROCESSES_TAG,
            MORE_MENU_SETTINGS_TAG,
            MORE_MENU_HELP_TAG,
            MORE_MENU_EXIT_TAG,
        ).forEach { tag -> composeRule.onNodeWithTag(tag).assertExists() }
    }

    @Test
    fun cancellingTheNameDialogCreatesNoTab() {
        showScreen()
        openNewFileDialog()

        composeRule.onNodeWithTag(MORE_MENU_NEW_FILE_CANCEL_TAG).performClick()

        composeRule.onNodeWithTag(MORE_MENU_NEW_FILE_DIALOG_TAG).assertDoesNotExist()
        composeRule.runOnIdle { assertEquals(1, viewModel.tabs.value.size) }
    }

    @Test
    fun aBlankNameCannotBeConfirmed() {
        showScreen()
        openNewFileDialog()

        composeRule.onNodeWithTag(MORE_MENU_NEW_FILE_CONFIRM_TAG).assertIsNotEnabled()

        composeRule.onNodeWithTag(MORE_MENU_NEW_FILE_INPUT_TAG).performTextInput("   ")
        composeRule.onNodeWithTag(MORE_MENU_NEW_FILE_CONFIRM_TAG).assertIsNotEnabled()

        composeRule.onNodeWithTag(MORE_MENU_NEW_FILE_INPUT_TAG).performTextInput("a.kt")
        composeRule.onNodeWithTag(MORE_MENU_NEW_FILE_CONFIRM_TAG).assertIsEnabled()
    }

    @Test
    fun aNameWithAPathSeparatorCannotBeConfirmed() {
        showScreen()
        openNewFileDialog()

        composeRule.onNodeWithTag(MORE_MENU_NEW_FILE_INPUT_TAG).performTextInput("src/a.kt")

        composeRule.onNodeWithTag(MORE_MENU_NEW_FILE_CONFIRM_TAG).assertIsNotEnabled()
    }

    @Test
    fun confirmingCreatesAndActivatesANamedTab() {
        showScreen()
        openNewFileDialog()

        composeRule.onNodeWithTag(MORE_MENU_NEW_FILE_INPUT_TAG).performTextInput("a.kt")
        composeRule.onNodeWithTag(MORE_MENU_NEW_FILE_CONFIRM_TAG).performClick()

        composeRule.onNodeWithTag(MORE_MENU_NEW_FILE_DIALOG_TAG).assertDoesNotExist()
        composeRule.onNodeWithTag(tabTag(2L)).assertExists()
        composeRule.runOnIdle {
            val tab = viewModel.tabs.value.last()
            assertEquals("a.kt", tab.displayName)
            assertNull(tab.documentKey)
            assertEquals(2L, viewModel.activeTabId.value)
            assertEquals(2, viewModel.tabs.value.size)
        }
    }

    @Test
    fun closeFileClosesTheActiveTab() {
        showScreen()
        composeRule.onNodeWithTag(TAB_NEW_TAG).performClick()
        composeRule.runOnIdle { assertEquals(2L, viewModel.activeTabId.value) }

        openMenu()
        composeRule.onNodeWithTag(MORE_MENU_CLOSE_TAG).performClick()

        composeRule.onNodeWithTag(tabTag(2L)).assertDoesNotExist()
        composeRule.runOnIdle { assertEquals(1L, viewModel.activeTabId.value) }
    }

    @Test
    fun closeFileOfADirtyTabShowsTheThreeWayDialog() {
        showScreen()
        edit("x")

        openMenu()
        composeRule.onNodeWithTag(MORE_MENU_CLOSE_TAG).performClick()
        // The dirty tab is kept until the user answers.
        composeRule.onNodeWithTag(TABS_CLOSE_CANCEL_TAG).performClick()

        composeRule.onNodeWithTag(tabTag(1L)).assertExists()
        composeRule.runOnIdle { assertTrue(viewModel.dirty.value) }
    }

    @Test
    fun exitInvokesTheScreenCallback() {
        showScreen()

        openMenu()
        composeRule.onNodeWithTag(MORE_MENU_EXIT_TAG).performClick()

        composeRule.runOnIdle { assertTrue(exited) }
    }

    /** Mirrors what the editor view reports after an edit. */
    private fun edit(text: String) {
        composeRule.runOnIdle {
            viewModel.editorSession.insertText(text)
            viewModel.onDocumentVersionChanged(viewModel.editorSession.version())
        }
    }

    private companion object {
        val MENU_TIMEOUT_MILLIS = TimeUnit.SECONDS.toMillis(5)
    }
}

/** No file is opened by these tests; the menu never reads one. */
private object MoreMenuUnusedIo : DocumentIo {
    override suspend fun open(key: DocumentKey): ReadDocument = throw UnsupportedOperationException()

    override suspend fun adopt(key: DocumentKey): WritableDocument = throw UnsupportedOperationException()

    override suspend fun release(key: DocumentKey) = Unit

    override suspend fun holdsReadGrant(key: DocumentKey): Boolean = true
}

/** Unused as well: the menu actions never write a file. */
private object MoreMenuUnusedSaver : DocumentSaver {
    override suspend fun save(
        document: SavableDocument,
        bytes: ByteArray,
    ): SaveResult = SaveResult.Success
}
