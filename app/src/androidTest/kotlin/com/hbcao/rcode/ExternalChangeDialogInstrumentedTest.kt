package com.hbcao.rcode

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hbcao.rcode.bridge.UniffiCoreBridge
import com.hbcao.rcode.bridge.UniffiEditorSession
import com.hbcao.rcode.platform.document.DocumentFingerprint
import com.hbcao.rcode.platform.document.DocumentIo
import com.hbcao.rcode.platform.document.DocumentKey
import com.hbcao.rcode.platform.document.DocumentProbeResult
import com.hbcao.rcode.platform.document.DocumentReadException
import com.hbcao.rcode.platform.document.DocumentSaver
import com.hbcao.rcode.platform.document.GrantSource
import com.hbcao.rcode.platform.document.ReadDocument
import com.hbcao.rcode.platform.document.SavableDocument
import com.hbcao.rcode.platform.document.SaveResult
import com.hbcao.rcode.platform.document.WritableDocument
import com.hbcao.rcode.state.MainViewModel
import com.hbcao.rcode.ui.EXTERNAL_CHANGE_CANCEL_TAG
import com.hbcao.rcode.ui.EXTERNAL_CHANGE_DIALOG_TAG
import com.hbcao.rcode.ui.EXTERNAL_CHANGE_DIFF_TAG
import com.hbcao.rcode.ui.EXTERNAL_CHANGE_OVERWRITE_TAG
import com.hbcao.rcode.ui.EXTERNAL_CHANGE_RELOAD_TAG
import com.hbcao.rcode.ui.MainScreen
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.TimeUnit

/** Compose UI coverage of the external-change conflict dialog and its actions. */
@RunWith(AndroidJUnit4::class)
class ExternalChangeDialogInstrumentedTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var session: UniffiEditorSession
    private lateinit var viewModel: MainViewModel
    private lateinit var saver: ConflictSaver
    private val key = DocumentKey("content://test/a.txt")

    @Before
    fun setUp() {
        session = UniffiEditorSession()
        val io = ConflictDocumentIo(key)
        saver = ConflictSaver()
        viewModel =
            MainViewModel(
                bridge = UniffiCoreBridge(),
                sessionFactory = instrumentedSessionFactory(session),
                documentIo = io,
                documentSaver = saver,
                memoryPressureThresholdBytes = Long.MAX_VALUE / 4,
                memoryPressureResetBytes = 0L,
            )
    }

    @After
    fun tearDown() {
        session.close()
    }

    private fun openAndMakeDirty() {
        composeRule.runOnIdle { viewModel.openDocument(key) }
        composeRule.waitUntil(TIMEOUT_MILLIS) {
            viewModel.documentState.value.fileName == "a.txt"
        }
        composeRule.runOnIdle {
            session.insertText("local")
            viewModel.onDocumentVersionChanged(session.version())
            viewModel.onAppForeground()
        }
    }

    @Test
    fun conflictDialogShowsAllChoicesAndCancelKeepsLocalText() {
        composeRule.setContent {
            MaterialTheme {
                Surface {
                    MainScreen(viewModel)
                }
            }
        }
        openAndMakeDirty()
        composeRule.waitUntil(TIMEOUT_MILLIS) {
            composeRule.onAllNodesWithTag(EXTERNAL_CHANGE_DIALOG_TAG).fetchSemanticsNodes().isNotEmpty()
        }

        composeRule.onNodeWithTag(EXTERNAL_CHANGE_DIALOG_TAG).assertIsDisplayed()
        composeRule.onNodeWithTag(EXTERNAL_CHANGE_CANCEL_TAG).assertIsEnabled().assertHasClickAction()
        composeRule.onNodeWithTag(EXTERNAL_CHANGE_RELOAD_TAG).assertIsEnabled().assertHasClickAction()
        composeRule.onNodeWithTag(EXTERNAL_CHANGE_DIFF_TAG).assertIsNotEnabled()
        composeRule.onNodeWithTag(EXTERNAL_CHANGE_OVERWRITE_TAG).assertIsEnabled().assertHasClickAction()

        composeRule.onNodeWithTag(EXTERNAL_CHANGE_CANCEL_TAG).performClick()
        composeRule.waitUntil(TIMEOUT_MILLIS) {
            composeRule.onAllNodesWithTag(EXTERNAL_CHANGE_DIALOG_TAG).fetchSemanticsNodes().isEmpty()
        }
        composeRule.runOnIdle {
            assertNull(viewModel.externalConflict.value)
            assertTrue(viewModel.dirty.value)
            assertEquals("localexternal", session.text())
        }
    }

    @Test
    fun conflictDialogReloadReplacesWithExternalContent() {
        composeRule.setContent {
            MaterialTheme {
                Surface {
                    MainScreen(viewModel)
                }
            }
        }
        openAndMakeDirty()
        composeRule.waitUntil(TIMEOUT_MILLIS) {
            composeRule.onAllNodesWithTag(EXTERNAL_CHANGE_DIALOG_TAG).fetchSemanticsNodes().isNotEmpty()
        }

        composeRule.onNodeWithTag(EXTERNAL_CHANGE_RELOAD_TAG).performClick()
        composeRule.waitUntil(TIMEOUT_MILLIS) {
            composeRule.onAllNodesWithTag(EXTERNAL_CHANGE_DIALOG_TAG).fetchSemanticsNodes().isEmpty()
        }
        composeRule.runOnIdle {
            assertNull(viewModel.externalConflict.value)
            assertFalse(viewModel.dirty.value)
            assertEquals("external", session.text())
        }
    }

    @Test
    fun conflictDialogOverwriteWritesLocalContentAndClearsDirty() {
        composeRule.setContent {
            MaterialTheme {
                Surface {
                    MainScreen(viewModel)
                }
            }
        }
        openAndMakeDirty()
        composeRule.waitUntil(TIMEOUT_MILLIS) {
            composeRule.onAllNodesWithTag(EXTERNAL_CHANGE_DIALOG_TAG).fetchSemanticsNodes().isNotEmpty()
        }

        composeRule.onNodeWithTag(EXTERNAL_CHANGE_OVERWRITE_TAG).performClick()
        composeRule.waitUntil(TIMEOUT_MILLIS) {
            composeRule.onAllNodesWithTag(EXTERNAL_CHANGE_DIALOG_TAG).fetchSemanticsNodes().isEmpty()
        }
        composeRule.runOnIdle {
            assertNull(viewModel.externalConflict.value)
            assertFalse(viewModel.dirty.value)
            assertEquals("localexternal", session.text())
            assertEquals(1, saver.saveCount)
        }
    }

    private companion object {
        val TIMEOUT_MILLIS = TimeUnit.SECONDS.toMillis(5)
    }
}

private class ConflictDocumentIo(
    private val key: DocumentKey,
) : DocumentIo {
    override suspend fun open(key: DocumentKey): ReadDocument =
        ReadDocument(
            key = key,
            displayName = "a.txt",
            path = key.uri,
            bytes = "external".encodeToByteArray(),
            canWrite = true,
            savable = ConflictSavable(key.uri),
        )

    override suspend fun open(
        key: DocumentKey,
        source: GrantSource,
    ): ReadDocument = open(key)

    override suspend fun adopt(key: DocumentKey): WritableDocument =
        throw DocumentReadException.Io(key.uri, IllegalStateException("unused"))

    override suspend fun release(key: DocumentKey) = Unit

    override suspend fun holdsReadGrant(key: DocumentKey): Boolean = true

    override suspend fun probe(
        key: DocumentKey,
        source: GrantSource,
        baseline: com.hbcao.rcode.platform.document.DocumentBaseline?,
    ): DocumentProbeResult =
        DocumentProbeResult.Changed(
            DocumentFingerprint(size = 8L, lastModifiedMillis = 1L, headSha256 = "f".repeat(64)),
        )
}

private class ConflictSaver : DocumentSaver {
    var saveCount = 0
        private set

    override suspend fun save(
        document: SavableDocument,
        bytes: ByteArray,
    ): SaveResult {
        saveCount += 1
        return SaveResult.Success
    }
}

private class ConflictSavable(
    override val description: String,
) : SavableDocument {
    override fun openRead(): InputStream = ByteArrayInputStream("external".encodeToByteArray())

    override fun openWrite(): OutputStream = ByteArrayOutputStream()
}
