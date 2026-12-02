package com.hbcao.rcode.state

import com.hbcao.rcode.bridge.CoreBridge
import com.hbcao.rcode.editor.FakeEditorSession
import com.hbcao.rcode.platform.document.DocumentIo
import com.hbcao.rcode.platform.document.DocumentKey
import com.hbcao.rcode.platform.document.DocumentSaver
import com.hbcao.rcode.platform.draft.DraftKey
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Draft autosave wiring in [MainViewModel] (T-0022, V4, V5, V6): a fake session
 * drives the version callbacks, a recording store observes the writes and deletes.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MainViewModelDraftTest {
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
    fun `editing an untitled document writes a draft after the debounce`() =
        runTest {
            val store = RecordingDraftStore()
            val session = FakeEditorSession()
            val viewModel = newViewModel(FakeDocumentIo(), session, store)

            session.insertText("draft")
            viewModel.onDocumentVersionChanged(session.version())
            advanceUntilIdle()

            assertEquals(1, store.records.size)
            assertEquals(DraftKey.UNTITLED, store.records.single().key)
            assertEquals(DraftKey.UNTITLED_DISPLAY_NAME, store.records.single().displayName)
            assertNull(store.records.single().path)
            assertEquals("draft", store.singlePayload())
        }

    @Test
    fun `editing an opened document uses its URI as the draft key`() =
        runTest {
            val key = DocumentKey("content://test/a.txt")
            val io = FakeDocumentIo().apply { add(key, "alpha", displayName = "a.txt") }
            val session = FakeEditorSession()
            val store = RecordingDraftStore()
            val viewModel = newViewModel(io, session, store)

            viewModel.openDocument(key)
            advanceUntilIdle()
            assertTrue("opening is not an edit, so it writes no draft", store.records.isEmpty())

            session.insertText("!")
            viewModel.onDocumentVersionChanged(session.version())
            advanceUntilIdle()

            assertEquals(1, store.records.size)
            assertEquals(DraftKey(key.uri), store.records.single().key)
            assertEquals("a.txt", store.records.single().displayName)
            assertEquals(key.uri, store.records.single().path)
        }

    @Test
    fun `flushDraftNow writes without waiting for the debounce`() =
        runTest {
            val session = FakeEditorSession()
            val store = RecordingDraftStore()
            val viewModel = newViewModel(FakeDocumentIo(), session, store)

            session.insertText("backgrounded")
            viewModel.onDocumentVersionChanged(session.version())
            viewModel.flushDraftNow()
            advanceUntilIdle()

            assertEquals(1, store.records.size)
            assertEquals("backgrounded", store.singlePayload())
        }

    @Test
    fun `saving deletes the draft of the saved document`() =
        runTest {
            val key = DocumentKey("content://test/a.txt")
            val io = FakeDocumentIo().apply { add(key, "alpha") }
            val session = FakeEditorSession()
            val store = RecordingDraftStore()
            val viewModel = newViewModel(io, session, store)

            viewModel.openDocument(key)
            advanceUntilIdle()
            session.insertText("!")
            viewModel.onDocumentVersionChanged(session.version())
            advanceUntilIdle()
            assertEquals(1, store.records.size)

            viewModel.saveDocument()
            advanceUntilIdle()

            assertTrue(store.deleted.contains(DraftKey(key.uri)))
            assertTrue(store.records.none { it.key == DraftKey(key.uri) })
        }

    @Test
    fun `edits made during a save are drafted after it finishes`() =
        runTest {
            val key = DocumentKey("content://test/a.txt")
            val io = FakeDocumentIo().apply { add(key, "alpha") }
            val session = FakeEditorSession()
            val saver = FakeDocumentSaver()
            val store = RecordingDraftStore()
            val viewModel = newViewModel(io, session, store, saver)

            viewModel.openDocument(key)
            advanceUntilIdle()
            session.insertText("!")
            viewModel.onDocumentVersionChanged(session.version())
            advanceUntilIdle()

            val gate = CompletableDeferred<Unit>()
            saver.gate = gate
            viewModel.saveDocument()
            advanceUntilIdle()
            assertEquals(SaveRequest.Saving, viewModel.saveRequest.value)

            session.insertText("d")
            viewModel.onDocumentVersionChanged(session.version())
            gate.complete(Unit)
            advanceUntilIdle()

            assertTrue(store.deleted.contains(DraftKey(key.uri)))
            val latest = store.records.lastOrNull { it.key == DraftKey(key.uri) }
            assertEquals("the post-save draft must hold the newer text", session.version(), latest?.documentVersion)
            assertTrue(viewModel.dirty.value)
        }

    @Test
    fun `confirming discard and opening another file deletes the old draft`() =
        runTest {
            val key = DocumentKey("content://test/a.txt")
            val io = FakeDocumentIo().apply { add(key, "alpha") }
            val session = FakeEditorSession()
            val store = RecordingDraftStore()
            val viewModel = newViewModel(io, session, store)

            session.insertText("unsaved")
            viewModel.onDocumentVersionChanged(session.version())
            advanceUntilIdle()
            assertEquals(DraftKey.UNTITLED, store.records.single().key)

            viewModel.openDocument(key)
            advanceUntilIdle()
            assertEquals(OpenRequest.ConfirmDiscard, viewModel.openRequest.value)
            assertFalse("nothing is deleted before the user confirms", store.deleted.contains(DraftKey.UNTITLED))

            viewModel.confirmOpen()
            advanceUntilIdle()

            assertTrue(store.deleted.contains(DraftKey.UNTITLED))
            assertEquals("alpha", session.text())
        }

    @Test
    fun `cancelling the discard prompt keeps the draft`() =
        runTest {
            val key = DocumentKey("content://test/a.txt")
            val io = FakeDocumentIo().apply { add(key, "alpha") }
            val session = FakeEditorSession()
            val store = RecordingDraftStore()
            val viewModel = newViewModel(io, session, store)

            session.insertText("unsaved")
            viewModel.onDocumentVersionChanged(session.version())
            advanceUntilIdle()

            viewModel.openDocument(key)
            advanceUntilIdle()
            viewModel.cancelOpen()
            advanceUntilIdle()

            assertFalse(store.deleted.contains(DraftKey.UNTITLED))
            assertEquals(1, store.records.size)
        }

    private fun RecordingDraftStore.singlePayload(): String =
        records
            .single()
            .payload
            .toString(Charsets.UTF_8)

    private fun TestScope.newViewModel(
        io: DocumentIo,
        session: FakeEditorSession = FakeEditorSession(),
        store: RecordingDraftStore = RecordingDraftStore(),
        saver: DocumentSaver = FakeDocumentSaver(),
    ): MainViewModel {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        return MainViewModel(
            bridge = FakeBridge(),
            editorSession = session,
            documentIo = io,
            documentSaver = saver,
            workDispatcher = dispatcher,
            ioDispatcher = dispatcher,
            draftStore = store,
        )
    }
}
