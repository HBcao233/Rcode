package com.hbcao.rcode.state

import com.hbcao.rcode.bridge.CoreBridge
import com.hbcao.rcode.editor.EditorSessionApi
import com.hbcao.rcode.editor.FakeEditorSession
import com.hbcao.rcode.platform.document.DocumentKey
import com.hbcao.rcode.state.session.EditorSessionFactory
import com.hbcao.rcode.state.session.TabUiState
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
 * Multi-tab behaviour of [MainViewModel] with **distinct** sessions per tab
 * (T-0037 V1/V2/V3/V8). The M1 single-tab tests keep using one shared fake; these
 * tests verify that tabs never see each other's text, cursor or history.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MainViewModelTabsTest {
    private class FakeBridge : CoreBridge {
        override fun ping(): String = "rcode-core 0.1.0"
    }

    private class Factory(
        initial: FakeEditorSession,
    ) : EditorSessionFactory {
        val created = mutableListOf<FakeEditorSession>()
        private var handedOutInitial = false
        private val first = initial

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
    ): Pair<MainViewModel, Factory> {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val viewModel =
            MainViewModel(
                bridge = FakeBridge(),
                sessionFactory = factory,
                documentIo = io,
                documentSaver = saver,
                workDispatcher = dispatcher,
                ioDispatcher = dispatcher,
            )
        return viewModel to factory
    }

    private fun FakeDocumentIo.with(vararg documents: Triple<DocumentKey, String, String>) =
        apply {
            documents.forEach { (key, text, name) -> add(key, text, displayName = name) }
        }

    @Test
    fun `opening a file reuses the blank tab and closes its old session`() =
        runTest {
            val key = DocumentKey("content://test/a.txt")
            val io = FakeDocumentIo().with(Triple(key, "alpha", "a.txt"))
            val (viewModel, factory) = newViewModel(io)
            advanceUntilIdle()

            viewModel.openDocument(key)
            advanceUntilIdle()

            assertEquals(1, viewModel.tabs.value.size)
            assertEquals(
                1L,
                viewModel.tabs.value
                    .single()
                    .documentId,
            )
            assertEquals("alpha", viewModel.editorSession.text())
            assertEquals(2, factory.created.size)
            // The blank session was cancelled, released (small cache kept) and closed
            // on the highlight worker after its pass exited.
            assertEquals(1, factory.created[0].cancelHighlightCalls)
            assertEquals(listOf(true), factory.created[0].releaseHighlightCalls)
            assertEquals(1, factory.created[0].closeCalls)
        }

    @Test
    fun `opening another file appends a tab and keeps the first one open`() =
        runTest {
            val first = DocumentKey("content://test/a.txt")
            val second = DocumentKey("content://test/b.txt")
            val io =
                FakeDocumentIo().with(
                    Triple(first, "alpha", "a.txt"),
                    Triple(second, "beta", "b.txt"),
                )
            val (viewModel, factory) = newViewModel(io)

            viewModel.openDocument(first)
            advanceUntilIdle()
            viewModel.openDocument(second)
            advanceUntilIdle()

            assertEquals(2, viewModel.tabs.value.size)
            assertEquals(listOf(1L, 2L), viewModel.tabs.value.map { it.documentId })
            assertEquals("beta", viewModel.editorSession.text())
            // The background tab still has its own text and session.
            assertEquals("alpha", factory.created[1].text())
            assertEquals(0, factory.created[1].closeCalls)
        }

    @Test
    fun `tabs keep isolated text and undo history`() =
        runTest {
            val first = DocumentKey("content://test/a.txt")
            val second = DocumentKey("content://test/b.txt")
            val io =
                FakeDocumentIo().with(
                    Triple(first, "alpha", "a.txt"),
                    Triple(second, "beta", "b.txt"),
                )
            val (viewModel, factory) = newViewModel(io)
            viewModel.openDocument(first)
            advanceUntilIdle()
            viewModel.openDocument(second)
            advanceUntilIdle()

            val tabA = factory.created[1]
            val tabB = factory.created[2]
            assertSame(tabB, viewModel.editorSession)
            tabB.insertText("!")
            viewModel.onDocumentVersionChanged(tabB.version())
            assertTrue(viewModel.dirty.value)

            viewModel.activateSession(
                viewModel.tabs.value
                    .first()
                    .tabId,
            )
            advanceUntilIdle()

            assertSame(tabA, viewModel.editorSession)
            assertEquals("alpha", viewModel.editorSession.text())
            assertEquals("!beta", tabB.text())
            assertEquals("a.txt", viewModel.documentState.value.fileName)

            // Undo in A only replays A's history; B keeps its version and text.
            val bVersion = tabB.version()
            tabA.insertText("x")
            tabA.undo()
            assertEquals("alpha", tabA.text())
            assertEquals(bVersion, tabB.version())
            assertEquals("!beta", tabB.text())
        }

    @Test
    fun `opening the same URI activates the existing tab without reading again`() =
        runTest {
            val key = DocumentKey("content://test/a.txt")
            val io = FakeDocumentIo().with(Triple(key, "alpha", "a.txt"))
            val (viewModel, factory) = newViewModel(io)

            viewModel.openDocument(key)
            advanceUntilIdle()
            val session = viewModel.editorSession
            val identity =
                viewModel.tabs.value
                    .single()
                    .documentId
            viewModel.openDocument(key)
            advanceUntilIdle()

            assertEquals(1, io.openCount)
            assertEquals(1, viewModel.tabs.value.size)
            assertEquals(
                identity,
                viewModel.tabs.value
                    .single()
                    .documentId,
            )
            assertSame(session, viewModel.editorSession)
            assertEquals(2, factory.created.size)
        }

    @Test
    fun `closing a tab releases its session and activates the neighbour`() =
        runTest {
            val first = DocumentKey("content://test/a.txt")
            val second = DocumentKey("content://test/b.txt")
            val io =
                FakeDocumentIo().with(
                    Triple(first, "alpha", "a.txt"),
                    Triple(second, "beta", "b.txt"),
                )
            val (viewModel, factory) = newViewModel(io)
            viewModel.openDocument(first)
            advanceUntilIdle()
            viewModel.openDocument(second)
            advanceUntilIdle()
            val closedSession = factory.created[2]
            val closedTab: TabUiState = viewModel.tabs.value.single { it.displayName == "b.txt" }

            viewModel.closeTab(closedTab.tabId)
            advanceUntilIdle()

            assertEquals(1, viewModel.tabs.value.size)
            assertEquals(
                "a.txt",
                viewModel.tabs.value
                    .single()
                    .displayName,
            )
            assertEquals(1, closedSession.releaseHighlightCalls.size)
            assertFalse(closedSession.releaseHighlightCalls.single())
            assertEquals(1, closedSession.closeCalls)
            assertEquals("alpha", viewModel.editorSession.text())
        }

    @Test
    fun `closing the last tab creates a new empty untitled tab`() =
        runTest {
            val key = DocumentKey("content://test/a.txt")
            val io = FakeDocumentIo().with(Triple(key, "alpha", "a.txt"))
            val (viewModel, factory) = newViewModel(io)
            viewModel.openDocument(key)
            advanceUntilIdle()

            viewModel.closeTab(
                viewModel.tabs.value
                    .single()
                    .tabId,
            )
            advanceUntilIdle()

            assertEquals(1, viewModel.tabs.value.size)
            assertEquals(
                DocumentUiState(fileName = "untitled.txt", path = null, canWrite = false, documentId = 2),
                viewModel.documentState.value,
            )
            assertEquals("", viewModel.editorSession.text())
            assertNull(
                viewModel.tabs.value
                    .single()
                    .documentKey,
            )
            // A new session identity, so the editor viewport resets after closing the
            // last file tab instead of reusing its documentId.
            assertEquals(
                2L,
                viewModel.tabs.value
                    .single()
                    .documentId,
            )
            assertEquals(1, factory.created[1].closeCalls)
        }

    @Test
    fun `closing a saving tab is rejected`() =
        runTest {
            val key = DocumentKey("content://test/a.txt")
            val io = FakeDocumentIo().with(Triple(key, "alpha", "a.txt"))
            val saver = FakeDocumentSaver()
            val (viewModel, factory) = newViewModel(io, saver = saver)
            viewModel.openDocument(key)
            advanceUntilIdle()

            val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
            saver.gate = gate
            viewModel.saveDocument()
            advanceUntilIdle()
            assertEquals(1, saver.saveCount)

            viewModel.closeTab(
                viewModel.tabs.value
                    .single()
                    .tabId,
            )
            advanceUntilIdle()

            assertEquals("the tab must stay open while saving", 1, viewModel.tabs.value.size)
            assertEquals(0, factory.created[1].closeCalls)

            gate.complete(Unit)
            advanceUntilIdle()
            assertEquals(1, viewModel.tabs.value.size)
        }
}
