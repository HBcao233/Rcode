package com.hbcao.rcode

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hbcao.rcode.bridge.UniffiCoreBridge
import com.hbcao.rcode.bridge.UniffiEditorSession
import com.hbcao.rcode.editor.DocumentFormat
import com.hbcao.rcode.editor.LineEnding
import com.hbcao.rcode.platform.document.DocumentIo
import com.hbcao.rcode.platform.document.DocumentKey
import com.hbcao.rcode.platform.document.DocumentSaver
import com.hbcao.rcode.platform.document.ReadDocument
import com.hbcao.rcode.platform.document.SavableDocument
import com.hbcao.rcode.platform.document.SaveResult
import com.hbcao.rcode.platform.document.WritableDocument
import com.hbcao.rcode.platform.draft.DraftRecord
import com.hbcao.rcode.platform.draft.FileDraftStore
import com.hbcao.rcode.state.DocumentUiState
import com.hbcao.rcode.state.MainViewModel
import com.hbcao.rcode.state.RecoveryOutcome
import com.hbcao.rcode.ui.DOCUMENT_TITLE_TAG
import com.hbcao.rcode.ui.TITLE_DIRTY_DOT_TAG
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * T-0023 on a device: a draft written by T-0022 is restored at startup, without a
 * dialog, as a dirty document.
 *
 * The first test drives [MainViewModel] with the real [FileDraftStore] and the real
 * Rust session in a throwaway directory, so the stored record is decoded exactly as in
 * production. The second seeds the app's own drafts directory and checks the visible
 * result of the recovery in `MainActivity` (dirty dot, `untitled.txt`).
 */
@RunWith(AndroidJUnit4::class)
class DraftRecoveryInstrumentedTest {
    @get:Rule
    val composeRule = createEmptyComposeRule()

    @Test
    fun theViewRestoresTheDraftAsADirtyUntitledDocument() =
        runBlocking {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val directory = File(context.filesDir, "drafts-recovery-${System.nanoTime()}")
            val session = UniffiEditorSession()
            try {
                val store = FileDraftStore(directory)
                val payload = "恢复\r\n中文🙂\r\n"
                store.write(untitledRecord(payload.toByteArray()))
                val viewModel =
                    MainViewModel(
                        bridge = UniffiCoreBridge(),
                        sessionFactory = instrumentedSessionFactory(session),
                        documentIo = UnusedDocumentIo,
                        documentSaver = UnusedDocumentSaver,
                        draftStore = store,
                    )

                val outcome = awaitRecovery(viewModel)

                assertEquals(RecoveryOutcome.Restored("untitled.txt"), outcome)
                // `open` normalizes CRLF to LF and drops the BOM; the text itself is kept.
                assertEquals("恢复\n中文🙂\n", session.text())
                assertTrue("the restored text is not on disk yet, so it must be dirty", viewModel.dirty.value)
                assertEquals(
                    DocumentUiState(fileName = "untitled.txt", path = null, canWrite = false, documentId = 0),
                    viewModel.documentState.value,
                )
                assertTrue("the draft still protects the restored text", store.read(TAB_ID) != null)
            } finally {
                session.close()
                directory.deleteRecursively()
            }
        }

    @Test
    fun theActivityShowsTheRestoredDraftAsDirty() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = FileDraftStore(File(context.filesDir, APP_DRAFT_DIRECTORY))
        runBlocking { store.write(untitledRecord("restored on device".toByteArray())) }
        try {
            ActivityScenario.launch(MainActivity::class.java).use {
                composeRule.waitUntil(RECOVERY_TIMEOUT_MILLIS) {
                    composeRule.onAllNodesWithTag(TITLE_DIRTY_DOT_TAG).fetchSemanticsNodes().isNotEmpty()
                }
                composeRule.onNodeWithTag(TITLE_DIRTY_DOT_TAG).assertIsDisplayed()
                // The tab strip repeats the name, so the title is addressed by tag.
                composeRule.onNodeWithTag(DOCUMENT_TITLE_TAG).assertIsDisplayed()
            }
        } finally {
            // Leave no draft behind: another test would otherwise restore it.
            runBlocking { store.delete(TAB_ID) }
        }
    }

    private suspend fun awaitRecovery(viewModel: MainViewModel): RecoveryOutcome? =
        withTimeout(RECOVERY_TIMEOUT_MILLIS) {
            while (viewModel.recoveryOutcome.value == null) delay(POLL_MILLIS)
            viewModel.recoveryOutcome.value
        }

    private fun untitledRecord(payload: ByteArray): DraftRecord =
        DraftRecord(
            tabId = TAB_ID,
            documentKey = null,
            path = null,
            displayName = "untitled.txt",
            documentVersion = 2,
            savedAtMillis = System.currentTimeMillis(),
            format = DocumentFormat(bom = false, lineEnding = LineEnding.LF),
            payload = payload,
        )

    /** The `untitled` draft never touches `DocumentIo`; anything else would be a bug. */
    private object UnusedDocumentIo : DocumentIo {
        override suspend fun open(key: DocumentKey): ReadDocument = error("unexpected open($key)")

        override suspend fun adopt(key: DocumentKey): WritableDocument = error("unexpected adopt($key)")

        override suspend fun release(key: DocumentKey) = Unit
    }

    /** Recovery never saves; anything else would be a bug. */
    private object UnusedDocumentSaver : DocumentSaver {
        override suspend fun save(
            document: SavableDocument,
            bytes: ByteArray,
        ): SaveResult = error("unexpected save($document)")
    }

    private companion object {
        /** The first tab of a fresh process; the draft is keyed by tab id (T-0039). */
        const val TAB_ID = 1L

        /** `MainActivity` writes drafts here (T-0022). */
        const val APP_DRAFT_DIRECTORY = "drafts"

        const val RECOVERY_TIMEOUT_MILLIS = 10_000L

        const val POLL_MILLIS = 20L
    }
}
