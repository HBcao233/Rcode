package com.hbcao.rcode.state.session

import com.hbcao.rcode.platform.document.DocumentKey
import com.hbcao.rcode.platform.session.SessionSnapshot
import com.hbcao.rcode.platform.session.SessionSnapshotStore
import com.hbcao.rcode.platform.session.SessionTab
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Coalescing and flush behaviour of [SessionSnapshotWriter] (T-0039). */
@OptIn(ExperimentalCoroutinesApi::class)
class SessionSnapshotWriterTest {
    private fun snapshot(
        activeTabId: Long,
        displayName: String = "a.txt",
    ): SessionSnapshot =
        SessionSnapshot(
            activeTabId = activeTabId,
            nextTabId = activeTabId + 1,
            tabs =
                listOf(
                    SessionTab(
                        tabId = activeTabId,
                        documentKey = DocumentKey("content://test/$displayName"),
                        displayName = displayName,
                        path = "content://test/$displayName",
                        dirty = false,
                    ),
                ),
        )

    @Test
    fun `snapshots queued while a write runs collapse into the newest`() =
        runTest {
            val store = GatedSnapshotStore()
            val writer = SessionSnapshotWriter(store, this, StandardTestDispatcher(testScheduler))

            val first = snapshot(1L)
            val second = snapshot(2L)
            val third = snapshot(3L)
            writer.schedule(first)
            runCurrent()
            writer.schedule(second)
            writer.schedule(third)
            store.gate!!.complete(Unit)
            advanceUntilIdle()

            assertEquals("the middle snapshot is replaced before it is written", listOf(first, third), store.written)
            assertEquals(third, store.written.last())
        }

    @Test
    fun `flushNow waits for the newest snapshot`() =
        runTest {
            val store = GatedSnapshotStore()
            store.gate = null
            val writer = SessionSnapshotWriter(store, this, StandardTestDispatcher(testScheduler))

            val target = snapshot(9L)
            writer.flushNow(target)

            assertEquals(listOf(target), store.written)
        }

    @Test
    fun `a failed write is logged and does not throw`() =
        runTest {
            val logs = mutableListOf<String>()
            val store =
                object : SessionSnapshotStore {
                    override suspend fun read(): SessionSnapshot? = null

                    override suspend fun write(snapshot: SessionSnapshot): Boolean = false
                }
            val writer =
                SessionSnapshotWriter(store, this, StandardTestDispatcher(testScheduler)) { message, _ ->
                    logs += message
                }

            writer.flushNow(snapshot(1L))

            assertTrue(logs.isNotEmpty())
        }

    private class GatedSnapshotStore : SessionSnapshotStore {
        val written = mutableListOf<SessionSnapshot>()

        /** When set, the first write suspends until it completes. */
        var gate: CompletableDeferred<Unit>? = CompletableDeferred()

        override suspend fun read(): SessionSnapshot? = null

        override suspend fun write(snapshot: SessionSnapshot): Boolean {
            gate?.await()
            written += snapshot
            return true
        }
    }
}
