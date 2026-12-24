package com.hbcao.rcode.state

import com.hbcao.rcode.editor.DocumentFormat
import com.hbcao.rcode.editor.EditorSessionApi
import com.hbcao.rcode.editor.EncodedDocument
import com.hbcao.rcode.editor.FakeEditorSession
import com.hbcao.rcode.editor.LineEnding
import com.hbcao.rcode.platform.document.DocumentBaseline
import com.hbcao.rcode.platform.document.DocumentKey
import com.hbcao.rcode.platform.draft.DraftMetadata
import com.hbcao.rcode.platform.draft.DraftRecord
import com.hbcao.rcode.platform.draft.DraftStore
import com.hbcao.rcode.platform.draft.DraftWriteResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for the debounce/interval policy of [DraftAutosaveController] (V1, V4,
 * V5). Virtual time comes from the test scheduler; a recording store stands in for
 * the real file I/O.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DraftAutosaveControllerTest {
    private val tabId = TAB_ID

    private fun controller(
        store: DraftStore,
        session: EditorSessionApi = FakeEditorSession(),
        scope: TestScope,
        logger: (String, Throwable?) -> Unit = { _, _ -> },
    ): DraftAutosaveController {
        val dispatcher = StandardTestDispatcher(scope.testScheduler)
        return DraftAutosaveController(
            store = store,
            session = session,
            scope = scope,
            workDispatcher = dispatcher,
            ioDispatcher = dispatcher,
            clock = { scope.testScheduler.currentTime },
            logger = logger,
        )
    }

    private fun DraftAutosaveController.report(
        version: Long,
        tabId: Long = TAB_ID,
        documentKey: DocumentKey? = KEY,
        path: String? = "content://test/a.txt",
        displayName: String = "a.txt",
        format: DocumentFormat = FORMAT,
        baseline: DocumentBaseline? = null,
    ) {
        onVersionChanged(
            version = version,
            tabId = tabId,
            documentKey = documentKey,
            format = format,
            path = path,
            displayName = displayName,
            baseline = baseline,
        )
    }

    private fun RecordingDraftStore.singlePayload(): String =
        records
            .single()
            .payload
            .toString(Charsets.UTF_8)

    private fun RecordingDraftStore.firstPayload(): String =
        records
            .first()
            .payload
            .toString(Charsets.UTF_8)

    private fun RecordingDraftStore.lastPayload(): String =
        records
            .last()
            .payload
            .toString(Charsets.UTF_8)

    @Test
    fun `successive edits within the debounce write once with the newest version`() =
        runTest {
            val store = RecordingDraftStore()
            val session = FakeEditorSession()
            val controller = controller(store, session, this)

            session.insertText("a")
            controller.report(session.version())
            advanceTimeBy(1_000)
            session.insertText("b")
            controller.report(session.version())
            advanceTimeBy(1_000)
            assertTrue("the debounce must not have elapsed yet", store.records.isEmpty())

            advanceTimeBy(500)
            advanceUntilIdle()

            assertEquals(1, store.records.size)
            assertEquals(session.version(), store.records.single().documentVersion)
            assertEquals("ab", store.singlePayload())
        }

    @Test
    fun `continuous typing forces a write every maximum interval`() =
        runTest {
            val store = RecordingDraftStore()
            val session = FakeEditorSession()
            val controller = controller(store, session, this)

            repeat(30) {
                session.insertText("x")
                controller.report(session.version())
                advanceTimeBy(500)
            }
            advanceUntilIdle()

            assertTrue("typing for 15 s must have produced a draft", store.records.isNotEmpty())
            assertEquals("x".repeat(30), store.firstPayload())
        }

    @Test
    fun `flushNow writes immediately without waiting for the debounce`() =
        runTest {
            val store = RecordingDraftStore()
            val session = FakeEditorSession()
            val controller = controller(store, session, this)

            session.insertText("now")
            controller.report(session.version())
            controller.flushNow()
            advanceUntilIdle()

            assertEquals(1, store.records.size)
            assertEquals("now", store.singlePayload())
        }

    @Test
    fun `onSaved deletes the draft and ignores that version afterwards`() =
        runTest {
            val store = RecordingDraftStore()
            val session = FakeEditorSession()
            val controller = controller(store, session, this)

            session.insertText("saved")
            controller.report(session.version())
            advanceUntilIdle()
            assertEquals(1, store.records.size)

            controller.onSaved(tabId, session.version())
            advanceUntilIdle()

            assertTrue(store.deleted.contains(tabId))

            controller.report(session.version())
            advanceUntilIdle()
            assertEquals("an unchanged version must not be rewritten", 0, store.records.size)
        }

    @Test
    fun `a newer version after a save is written again`() =
        runTest {
            val store = RecordingDraftStore()
            val session = FakeEditorSession()
            val controller = controller(store, session, this)

            session.insertText("saved")
            val savedVersion = session.version()
            controller.report(savedVersion)
            advanceUntilIdle()
            controller.onSaved(tabId, savedVersion)

            session.insertText("more")
            controller.report(session.version())
            advanceUntilIdle()

            assertEquals(1, store.records.size)
            assertEquals("savedmore", store.lastPayload())
        }

    @Test
    fun `onDiscarded cancels the pending write and removes the draft`() =
        runTest {
            val store = RecordingDraftStore()
            val session = FakeEditorSession()
            val controller = controller(store, session, this)

            session.insertText("discard")
            controller.report(session.version())
            controller.onDiscarded(tabId)
            advanceUntilIdle()

            assertTrue(store.records.isEmpty())
            assertTrue(store.deleted.contains(tabId))
            assertNull(store.read(tabId))
        }

    @Test
    fun `each tab writes its own draft file`() =
        runTest {
            val store = RecordingDraftStore()
            val first = FakeEditorSession()
            val second = FakeEditorSession()
            // Each tab owns its controller; a controller encodes its own session.
            val firstController = controller(store, first, this)
            val secondController = controller(store, second, this)

            first.insertText("first")
            firstController.report(first.version(), tabId = 1L)
            advanceUntilIdle()
            second.insertText("second")
            secondController.report(second.version(), tabId = 2L)
            advanceUntilIdle()

            assertEquals(listOf(1L, 2L), store.records.map { it.tabId })
            assertEquals("first", store.read(1L)?.payload?.toString(Charsets.UTF_8))
            assertEquals("second", store.read(2L)?.payload?.toString(Charsets.UTF_8))
        }

    @Test
    fun `pausing keeps the latest version and resumes the write`() =
        runTest {
            val store = RecordingDraftStore()
            val session = FakeEditorSession()
            val controller = controller(store, session, this)

            controller.pause()
            session.insertText("paused")
            controller.report(session.version())
            advanceUntilIdle()
            assertTrue(store.records.isEmpty())

            controller.resume()
            advanceUntilIdle()

            assertEquals(1, store.records.size)
            assertEquals("paused", store.singlePayload())
        }

    @Test
    fun `flushNow does nothing while paused`() =
        runTest {
            val store = RecordingDraftStore()
            val session = FakeEditorSession()
            val controller = controller(store, session, this)

            controller.pause()
            session.insertText("paused")
            controller.report(session.version())
            controller.flushNow()
            advanceUntilIdle()

            assertTrue(store.records.isEmpty())
        }

    @Test
    fun `an encode failure is logged and leaves the draft untouched`() =
        runTest {
            val store = RecordingDraftStore()
            val logs = mutableListOf<Pair<String, Throwable?>>()
            val session =
                object : EditorSessionApi by FakeEditorSession("text") {
                    override fun encode(format: DocumentFormat): EncodedDocument = throw IllegalStateException("encode boom")
                }
            val controller = controller(store, session, this) { message, error -> logs += message to error }

            controller.report(2)
            advanceUntilIdle()

            assertTrue(store.records.isEmpty())
            assertTrue(logs.any { (_, error) -> error is IllegalStateException })
        }

    @Test
    fun `a write failure is logged, retried once and never crashes`() =
        runTest {
            val store = RecordingDraftStore()
            store.nextResult = { DraftWriteResult.Failure(IllegalStateException("disk full")) }
            val logs = mutableListOf<Pair<String, Throwable?>>()
            val controller = controller(store, FakeEditorSession("text"), this) { message, error -> logs += message to error }

            controller.report(2)
            advanceUntilIdle()

            assertEquals("one attempt plus one retry", 2, store.records.size)
            assertTrue(logs.isNotEmpty())
        }

    @Test
    fun `baseline fields are stored in the draft`() =
        runTest {
            val store = RecordingDraftStore()
            val session = FakeEditorSession()
            val controller = controller(store, session, this)
            val baseline = DocumentBaseline.fromBytes("alpha".toByteArray(), 77L)

            session.insertText("alpha")
            controller.report(session.version(), baseline = baseline)
            advanceUntilIdle()

            val record = store.records.single()
            assertEquals(baseline.size, record.externalSize)
            assertEquals(baseline.lastModifiedMillis, record.externalMtimeMillis)
            assertEquals(baseline.headSha256, record.externalHash)
        }

    @Test
    fun `same version with a new baseline is rewritten`() =
        runTest {
            val store = RecordingDraftStore()
            val session = FakeEditorSession()
            val controller = controller(store, session, this)
            val first = DocumentBaseline.fromBytes("one".toByteArray(), 1L)
            val second = DocumentBaseline.fromBytes("two".toByteArray(), 2L)

            session.insertText("x")
            controller.report(session.version(), baseline = first)
            advanceUntilIdle()
            assertEquals(1, store.records.size)

            controller.report(session.version(), baseline = second)
            advanceUntilIdle()

            assertEquals(2, store.records.size)
            val last = store.records.last()
            assertEquals(session.version(), last.documentVersion)
            assertEquals(second.size, last.externalSize)
            assertEquals(second.headSha256, last.externalHash)
        }

    @Test
    fun `onDiscarded waits for an in-flight write and leaves no stale draft`() =
        runTest {
            val store = RecordingDraftStore()
            val gate = CompletableDeferred<Unit>()
            store.writeGate = gate
            val session = FakeEditorSession()
            val controller = controller(store, session, this)

            session.insertText("old")
            controller.report(session.version())
            advanceTimeBy(1_500)
            assertTrue("the write should be blocked on the gate", store.records.isEmpty())

            val discard = launch { controller.onDiscarded(TAB_ID) }
            gate.complete(Unit)
            advanceUntilIdle()
            discard.join()

            assertTrue(store.deleted.contains(TAB_ID))
            assertTrue(store.records.isEmpty())
            assertNull(store.read(TAB_ID))
        }

    @Test
    fun `refreshDraftMetadata rewrites the same version with a new baseline`() =
        runTest {
            val store = RecordingDraftStore()
            val session = FakeEditorSession()
            val controller = controller(store, session, this)
            val first = DocumentBaseline.fromBytes("one".toByteArray(), 1L)
            val second = DocumentBaseline.fromBytes("two".toByteArray(), 2L)

            session.insertText("x")
            controller.report(session.version(), baseline = first)
            advanceUntilIdle()
            assertEquals(1, store.records.size)

            controller.refreshDraftMetadata(
                tabId = TAB_ID,
                documentKey = KEY,
                format = FORMAT,
                path = "content://test/a.txt",
                displayName = "a.txt",
                baseline = second,
            )
            advanceUntilIdle()

            assertEquals(2, store.records.size)
            val last = store.records.last()
            assertEquals(session.version(), last.documentVersion)
            assertEquals(second.size, last.externalSize)
            assertEquals(second.headSha256, last.externalHash)
        }

    @Test
    fun `an older pending version is not written after a newer one`() =
        runTest {
            val store = RecordingDraftStore()
            val session = FakeEditorSession()
            val controller = controller(store, session, this)

            session.insertText("a")
            controller.report(session.version())
            session.insertText("b")
            controller.report(session.version())
            advanceUntilIdle()

            assertEquals(1, store.records.size)
            assertEquals(session.version(), store.records.single().documentVersion)
        }

    private companion object {
        const val TAB_ID = 1L
        val KEY = DocumentKey("content://test/a.txt")
        val FORMAT = DocumentFormat(bom = false, lineEnding = LineEnding.LF)
    }
}

/** Records calls; never touches the filesystem. */
internal class RecordingDraftStore : DraftStore {
    val records = mutableListOf<DraftRecord>()
    val deleted = mutableListOf<Long>()

    /** Overrides the write outcome when set. */
    var nextResult: ((DraftRecord) -> DraftWriteResult)? = null

    /** When set, [write] suspends until it completes (race tests). */
    var writeGate: CompletableDeferred<Unit>? = null

    override suspend fun write(record: DraftRecord): DraftWriteResult {
        writeGate?.await()
        records += record
        return nextResult?.invoke(record) ?: DraftWriteResult.Written(record.documentVersion)
    }

    override suspend fun read(tabId: Long): DraftRecord? = records.lastOrNull { it.tabId == tabId }

    override suspend fun list(): List<DraftMetadata> =
        records.map {
            DraftMetadata(
                tabId = it.tabId,
                documentKey = it.documentKey,
                path = it.path,
                displayName = it.displayName,
                documentVersion = it.documentVersion,
                savedAtMillis = it.savedAtMillis,
                format = it.format,
                externalSize = it.externalSize,
                externalMtimeMillis = it.externalMtimeMillis,
                externalHash = it.externalHash,
            )
        }

    override suspend fun delete(tabId: Long) {
        deleted += tabId
        records.removeAll { it.tabId == tabId }
    }

    override suspend fun deleteExpired(nowMillis: Long) = Unit
}
