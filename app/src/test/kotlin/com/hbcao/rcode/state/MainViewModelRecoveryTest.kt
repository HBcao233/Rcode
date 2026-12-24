package com.hbcao.rcode.state

import com.hbcao.rcode.bridge.CoreBridge
import com.hbcao.rcode.editor.DocumentFormat
import com.hbcao.rcode.editor.DocumentOpenException
import com.hbcao.rcode.editor.EditorSessionApi
import com.hbcao.rcode.editor.FakeEditorSession
import com.hbcao.rcode.editor.LineEnding
import com.hbcao.rcode.platform.document.DocumentIo
import com.hbcao.rcode.platform.document.DocumentKey
import com.hbcao.rcode.platform.document.DocumentReadException
import com.hbcao.rcode.platform.document.DocumentSaver
import com.hbcao.rcode.platform.draft.DraftMetadata
import com.hbcao.rcode.platform.draft.DraftRecord
import com.hbcao.rcode.platform.draft.DraftStore
import com.hbcao.rcode.platform.draft.DraftWriteResult
import com.hbcao.rcode.platform.session.SessionSnapshot
import com.hbcao.rcode.platform.session.SessionSnapshotStore
import com.hbcao.rcode.platform.session.SessionTab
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
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Startup draft recovery in [MainViewModel]: a fake session, a fake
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

    @Test
    fun `the M1 fallback rekeys the restored draft to the startup tab`() =
        runTest {
            val key = DocumentKey("content://test/a.txt")
            val io = FakeDocumentIo().apply { add(key, "on disk", displayName = "a.txt") }
            val store = RecoveryDraftStore(listOf(draft(key.uri, "recovered", tabId = 5L)))
            val snapshots = RecordingSnapshotStore(snapshot = null)
            val viewModel = newViewModel(io = io, store = store, snapshotStore = snapshots)
            advanceUntilIdle()

            assertEquals("recovered", viewModel.editorSession.text())
            val rekeyed = store.writes.last { it.tabId == 1L }
            assertEquals("recovered", rekeyed.payload.toString(Charsets.UTF_8))
            assertEquals(key, rekeyed.documentKey)
            assertTrue("the source draft is removed only after the copy", store.deleted.contains(5L))
        }

    @Test
    fun `a snapshot restores the tab set and loads only the active tab`() =
        runTest {
            val keyA = DocumentKey("content://test/a.txt")
            val io = FakeDocumentIo().apply { add(keyA, "disk alpha") }
            val draft =
                DraftRecord(
                    tabId = 2L,
                    documentKey = null,
                    path = null,
                    displayName = "untitled.txt",
                    documentVersion = 3,
                    savedAtMillis = 1,
                    format = FORMAT,
                    payload = "recovered".toByteArray(),
                )
            val store = RecoveryDraftStore(listOf(draft))
            val snapshots =
                RecordingSnapshotStore(
                    SessionSnapshot(
                        activeTabId = 2L,
                        nextTabId = 3L,
                        tabs = listOf(fileTab(1L, keyA), untitledTab(2L, dirty = true, caretByte = 5)),
                    ),
                )
            val factory = RecordingFactory()
            val viewModel = newViewModel(io = io, store = store, snapshotStore = snapshots, factory = factory)
            advanceUntilIdle()

            assertEquals(listOf(1L, 2L), viewModel.tabs.value.map { it.tabId })
            assertEquals(2L, viewModel.activeTabId.value)
            assertEquals("recovered", viewModel.editorSession.text())
            assertTrue("the draft was not saved, so the tab stays dirty", viewModel.dirty.value)
            assertEquals("the caret is restored after open", 5, viewModel.editorSession.cursor().byteOffset)
            assertEquals("background tabs are not read at startup", 0, io.openCount)

            // The background tab loads on its first activation, once.
            viewModel.activateSession(1L)
            advanceUntilIdle()
            assertEquals(1, io.openCount)
            assertEquals("disk alpha", viewModel.editorSession.text())
            assertFalse(viewModel.dirty.value)

            viewModel.activateSession(2L)
            advanceUntilIdle()
            assertEquals("an already loaded tab is not read again", 1, io.openCount)
            assertEquals("recovered", viewModel.editorSession.text())

            val written = snapshots.written.last()
            assertEquals(2L, written.activeTabId)
            assertEquals(listOf(1L, 2L), written.tabs.map { it.tabId })
            assertTrue("the watermark must not go back", written.nextTabId > 2L)
            assertTrue(written.tabs.first { it.tabId == 2L }.dirty)
        }

    @Test
    fun `a dirty file tab is restored from its draft without reading the file`() =
        runTest {
            val key = DocumentKey("content://test/a.txt")
            val io = FakeDocumentIo().apply { add(key, "on disk", displayName = "a.txt") }
            val store = RecoveryDraftStore(listOf(draft(key.uri, "recovered", tabId = 1L)))
            val snapshots =
                RecordingSnapshotStore(
                    SessionSnapshot(activeTabId = 1L, nextTabId = 2L, tabs = listOf(fileTab(1L, key, dirty = true))),
                )
            val viewModel = newViewModel(io = io, store = store, snapshotStore = snapshots, factory = RecordingFactory())
            advanceUntilIdle()

            assertEquals("recovered", viewModel.editorSession.text())
            assertEquals(0, io.openCount)
            assertEquals(listOf(key), io.adopted)
            assertTrue(viewModel.dirty.value)
            assertSame(io.savables.getValue(key), viewModel.currentDocument)
            assertEquals("a.txt", viewModel.documentState.value.fileName)
            assertEquals(key.uri, viewModel.documentState.value.path)
        }

    @Test
    fun `an orphan draft is deleted and the tab falls back to its file`() =
        runTest {
            val key = DocumentKey("content://test/a.txt")
            val io = FakeDocumentIo().apply { add(key, "disk alpha") }
            val orphan = draft("content://test/other.txt", "stale", tabId = 1L)
            val store = RecoveryDraftStore(listOf(orphan))
            val snapshots =
                RecordingSnapshotStore(
                    SessionSnapshot(activeTabId = 1L, nextTabId = 2L, tabs = listOf(fileTab(1L, key, dirty = true))),
                )
            val viewModel = newViewModel(io = io, store = store, snapshotStore = snapshots, factory = RecordingFactory())
            advanceUntilIdle()

            assertEquals(listOf(1L), store.deleted)
            assertEquals("disk alpha", viewModel.editorSession.text())
            assertFalse(viewModel.dirty.value)
            assertEquals(1, io.openCount)
        }

    @Test
    fun `an unreadable draft falls back to the file`() =
        runTest {
            val key = DocumentKey("content://test/a.txt")
            val io = FakeDocumentIo().apply { add(key, "disk alpha") }
            val store = RecoveryDraftStore(listOf(draft(key.uri, "stale", tabId = 1L)))
            store.readResult = { null }
            val snapshots =
                RecordingSnapshotStore(
                    SessionSnapshot(activeTabId = 1L, nextTabId = 2L, tabs = listOf(fileTab(1L, key, dirty = true))),
                )
            val viewModel = newViewModel(io = io, store = store, snapshotStore = snapshots, factory = RecordingFactory())
            advanceUntilIdle()

            assertEquals("disk alpha", viewModel.editorSession.text())
            assertFalse(viewModel.dirty.value)
            assertEquals(1, io.openCount)
            assertEquals("the unreadable draft is dropped", listOf(1L), store.deleted)
        }

    @Test
    fun `a clean user-named tab without a URI keeps its name and does no IO`() =
        runTest {
            val io = FakeDocumentIo()
            val store = RecoveryDraftStore()
            val snapshots =
                RecordingSnapshotStore(
                    SessionSnapshot(
                        activeTabId = 4L,
                        nextTabId = 5L,
                        tabs = listOf(untitledTab(4L, displayName = "a.txt")),
                    ),
                )
            val viewModel = newViewModel(io = io, store = store, snapshotStore = snapshots, factory = RecordingFactory())
            advanceUntilIdle()

            assertEquals("a.txt", viewModel.documentState.value.fileName)
            assertNull(viewModel.documentState.value.path)
            assertEquals("", viewModel.editorSession.text())
            assertEquals(0, io.openCount)
            assertFalse(viewModel.dirty.value)
        }

    @Test
    fun `restoring rebinds the editor view off the startup session`() =
        runTest {
            val key = DocumentKey("content://test/a.txt")
            val io = FakeDocumentIo().apply { add(key, "disk alpha") }
            val snapshots =
                GatedRecordingSnapshotStore(
                    SessionSnapshot(activeTabId = 1L, nextTabId = 2L, tabs = listOf(fileTab(1L, key))),
                )
            val factory = RecordingFactory()
            val viewModel = newViewModel(io = io, store = RecoveryDraftStore(), snapshotStore = snapshots, factory = factory)
            advanceUntilIdle()

            // The activity created the editor before the restore finished: it points at
            // the startup session, which the restore is about to replace and close.
            val viewport = FixedViewport(0f, 0f)
            viewModel.attachEditorViewport(viewport)
            val startup = factory.created.first()
            assertSame(startup, viewport.bound)

            snapshots.gate.complete(Unit)
            advanceUntilIdle()

            assertSame(
                "the view must be rebound before the startup session is closed",
                viewModel.editorSession,
                viewport.bound,
            )
            assertTrue(startup !== viewport.bound)
        }

    @Test
    fun `stopping captures the live viewport and caret into the snapshot`() =
        runTest {
            val session = FakeEditorSession()
            session.insertText("hello")
            val store = RecoveryDraftStore()
            val snapshots = RecordingSnapshotStore()
            val viewModel = newViewModel(session = session, store = store, snapshotStore = snapshots)
            advanceUntilIdle()
            val viewport = FixedViewport(scrollX = 10f, scrollY = 20f)
            viewModel.attachEditorViewport(viewport)
            session.setSelection(3, 3)

            viewModel.flushSessionSnapshot()
            advanceUntilIdle()

            val tab =
                snapshots.written
                    .last()
                    .tabs
                    .single()
            assertEquals(3, tab.caretByte)
            assertEquals(10f, tab.scrollX)
            assertEquals(20f, tab.scrollY)
        }

    @Test
    fun `an onStop snapshot cannot overwrite the saved tab set while recovery runs`() =
        runTest {
            val key = DocumentKey("content://test/a.txt")
            val io = FakeDocumentIo().apply { add(key, "disk alpha") }
            val store = RecoveryDraftStore()
            val snapshots =
                GatedRecordingSnapshotStore(
                    SessionSnapshot(activeTabId = 1L, nextTabId = 2L, tabs = listOf(fileTab(1L, key))),
                )
            val viewModel = newViewModel(io = io, store = store, snapshotStore = snapshots, factory = RecordingFactory())
            advanceUntilIdle()

            viewModel.flushSessionSnapshot()
            advanceUntilIdle()
            assertTrue("the single startup placeholder must not be persisted yet", snapshots.written.isEmpty())

            snapshots.gate.complete(Unit)
            advanceUntilIdle()

            assertEquals(1, viewModel.tabs.value.size)
            assertEquals("disk alpha", viewModel.editorSession.text())
            assertTrue(snapshots.written.isNotEmpty())
            assertEquals(
                "a.txt",
                snapshots.written
                    .last()
                    .tabs
                    .single()
                    .displayName,
            )
        }

    @Test
    fun `foreground external checks still run after recovery fails`() =
        runTest {
            val key = DocumentKey("content://test/a.txt")
            val io = FakeDocumentIo().apply { add(key, "alpha", displayName = "a.txt") }
            val store = RecoveryDraftStore().apply { listFailure = IllegalStateException("listing failed") }
            val viewModel = newViewModel(io = io, store = store)
            advanceUntilIdle()
            assertTrue("the failed listing must not leave recovery pending", store.calls.contains("list"))

            viewModel.openDocument(key)
            advanceUntilIdle()
            assertEquals("alpha", viewModel.editorSession.text())

            io.modelExternalChanges = true
            io.add(key, "external", displayName = "a.txt")
            viewModel.onAppForeground()
            advanceUntilIdle()

            assertEquals("external", viewModel.editorSession.text())
            assertFalse(viewModel.dirty.value)
        }

    @Test
    fun `a corrupt snapshot falls back to the M1 recovery path`() =
        runTest {
            val store = RecoveryDraftStore(listOf(untitledDraft("stale draft", savedAt = 1)))
            val snapshots = RecordingSnapshotStore(snapshot = null)
            val viewModel = newViewModel(store = store, snapshotStore = snapshots)
            advanceUntilIdle()

            assertEquals("stale draft", viewModel.editorSession.text())
            assertTrue(viewModel.dirty.value)
            assertEquals(RecoveryOutcome.Restored("untitled.txt"), viewModel.recoveryOutcome.value)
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

    @Test
    fun `a restored tab whose grant is gone stays and offers to pick the file again`() =
        runTest {
            val key = DocumentKey("content://test/lost.txt")
            // The persisted SAF grant did not survive: the provider refuses the read.
            val io = FakeDocumentIo().apply { failure = DocumentReadException.PermissionDenied(key.uri) }
            val snapshots =
                RecordingSnapshotStore(
                    SessionSnapshot(activeTabId = 1L, nextTabId = 2L, tabs = listOf(fileTab(1L, key))),
                )
            val viewModel = newViewModel(io = io, store = RecoveryDraftStore(), snapshotStore = snapshots)
            advanceUntilIdle()

            assertEquals(
                UnavailableDocument(tabId = 1L, displayName = "lost.txt", failure = OpenFailure.PermissionDenied),
                viewModel.unavailableDocument.value,
            )
            assertEquals("the tab is kept, with empty content", 1, viewModel.tabs.value.size)
            assertEquals("", viewModel.editorSession.text())
            assertFalse(viewModel.dirty.value)
            assertTrue(
                "The tab still refers to its key, so the failed read keeps its grant",
                io.released.isEmpty(),
            )

            // The user picks the same file again: the tab gets its content back in place.
            io.failure = null
            io.add(key, "alpha", displayName = "lost.txt")
            viewModel.requestRelink(1L)
            assertEquals(1L, viewModel.relinkRequest.value?.tabId)
            viewModel.relinkDocument(1L, key)
            advanceUntilIdle()

            assertNull(viewModel.relinkRequest.value)
            assertNull(viewModel.unavailableDocument.value)
            assertEquals("alpha", viewModel.editorSession.text())
            assertEquals("lost.txt", viewModel.documentState.value.fileName)
            assertFalse(viewModel.dirty.value)
            assertSame("the tab now owns a writable handle", io.savables.getValue(key), viewModel.currentDocument)
            assertEquals("the tab id is reused, not replaced", listOf(1L), viewModel.tabs.value.map { it.tabId })
        }

    @Test
    fun `a restored tab without a persisted grant is unavailable without a read`() =
        runTest {
            val key = DocumentKey("content://test/lost.txt")
            // The system no longer lists the grant; the provider is not asked at all.
            val io = FakeDocumentIo().apply { withoutGrant += key }
            val snapshots =
                RecordingSnapshotStore(
                    SessionSnapshot(activeTabId = 1L, nextTabId = 2L, tabs = listOf(fileTab(1L, key))),
                )
            val viewModel = newViewModel(io = io, store = RecoveryDraftStore(), snapshotStore = snapshots)
            advanceUntilIdle()

            assertEquals(
                UnavailableDocument(tabId = 1L, displayName = "lost.txt", failure = OpenFailure.PermissionDenied),
                viewModel.unavailableDocument.value,
            )
            assertEquals(OpenFailure.PermissionDenied, viewModel.openError.value)
            assertEquals("the provider must not be read without a grant", 0, io.openCount)
            assertEquals("", viewModel.editorSession.text())
        }

    @Test
    fun `relinking a different file releases the grant of the lost one`() =
        runTest {
            val lost = DocumentKey("content://test/lost.txt")
            val picked = DocumentKey("content://test/picked.txt")
            val io =
                FakeDocumentIo().apply {
                    failure = DocumentReadException.PermissionDenied(lost.uri)
                    add(picked, "beta", displayName = "picked.txt")
                }
            val snapshots =
                RecordingSnapshotStore(
                    SessionSnapshot(activeTabId = 1L, nextTabId = 2L, tabs = listOf(fileTab(1L, lost))),
                )
            val viewModel = newViewModel(io = io, store = RecoveryDraftStore(), snapshotStore = snapshots)
            advanceUntilIdle()

            // The provider answers again (the app now holds a fresh grant).
            io.failure = null
            viewModel.relinkDocument(1L, picked)
            advanceUntilIdle()

            assertEquals("beta", viewModel.editorSession.text())
            assertEquals("picked.txt", viewModel.documentState.value.fileName)
            assertEquals("the unusable grant is dropped", listOf(lost), io.released)
        }

    @Test
    fun `a failed relink to a file another tab holds keeps that tab's grant`() =
        runTest {
            val lost = DocumentKey("content://test/lost.txt")
            val shared = DocumentKey("content://test/b.txt")
            val io =
                FakeDocumentIo().apply {
                    failure = DocumentReadException.PermissionDenied(lost.uri)
                    add(shared, "beta", displayName = "b.txt")
                }
            val snapshots =
                RecordingSnapshotStore(
                    SessionSnapshot(
                        activeTabId = 1L,
                        nextTabId = 3L,
                        tabs = listOf(fileTab(1L, lost), fileTab(2L, shared)),
                    ),
                )
            val viewModel = newViewModel(io = io, store = RecoveryDraftStore(), snapshotStore = snapshots)
            advanceUntilIdle()

            // Reading the shared file fails after the pick: its grant must survive.
            io.failure = DocumentReadException.Io(shared.uri, java.io.IOException("disk"))
            viewModel.relinkDocument(1L, shared)
            advanceUntilIdle()

            assertEquals(OpenFailure.ReadFailed, viewModel.openError.value)
            assertNotNull("the tab stays unavailable", viewModel.unavailableDocument.value)
            assertTrue(
                "the background tab still needs its persisted grant to load later",
                io.released.isEmpty(),
            )
        }

    private fun keyOf(record: DraftRecord): DocumentKey = record.documentKey!!

    private fun fileTab(
        tabId: Long,
        key: DocumentKey,
        dirty: Boolean = false,
        caretByte: Int = 0,
    ) = SessionTab(
        tabId = tabId,
        documentKey = key,
        displayName = key.uri.substringAfterLast('/'),
        path = key.uri,
        dirty = dirty,
        caretByte = caretByte,
    )

    private fun untitledTab(
        tabId: Long,
        dirty: Boolean = false,
        caretByte: Int = 0,
        displayName: String = "untitled.txt",
    ) = SessionTab(
        tabId = tabId,
        documentKey = null,
        displayName = displayName,
        path = null,
        dirty = dirty,
        caretByte = caretByte,
    )

    private fun TestScope.newViewModel(
        io: DocumentIo = FakeDocumentIo(),
        session: EditorSessionApi = FakeEditorSession(),
        store: DraftStore,
        saver: DocumentSaver = FakeDocumentSaver(),
        snapshotStore: SessionSnapshotStore? = null,
        factory: EditorSessionFactory = testSessionFactory(session),
    ): MainViewModel {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        return MainViewModel(
            bridge = FakeBridge(),
            sessionFactory = factory,
            documentIo = io,
            documentSaver = saver,
            workDispatcher = dispatcher,
            ioDispatcher = dispatcher,
            draftStore = store,
            snapshotStore = snapshotStore,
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

    /** Thrown by [deleteExpired] when set (startup listing failure). */
    var listFailure: Throwable? = null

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
        listFailure?.let {
            calls += "list"
            throw it
        }
    }
}

/** A snapshot store whose reads return [snapshot]; records every write. */
private class RecordingSnapshotStore(
    var snapshot: SessionSnapshot? = null,
) : SessionSnapshotStore {
    val written = mutableListOf<SessionSnapshot>()

    override suspend fun read(): SessionSnapshot? = snapshot

    override suspend fun write(snapshot: SessionSnapshot): Boolean {
        this.snapshot = snapshot
        written += snapshot
        return true
    }
}

/** Returns a fresh [FakeEditorSession] per tab, so multi-tab recovery isolates text. */
private class RecordingFactory : EditorSessionFactory {
    val created = mutableListOf<FakeEditorSession>()

    override fun create(): EditorSessionApi = FakeEditorSession().also { created += it }
}

/** [EditorViewport] that reports fixed scroll offsets, records rebinds and accepts them. */
private class FixedViewport(
    private val scrollX: Float,
    private val scrollY: Float,
) : com.hbcao.rcode.editor.EditorViewport {
    var bound: EditorSessionApi? = null

    override fun isComposing(): Boolean = false

    override fun commitComposition() = Unit

    override fun abandonComposition() = Unit

    override fun scrollOffsets(): Pair<Float, Float> = scrollX to scrollY

    override fun rebindSession(
        newSession: EditorSessionApi,
        documentId: Long,
        scrollX: Float,
        scrollY: Float,
    ) {
        bound = newSession
    }
}

/** [SessionSnapshotStore] whose read waits for [gate], used to hold recovery in flight. */
private class GatedRecordingSnapshotStore(
    private val snapshot: SessionSnapshot,
) : SessionSnapshotStore {
    val gate = CompletableDeferred<Unit>()
    val written = mutableListOf<SessionSnapshot>()

    override suspend fun read(): SessionSnapshot? {
        gate.await()
        return snapshot
    }

    override suspend fun write(snapshot: SessionSnapshot): Boolean {
        written += snapshot
        return true
    }
}
