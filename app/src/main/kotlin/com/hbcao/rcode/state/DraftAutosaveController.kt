package com.hbcao.rcode.state

import com.hbcao.rcode.editor.DocumentFormat
import com.hbcao.rcode.editor.EditorSessionApi
import com.hbcao.rcode.platform.document.DocumentBaseline
import com.hbcao.rcode.platform.document.DocumentKey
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
 * Debounced draft autosave.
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
        val tabId: Long,
        val documentKey: DocumentKey?,
        val version: Long,
        val format: DocumentFormat,
        val path: String?,
        val displayName: String,
        val baseline: DocumentBaseline? = null,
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

        data object Discarded : WriteOutcome()
    }

    private val writeMutex = Mutex()

    /** Highest version handed to the store per tab, so unchanged text is not rewritten. */
    private val writtenVersions = mutableMapOf<Long, Long>()

    /** Baseline written with [writtenVersions], so a metadata-only change is rewritten. */
    private val writtenBaselines = mutableMapOf<Long, DocumentBaseline?>()

    private var pending: PendingWrite? = null
    private var burstStartMillis: Long? = null
    private var timer: Job? = null
    private var paused = false

    /** Bumped by save/discard so an in-flight write cannot land after the delete. */
    @Volatile
    private var discardEpoch: Long = 0L

    /**
     * Reports a new document version of [tabId].
     *
     * @param version version from the editor callback (or `encode`).
     * @param tabId identity of the tab, also the draft primary key.
     * @param documentKey SAF URI of the tab, `null` when it has no persisted document.
     * @param format BOM and line ending to encode with.
     * @param path readable location stored for the recovery UI, `null` when none.
     * @param displayName file name stored for the recovery UI.
     * @param baseline external-change baseline stored with the draft, or `null`.
     */
    fun onVersionChanged(
        version: Long,
        tabId: Long,
        documentKey: DocumentKey?,
        format: DocumentFormat,
        path: String?,
        displayName: String,
        baseline: DocumentBaseline? = null,
    ) {
        val current = pending
        if (current != null &&
            current.tabId == tabId &&
            current.version == version &&
            current.baseline == baseline
        ) {
            return
        }
        val lastVersion = writtenVersions[tabId]
        if (current == null && lastVersion != null) {
            if (version < lastVersion) return
            if (version == lastVersion && writtenBaselines[tabId] == baseline) return
        }

        val now = clock()
        if (current == null || current.tabId != tabId) burstStartMillis = now
        pending =
            PendingWrite(
                tabId = tabId,
                documentKey = documentKey,
                version = version,
                format = format,
                path = path,
                displayName = displayName,
                baseline = baseline,
            )
        if (paused) return
        restartTimer(now)
    }

    /**
     * Rewrites the draft metadata of [tabId] even when the text version is unchanged,
     * used after the tab's backing document is renamed, moved or detached.
     */
    fun refreshDraftMetadata(
        tabId: Long,
        documentKey: DocumentKey?,
        format: DocumentFormat,
        path: String?,
        displayName: String,
        baseline: DocumentBaseline? = null,
    ) {
        val version = session.version()
        writtenVersions.remove(tabId)
        writtenBaselines.remove(tabId)
        pending =
            PendingWrite(
                tabId = tabId,
                documentKey = documentKey,
                version = version,
                format = format,
                path = path,
                displayName = displayName,
                baseline = baseline,
            )
        if (!paused) restartTimer(clock())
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
     * Discards the draft of [tabId] after a successful save: nothing pending for that
     * version is written and a newer version starts a new burst (V5).
     *
     * @param version version that is now on disk.
     */
    suspend fun onSaved(
        tabId: Long,
        version: Long,
    ) {
        discardEpoch += 1
        cancelTimer()
        if (pending?.tabId == tabId) pending = null
        writtenVersions[tabId] = version
        writtenBaselines[tabId] = null
        deleteDraft(tabId)
    }

    /** Cancels pending writes and removes the draft of [tabId] after the user discarded it. */
    suspend fun onDiscarded(tabId: Long) {
        discardEpoch += 1
        cancelTimer()
        if (pending?.tabId == tabId) pending = null
        writtenVersions.remove(tabId)
        writtenBaselines.remove(tabId)
        deleteDraft(tabId)
    }

    private suspend fun deleteDraft(tabId: Long) {
        try {
            withContext(NonCancellable + ioDispatcher) {
                // Wait for an in-flight drain so the delete is the last store operation.
                writeMutex.withLock { store.delete(tabId) }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger("draft: deleting $tabId failed", e)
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
                val lastVersion = writtenVersions[target.tabId]
                if (lastVersion != null) {
                    if (target.version < lastVersion) return
                    if (target.version == lastVersion && writtenBaselines[target.tabId] == target.baseline) return
                }

                val epoch = discardEpoch
                when (val outcome = write(target, epoch)) {
                    is WriteOutcome.Written -> {
                        if (discardEpoch != epoch) return
                        writtenVersions[target.tabId] = outcome.version
                        writtenBaselines[target.tabId] = target.baseline
                        burstStartMillis = null
                    }
                    is WriteOutcome.Skipped -> {
                        if (discardEpoch != epoch) return
                        writtenVersions[target.tabId] = outcome.version
                        writtenBaselines[target.tabId] = target.baseline
                        burstStartMillis = null
                    }
                    is WriteOutcome.Failure -> {
                        if (discardEpoch != epoch) return
                        logger("draft: autosaving ${target.tabId} failed", outcome.cause)
                        if (target.attempt < MAX_RETRIES) {
                            pending = target.copy(attempt = target.attempt + 1)
                            burstStartMillis = clock()
                            restartTimer(clock())
                        }
                        return
                    }
                    WriteOutcome.Discarded -> return
                }
                if (pending == null) return
            }
        }
    }

    /** Encodes the latest text and stores it; never throws except cancellation. */
    private suspend fun write(
        target: PendingWrite,
        epoch: Long,
    ): WriteOutcome =
        withContext(NonCancellable) {
            val encoded =
                try {
                    // A 10 MB encode must never run on the UI thread.
                    withContext(workDispatcher) { session.encode(target.format) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    return@withContext WriteOutcome.Failure(e)
                }
            if (discardEpoch != epoch) return@withContext WriteOutcome.Discarded
            val record =
                DraftRecord(
                    tabId = target.tabId,
                    documentKey = target.documentKey,
                    path = target.path,
                    displayName = target.displayName,
                    documentVersion = encoded.version,
                    savedAtMillis = clock(),
                    format = target.format,
                    payload = encoded.bytes,
                    externalSize = target.baseline?.size,
                    externalMtimeMillis = target.baseline?.lastModifiedMillis,
                    externalHash = target.baseline?.headSha256,
                )
            val result =
                try {
                    withContext(ioDispatcher) { store.write(record) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    return@withContext WriteOutcome.Failure(e)
                }
            if (discardEpoch != epoch) return@withContext WriteOutcome.Discarded
            when (result) {
                is DraftWriteResult.Written -> WriteOutcome.Written(record.documentVersion)
                is DraftWriteResult.Skipped -> WriteOutcome.Skipped(record.documentVersion)
                is DraftWriteResult.Failure -> WriteOutcome.Failure(result.cause)
            }
        }

    companion object {
        /** write this long after the last edit. */
        const val DRAFT_DEBOUNCE_MS = 1_500L

        /** continuous typing still saves at least this often. */
        const val DRAFT_MAX_INTERVAL_MS = 15_000L

        /** A failed write is retried once on the next debounce; then the next edit. */
        private const val MAX_RETRIES = 1
    }
}
