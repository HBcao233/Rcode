package com.hbcao.rcode.state

import com.hbcao.rcode.bridge.CoreBridge
import com.hbcao.rcode.editor.DocumentFormat
import com.hbcao.rcode.editor.DocumentOpenException
import com.hbcao.rcode.editor.EditorSessionApi
import com.hbcao.rcode.editor.FakeEditorSession
import com.hbcao.rcode.editor.LineEnding
import com.hbcao.rcode.platform.document.DocumentIo
import com.hbcao.rcode.platform.document.DocumentKey
import com.hbcao.rcode.platform.document.DocumentSaver
import com.hbcao.rcode.platform.draft.DraftMetadata
import com.hbcao.rcode.platform.draft.DraftRecord
import com.hbcao.rcode.platform.draft.DraftStore
import com.hbcao.rcode.platform.draft.DraftWriteResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Startup draft recovery in [MainViewModel] (T-0023, V1–V9): a fake session, a fake
 * [DocumentIo] and a recording [DraftStore] seeded with the drafts of a previous
 * process.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MainViewModelRecoveryTest {
    private class FakeBridge : CoreBridge {
        override fun ping(): String = "rcode-core 0.1.0"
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
    fun `startup restores the newest draft and cleans up expired ones first`() =
        runTest {
            val store = RecoveryDraftStore(listOf(untitledDraft("restored text", savedAt = 7)))
            val session = FakeEditorSession()
            val viewModel = newViewModel(session = session, store = store)
            advanceUntilIdle()

            assertEquals(listOf("deleteExpired", "list", "read:1"), store.calls)
            assertEquals("restored text", session.text())
            assertEquals(RecoveryOutcome.Restored("untitled.txt"), viewModel.recoveryOutcome.value)
            assertEquals(DraftRecoveryState.Idle, viewModel.draftRecovery.value)
        }

    @Test
    fun `no draft keeps the startup document and produces no outcome`() =
        runTest {
            val store = RecoveryDraftStore()
            val session = FakeEditorSession()
            val viewModel = newViewModel(session = session, store = store)
            advanceUntilIdle()

            assertEquals(listOf("deleteExpired", "list"), store.calls)
            assertNull(viewModel.recoveryOutcome.value)
            assertEquals(DraftRecoveryState.Idle, viewModel.draftRecovery.value)
            assertEquals("", session.text())
            assertEquals(
                DocumentUiState(
                    fileName = "untitled.txt",
                    path = null,
                    canWrite = false,
                    documentId = 0,
                ),
                viewModel.documentState.value,
            )
            assertFalse(viewModel.dirty.value)
        }

    @Test
    fun `only the newest of several drafts is read, the older ones are kept`() =
        runTest {
            val newer = draft("content://test/new.txt", "new", tabId = 1L, savedAt = 200)
            val older = draft("content://test/old.txt", "old", tabId = 2L, savedAt = 100)
            val io = FakeDocumentIo().apply { add(keyOf(newer), "ignored") }
            val store = RecoveryDraftStore(listOf(older, newer))
            val viewModel = newViewModel(io = io, store = store)
            advanceUntilIdle()

            assertTrue(store.calls.contains("read:1"))
            assertFalse("the older draft must not be read", store.calls.contains("read:2"))
            assertTrue(store.deleted.isEmpty())
            assertEquals("both drafts stay on disk for multi-tab recovery", 2, store.drafts.size)
            assertTrue(store.drafts.any { it.tabId == older.tabId })
            assertEquals("new", viewModel.editorSession.text())
        }

    @Test
    fun `restoring a file draft keeps its document handle and marks it dirty`() =
        runTest {
            val key = DocumentKey("content://test/a.txt")
            val io = FakeDocumentIo().apply { add(key, "on disk", displayName = "a.txt") }
            val store = RecoveryDraftStore(listOf(draft(key.uri, "recovered", displayName = "a.txt")))
            val session = FakeEditorSession()
            session.insertText("typed before recovery")
            val viewModel = newViewModel(io = io, session = session, store = store)
            advanceUntilIdle()

            assertEquals("recovered", session.text())
            assertTrue(viewModel.dirty.value)
            assertSame("the save target is the adopted document", io.savables.getValue(key), viewModel.currentDocument)
            val document = viewModel.documentState.value
            assertEquals("a.txt", document.fileName)
            assertEquals(key.uri, document.path)
            assertTrue(document.canWrite)
            assertEquals("a fresh document resets the editor viewport", 1L, document.documentId)
            assertEquals(EditHistoryState(canUndo = false, canRedo = false), viewModel.editHistoryState.value)
            assertTrue("the draft still protects the recovered text", store.deleted.isEmpty())
            assertEquals(RecoveryOutcome.Restored("a.txt"), viewModel.recoveryOutcome.value)
        }

    @Test
    fun `restoring an untitled draft saves through save as`() =
        runTest {
            val store = RecoveryDraftStore(listOf(untitledDraft("draft", savedAt = 1)))
            val viewModel = newViewModel(store = store)
            advanceUntilIdle()

            assertEquals(
                DocumentUiState(
                    fileName = "untitled.txt",
                    path = null,
                    canWrite = false,
                    documentId = 1,
                ),
                viewModel.documentState.value,
            )
            assertTrue(viewModel.dirty.value)
            assertNull(viewModel.currentDocument)

            viewModel.saveDocument()

            val request = viewModel.saveRequest.value as SaveRequest.SaveAs
            assertEquals(SaveAsReason.Unbacked, request.reason)
        }

    @Test
    fun `a lost grant still restores the text read-only`() =
        runTest {
            val key = DocumentKey("content://test/gone.txt")
            val io = FakeDocumentIo().apply { failure = IllegalStateException("grant lost") }
            val store = RecoveryDraftStore(listOf(draft(key.uri, "recovered", displayName = "gone.txt")))
            val viewModel = newViewModel(io = io, store = store)
            advanceUntilIdle()

            assertEquals("recovered", viewModel.editorSession.text())
            val document = viewModel.documentState.value
            assertFalse(document.canWrite)
            assertEquals("gone.txt", document.fileName)
            assertEquals(key.uri, document.path)
            assertNull(viewModel.currentDocument)
            assertEquals(RecoveryOutcome.Restored("gone.txt"), viewModel.recoveryOutcome.value)

            viewModel.saveDocument()
            assertEquals(SaveAsReason.ReadOnly, (viewModel.saveRequest.value as SaveRequest.SaveAs).reason)
        }

    @Test
    fun `an unreadable draft is reported and deleted`() =
        runTest {
            val store = RecoveryDraftStore(listOf(untitledDraft("broken", savedAt = 1)))
            store.readResult = { null }
            val viewModel = newViewModel(store = store)
            advanceUntilIdle()

            assertEquals(
                RecoveryOutcome.Failed(DraftRecoveryFailure.Unreadable),
                viewModel.recoveryOutcome.value,
            )
            assertEquals(
                DocumentUiState(
                    fileName = "untitled.txt",
                    path = null,
                    canWrite = false,
                    documentId = 0,
                ),
                viewModel.documentState.value,
            )
            assertFalse(viewModel.dirty.value)
            assertEquals(listOf(1L), store.deleted)
        }

    @Test
    fun `an unopenable payload is reported and deleted`() =
        runTest {
            val store = RecoveryDraftStore(listOf(untitledDraft("broken", savedAt = 1)))
            val session = FakeEditorSession()
            session.openFailure = DocumentOpenException.NotUtf8(offset = 0)
            val viewModel = newViewModel(session = session, store = store)
            advanceUntilIdle()

            assertEquals(
                RecoveryOutcome.Failed(DraftRecoveryFailure.InvalidPayload),
                viewModel.recoveryOutcome.value,
            )
            assertEquals(
                DocumentUiState(
                    fileName = "untitled.txt",
                    path = null,
                    canWrite = false,
                    documentId = 0,
                ),
                viewModel.documentState.value,
            )
            assertEquals("", session.text())
            assertFalse(viewModel.dirty.value)
            assertEquals(listOf(1L), store.deleted)
        }

    @Test
    fun `editing before the draft is loaded abandons the recovery`() =
        runTest {
            val store = RecoveryDraftStore(listOf(untitledDraft("stale draft", savedAt = 1)))
            val session = FakeEditorSession()
            val gate = CompletableDeferred<Unit>()
            store.readGate = gate
            val viewModel = newViewModel(session = session, store = store)
            advanceUntilIdle()
            assertEquals(
                DraftRecoveryState.Restoring(1L),
                viewModel.draftRecovery.value,
            )

            session.insertText("user text")
            viewModel.onDocumentVersionChanged(session.version())
            gate.complete(Unit)
            advanceUntilIdle()

            assertEquals("user text", session.text())
            assertNull(viewModel.recoveryOutcome.value)
            assertEquals(DraftRecoveryState.Idle, viewModel.draftRecovery.value)
            assertTrue(store.deleted.isEmpty())
        }

    @Test
    fun `draft writes are paused while the recovery reads`() =
        runTest {
            val store = RecoveryDraftStore(listOf(untitledDraft("stale draft", savedAt = 1)))
            val session = FakeEditorSession()
            val gate = CompletableDeferred<Unit>()
            store.readGate = gate
            val viewModel = newViewModel(session = session, store = store)
            advanceUntilIdle()

            session.insertText("user text")
            viewModel.onDocumentVersionChanged(session.version())
            viewModel.flushDraftNow()
            advanceUntilIdle()
            assertTrue("nothing may be written before the recovery finishes", store.writes.isEmpty())

            gate.complete(Unit)
            advanceUntilIdle()

            assertEquals(
                "the pending draft is written once the recovery resumes",
                "user text",
                store.writes
                    .last()
                    .payload
                    .toString(Charsets.UTF_8),
            )
        }

    @Test
    fun `saving a restored file deletes its draft`() =
        runTest {
            val key = DocumentKey("content://test/a.txt")
            val io = FakeDocumentIo().apply { add(key, "on disk", displayName = "a.txt") }
            val store = RecoveryDraftStore(listOf(draft(key.uri, "recovered", displayName = "a.txt")))
            val session = FakeEditorSession()
            val viewModel = newViewModel(io = io, session = session, store = store)
            advanceUntilIdle()

            viewModel.saveDocument()
            advanceUntilIdle()

            assertTrue(store.deleted.contains(1L))
            assertTrue(viewModel.saveOutcome.value is SaveOutcome.Saved)
            assertFalse(viewModel.dirty.value)
            assertEquals("recovered", session.text())
        }

    @Test
    fun `saving a restored untitled draft deletes the untitled draft`() =
        runTest {
            val store = RecoveryDraftStore(listOf(untitledDraft("recovered", savedAt = 1)))
            val io = FakeDocumentIo()
            val created = DocumentKey("content://test/created.txt")
            io.addCreated(created, displayName = "created.txt")
            val viewModel = newViewModel(io = io, store = store)
            advanceUntilIdle()

            viewModel.saveAs(created)
            advanceUntilIdle()

            assertTrue(store.deleted.contains(1L))
            assertTrue(viewModel.saveOutcome.value is SaveOutcome.Saved)
            assertFalse(viewModel.dirty.value)
        }

    private fun draft(
        key: String,
        text: String,
        tabId: Long = 1L,
        displayName: String = key.substringAfterLast('/'),
        savedAt: Long = 0L,
    ): DraftRecord =
        DraftRecord(
            tabId = tabId,
            documentKey = DocumentKey(key),
            path = key,
            displayName = displayName,
            documentVersion = 7,
            savedAtMillis = savedAt,
            format = FORMAT,
            payload = text.toByteArray(),
        )

    private fun untitledDraft(
        text: String,
        savedAt: Long,
    ): DraftRecord =
        DraftRecord(
            tabId = 1L,
            documentKey = null,
            path = null,
            displayName = "untitled.txt",
            documentVersion = 3,
            savedAtMillis = savedAt,
            format = FORMAT,
            payload = text.toByteArray(),
        )

    private fun keyOf(record: DraftRecord): DocumentKey = record.documentKey!!

    private fun TestScope.newViewModel(
        io: DocumentIo = FakeDocumentIo(),
        session: EditorSessionApi = FakeEditorSession(),
        store: DraftStore,
        saver: DocumentSaver = FakeDocumentSaver(),
    ): MainViewModel {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        return MainViewModel(
            bridge = FakeBridge(),
            sessionFactory = testSessionFactory(session),
            documentIo = io,
            documentSaver = saver,
            workDispatcher = dispatcher,
            ioDispatcher = dispatcher,
            draftStore = store,
        )
    }

    private companion object {
        val FORMAT = DocumentFormat(bom = false, lineEnding = LineEnding.LF)
    }
}

/** [DraftStore] seeded with the drafts of a previous process; records every call. */
private class RecoveryDraftStore(
    initial: List<DraftRecord> = emptyList(),
) : DraftStore {
    val drafts = initial.toMutableList()
    val calls = mutableListOf<String>()
    val deleted = mutableListOf<Long>()
    val writes = mutableListOf<DraftRecord>()

    /** When set, [read] suspends until it completes (race and pause tests). */
    var readGate: CompletableDeferred<Unit>? = null

    /** Overrides what [read] returns when set. */
    var readResult: ((Long) -> DraftRecord?)? = null

    override suspend fun write(record: DraftRecord): DraftWriteResult {
        calls += "write:${record.tabId}"
        writes += record
        drafts += record
        return DraftWriteResult.Written(record.documentVersion)
    }

    override suspend fun read(tabId: Long): DraftRecord? {
        calls += "read:$tabId"
        readGate?.await()
        readResult?.let { return it(tabId) }
        return drafts.lastOrNull { it.tabId == tabId }
    }

    override suspend fun list(): List<DraftMetadata> {
        calls += "list"
        return drafts.map {
            DraftMetadata(
                tabId = it.tabId,
                documentKey = it.documentKey,
                path = it.path,
                displayName = it.displayName,
                documentVersion = it.documentVersion,
                savedAtMillis = it.savedAtMillis,
                format = it.format,
            )
        }
    }

    override suspend fun delete(tabId: Long) {
        calls += "delete:$tabId"
        deleted += tabId
        drafts.removeAll { it.tabId == tabId }
    }

    override suspend fun deleteExpired(nowMillis: Long) {
        calls += "deleteExpired"
    }
}
