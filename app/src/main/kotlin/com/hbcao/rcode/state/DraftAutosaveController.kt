package com.hbcao.rcode.state

import com.hbcao.rcode.editor.DocumentFormat
import com.hbcao.rcode.editor.EditorSessionApi
import com.hbcao.rcode.platform.draft.DraftKey
import com.hbcao.rcode.platform.draft.DraftRecord
import com.hbcao.rcode.platform.draft.DraftStore
import com.hbcao.rcode.platform.draft.DraftWriteResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Debounced draft autosave (T-0022, G4).
 *
 * The controller turns the editor's version callbacks into draft writes without
 * affecting editing: a pause of [DRAFT_DEBOUNCE_MS] after the last edit triggers a
 * write, continuous typing forces one at least every [DRAFT_MAX_INTERVAL_MS], and
 * [flushNow] writes immediately (used by `Activity.onStop`).
 *
 * The encoded bytes are produced by [EditorSessionApi.encode] on [workDispatcher]
 * and written by [DraftStore] on [ioDispatcher]; nothing here runs on the UI thread
 * beyond scheduling. The whole encode-and-write runs under [NonCancellable], so a
 * cancelled coroutine cannot leave a half-written temporary file behind.
 *
 * A failed encode or write is logged once, the previous draft stays intact, and the
 * controller retries once after the next debounce; `dirty`, the UI and the session
 * are never touched. Use [pause] / [resume] while an open or save transaction runs so
 * draft I/O never overlaps it (V5).
 *
 * All methods must be called from the same (main) thread; the write itself hops to the
 * injected dispatchers and returns to that thread.
 */
class DraftAutosaveController(
    private val store: DraftStore,
    private val session: EditorSessionApi,
    private val scope: CoroutineScope,
    private val workDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clock: () -> Long = System::currentTimeMillis,
    private val logger: (String, Throwable?) -> Unit = { _, _ -> },
) {
    private data class PendingWrite(
        val key: DraftKey,
        val version: Long,
        val format: DocumentFormat,
        val path: String?,
        val displayName: String,
        val attempt: Int = 0,
    )

    private sealed class WriteOutcome {
        class Written(
            val version: Long,
        ) : WriteOutcome()

        class Skipped(
            val version: Long,
        ) : WriteOutcome()

        class Failure(
            val cause: Throwable,
        ) : WriteOutcome()
    }

    private val writeMutex = Mutex()

    /** Highest version handed to the store per key, so unchanged text is not rewritten. */
    private val writtenVersions = mutableMapOf<DraftKey, Long>()

    private var pending: PendingWrite? = null
    private var burstStartMillis: Long? = null
    private var timer: Job? = null
    private var paused = false

    /**
     * Reports a new document version.
     *
     * @param version version from the editor callback (or `encode`).
     * @param key draft key, or `null` for "no document": nothing is written.
     * @param format BOM and line ending to encode with.
     * @param path readable location stored for the recovery UI, `null` for untitled.
     * @param displayName file name stored for the recovery UI.
     */
    fun onVersionChanged(
        version: Long,
        key: DraftKey?,
        format: DocumentFormat,
        path: String?,
        displayName: String,
    ) {
        if (key == null) {
            pending = null
            cancelTimer()
            return
        }
        val current = pending
        if (current != null && current.key == key && current.version == version) return
        if (current == null && writtenVersions[key]?.let { version <= it } == true) return

        val now = clock()
        if (current == null || current.key != key) burstStartMillis = now
        pending =
            PendingWrite(
                key = key,
                version = version,
                format = format,
                path = path,
                displayName = displayName,
            )
        if (paused) return
        restartTimer(now)
    }

    /** Writes any pending draft right away, ignoring the debounce (e.g. `onStop`). */
    fun flushNow() {
        if (paused || pending == null) return
        cancelTimer()
        scope.launch { drain() }
    }

    /** Stops scheduled writes while an open or save transaction owns the I/O (V5). */
    fun pause() {
        paused = true
        cancelTimer()
    }

    /** Resumes after [pause]; a draft that became pending meanwhile is scheduled. */
    fun resume() {
        if (!paused) return
        paused = false
        if (pending != null) restartTimer(clock())
    }

    /**
     * Discards the draft of [key] after a successful save: nothing pending for that
     * version is written and a newer version starts a new burst (V5).
     *
     * @param version version that is now on disk.
     */
    suspend fun onSaved(
        key: DraftKey,
        version: Long,
    ) {
        cancelTimer()
        if (pending?.key == key) pending = null
        writtenVersions[key] = version
        deleteDraft(key)
    }

    /** Cancels pending writes and removes the draft of [key] after the user discarded it. */
    suspend fun onDiscarded(key: DraftKey) {
        cancelTimer()
        if (pending?.key == key) pending = null
        writtenVersions.remove(key)
        deleteDraft(key)
    }

    private suspend fun deleteDraft(key: DraftKey) {
        try {
            withContext(NonCancellable + ioDispatcher) { store.delete(key) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger("draft: deleting ${key.value} failed", e)
        }
    }

    /**
     * Schedules the next write: the earlier of the debounce and the moment the
     * current typing burst reaches [DRAFT_MAX_INTERVAL_MS].
     */
    private fun restartTimer(now: Long) {
        cancelTimer()
        val burstStart = burstStartMillis ?: now
        val untilForced = (DRAFT_MAX_INTERVAL_MS - (now - burstStart)).coerceAtLeast(0)
        val wait = minOf(DRAFT_DEBOUNCE_MS, untilForced)
        timer =
            scope.launch {
                if (wait > 0) delay(wait)
                drain()
            }
    }

    private fun cancelTimer() {
        timer?.cancel()
        timer = null
    }

    /**
     * Writes the newest pending version, then loops if edits arrived meanwhile. Only
     * one drain runs at a time; [writeMutex] also serializes a [flushNow] that races a
     * debounced write.
     */
    private suspend fun drain() {
        timer = null
        writeMutex.withLock {
            if (paused) return
            while (true) {
                val target = pending ?: return
                pending = null
                if (writtenVersions[target.key]?.let { target.version <= it } == true) return

                when (val outcome = write(target)) {
                    is WriteOutcome.Written -> {
                        writtenVersions[target.key] = outcome.version
                        burstStartMillis = null
                    }
                    is WriteOutcome.Skipped -> {
                        writtenVersions[target.key] = outcome.version
                        burstStartMillis = null
                    }
                    is WriteOutcome.Failure -> {
                        logger("draft: autosaving ${target.key.value} failed", outcome.cause)
                        if (target.attempt < MAX_RETRIES) {
                            pending = target.copy(attempt = target.attempt + 1)
                            burstStartMillis = clock()
                            restartTimer(clock())
                        }
                        return
                    }
                }
                if (pending == null) return
            }
        }
    }

    /** Encodes the latest text and stores it; never throws except cancellation. */
    private suspend fun write(target: PendingWrite): WriteOutcome =
        withContext(NonCancellable) {
            val encoded =
                try {
                    // A 10 MB encode must never run on the UI thread (V7).
                    withContext(workDispatcher) { session.encode(target.format) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    return@withContext WriteOutcome.Failure(e)
                }
            val record =
                DraftRecord(
                    key = target.key,
                    path = target.path,
                    displayName = target.displayName,
                    documentVersion = encoded.version,
                    savedAtMillis = clock(),
                    format = target.format,
                    payload = encoded.bytes,
                )
            val result =
                try {
                    withContext(ioDispatcher) { store.write(record) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    return@withContext WriteOutcome.Failure(e)
                }
            when (result) {
                is DraftWriteResult.Written -> WriteOutcome.Written(record.documentVersion)
                is DraftWriteResult.Skipped -> WriteOutcome.Skipped(record.documentVersion)
                is DraftWriteResult.Failure -> WriteOutcome.Failure(result.cause)
            }
        }

    companion object {
        /** Q-T22-1: write this long after the last edit. */
        const val DRAFT_DEBOUNCE_MS = 1_500L

        /** Q-T22-1: continuous typing still saves at least this often. */
        const val DRAFT_MAX_INTERVAL_MS = 15_000L

        /** A failed write is retried once on the next debounce; then the next edit. */
        private const val MAX_RETRIES = 1
    }
}
