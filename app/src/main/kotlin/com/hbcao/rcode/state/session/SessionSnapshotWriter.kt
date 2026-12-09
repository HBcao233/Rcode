package com.hbcao.rcode.state.session

import com.hbcao.rcode.platform.session.SessionSnapshot
import com.hbcao.rcode.platform.session.SessionSnapshotStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Coalesced snapshot writes (T-0039).
 *
 * The tab set changes on every switch, edit, save and close, but only the newest state
 * matters. [schedule] keeps at most one writer coroutine alive: while it runs, newer
 * snapshots replace the pending one instead of queueing, so a burst of edits produces a
 * handful of writes, not one per callback. [flushNow] writes the given snapshot
 * immediately (`Activity.onStop`) and waits for the file.
 *
 * All calls happen on the main thread; the write itself runs on [ioDispatcher]. A failed
 * write is only logged: the previous snapshot stays valid.
 */
class SessionSnapshotWriter(
    private val store: SessionSnapshotStore,
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val logger: (String, Throwable?) -> Unit = { _, _ -> },
) {
    private val mutex = Mutex()
    private var pending: SessionSnapshot? = null
    private var job: Job? = null

    /** Requests a write of [snapshot]; a newer call replaces an unsaved earlier one. */
    fun schedule(snapshot: SessionSnapshot) {
        pending = snapshot
        if (job?.isActive == true) return
        job =
            scope.launch {
                mutex.withLock {
                    while (true) {
                        val target = pending ?: return@withLock
                        pending = null
                        write(target)
                    }
                }
            }
    }

    /** Writes [snapshot] now, ignoring the coalescing delay. */
    suspend fun flushNow(snapshot: SessionSnapshot) {
        pending = snapshot
        mutex.withLock {
            val target = pending ?: return
            pending = null
            write(target)
        }
    }

    private suspend fun write(snapshot: SessionSnapshot) {
        try {
            val written = withContext(ioDispatcher) { store.write(snapshot) }
            if (!written) logger("session: writing the snapshot failed", null)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger("session: writing the snapshot failed", e)
        }
    }
}
