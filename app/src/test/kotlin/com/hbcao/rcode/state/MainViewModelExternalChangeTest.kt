package com.hbcao.rcode.state

import com.hbcao.rcode.bridge.CoreBridge
import com.hbcao.rcode.editor.DocumentFormat
import com.hbcao.rcode.editor.EditorSessionApi
import com.hbcao.rcode.editor.FakeEditorSession
import com.hbcao.rcode.editor.LineEnding
import com.hbcao.rcode.platform.document.DocumentBaseline
import com.hbcao.rcode.platform.document.DocumentFingerprint
import com.hbcao.rcode.platform.document.DocumentKey
import com.hbcao.rcode.platform.document.DocumentProbeResult
import com.hbcao.rcode.platform.document.DocumentReadException
import com.hbcao.rcode.platform.draft.DraftRecord
import com.hbcao.rcode.state.session.EditorSessionFactory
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** JVM coverage of external-change detection, reload, conflict choices and save checks. */
@OptIn(ExperimentalCoroutinesApi::class)
class MainViewModelExternalChangeTest {
    private class FakeBridge : CoreBridge {
        override fun ping(): String = "rcode-core 0.1.0"
    }

    private class Factory(
        private val initial: FakeEditorSession,
    ) : EditorSessionFactory {
        private var creations = 0

        override fun create(): EditorSessionApi {
            creations += 1
            // The startup blank tab and the reused blank tab for the first file share
            // the injected session, like testSessionFactory; later tabs get their own.
            return if (creations <= 2) initial else FakeEditorSession()
        }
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
        io: FakeDocumentIo,
        session: FakeEditorSession = FakeEditorSession(),
        saver: FakeDocumentSaver = FakeDocumentSaver(),
        store: RecordingDraftStore? = null,
    ): MainViewModel {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        return MainViewModel(
            bridge = FakeBridge(),
            sessionFactory = Factory(session),
            documentIo = io,
            documentSaver = saver,
            workDispatcher = dispatcher,
            ioDispatcher = dispatcher,
            draftStore = store,
        )
    }

    private fun dirtyConflict(
        io: FakeDocumentIo,
        key: DocumentKey,
        fingerprint: DocumentFingerprint = DocumentFingerprint(99L, 1L, "f".repeat(64)),
    ) {
        io.probeResults[key] = DocumentProbeResult.Changed(fingerprint)
    }

    @Test
    fun `activation silently reloads a clean changed file as one undoable edit`() =
        runTest {
            val key = DocumentKey("content://test/a.txt")
            val io = FakeDocumentIo().apply { add(key, "alpha", displayName = "a.txt") }
            val session = FakeEditorSession()
            val saver = FakeDocumentSaver()
            val viewModel = newViewModel(io, session, saver)
            viewModel.openDocument(key)
            advanceUntilIdle()
            val documentId =
                viewModel.tabs.value
                    .single()
                    .documentId

            session.insertText("!")
            viewModel.onDocumentVersionChanged(session.version())
            viewModel.saveDocument()
            advanceUntilIdle()
            assertFalse(viewModel.dirty.value)
            io.add(key, session.text(), displayName = "a.txt")
            io.modelExternalChanges = true

            viewModel.newTab()
            advanceUntilIdle()
            io.add(key, "external", displayName = "a.txt")
            viewModel.activateSession(1L)
            advanceUntilIdle()

            assertEquals("external", session.text())
            assertFalse(viewModel.dirty.value)
            val firstTab = viewModel.tabs.value.first { it.tabId == 1L }
            assertEquals(documentId, firstTab.documentId)
            assertTrue(session.canUndo())

            session.undo()
            viewModel.onDocumentVersionChanged(session.version())
            assertEquals("!alpha", session.text())
            assertTrue(viewModel.dirty.value)
        }

    @Test
    fun `foreground conflict cancels without repeating and save shows it again`() =
        runTest {
            val key = DocumentKey("content://test/a.txt")
            val io = FakeDocumentIo().apply { add(key, "alpha", displayName = "a.txt") }
            val session = FakeEditorSession()
            val saver = FakeDocumentSaver()
            val viewModel = newViewModel(io, session, saver)
            viewModel.openDocument(key)
            advanceUntilIdle()

            session.insertText("local")
            viewModel.onDocumentVersionChanged(session.version())
            val localText = session.text()
            io.modelExternalChanges = true
            io.add(key, "external", displayName = "a.txt")

            viewModel.onAppForeground()
            advanceUntilIdle()
            val conflict = viewModel.externalConflict.value
            assertNotNull(conflict)
            assertTrue(viewModel.dirty.value)
            assertEquals(localText, session.text())

            viewModel.resolveExternalConflict(ExternalConflictAction.Cancel)
            assertNull(viewModel.externalConflict.value)
            assertEquals(localText, session.text())
            assertTrue(viewModel.dirty.value)

            viewModel.onAppForeground()
            advanceUntilIdle()
            assertNull("the same fingerprint must not prompt again", viewModel.externalConflict.value)

            viewModel.saveDocument()
            advanceUntilIdle()
            assertNotNull("pressing Save must show the unresolved conflict again", viewModel.externalConflict.value)
            assertEquals(0, saver.saveCount)
            assertNull(viewModel.saveRequest.value)

            viewModel.resolveExternalConflict(ExternalConflictAction.Reload)
            advanceUntilIdle()
            assertEquals("external", session.text())
            assertFalse(viewModel.dirty.value)
            assertTrue(session.canUndo())
            session.undo()
            viewModel.onDocumentVersionChanged(session.version())
            assertEquals(localText, session.text())
            assertTrue(viewModel.dirty.value)
        }

    @Test
    fun `overwrite writes local content clears dirty and keeps undo history`() =
        runTest {
            val key = DocumentKey("content://test/a.txt")
            val io = FakeDocumentIo().apply { add(key, "alpha", displayName = "a.txt") }
            val session = FakeEditorSession()
            val saver = FakeDocumentSaver()
            val viewModel = newViewModel(io, session, saver)
            viewModel.openDocument(key)
            advanceUntilIdle()
            session.insertText("!")
            viewModel.onDocumentVersionChanged(session.version())
            val localText = session.text()
            io.modelExternalChanges = true
            io.add(key, "external", displayName = "a.txt")
            viewModel.onAppForeground()
            advanceUntilIdle()
            assertNotNull(viewModel.externalConflict.value)

            viewModel.resolveExternalConflict(ExternalConflictAction.Overwrite)
            advanceUntilIdle()

            assertEquals(1, saver.saveCount)
            val written = saver.written.values.single()
            assertEquals(localText, written.toString(Charsets.UTF_8))
            assertNull(saver.lastExpectedBaseline)
            assertFalse(viewModel.dirty.value)
            assertNull(viewModel.externalConflict.value)
            assertTrue(session.canUndo())
            session.undo()
            viewModel.onDocumentVersionChanged(session.version())
            assertEquals("alpha", session.text())
            assertTrue(viewModel.dirty.value)
        }

    @Test
    fun `save precheck aborts on dirty conflict and keeps a closing tab open`() =
        runTest {
            val key = DocumentKey("content://test/a.txt")
            val io = FakeDocumentIo().apply { add(key, "alpha", displayName = "a.txt") }
            val session = FakeEditorSession()
            val saver = FakeDocumentSaver()
            val viewModel = newViewModel(io, session, saver)
            viewModel.openDocument(key)
            advanceUntilIdle()
            session.insertText("!")
            viewModel.onDocumentVersionChanged(session.version())
            io.modelExternalChanges = true
            io.add(key, "external", displayName = "a.txt")

            viewModel.requestCloseTab(1L)
            assertNotNull(viewModel.closeRequest.value)
            viewModel.resolveCloseRequest(CloseTabAction.Save)
            advanceUntilIdle()

            assertNotNull(viewModel.externalConflict.value)
            assertNull(viewModel.closeRequest.value)
            assertEquals(1, viewModel.tabs.value.size)
            assertEquals(0, saver.saveCount)
            assertTrue(viewModel.dirty.value)
            assertNull(viewModel.saveRequest.value)
        }

    @Test
    fun `clean save silently reloads instead of overwriting`() =
        runTest {
            val key = DocumentKey("content://test/a.txt")
            val io = FakeDocumentIo().apply { add(key, "alpha", displayName = "a.txt") }
            val session = FakeEditorSession()
            val saver = FakeDocumentSaver()
            val viewModel = newViewModel(io, session, saver)
            viewModel.openDocument(key)
            advanceUntilIdle()
            io.modelExternalChanges = true
            io.add(key, "external", displayName = "a.txt")

            viewModel.saveDocument()
            advanceUntilIdle()

            assertEquals(0, saver.saveCount)
            assertEquals("external", session.text())
            assertFalse(viewModel.dirty.value)
            assertNull(viewModel.saveRequest.value)
            assertNull(viewModel.externalConflict.value)
        }

    @Test
    fun `probe failure aborts save and reload failure preserves local state and draft`() =
        runTest {
            val key = DocumentKey("content://test/a.txt")
            val io = FakeDocumentIo().apply { add(key, "alpha", displayName = "a.txt") }
            val session = FakeEditorSession()
            val saver = FakeDocumentSaver()
            val store = RecordingDraftStore()
            val viewModel = newViewModel(io, session, saver, store)
            viewModel.openDocument(key)
            advanceUntilIdle()
            session.insertText("!")
            viewModel.onDocumentVersionChanged(session.version())
            viewModel.flushDraftNow()
            advanceUntilIdle()
            assertEquals(1, store.records.size)

            io.probeFailure = IllegalStateException("probe boom")
            viewModel.saveDocument()
            advanceUntilIdle()
            assertEquals(0, saver.saveCount)
            assertEquals(ExternalChangeNotice.SaveBlocked, viewModel.externalChangeNotice.value)
            assertTrue(viewModel.dirty.value)
            assertEquals("!alpha", session.text())

            io.probeFailure = null
            dirtyConflict(io, key)
            viewModel.dismissExternalChangeNotice()
            viewModel.onAppForeground()
            advanceUntilIdle()
            assertNotNull(viewModel.externalConflict.value)

            io.failure = DocumentReadException.Io(key.uri, java.io.IOException("read boom"))
            viewModel.resolveExternalConflict(ExternalConflictAction.Reload)
            advanceUntilIdle()

            assertEquals(ExternalChangeNotice.ReloadFailed, viewModel.externalChangeNotice.value)
            assertEquals("!alpha", session.text())
            assertTrue(viewModel.dirty.value)
            assertTrue("the draft must be kept", store.deleted.isEmpty())
        }

    @Test
    fun `repeated triggers share one in-flight probe and stale results are dropped`() =
        runTest {
            val key = DocumentKey("content://test/a.txt")
            val io = FakeDocumentIo().apply { add(key, "alpha", displayName = "a.txt") }
            val session = FakeEditorSession()
            val viewModel = newViewModel(io, session)
            viewModel.openDocument(key)
            advanceUntilIdle()
            io.modelExternalChanges = true
            io.add(key, "external", displayName = "a.txt")
            val gate = CompletableDeferred<Unit>()
            io.probeGate = gate

            viewModel.onAppForeground()
            viewModel.onAppForeground()
            assertEquals(1, io.probeCount)

            session.insertText("new")
            viewModel.onDocumentVersionChanged(session.version())
            gate.complete(Unit)
            advanceUntilIdle()

            assertNull(viewModel.externalConflict.value)
            assertEquals("newalpha", session.text())
            assertTrue(viewModel.dirty.value)
        }

    @Test
    fun `a version 2 draft has no baseline and never triggers a probe`() =
        runTest {
            val key = DocumentKey("content://test/a.txt")
            val io = FakeDocumentIo().apply { add(key, "external disk", displayName = "a.txt") }
            io.modelExternalChanges = true
            val draft =
                DraftRecord(
                    tabId = 1L,
                    documentKey = key,
                    path = key.uri,
                    displayName = "a.txt",
                    documentVersion = 2,
                    savedAtMillis = 1L,
                    format = DocumentFormat(bom = false, lineEnding = LineEnding.LF),
                    payload = "recovered".toByteArray(),
                )
            val store = RecordingDraftStore().apply { write(draft) }
            val session = FakeEditorSession()
            val viewModel = newViewModel(io, session, store = store)
            advanceUntilIdle()

            assertEquals("recovered", session.text())
            assertTrue(viewModel.dirty.value)
            assertNull(viewModel.externalConflict.value)
            assertEquals(0, io.probeCount)
        }

    @Test
    fun `a version 3 dirty draft detects a file changed while the process was dead`() =
        runTest {
            val key = DocumentKey("content://test/a.txt")
            val io = FakeDocumentIo().apply { add(key, "new content", displayName = "a.txt") }
            io.modelExternalChanges = true
            val oldBaseline = DocumentBaseline.fromBytes("old".toByteArray())
            val draft =
                DraftRecord(
                    tabId = 1L,
                    documentKey = key,
                    path = key.uri,
                    displayName = "a.txt",
                    documentVersion = 2,
                    savedAtMillis = 1L,
                    format = DocumentFormat(bom = false, lineEnding = LineEnding.LF),
                    payload = "recovered".toByteArray(),
                    externalSize = oldBaseline.size,
                    externalMtimeMillis = oldBaseline.lastModifiedMillis,
                    externalHash = oldBaseline.headSha256,
                )
            val store = RecordingDraftStore().apply { write(draft) }
            val session = FakeEditorSession()
            val viewModel = newViewModel(io, session, store = store)
            advanceUntilIdle()

            assertEquals("recovered", session.text())
            assertTrue(viewModel.dirty.value)
            assertNotNull(viewModel.externalConflict.value)
            assertTrue(io.probeCount >= 1)
        }

    @Test
    fun `save on an externally deleted file falls back to save as`() =
        runTest {
            val key = DocumentKey("content://test/a.txt")
            val io = FakeDocumentIo().apply { add(key, "alpha", displayName = "a.txt") }
            val session = FakeEditorSession()
            val saver = FakeDocumentSaver()
            val viewModel = newViewModel(io, session, saver)
            viewModel.openDocument(key)
            advanceUntilIdle()
            session.insertText("!")
            viewModel.onDocumentVersionChanged(session.version())
            io.probeResults[key] =
                DocumentProbeResult.Failed(
                    com.hbcao.rcode.platform.document.DocumentProbeFailure.NotFound,
                )

            viewModel.saveDocument()
            advanceUntilIdle()

            val request = viewModel.saveRequest.value as SaveRequest.SaveAs
            assertEquals(SaveAsReason.Missing, request.reason)
            assertEquals(0, saver.saveCount)
            assertTrue(viewModel.dirty.value)
            assertEquals("!alpha", session.text())
            assertEquals(ExternalChangeNotice.FileDeleted, viewModel.externalChangeNotice.value)

            val created = DocumentKey("content://test/copy.txt")
            io.addCreated(created, displayName = "copy.txt")
            viewModel.saveAs(created)
            advanceUntilIdle()

            assertEquals(1, saver.saveCount)
            val written = saver.written.values.single()
            assertEquals("!alpha", written.toString(Charsets.UTF_8))
            assertEquals("copy.txt", viewModel.documentState.value.fileName)
            assertFalse(viewModel.dirty.value)
            assertTrue(io.released.contains(key))
        }

    @Test
    fun `an externally deleted file shows the deleted notice and marks a clean tab dirty`() =
        runTest {
            val key = DocumentKey("content://test/a.txt")
            val io = FakeDocumentIo().apply { add(key, "alpha", displayName = "a.txt") }
            val session = FakeEditorSession()
            val viewModel = newViewModel(io, session)
            viewModel.openDocument(key)
            advanceUntilIdle()
            assertFalse(viewModel.dirty.value)
            io.probeResults[key] =
                DocumentProbeResult.Failed(
                    com.hbcao.rcode.platform.document.DocumentProbeFailure.NotFound,
                )

            viewModel.onAppForeground()
            advanceUntilIdle()

            assertEquals(ExternalChangeNotice.FileDeleted, viewModel.externalChangeNotice.value)
            assertTrue(viewModel.dirty.value)
            val tab = viewModel.tabs.value.single()
            assertTrue(tab.dirty)
            assertEquals("alpha", session.text())
            assertNull(viewModel.externalConflict.value)
        }

    @Test
    fun `save before close on a deleted file keeps the picker path and closes after save as`() =
        runTest {
            val key = DocumentKey("content://test/a.txt")
            val io = FakeDocumentIo().apply { add(key, "alpha", displayName = "a.txt") }
            val session = FakeEditorSession()
            val saver = FakeDocumentSaver()
            val viewModel = newViewModel(io, session, saver)
            viewModel.openDocument(key)
            advanceUntilIdle()
            session.insertText("!")
            viewModel.onDocumentVersionChanged(session.version())
            io.probeResults[key] =
                DocumentProbeResult.Failed(
                    com.hbcao.rcode.platform.document.DocumentProbeFailure.NotFound,
                )

            viewModel.requestCloseTab(1L)
            viewModel.resolveCloseRequest(CloseTabAction.Save)
            advanceUntilIdle()
            assertEquals(SaveAsReason.Missing, (viewModel.saveRequest.value as SaveRequest.SaveAs).reason)
            assertEquals(1, viewModel.tabs.value.size)

            val created = DocumentKey("content://test/copy.txt")
            io.addCreated(created, displayName = "copy.txt")
            viewModel.saveAs(created)
            advanceUntilIdle()

            assertEquals(1, saver.saveCount)
            assertFalse(viewModel.dirty.value)
            assertEquals("untitled.txt", viewModel.documentState.value.fileName)
        }

    @Test
    fun `reload failure through a decode error keeps local text and baseline`() =
        runTest {
            val key = DocumentKey("content://test/a.txt")
            val io = FakeDocumentIo().apply { add(key, "alpha", displayName = "a.txt") }
            val session = FakeEditorSession()
            val viewModel = newViewModel(io, session)
            viewModel.openDocument(key)
            advanceUntilIdle()
            session.insertText("!")
            viewModel.onDocumentVersionChanged(session.version())
            dirtyConflict(io, key)
            viewModel.onAppForeground()
            advanceUntilIdle()
            assertNotNull(viewModel.externalConflict.value)

            io.addBytes(key, byteArrayOf(0xFF.toByte()), displayName = "a.txt")
            viewModel.resolveExternalConflict(ExternalConflictAction.Reload)
            advanceUntilIdle()

            assertEquals(ExternalChangeNotice.ReloadFailed, viewModel.externalChangeNotice.value)
            assertEquals("!alpha", session.text())
            assertTrue(viewModel.dirty.value)
        }
}
