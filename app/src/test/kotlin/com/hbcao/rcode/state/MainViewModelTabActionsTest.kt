package com.hbcao.rcode.state

import com.hbcao.rcode.bridge.CoreBridge
import com.hbcao.rcode.editor.EditorSessionApi
import com.hbcao.rcode.editor.EditorViewport
import com.hbcao.rcode.editor.FakeEditorSession
import com.hbcao.rcode.editor.SyntaxLanguage
import com.hbcao.rcode.platform.document.DocumentKey
import com.hbcao.rcode.platform.document.SaveResult
import com.hbcao.rcode.platform.document.SaveStage
import com.hbcao.rcode.state.session.EditorSessionFactory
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
 * Tab actions and the dirty-close state machine of [MainViewModel] (T-0038, V1–V3,
 * V6). The editor is replaced by a recording [EditorViewport], so the ADR-0005 §3
 * hand-over order is asserted without an instrumented test.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MainViewModelTabActionsTest {
    private class FakeBridge : CoreBridge {
        override fun ping(): String = "rcode-core 0.1.0"
    }

    private class Factory(
        initial: FakeEditorSession,
    ) : EditorSessionFactory {
        val created = mutableListOf<FakeEditorSession>()
        private val first = initial
        private var handedOutInitial = false

        override fun create(): EditorSessionApi {
            val session =
                if (!handedOutInitial) {
                    handedOutInitial = true
                    first
                } else {
                    FakeEditorSession()
                }
            created += session
            return session
        }
    }

    /** Records the hand-over calls in order; nothing here draws or measures text. */
    private class FakeViewport : EditorViewport {
        val events = mutableListOf<String>()
        var composing = false
        var bound: EditorSessionApi? = null
        var boundDocumentId = -1L
        var scrollX = 0f
        var scrollY = 0f

        override fun isComposing(): Boolean = composing

        override fun commitComposition() {
            events += "commit"
            composing = false
        }

        override fun abandonComposition() {
            events += "abandon"
            composing = false
        }

        override fun scrollOffsets(): Pair<Float, Float> {
            events += "read"
            return scrollX to scrollY
        }

        override fun rebindSession(
            newSession: EditorSessionApi,
            documentId: Long,
            scrollX: Float,
            scrollY: Float,
        ) {
            events += "rebind:$scrollX,$scrollY"
            bound = newSession
            boundDocumentId = documentId
            this.scrollX = scrollX
            this.scrollY = scrollY
            composing = false
        }

        override fun applyInstalledVisualState(
            tabWidth: Int,
            wrapColumns: Int,
        ) {
            // The real EditorView must not touch the outgoing session here; the fake only
            // records its position in the sequence (T-0038 hand-over ordering).
            events += "installed"
        }

        fun clear() {
            events.clear()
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
        io: FakeDocumentIo = FakeDocumentIo(),
        factory: Factory = Factory(FakeEditorSession()),
        saver: FakeDocumentSaver = FakeDocumentSaver(),
        store: RecordingDraftStore? = null,
        memoryThresholdBytes: Long = 200L * 1024 * 1024,
        memoryResetBytes: Long = 180L * 1024 * 1024,
    ): Triple<MainViewModel, Factory, FakeViewport> {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val viewModel =
            MainViewModel(
                bridge = FakeBridge(),
                sessionFactory = factory,
                documentIo = io,
                documentSaver = saver,
                workDispatcher = dispatcher,
                ioDispatcher = dispatcher,
                draftStore = store,
                memoryPressureThresholdBytes = memoryThresholdBytes,
                memoryPressureResetBytes = memoryResetBytes,
            )
        return Triple(viewModel, factory, FakeViewport())
    }

    private fun FakeDocumentIo.with(vararg documents: Triple<DocumentKey, String, String>) =
        apply {
            documents.forEach { (key, text, name) -> add(key, text, displayName = name) }
        }

    private fun MainViewModel.makeDirty(session: FakeEditorSession) {
        session.insertText("!")
        onDocumentVersionChanged(session.version())
    }

    @Test
    fun `new tab appends an untitled tab and activates it`() =
        runTest {
            val (viewModel, factory, viewport) = newViewModel()
            viewModel.attachEditorViewport(viewport)
            val firstTab = viewModel.activeTabId.value

            viewModel.newTab()

            assertEquals(2, viewModel.tabs.value.size)
            val newTab = viewModel.tabs.value.last()
            assertEquals("untitled.txt", newTab.displayName)
            assertNull(newTab.documentKey)
            assertEquals(newTab.tabId, viewModel.activeTabId.value)
            assertTrue(viewModel.activeTabId.value != firstTab)
            assertEquals(
                DocumentUiState(fileName = "untitled.txt", path = null, canWrite = false, documentId = 1),
                viewModel.documentState.value,
            )
            // The new session is the one the host created for the second tab.
            assertSame(factory.created.last(), viewport.bound)
            assertFalse(viewModel.dirty.value)
        }

    @Test
    fun `new tab saves the old viewport before rebinding`() =
        runTest {
            val (viewModel, _, viewport) = newViewModel()
            viewModel.attachEditorViewport(viewport)
            viewport.scrollX = 7f
            viewport.scrollY = 9f
            viewport.clear()

            viewModel.newTab()

            assertEquals(listOf("read", "installed", "rebind:0.0,0.0"), viewport.events)
        }

    @Test
    fun `switching commits the composition then saves and restores each viewport`() =
        runTest {
            val first = DocumentKey("content://test/a.txt")
            val second = DocumentKey("content://test/b.txt")
            val io =
                FakeDocumentIo().with(
                    Triple(first, "alpha", "a.txt"),
                    Triple(second, "beta", "b.txt"),
                )
            val (viewModel, _, viewport) = newViewModel(io)
            viewModel.openDocument(first)
            advanceUntilIdle()
            viewModel.openDocument(second)
            advanceUntilIdle()
            viewModel.attachEditorViewport(viewport)
            val tabs = viewModel.tabs.value
            val firstTabId = tabs.first().tabId
            val secondTabId = tabs.last().tabId

            // Scroll tab B, then switch to A in the middle of a composition.
            viewport.scrollX = 11f
            viewport.scrollY = 22f
            viewport.composing = true
            viewport.clear()
            viewModel.requestActivateTab(firstTabId)

            assertEquals(listOf("commit", "read", "installed", "rebind:0.0,0.0"), viewport.events)
            assertEquals(firstTabId, viewModel.activeTabId.value)
            assertSame(viewModel.editorSession, viewport.bound)

            // Scroll tab A, then go back: B comes back where it was left.
            viewport.scrollX = 33f
            viewport.scrollY = 44f
            viewModel.requestActivateTab(secondTabId)

            assertEquals(secondTabId, viewModel.activeTabId.value)
            assertEquals(11f, viewport.scrollX)
            assertEquals(22f, viewport.scrollY)
        }

    @Test
    fun `requesting to close a clean tab closes it immediately`() =
        runTest {
            val first = DocumentKey("content://test/a.txt")
            val second = DocumentKey("content://test/b.txt")
            val io =
                FakeDocumentIo().with(
                    Triple(first, "alpha", "a.txt"),
                    Triple(second, "beta", "b.txt"),
                )
            val (viewModel, _, _) = newViewModel(io)
            viewModel.openDocument(first)
            advanceUntilIdle()
            viewModel.openDocument(second)
            advanceUntilIdle()
            val closed = viewModel.tabs.value.last()

            viewModel.requestCloseTab(closed.tabId)
            advanceUntilIdle()

            assertNull(viewModel.closeRequest.value)
            assertEquals(1, viewModel.tabs.value.size)
            assertEquals("a.txt", viewModel.tabs.value[0].displayName)
        }

    @Test
    fun `requesting to close a dirty tab asks first and keeps it open`() =
        runTest {
            val key = DocumentKey("content://test/a.txt")
            val io = FakeDocumentIo().with(Triple(key, "alpha", "a.txt"))
            val (viewModel, factory, viewport) = newViewModel(io)
            viewModel.attachEditorViewport(viewport)
            viewModel.openDocument(key)
            advanceUntilIdle()
            viewModel.makeDirty(factory.created.last())

            viewModel.requestCloseTab(viewModel.activeTabId.value)
            advanceUntilIdle()

            val request = viewModel.closeRequest.value
            assertNotNull(request)
            assertEquals("a.txt", request!!.displayName)
            assertEquals(CloseTabAction.entries, request.actions)
            assertEquals(1, viewModel.tabs.value.size)
            assertTrue(viewModel.isTabStripFrozen)
        }

    @Test
    fun `cancelling the close dialog changes nothing`() =
        runTest {
            val key = DocumentKey("content://test/a.txt")
            val io = FakeDocumentIo().with(Triple(key, "alpha", "a.txt"))
            val store = RecordingDraftStore()
            val (viewModel, factory, _) = newViewModel(io, store = store)
            viewModel.openDocument(key)
            advanceUntilIdle()
            viewModel.makeDirty(factory.created.last())
            viewModel.requestCloseTab(viewModel.activeTabId.value)
            advanceUntilIdle()
            val draftsBefore = store.records.size

            viewModel.resolveCloseRequest(CloseTabAction.Cancel)
            advanceUntilIdle()

            assertNull(viewModel.closeRequest.value)
            assertEquals(1, viewModel.tabs.value.size)
            assertTrue(viewModel.dirty.value)
            assertTrue("no draft is deleted by a cancel", store.deleted.isEmpty())
            assertEquals(draftsBefore, store.records.size)
            assertFalse(viewModel.isTabStripFrozen)
        }

    @Test
    fun `discarding closes the tab, deletes the draft and abandons the composition`() =
        runTest {
            val key = DocumentKey("content://test/a.txt")
            val io = FakeDocumentIo().with(Triple(key, "alpha", "a.txt"))
            val store = RecordingDraftStore()
            val (viewModel, factory, viewport) = newViewModel(io, store = store)
            viewModel.attachEditorViewport(viewport)
            viewModel.openDocument(key)
            advanceUntilIdle()
            viewModel.makeDirty(factory.created.last())
            viewModel.requestCloseTab(viewModel.activeTabId.value)
            advanceUntilIdle()
            viewport.composing = true
            viewport.clear()

            viewModel.resolveCloseRequest(CloseTabAction.Discard)
            advanceUntilIdle()

            assertEquals(listOf("abandon"), viewport.events.take(1))
            assertEquals(1L, store.deleted.single())
            assertEquals(1, viewModel.tabs.value.size)
            assertEquals(
                DocumentUiState(fileName = "untitled.txt", path = null, canWrite = false, documentId = 2),
                viewModel.documentState.value,
            )
            assertNull(viewModel.closeRequest.value)
        }

    @Test
    fun `discarding the active tab rebinds the view before the session is closed`() =
        runTest {
            val first = DocumentKey("content://test/a.txt")
            val second = DocumentKey("content://test/b.txt")
            val io =
                FakeDocumentIo().with(
                    Triple(first, "alpha", "a.txt"),
                    Triple(second, "beta", "b.txt"),
                )
            val (viewModel, factory, viewport) = newViewModel(io)
            viewModel.attachEditorViewport(viewport)
            viewModel.openDocument(first)
            advanceUntilIdle()
            val firstTabId = viewModel.activeTabId.value
            // The session the first tab actually owns (the pristine startup session was
            // already replaced and closed by the open).
            val closedSession = viewModel.editorSession as FakeEditorSession
            viewModel.openDocument(second)
            advanceUntilIdle()
            viewModel.activateSession(firstTabId)
            advanceUntilIdle()

            // Records its close in the same sequence as the editor hand-over.
            closedSession.onClose = { viewport.events += "close" }
            viewModel.makeDirty(closedSession)
            viewport.clear()
            viewModel.requestCloseTab(firstTabId)
            advanceUntilIdle()

            viewModel.resolveCloseRequest(CloseTabAction.Discard)
            advanceUntilIdle()

            val closeIndex = viewport.events.indexOf("close")
            val rebindIndex = viewport.events.indexOfFirst { it.startsWith("rebind:") }
            assertEquals("the discarded session is closed exactly once", 1, closedSession.closeCalls)
            assertTrue(
                "the editor must be rebound (events: ${viewport.events}) before the session " +
                    "the highlight worker closes can be reached again",
                rebindIndex in 0 until closeIndex,
            )
            assertSame(factory.created.last(), viewport.bound)
        }

    @Test
    fun `saving an untitled tab before closing asks for a location then closes it`() =
        runTest {
            val io = FakeDocumentIo()
            val (viewModel, factory, _) = newViewModel(io)
            val session = factory.created.first()
            viewModel.makeDirty(session)
            viewModel.requestCloseTab(viewModel.activeTabId.value)
            advanceUntilIdle()
            assertEquals(CloseTabAction.entries, viewModel.closeRequest.value!!.actions)

            viewModel.resolveCloseRequest(CloseTabAction.Save)
            advanceUntilIdle()

            val request = viewModel.saveRequest.value
            assertTrue("an untitled tab must use ACTION_CREATE_DOCUMENT", request is SaveRequest.SaveAs)

            val created = DocumentKey("content://test/new.txt")
            io.addCreated(created, displayName = "new.txt")
            viewModel.saveAs(created)
            advanceUntilIdle()

            assertTrue(viewModel.saveOutcome.value is SaveOutcome.Saved)
            assertNull(viewModel.saveRequest.value)
            // The last tab was closed, so the host created a fresh empty one.
            assertEquals(1, viewModel.tabs.value.size)
            assertEquals(
                DocumentUiState(fileName = "untitled.txt", path = null, canWrite = false, documentId = 1),
                viewModel.documentState.value,
            )
        }

    @Test
    fun `a cancelled save as aborts the close`() =
        runTest {
            val (viewModel, factory, _) = newViewModel()
            viewModel.makeDirty(factory.created.first())
            viewModel.requestCloseTab(viewModel.activeTabId.value)
            advanceUntilIdle()

            viewModel.resolveCloseRequest(CloseTabAction.Save)
            advanceUntilIdle()
            assertTrue(viewModel.saveRequest.value is SaveRequest.SaveAs)

            viewModel.cancelSave()
            advanceUntilIdle()

            assertNull(viewModel.saveRequest.value)
            assertEquals(1, viewModel.tabs.value.size)
            assertTrue(viewModel.dirty.value)
            assertFalse(viewModel.isTabStripFrozen)
        }

    @Test
    fun `a failed save keeps the tab open and shows the error`() =
        runTest {
            val key = DocumentKey("content://test/a.txt")
            val io = FakeDocumentIo().with(Triple(key, "alpha", "a.txt"))
            val saver = FakeDocumentSaver()
            val (viewModel, factory, _) = newViewModel(io, saver = saver)
            viewModel.openDocument(key)
            advanceUntilIdle()
            viewModel.makeDirty(factory.created.last())
            viewModel.requestCloseTab(viewModel.activeTabId.value)
            advanceUntilIdle()
            saver.failure = SaveResult.Failure(SaveStage.WRITE_TEMP, IllegalStateException("disk full"), true)

            viewModel.resolveCloseRequest(CloseTabAction.Save)
            advanceUntilIdle()

            assertEquals(1, viewModel.tabs.value.size)
            assertTrue(viewModel.saveOutcome.value is SaveOutcome.Failed)
            assertFalse(viewModel.isTabStripFrozen)
        }

    @Test
    fun `repeated close requests are ignored while the dialog is pending`() =
        runTest {
            val key = DocumentKey("content://test/a.txt")
            val io = FakeDocumentIo().with(Triple(key, "alpha", "a.txt"))
            val (viewModel, factory, _) = newViewModel(io)
            viewModel.openDocument(key)
            advanceUntilIdle()
            viewModel.makeDirty(factory.created.last())

            viewModel.requestCloseTab(viewModel.activeTabId.value)
            val request = viewModel.closeRequest.value
            viewModel.requestCloseTab(viewModel.activeTabId.value)
            viewModel.newTab()
            advanceUntilIdle()

            assertSame(request, viewModel.closeRequest.value)
            assertEquals(1, viewModel.tabs.value.size)
        }

    @Test
    fun `the strip is frozen while a close save is running`() =
        runTest {
            val key = DocumentKey("content://test/a.txt")
            val io = FakeDocumentIo().with(Triple(key, "alpha", "a.txt"))
            val saver = FakeDocumentSaver()
            val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
            saver.gate = gate
            val (viewModel, factory, _) = newViewModel(io, saver = saver)
            viewModel.openDocument(key)
            advanceUntilIdle()
            viewModel.makeDirty(factory.created.last())
            viewModel.requestCloseTab(viewModel.activeTabId.value)
            advanceUntilIdle()
            viewModel.resolveCloseRequest(CloseTabAction.Save)
            advanceUntilIdle()
            assertTrue(viewModel.isTabStripFrozen)

            viewModel.requestActivateTab(viewModel.activeTabId.value)
            viewModel.newTab()
            assertEquals(1, viewModel.tabs.value.size)

            gate.complete(Unit)
            advanceUntilIdle()
            assertEquals("the saved tab is closed after the write", 1, viewModel.tabs.value.size)
            assertEquals(
                DocumentUiState(fileName = "untitled.txt", path = null, canWrite = false, documentId = 2),
                viewModel.documentState.value,
            )
        }

    @Test
    fun `opening a file is ignored while a close dialog is open`() =
        runTest {
            val first = DocumentKey("content://test/a.txt")
            val second = DocumentKey("content://test/b.txt")
            val io =
                FakeDocumentIo().with(
                    Triple(first, "alpha", "a.txt"),
                    Triple(second, "beta", "b.txt"),
                )
            val (viewModel, factory, _) = newViewModel(io)
            viewModel.openDocument(first)
            advanceUntilIdle()
            viewModel.makeDirty(factory.created.last())
            viewModel.requestCloseTab(viewModel.activeTabId.value)
            advanceUntilIdle()

            viewModel.openDocument(second)
            advanceUntilIdle()

            assertEquals(1, viewModel.tabs.value.size)
            assertEquals(1, io.openCount)
            assertNotNull(viewModel.closeRequest.value)
        }

    @Test
    fun `closing a background tab keeps the active tab`() =
        runTest {
            val first = DocumentKey("content://test/a.txt")
            val second = DocumentKey("content://test/b.txt")
            val io =
                FakeDocumentIo().with(
                    Triple(first, "alpha", "a.txt"),
                    Triple(second, "beta", "b.txt"),
                )
            val (viewModel, _, _) = newViewModel(io)
            viewModel.openDocument(first)
            advanceUntilIdle()
            viewModel.openDocument(second)
            advanceUntilIdle()
            val active = viewModel.activeTabId.value
            val background = viewModel.tabs.value.first()

            viewModel.requestCloseTab(background.tabId)
            advanceUntilIdle()

            assertEquals(active, viewModel.activeTabId.value)
            assertEquals("b.txt", viewModel.tabs.value[0].displayName)
            assertEquals("beta", viewModel.editorSession.text())
        }

    @Test
    fun `tab snapshots refresh the dirty marker and size after an edit`() =
        runTest {
            val key = DocumentKey("content://test/a.txt")
            val io = FakeDocumentIo().with(Triple(key, "alpha", "a.txt"))
            val (viewModel, factory, _) = newViewModel(io)
            viewModel.openDocument(key)
            advanceUntilIdle()
            val before = viewModel.tabs.value.single()
            assertEquals(5L, before.byteLength)
            assertFalse(before.dirty)

            viewModel.makeDirty(factory.created.last())

            val after = viewModel.tabs.value.single()
            assertTrue(after.dirty)
            assertEquals(6L, after.byteLength)
        }

    @Test
    fun `memory pressure is published when the total crosses the threshold`() =
        runTest {
            val key = DocumentKey("content://test/a.txt")
            val io = FakeDocumentIo().with(Triple(key, "0123456789", "a.txt"))
            val (viewModel, _, _) =
                newViewModel(
                    io,
                    memoryThresholdBytes = 10L,
                    memoryResetBytes = 5L,
                )
            assertFalse(viewModel.memoryPressure.value)

            viewModel.openDocument(key)
            advanceUntilIdle()
            assertTrue("10 bytes reach the 10-byte threshold", viewModel.memoryPressure.value)
            assertEquals(10L, viewModel.totalTabBytes())

            viewModel.requestCloseTab(viewModel.activeTabId.value)
            advanceUntilIdle()
            assertFalse("dropping below the reset threshold clears the hint", viewModel.memoryPressure.value)
        }

    // region named new tab (T-0062)

    @Test
    fun `new tab with a display name keeps the name without a document key`() =
        runTest {
            val (viewModel, factory, viewport) = newViewModel()
            viewModel.attachEditorViewport(viewport)

            viewModel.newTab("  a.kt  ")

            val tab = viewModel.tabs.value.last()
            assertEquals("a.kt", tab.displayName)
            assertNull("a name is not a URI", tab.documentKey)
            assertEquals(tab.tabId, viewModel.activeTabId.value)
            assertSame(factory.created.last(), viewport.bound)
            assertEquals("a.kt", viewModel.documentState.value.fileName)
            assertNull(viewModel.documentState.value.path)
            assertFalse(viewModel.dirty.value)
            assertEquals(
                "Q-T62-3: the extension binds the language immediately",
                SyntaxLanguage.Kotlin,
                factory.created.last().languageHint,
            )

            // Q-T62-3: the name, not the missing URI, decides the language again when
            // the tab is switched back to; clear the fake as a fresh session would be.
            val named = factory.created.last()
            named.setLanguageHint(null)
            viewModel.newTab()
            viewModel.requestActivateTab(tab.tabId)
            assertEquals(SyntaxLanguage.Kotlin, named.languageHint)
        }

    @Test
    fun `a blank display name falls back to untitled`() =
        runTest {
            val (viewModel, _, _) = newViewModel()

            viewModel.newTab("   ")

            val tab = viewModel.tabs.value.last()
            assertEquals("untitled.txt", tab.displayName)
        }

    @Test
    fun `a display name is clamped before it reaches the stores`() {
        assertEquals("a.txt", normalizeBlankTabName("  a.txt  "))
        assertEquals(255, normalizeBlankTabName("x".repeat(300)).length)

        // Q-T62-2: clamping counts code points, so a surrogate pair is never split.
        val emoji = "\uD83D\uDE00"
        val clamped = normalizeBlankTabName(emoji.repeat(300))
        assertEquals(255, clamped.codePointCount(0, clamped.length))
        assertEquals(510, clamped.length)
        assertTrue(
            "4 KiB is the hard limit of SessionSnapshotStore/FileDraftStore",
            clamped.toByteArray(Charsets.UTF_8).size <= BLANK_TAB_NAME_MAX_BYTES,
        )
    }

    @Test
    fun `a named blank tab is not reused when a file is opened`() =
        runTest {
            val key = DocumentKey("content://test/a.txt")
            val io = FakeDocumentIo().with(Triple(key, "alpha", "a.txt"))
            val (viewModel, _, _) = newViewModel(io)
            viewModel.newTab("notes.md")
            advanceUntilIdle()

            viewModel.openDocument(key)
            advanceUntilIdle()

            assertEquals(3, viewModel.tabs.value.size)
            assertEquals("notes.md", viewModel.tabs.value[1].displayName)
            val opened = viewModel.tabs.value.last()
            assertEquals("a.txt", opened.displayName)
            assertNull(viewModel.openRequest.value)
        }

    @Test
    fun `editing a named blank tab writes a draft that keeps the name`() =
        runTest {
            val store = RecordingDraftStore()
            val (viewModel, factory, _) = newViewModel(store = store)
            viewModel.newTab("a.txt")
            val session = factory.created.last()

            session.insertText("body")
            viewModel.onDocumentVersionChanged(session.version())
            advanceUntilIdle()

            val record = store.records.single()
            assertEquals("the draft is keyed by tabId", 2L, record.tabId)
            assertEquals("a.txt", record.displayName)
            assertEquals("body", record.payload.toString(Charsets.UTF_8))
        }

    // endregion
}
