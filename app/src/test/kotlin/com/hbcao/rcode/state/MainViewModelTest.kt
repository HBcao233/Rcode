package com.hbcao.rcode.state

import com.hbcao.rcode.bridge.CoreBridge
import com.hbcao.rcode.editor.DocumentOpenException
import com.hbcao.rcode.editor.FakeEditorSession
import com.hbcao.rcode.editor.UnsupportedEncodingKind
import com.hbcao.rcode.platform.document.DocumentBaseline
import com.hbcao.rcode.platform.document.DocumentIo
import com.hbcao.rcode.platform.document.DocumentKey
import com.hbcao.rcode.platform.document.DocumentMetadata
import com.hbcao.rcode.platform.document.DocumentProbeFailure
import com.hbcao.rcode.platform.document.DocumentProbeResult
import com.hbcao.rcode.platform.document.DocumentReadException
import com.hbcao.rcode.platform.document.DocumentSaver
import com.hbcao.rcode.platform.document.ExternalChangeDecision
import com.hbcao.rcode.platform.document.ExternalChangePolicy
import com.hbcao.rcode.platform.document.GrantSource
import com.hbcao.rcode.platform.document.ReadDocument
import com.hbcao.rcode.platform.document.SavableDocument
import com.hbcao.rcode.platform.document.SaveResult
import com.hbcao.rcode.platform.document.WritableDocument
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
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
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.io.OutputStream

@OptIn(ExperimentalCoroutinesApi::class)
class MainViewModelTest {
    private class FakeBridge(
        private val result: () -> String,
    ) : CoreBridge {
        override fun ping(): String = result()
    }

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    // region M0 core status

    @Test
    fun `refresh publishes core version as Ready`() =
        runTest {
            val viewModel =
                MainViewModel(
                    FakeBridge { "rcode-core 0.1.0" },
                    testSessionFactory(FakeEditorSession()),
                    FakeDocumentIo(),
                    FakeDocumentSaver(),
                    StandardTestDispatcher(testScheduler),
                    StandardTestDispatcher(testScheduler),
                )
            viewModel.refresh()
            assertEquals(MainUiState.Ready("rcode-core 0.1.0"), viewModel.state.value)
        }

    @Test
    fun `bridge failure publishes Error`() =
        runTest {
            val viewModel =
                MainViewModel(
                    FakeBridge { throw IllegalStateException("boom") },
                    testSessionFactory(FakeEditorSession()),
                    FakeDocumentIo(),
                    FakeDocumentSaver(),
                    StandardTestDispatcher(testScheduler),
                    StandardTestDispatcher(testScheduler),
                )
            viewModel.refresh()
            assertEquals(MainUiState.Error("boom"), viewModel.state.value)
        }

    @Test
    fun `editor session is exposed for the screen`() {
        val session = FakeEditorSession("hello")
        val viewModel =
            MainViewModel(
                FakeBridge { "rcode-core 0.1.0" },
                testSessionFactory(session),
                FakeDocumentIo(),
                FakeDocumentSaver(),
                StandardTestDispatcher(),
                StandardTestDispatcher(),
            )

        assertEquals("hello", viewModel.editorSession.text())
    }

    // endregion

    // region open flow

    @Test
    fun `open loads the bytes and publishes the provider display name`() =
        runTest {
            val key = DocumentKey("content://test/a.txt")
            val io = FakeDocumentIo().apply { add(key, "hello\n", displayName = "a.txt") }
            val session = FakeEditorSession()
            val viewModel = newViewModel(io, session)

            viewModel.openDocument(key)
            advanceUntilIdle()

            assertEquals(
                DocumentUiState(
                    "a.txt",
                    path = "content://test/a.txt",
                    canWrite = true,
                    documentId = 1,
                ),
                viewModel.documentState.value,
            )
            assertNull(viewModel.openRequest.value)
            assertNull(viewModel.openError.value)
            assertEquals("hello\n", session.text())
            assertFalse(viewModel.dirty.value)
            assertNotNull(viewModel.currentDocument)
            assertSame(io.savables.getValue(key), viewModel.currentDocument)
            assertTrue(io.released.isEmpty())
        }

    @Test
    fun `open reports a read-only document`() =
        runTest {
            val key = DocumentKey("content://test/ro.txt")
            val io = FakeDocumentIo().apply { add(key, "body", canWrite = false) }
            val viewModel = newViewModel(io)

            viewModel.openDocument(key)
            advanceUntilIdle()

            assertEquals(
                DocumentUiState("ro.txt", path = "content://test/ro.txt", canWrite = false, documentId = 1),
                viewModel.documentState.value,
            )
        }

    @Test
    fun `large file asks first and confirm opens it`() =
        runTest {
            val key = DocumentKey("content://test/big.txt")
            val io = FakeDocumentIo().apply { add(key, "0123456789", displayName = "big.txt") }
            val session = FakeEditorSession()
            val viewModel = newViewModel(io, session, largeFileThresholdBytes = 8)

            viewModel.openDocument(key)
            advanceUntilIdle()

            assertEquals(OpenRequest.ConfirmLargeFile("big.txt", 10), viewModel.openRequest.value)
            assertEquals(blankDocumentState(), viewModel.documentState.value)
            assertEquals("", session.text())

            viewModel.confirmOpen()
            advanceUntilIdle()

            assertEquals(
                DocumentUiState("big.txt", path = "content://test/big.txt", canWrite = true, documentId = 1),
                viewModel.documentState.value,
            )
            assertEquals("0123456789", session.text())
            assertNull(viewModel.openRequest.value)
        }

    @Test
    fun `cancelling the large-file prompt keeps the document and releases the new grant`() =
        runTest {
            val first = DocumentKey("content://test/a.txt")
            val second = DocumentKey("content://test/big.txt")
            val io =
                FakeDocumentIo().apply {
                    add(first, "alpha")
                    add(second, "0123456789", displayName = "big.txt")
                }
            val session = FakeEditorSession()
            val viewModel = newViewModel(io, session, largeFileThresholdBytes = 8)

            viewModel.openDocument(first)
            advanceUntilIdle()
            val opened = viewModel.documentState.value

            viewModel.openDocument(second)
            advanceUntilIdle()
            assertEquals(OpenRequest.ConfirmLargeFile("big.txt", 10), viewModel.openRequest.value)

            viewModel.cancelOpen()
            advanceUntilIdle()

            assertEquals(opened, viewModel.documentState.value)
            assertEquals("alpha", session.text())
            assertNull(viewModel.openRequest.value)
            assertNull(viewModel.openError.value)
            assertEquals(listOf(second), io.released)
        }

    @Test
    fun `read failures surface as failures and keep the current document`() =
        runTest {
            val first = DocumentKey("content://test/a.txt")
            val failing = DocumentKey("content://test/gone.txt")
            val io = FakeDocumentIo().apply { add(first, "alpha") }
            val viewModel = newViewModel(io)

            viewModel.openDocument(first)
            advanceUntilIdle()
            val opened = viewModel.documentState.value

            val failures =
                listOf(
                    DocumentReadException.NotFound("gone.txt") to OpenFailure.FileNotFound,
                    DocumentReadException.PermissionDenied("gone.txt") to OpenFailure.PermissionDenied,
                    DocumentReadException.TooLarge(64L * 1024 * 1024) to OpenFailure.TooLarge(64L * 1024 * 1024),
                    DocumentReadException.Io("gone.txt", java.io.IOException("disk")) to OpenFailure.ReadFailed,
                )
            for ((index, failure) in failures.withIndex()) {
                val (exception, expected) = failure
                io.failure = exception

                viewModel.openDocument(failing)
                advanceUntilIdle()

                assertEquals(expected, viewModel.openError.value)
                assertEquals(opened, viewModel.documentState.value)
                assertEquals("alpha", viewModel.editorSession.text())
                assertEquals(
                    "A failed read must not leave the grant it took behind",
                    List(index + 1) { failing },
                    io.released,
                )

                viewModel.dismissOpenError()
                assertNull(viewModel.openError.value)
            }
            assertEquals("each retry released exactly one grant", failures.size, io.released.size)
        }

    @Test
    fun `unsupported files are rejected without touching the document`() =
        runTest {
            val first = DocumentKey("content://test/a.txt")
            val binary = DocumentKey("content://test/b.bin")
            val io =
                FakeDocumentIo().apply {
                    add(first, "alpha")
                    add(binary, "??")
                }
            val session = FakeEditorSession()
            val viewModel = newViewModel(io, session)

            viewModel.openDocument(first)
            advanceUntilIdle()
            val opened = viewModel.documentState.value

            session.openFailure = DocumentOpenException.NotUtf8(offset = 3)
            viewModel.openDocument(binary)
            advanceUntilIdle()

            assertEquals(OpenFailure.NotUtf8(3), viewModel.openError.value)
            assertEquals(opened, viewModel.documentState.value)
            assertEquals("alpha", session.text())
            assertEquals(listOf(binary), io.released)

            viewModel.dismissOpenError()
            session.openFailure = DocumentOpenException.UnsupportedEncoding(UnsupportedEncodingKind.Utf16Le)
            viewModel.openDocument(binary)
            advanceUntilIdle()

            assertEquals(
                OpenFailure.UnsupportedEncoding(UnsupportedEncodingKind.Utf16Le),
                viewModel.openError.value,
            )
            assertEquals(opened, viewModel.documentState.value)
        }

    @Test
    fun `unexpected failures are logged and never swallowed`() =
        runTest {
            val key = DocumentKey("content://test/a.txt")
            val io = FakeDocumentIo().apply { failure = IllegalStateException("boom") }
            val logged = mutableListOf<Pair<String, Throwable?>>()
            val viewModel =
                newViewModel(io, logger = { message, error -> logged += message to error })

            viewModel.openDocument(key)
            advanceUntilIdle()

            assertEquals(OpenFailure.Internal, viewModel.openError.value)
            assertEquals(blankDocumentState(), viewModel.documentState.value)
            val failure = logged.lastOrNull { (_, error) -> error is IllegalStateException }
            assertNotNull(failure)
            assertEquals("boom", failure?.second?.message)
        }

    @Test
    fun `edits in one tab are kept when another file opens in a new tab`() =
        runTest {
            val first = DocumentKey("content://test/a.txt")
            val second = DocumentKey("content://test/b.txt")
            val io =
                FakeDocumentIo().apply {
                    add(first, "alpha", displayName = "a.txt")
                    add(second, "beta", displayName = "b.txt")
                }
            val session = FakeEditorSession()
            val viewModel = newViewModel(io, session)

            viewModel.openDocument(first)
            advanceUntilIdle()

            session.insertText("!")
            viewModel.onDocumentVersionChanged(session.version())
            assertTrue(viewModel.dirty.value)

            viewModel.openDocument(second)
            advanceUntilIdle()

            // No discard prompt, the file gets its own tab and the edited
            // tab stays open behind it.
            assertNull(viewModel.openRequest.value)
            assertEquals(
                DocumentUiState("b.txt", path = "content://test/b.txt", canWrite = true, documentId = 2),
                viewModel.documentState.value,
            )
            assertEquals(viewModel.tabs.value.toString(), 2, viewModel.tabs.value.size)
            assertEquals("a.txt", viewModel.tabs.value[0].displayName)
            assertEquals(1L, viewModel.tabs.value[0].documentId)
            assertFalse(viewModel.dirty.value)
            // The first tab is still open, so its persisted grant is still needed.
            assertTrue(io.released.isEmpty())
        }

    @Test
    fun `opening from a dirty untitled tab appends a tab and keeps the edit`() =
        runTest {
            val key = DocumentKey("content://test/a.txt")
            val io = FakeDocumentIo().apply { add(key, "alpha") }
            val session = FakeEditorSession()
            val viewModel = newViewModel(io, session)

            session.insertText("draft")
            viewModel.onDocumentVersionChanged(session.version())

            viewModel.openDocument(key)
            advanceUntilIdle()

            assertNull(viewModel.openRequest.value)
            assertEquals(
                DocumentUiState("a.txt", path = "content://test/a.txt", canWrite = true, documentId = 1),
                viewModel.documentState.value,
            )
            assertEquals(2, viewModel.tabs.value.size)
        }

    @Test
    fun `a second request while reading is ignored`() =
        runTest {
            val first = DocumentKey("content://test/a.txt")
            val second = DocumentKey("content://test/b.txt")
            val gate = CompletableDeferred<Unit>()
            val io =
                FakeDocumentIo().apply {
                    add(first, "alpha")
                    add(second, "beta")
                    this.gate = gate
                }
            val viewModel = newViewModel(io)

            viewModel.openDocument(first)
            advanceUntilIdle()
            assertEquals(1, io.openCount)
            assertEquals(OpenRequest.Reading, viewModel.openRequest.value)

            viewModel.openDocument(second)
            advanceUntilIdle()
            assertEquals(1, io.openCount)

            gate.complete(Unit)
            advanceUntilIdle()

            assertEquals(
                DocumentUiState("a.txt", path = "content://test/a.txt", canWrite = true, documentId = 1),
                viewModel.documentState.value,
            )
            assertEquals("alpha", viewModel.editorSession.text())
        }

    @Test
    fun `cancelling a read publishes no failure`() =
        runTest {
            val key = DocumentKey("content://test/a.txt")
            val gate = CompletableDeferred<Unit>()
            val io =
                FakeDocumentIo().apply {
                    add(key, "alpha")
                    this.gate = gate
                }
            val viewModel = newViewModel(io)

            viewModel.openDocument(key)
            advanceUntilIdle()
            assertEquals(OpenRequest.Reading, viewModel.openRequest.value)

            viewModel.cancelOpen()
            advanceUntilIdle()

            assertNull(viewModel.openError.value)
            assertNull(viewModel.openRequest.value)
            assertEquals(blankDocumentState(), viewModel.documentState.value)
            assertEquals("the stripped grant of the cancelled read is dropped", listOf(key), io.released)
        }

    @Test
    fun `reopening the same document keeps its grant`() =
        runTest {
            val key = DocumentKey("content://test/a.txt")
            val io = FakeDocumentIo().apply { add(key, "alpha") }
            val viewModel = newViewModel(io)

            viewModel.openDocument(key)
            advanceUntilIdle()
            viewModel.openDocument(key)
            advanceUntilIdle()

            assertEquals(
                DocumentUiState("a.txt", path = "content://test/a.txt", canWrite = true, documentId = 1),
                viewModel.documentState.value,
            )
            assertTrue(io.released.isEmpty())
        }

    // endregion

    // region bottom action bar

    @Test
    fun `ctrl and shift toggles are published as independent states`() =
        runTest {
            val viewModel = newViewModel(FakeDocumentIo())

            assertEquals(ActionBarState(), viewModel.actionBarState.value)

            viewModel.toggleCtrl()
            assertEquals(ActionBarState(ctrlActive = true), viewModel.actionBarState.value)

            viewModel.toggleShift()
            assertEquals(ActionBarState(ctrlActive = true, shiftActive = true), viewModel.actionBarState.value)

            viewModel.toggleCtrl()
            assertEquals(ActionBarState(shiftActive = true), viewModel.actionBarState.value)
        }

    @Test
    fun `another bottom bar button releases both modifiers`() =
        runTest {
            val viewModel = newViewModel(FakeDocumentIo())
            viewModel.toggleCtrl()
            viewModel.toggleShift()

            viewModel.onActionBarButtonPressed()

            assertEquals(ActionBarState(), viewModel.actionBarState.value)
        }

    @Test
    fun `editor input releases ctrl and keeps shift`() =
        runTest {
            val viewModel = newViewModel(FakeDocumentIo())
            viewModel.toggleCtrl()
            viewModel.toggleShift()

            viewModel.onEditorInteraction()

            assertEquals(ActionBarState(shiftActive = true), viewModel.actionBarState.value)
        }

    @Test
    fun `hardware modifiers are published without touching the touch toggles`() =
        runTest {
            val viewModel = newViewModel(FakeDocumentIo())
            assertEquals(HardwareModifiersState(), viewModel.hardwareModifiers.value)

            viewModel.onHardwareModifiersChanged(ctrl = true, shift = true)
            assertEquals(HardwareModifiersState(ctrl = true, shift = true), viewModel.hardwareModifiers.value)
            assertEquals(ActionBarState(), viewModel.actionBarState.value)

            // Releasing the physical keys must not clear a touch-activated Ctrl.
            viewModel.toggleCtrl()
            viewModel.onHardwareModifiersChanged(ctrl = false, shift = false)
            assertEquals(HardwareModifiersState(), viewModel.hardwareModifiers.value)
            assertEquals(ActionBarState(ctrlActive = true), viewModel.actionBarState.value)
        }

    @Test
    fun `hardware action lights a bar button and clears after the tint window`() =
        runTest {
            // The release tail runs on the ViewModel's Main scope: share this test's
            // virtual clock with it.
            Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
            val viewModel = newViewModel(FakeDocumentIo())
            assertNull(viewModel.hardwareAction.value)

            viewModel.onHardwareActionChanged(ActionBarItemId.Tab)
            assertEquals(ActionBarItemId.Tab, viewModel.hardwareAction.value)

            viewModel.onHardwareActionChanged(null)
            assertEquals(
                "the highlight stays for the release window",
                ActionBarItemId.Tab,
                viewModel.hardwareAction.value,
            )

            advanceTimeBy(149)
            assertEquals(ActionBarItemId.Tab, viewModel.hardwareAction.value)
            advanceTimeBy(2)
            assertNull(viewModel.hardwareAction.value)
        }

    @Test
    fun `a new hardware key replaces the pending highlight immediately`() =
        runTest {
            Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
            val viewModel = newViewModel(FakeDocumentIo())

            viewModel.onHardwareActionChanged(ActionBarItemId.MoveLeft)
            viewModel.onHardwareActionChanged(null)
            viewModel.onHardwareActionChanged(ActionBarItemId.BraceOpen)
            assertEquals(ActionBarItemId.BraceOpen, viewModel.hardwareAction.value)

            advanceTimeBy(1_000)
            assertEquals(
                "the old release must not clear the new key's highlight",
                ActionBarItemId.BraceOpen,
                viewModel.hardwareAction.value,
            )
        }

    @Test
    fun `edit history follows the version callback`() =
        runTest {
            val session = FakeEditorSession()
            val viewModel = newViewModel(FakeDocumentIo(), session)
            assertFalse(viewModel.editHistoryState.value.canUndo)
            assertFalse(viewModel.editHistoryState.value.canRedo)

            session.insertText("a")
            viewModel.onDocumentVersionChanged(session.version())
            assertTrue(viewModel.editHistoryState.value.canUndo)
            assertFalse(viewModel.editHistoryState.value.canRedo)

            session.undo()
            viewModel.onDocumentVersionChanged(session.version())
            assertFalse(viewModel.editHistoryState.value.canUndo)
            assertTrue(viewModel.editHistoryState.value.canRedo)
        }

    @Test
    fun `opening a document clears the edit history`() =
        runTest {
            val key = DocumentKey("content://test/a.txt")
            val io = FakeDocumentIo().apply { add(key, "alpha") }
            val session = FakeEditorSession()
            val viewModel = newViewModel(io, session)

            session.insertText("draft")
            viewModel.onDocumentVersionChanged(session.version())
            assertTrue(viewModel.editHistoryState.value.canUndo)

            viewModel.openDocument(key)
            advanceUntilIdle()

            // The dirty untitled tab stays open and the file gets a new
            // tab; the new tab starts with no undo history.
            assertNull(viewModel.openRequest.value)
            assertEquals(2, viewModel.tabs.value.size)
            assertFalse(viewModel.editHistoryState.value.canUndo)
            assertFalse(viewModel.editHistoryState.value.canRedo)
        }

    // endregion

    // region editor view settings

    @Test
    fun `editor view settings start at the documented defaults`() =
        runTest {
            val viewModel = newViewModel(FakeDocumentIo())

            assertEquals(EditorViewSettings(), viewModel.editorViewSettings.value)
            assertEquals(14, viewModel.editorViewSettings.value.textSizeSp)
            assertTrue(viewModel.editorViewSettings.value.lineNumbers)
            assertFalse(viewModel.editorViewSettings.value.softWrap)
        }

    @Test
    fun `the font stepper moves one point and stops at the bounds`() =
        runTest {
            val viewModel = newViewModel(FakeDocumentIo())

            repeat(6) { viewModel.decreaseTextSize() }
            assertEquals(8, viewModel.editorViewSettings.value.textSizeSp)
            viewModel.decreaseTextSize()
            assertEquals(8, viewModel.editorViewSettings.value.textSizeSp)

            repeat(24) { viewModel.increaseTextSize() }
            assertEquals(32, viewModel.editorViewSettings.value.textSizeSp)
            viewModel.increaseTextSize()
            assertEquals(32, viewModel.editorViewSettings.value.textSizeSp)
        }

    @Test
    fun `the line number toggle keeps the font size`() =
        runTest {
            val viewModel = newViewModel(FakeDocumentIo())
            viewModel.setTextSizeSp(18f)

            viewModel.setLineNumbersVisible(true)

            assertEquals(18, viewModel.editorViewSettings.value.textSizeSp)
            assertTrue(viewModel.editorViewSettings.value.lineNumbers)
            assertFalse(viewModel.dirty.value)
        }

    // endregion

    private fun blankDocumentState(): DocumentUiState =
        DocumentUiState(
            fileName = "untitled.txt",
            path = null,
            canWrite = false,
            documentId = 0,
        )

    private fun TestScope.newViewModel(
        io: DocumentIo,
        session: FakeEditorSession = FakeEditorSession(),
        saver: FakeDocumentSaver = FakeDocumentSaver(),
        largeFileThresholdBytes: Long = MainViewModel.LARGE_FILE_THRESHOLD_BYTES,
        logger: (String, Throwable?) -> Unit = { _, _ -> },
    ): MainViewModel {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        return MainViewModel(
            bridge = FakeBridge { "rcode-core 0.1.0" },
            sessionFactory = testSessionFactory(session),
            documentIo = io,
            documentSaver = saver,
            workDispatcher = dispatcher,
            ioDispatcher = dispatcher,
            largeFileThresholdBytes = largeFileThresholdBytes,
            logger = logger,
        )
    }
}

/** In-memory [DocumentIo] for the open and save tests; never touches Android APIs. */
internal class FakeDocumentIo : DocumentIo {
    private val documents = mutableMapOf<DocumentKey, ByteArray>()
    private val names = mutableMapOf<DocumentKey, String>()
    private val paths = mutableMapOf<DocumentKey, String>()
    private val writable = mutableMapOf<DocumentKey, Boolean>()

    /** [SavableDocument] per key, so tests can assert the handle handed. */
    val savables = mutableMapOf<DocumentKey, SavableDocument>()
    val released = mutableListOf<DocumentKey>()
    val adopted = mutableListOf<DocumentKey>()
    var openCount = 0
        private set
    var failure: Exception? = null

    /** URIs whose persisted read grant was dropped. */
    val withoutGrant = mutableSetOf<DocumentKey>()

    /** Optional per-key fixed probe result for external-change tests. */
    val probeResults = mutableMapOf<DocumentKey, DocumentProbeResult>()

    /** When true, [probe] compares [documents] against the baseline like a real file. */
    var modelExternalChanges = false

    /** Provider mtime per key for baseline tests. */
    val modifiedMillis = mutableMapOf<DocumentKey, Long>()

    /** Thrown by [probe] when set. */
    var probeFailure: Throwable? = null

    var probeCount = 0
        private set

    /** Grant source passed to the last [probe] call. */
    var lastProbeSource: GrantSource? = null
        private set

    /** When set, [open] suspends until it completes (re-entrancy and cancellation tests). */
    var gate: CompletableDeferred<Unit>? = null

    /** When set, [probe] suspends until it completes (merge/expiry tests). */
    var probeGate: CompletableDeferred<Unit>? = null

    fun add(
        key: DocumentKey,
        text: String,
        displayName: String = key.uri.substringAfterLast('/'),
        canWrite: Boolean = true,
        path: String = key.uri,
    ) {
        addBytes(key, text.encodeToByteArray(), displayName = displayName, canWrite = canWrite, path = path)
    }

    fun addBytes(
        key: DocumentKey,
        bytes: ByteArray,
        displayName: String = key.uri.substringAfterLast('/'),
        canWrite: Boolean = true,
        path: String = key.uri,
    ) {
        documents[key] = bytes
        names[key] = displayName
        paths[key] = path
        writable[key] = canWrite
        savables[key] = FakeSavableDocument(key.uri, canWrite)
    }

    /** Registers a `ACTION_CREATE_DOCUMENT` result: no contents, writable by default. */
    fun addCreated(
        key: DocumentKey,
        displayName: String = key.uri.substringAfterLast('/'),
        canWrite: Boolean = true,
    ) {
        names[key] = displayName
        paths[key] = key.uri
        writable[key] = canWrite
        savables[key] = FakeSavableDocument(key.uri, canWrite)
    }

    override suspend fun open(key: DocumentKey): ReadDocument {
        openCount += 1
        gate?.await()
        failure?.let { throw it }
        val bytes = documents[key] ?: throw DocumentReadException.NotFound(key.uri)
        return ReadDocument(
            key = key,
            displayName = names.getValue(key),
            path = paths.getValue(key),
            bytes = bytes,
            canWrite = writable.getValue(key),
            savable = savables.getValue(key),
            baseline = DocumentBaseline.fromBytes(bytes, modifiedMillis[key]),
        )
    }

    override suspend fun probe(
        key: DocumentKey,
        source: GrantSource,
        baseline: DocumentBaseline?,
    ): DocumentProbeResult {
        probeCount += 1
        lastProbeSource = source
        probeGate?.await()
        probeFailure?.let { throw it }
        probeResults[key]?.let { return it }
        if (!modelExternalChanges) return DocumentProbeResult.Unchanged
        if (baseline == null) return DocumentProbeResult.NoBaseline
        val bytes = documents[key] ?: return DocumentProbeResult.Failed(DocumentProbeFailure.NotFound)
        val metadata = DocumentMetadata(bytes.size.toLong(), modifiedMillis[key])
        val decision = ExternalChangePolicy.compareMetadata(baseline, metadata)
        return when (decision) {
            ExternalChangeDecision.NoBaseline -> DocumentProbeResult.NoBaseline
            ExternalChangeDecision.Unchanged -> DocumentProbeResult.Unchanged
            is ExternalChangeDecision.Changed -> DocumentProbeResult.Changed(decision.fingerprint)
            ExternalChangeDecision.NeedsHeadHash -> {
                val head = DocumentBaseline.sha256Hex(bytes, minOf(bytes.size, DocumentBaseline.HEAD_BYTES))
                when (val hashDecision = ExternalChangePolicy.compareHeadHash(baseline, metadata, head)) {
                    is ExternalChangeDecision.Changed -> DocumentProbeResult.Changed(hashDecision.fingerprint)
                    ExternalChangeDecision.Unchanged -> DocumentProbeResult.Unchanged
                    ExternalChangeDecision.NoBaseline -> DocumentProbeResult.NoBaseline
                    ExternalChangeDecision.NeedsHeadHash -> DocumentProbeResult.Unchanged
                }
            }
        }
    }

    override suspend fun metadata(
        key: DocumentKey,
        source: GrantSource,
    ): DocumentMetadata? = DocumentMetadata(documents[key]?.size?.toLong(), modifiedMillis[key])

    override suspend fun adopt(key: DocumentKey): WritableDocument {
        adopted += key
        failure?.let { throw it }
        return WritableDocument(
            key = key,
            displayName = names.getValue(key),
            path = paths.getValue(key),
            canWrite = writable.getValue(key),
            savable = savables.getValue(key),
        )
    }

    override suspend fun release(key: DocumentKey) {
        released += key
    }

    override suspend fun holdsReadGrant(key: DocumentKey): Boolean = key !in withoutGrant
}

/** Records the bytes of every save and replays a configured failure. */
internal class FakeDocumentSaver : DocumentSaver {
    /** Bytes written to each document, keyed by handle; the last save wins. */
    val written = mutableMapOf<SavableDocument, ByteArray>()
    var saveCount = 0
        private set

    /** Returned by [save] instead of [SaveResult.Success] when set. */
    var failure: SaveResult.Failure? = null

    /** Returns [SaveResult.ExternalChanged] once on the next save when `true`. */
    var externalChangedOnce: Boolean = false

    /** Thrown by [save] instead of returning a result when set. */
    var error: Throwable? = null

    /** When set, [save] suspends until it completes (concurrency tests). */
    var gate: CompletableDeferred<Unit>? = null

    override suspend fun save(
        document: SavableDocument,
        bytes: ByteArray,
    ): SaveResult = save(document, bytes, expectedBaseline = null)

    /** Last expected baseline passed to the three-argument save overload. */
    var lastExpectedBaseline: DocumentBaseline? = null
        private set

    override suspend fun save(
        document: SavableDocument,
        bytes: ByteArray,
        expectedBaseline: DocumentBaseline?,
    ): SaveResult {
        saveCount += 1
        lastExpectedBaseline = expectedBaseline
        gate?.await()
        error?.let { throw it }
        if (externalChangedOnce) {
            externalChangedOnce = false
            return SaveResult.ExternalChanged
        }
        written[document] = bytes
        return failure ?: SaveResult.Success
    }
}

internal class FakeSavableDocument(
    override val description: String,
    private val writable: Boolean,
) : SavableDocument {
    override fun openRead(): InputStream = ByteArrayInputStream(ByteArray(0))

    override fun openWrite(): OutputStream {
        check(writable) { "$description is read-only" }
        return OutputStream.nullOutputStream()
    }
}
