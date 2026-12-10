package com.hbcao.rcode

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hbcao.rcode.bridge.UniffiCoreBridge
import com.hbcao.rcode.bridge.UniffiEditorSession
import com.hbcao.rcode.editor.EditorSessionApi
import com.hbcao.rcode.editor.EditorViewportSnapshot
import com.hbcao.rcode.platform.document.DocumentIo
import com.hbcao.rcode.platform.document.DocumentKey
import com.hbcao.rcode.platform.document.DocumentReadException
import com.hbcao.rcode.platform.document.DocumentSaver
import com.hbcao.rcode.platform.document.ReadDocument
import com.hbcao.rcode.platform.document.SavableDocument
import com.hbcao.rcode.platform.document.SaveResult
import com.hbcao.rcode.platform.document.WritableDocument
import com.hbcao.rcode.state.MainViewModel
import com.hbcao.rcode.ui.DIRTY_DOT_TAG
import com.hbcao.rcode.ui.MainScreen
import com.hbcao.rcode.ui.TITLE_DIRTY_DOT_TAG
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream

/**
 * T-0028 on a device: the bottom action bar against a real Rust session.
 *
 * Buttons are located by `testTag` (`row1_0` = CTRL, `row1_2` = SHFT, `row1_3` = Undo,
 * `row1_4` = Redo, `row1_6` = Save) so the assertions do not depend on the language,
 * and the optimistic state changes are read from [MainViewModel.actionBarState] /
 * [MainViewModel.editHistoryState] instead of pixel colors.
 */
@RunWith(AndroidJUnit4::class)
class BottomActionBarInstrumentedTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var viewModel: MainViewModel
    private lateinit var session: CountingSession
    private lateinit var io: InMemoryDocumentIo
    private lateinit var saver: InMemorySaver

    @Before
    fun setUp() {
        io = InMemoryDocumentIo()
        saver = InMemorySaver()
        session = CountingSession(UniffiEditorSession())
        viewModel = MainViewModel(UniffiCoreBridge(), instrumentedSessionFactory(session), io, saver)
    }

    @After
    fun tearDown() {
        viewModel.editorSession.close()
    }

    @Test
    fun ctrlTogglesAndAnotherButtonReleasesIt() {
        showScreen()

        composeRule.onNodeWithTag(CTRL).performClick()
        composeRule.runOnIdle { assertTrue(viewModel.actionBarState.value.ctrlActive) }

        composeRule.onNodeWithTag(CTRL).performClick()
        composeRule.runOnIdle { assertFalse(viewModel.actionBarState.value.ctrlActive) }

        composeRule.onNodeWithTag(CTRL).performClick()
        composeRule.onNodeWithTag(TAB).performClick()
        composeRule.runOnIdle { assertFalse(viewModel.actionBarState.value.ctrlActive) }
    }

    @Test
    fun shiftIsAnIndependentToggle() {
        showScreen()

        composeRule.onNodeWithTag(CTRL).performClick()
        composeRule.onNodeWithTag(SHIFT).performClick()

        composeRule.runOnIdle {
            assertTrue(viewModel.actionBarState.value.ctrlActive)
            assertTrue(viewModel.actionBarState.value.shiftActive)
        }

        // A non-modifier button releases both (Q-T28-2).
        composeRule.onNodeWithTag(SEARCH).performClick()
        composeRule.runOnIdle {
            assertFalse(viewModel.actionBarState.value.ctrlActive)
            assertFalse(viewModel.actionBarState.value.shiftActive)
        }
    }

    @Test
    fun undoAndRedoAreDisabledUntilTheHistoryAllowsThem() {
        showScreen()

        composeRule.onNodeWithTag(UNDO).assertIsNotEnabled()
        composeRule.onNodeWithTag(REDO).assertIsNotEnabled()

        composeRule.runOnIdle { edit("a") }

        composeRule.onNodeWithTag(UNDO).assertIsEnabled()
        composeRule.onNodeWithTag(REDO).assertIsNotEnabled()
    }

    @Test
    fun saveShowsTheDirtyDotAndClearsItAfterSaving() {
        val key = DocumentKey("content://test/a.txt")
        io.add(key, "alpha")
        showScreen()

        composeRule.runOnIdle { viewModel.openDocument(key) }
        composeRule.waitUntil(OPEN_TIMEOUT_MILLIS) {
            viewModel.documentState.value.path != null
        }
        composeRule.onNodeWithTag(DIRTY_DOT_TAG, useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithTag(SAVE).assertIsEnabled()

        composeRule.runOnIdle { edit("!") }

        composeRule.onNodeWithTag(DIRTY_DOT_TAG, useUnmergedTree = true).assertExists()
        composeRule.onNodeWithTag(TITLE_DIRTY_DOT_TAG, useUnmergedTree = true).assertExists()

        composeRule.onNodeWithTag(SAVE).performClick()
        composeRule.waitUntil(SAVE_TIMEOUT_MILLIS) { !viewModel.dirty.value }

        composeRule.onNodeWithTag(DIRTY_DOT_TAG, useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithTag(TITLE_DIRTY_DOT_TAG, useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun saveIsDisabledForAReadOnlyDocument() {
        val key = DocumentKey("content://test/ro.txt")
        io.add(key, "alpha", canWrite = false)
        showScreen()

        composeRule.runOnIdle { viewModel.openDocument(key) }
        composeRule.waitUntil(OPEN_TIMEOUT_MILLIS) {
            viewModel.documentState.value.path != null
        }

        composeRule.onNodeWithTag(SAVE).assertIsNotEnabled()
    }

    /**
     * P: pressing the modifier toggles (and their auto-release) must not read the
     * session. The view records the Shift anchor from its cached viewport snapshot,
     * so no `viewport` / `cursor` call is needed for a plain tap.
     */
    @Test
    fun modifierTapsDoNotCallTheSession() {
        showScreen()
        composeRule.waitForIdle()
        val before = session.viewportCalls + session.cursorCalls

        composeRule.onNodeWithTag(CTRL).performClick()
        composeRule.onNodeWithTag(SHIFT).performClick()
        composeRule.onNodeWithTag(SHIFT).performClick()
        composeRule.onNodeWithTag(CTRL).performClick()
        composeRule.waitForIdle()

        assertEquals(before, session.viewportCalls + session.cursorCalls)
    }

    /** The tab button inserts four spaces (range item 3) and is one edit. */
    @Test
    fun tabInsertsSpacesAtTheCaret() {
        showScreen()
        composeRule.runOnIdle { viewModel.editorSession.moveCursor(0) }

        composeRule.onNodeWithTag(TAB).performClick()

        composeRule.waitUntil(SAVE_TIMEOUT_MILLIS) {
            viewModel.editorSession.text() == "    "
        }
    }

    /** H6: a tap on an arrow still moves exactly one step (no repeat). */
    @Test
    fun arrowTapMovesOneStep() {
        showScreen()
        composeRule.runOnIdle {
            viewModel.editorSession.insertText("abcdef")
            viewModel.editorSession.moveCursor(2)
        }

        composeRule.onNodeWithTag(MOVE_RIGHT).performClick()
        composeRule.waitUntil(SAVE_TIMEOUT_MILLIS) { viewModel.editorSession.cursor().byteOffset == 3 }

        Thread.sleep(200)
        composeRule.waitForIdle()
        assertEquals("a tap must not repeat", 3, viewModel.editorSession.cursor().byteOffset)
    }

    /**
     * H7/H8: holding an arrow repeats, and the release stops it without one more step
     * (Q-T33-5). The repeat waits on real time, so the hold is a real 800 ms pause
     * between the injected down and up events.
     */
    @Test
    fun holdingAnArrowRepeatsUntilRelease() {
        showScreen()
        composeRule.runOnIdle {
            viewModel.editorSession.insertText("abcdefgh")
            viewModel.editorSession.moveCursor(0)
        }

        composeRule.onNodeWithTag(MOVE_RIGHT).performTouchInput { down(center) }
        composeRule.waitUntil(3_000) { viewModel.editorSession.cursor().byteOffset >= 2 }
        Thread.sleep(400)
        composeRule.onNodeWithTag(MOVE_RIGHT).performTouchInput { up() }

        val afterRelease = viewModel.editorSession.cursor().byteOffset
        Thread.sleep(300)
        composeRule.waitForIdle()
        assertEquals("the release must stop the repeat", afterRelease, viewModel.editorSession.cursor().byteOffset)
        assertTrue("holding must move more than one step", afterRelease >= 2)
    }

    private fun showScreen() {
        composeRule.setContent {
            MaterialTheme {
                Surface {
                    MainScreen(viewModel)
                }
            }
        }
    }

    /** Mirrors what the editor view reports after an edit. */
    private fun edit(text: String) {
        viewModel.editorSession.insertText(text)
        viewModel.onDocumentVersionChanged(viewModel.editorSession.version())
    }

    private companion object {
        const val CTRL = "row1_0"
        const val TAB = "row1_1"
        const val SHIFT = "row1_2"
        const val UNDO = "row1_3"
        const val REDO = "row1_4"
        const val SEARCH = "row1_5"
        const val SAVE = "row1_6"
        const val MOVE_RIGHT = "row2_1"
        const val OPEN_TIMEOUT_MILLIS = 5_000L
        const val SAVE_TIMEOUT_MILLIS = 5_000L
    }
}

/** Delegating session that counts the bulk reads (T-0028, P). */
private class CountingSession(
    private val delegate: EditorSessionApi,
) : EditorSessionApi by delegate {
    var viewportCalls: Int = 0
        private set
    var cursorCalls: Int = 0
        private set

    override fun viewport(
        firstLine: Int,
        maxLines: Int,
    ): EditorViewportSnapshot {
        viewportCalls += 1
        return delegate.viewport(firstLine, maxLines)
    }

    override fun cursor(): com.hbcao.rcode.editor.EditorCursorState {
        cursorCalls += 1
        return delegate.cursor()
    }
}

/** In-memory [DocumentIo] for the bar tests; never touches a provider. */
private class InMemoryDocumentIo : DocumentIo {
    private val documents = mutableMapOf<DocumentKey, ReadDocument>()
    private val writables = mutableMapOf<DocumentKey, WritableDocument>()

    fun add(
        key: DocumentKey,
        text: String,
        canWrite: Boolean = true,
    ) {
        val savable = InMemorySavable(key.uri, canWrite)
        documents[key] =
            ReadDocument(
                key = key,
                displayName = key.uri.substringAfterLast('/'),
                path = key.uri,
                bytes = text.encodeToByteArray(),
                canWrite = canWrite,
                savable = savable,
            )
        writables[key] =
            WritableDocument(
                key = key,
                displayName = key.uri.substringAfterLast('/'),
                path = key.uri,
                canWrite = canWrite,
                savable = savable,
            )
    }

    override suspend fun open(key: DocumentKey): ReadDocument = documents[key] ?: throw DocumentReadException.NotFound(key.uri)

    override suspend fun adopt(key: DocumentKey): WritableDocument = writables[key] ?: throw DocumentReadException.NotFound(key.uri)

    override suspend fun release(key: DocumentKey) = Unit

    override suspend fun holdsReadGrant(key: DocumentKey): Boolean = documents.containsKey(key)
}

/** Saver that always succeeds; the atomic transaction is covered by T-0010 tests. */
private class InMemorySaver : DocumentSaver {
    override suspend fun save(
        document: SavableDocument,
        bytes: ByteArray,
    ): SaveResult = SaveResult.Success
}

private class InMemorySavable(
    override val description: String,
    private val writable: Boolean,
) : SavableDocument {
    override fun openRead(): InputStream = ByteArrayInputStream(ByteArray(0))

    override fun openWrite(): OutputStream {
        check(writable) { "$description is read-only" }
        return ByteArrayOutputStream()
    }
}
