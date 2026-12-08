package com.hbcao.rcode.state

import com.hbcao.rcode.editor.EditorSessionApi
import com.hbcao.rcode.editor.SyntaxLanguage
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * Schedules syntax highlighting for the **active** editing session (T-0020,
 * ADR-0005 §4).
 *
 * The Rust session is `Send + !Sync`, so exactly one worker coroutine calls
 * [EditorSessionApi.refreshHighlight], on a single-threaded dispatcher the caller
 * provides ([MainViewModel] passes `workDispatcher.limitedParallelism(1)`). Requests
 * are conflated ("latest wins"), so a burst of edits cannot queue up several parses.
 *
 * ## Tab switches
 *
 * [onDocumentOpened] with a different session cancels the old pass
 * ([EditorSessionApi.cancelHighlight]) and queues [EditorSessionApi.releaseHighlight]
 * **on the worker**, so it runs after the cancelled pass returned and never on the UI
 * thread. Documents up to [SMALL_DOCUMENT_KEEP_CACHE_BYTES] keep their span cache
 * (`keepSpanCache = true`); larger ones drop it. Closing a tab uses
 * [onDocumentClosed], which always drops the cache.
 *
 * Triggers:
 * - a document opens or its language hint changes: an immediate refresh;
 * - the document version changes: a debounced refresh ([debounceMillis]), with a
 *   hard upper bound ([maxDelayMillis]) so continuous typing still updates colours;
 * - scrolling, caret and selection moves never trigger anything.
 *
 * The worker publishes through [onHighlighted] when a pass completed for the version
 * it started from. Results of a stale generation (document, language or tab changed)
 * are dropped. Failures are logged and retried a bounded number of times and never
 * reach the UI: editing, opening and saving are unaffected (ADR-0004 §7).
 */
internal class SyntaxHighlightController(
    session: EditorSessionApi,
    private val scope: CoroutineScope,
    /** Single-threaded background dispatcher for the Rust parse. */
    private val workerDispatcher: CoroutineDispatcher,
    private val logger: (String, Throwable?) -> Unit = { _, _ -> },
    /** Called with the completed document version; the view redraws its runs. */
    private val onHighlighted: (Long) -> Unit = {},
    /** Called on the worker after a closed tab's session was released; closes it. */
    private val onSessionClosed: (EditorSessionApi) -> Unit = {},
    private val debounceMillis: Long = DEFAULT_DEBOUNCE_MILLIS,
    private val maxDelayMillis: Long = DEFAULT_MAX_DELAY_MILLIS,
) {
    private class SessionRelease(
        val session: EditorSessionApi,
        val keepSpanCache: Boolean,
        /** `true` when the tab is gone and the session can be closed after release. */
        val close: Boolean,
    )

    /** Conflated: many edits while a parse runs collapse into one more pass. */
    private val requests = Channel<Unit>(Channel.CONFLATED)

    /** Releases queued by the main thread; drained by the worker before each pass. */
    private val releases = ConcurrentLinkedQueue<SessionRelease>()

    private var debounceJob: Job? = null
    private var retryJob: Job? = null

    /** Invalidates in-flight results when the document, the language or the tab changes. */
    @Volatile
    private var generation: Long = 0

    /** `null` means no active document (all tabs closed or the ViewModel is cleared). */
    @Volatile
    private var session: EditorSessionApi? = session

    /** `null` means plain text: no parse is ever requested. */
    @Volatile
    internal var currentLanguage: SyntaxLanguage? = null
        private set

    /** First version of the current debounce window (real time, nano seconds). */
    private var pendingSinceNanos: Long = 0

    /** Version whose failure was retried last, and how many times. */
    private var retriedVersion: Long = -1
    private var retryCount: Int = 0

    private var lastPublishedVersion: Long = 0

    private val workerJob: Job =
        scope.launch(workerDispatcher) {
            for (ignored in requests) {
                drainReleases()
                refreshOnce()
            }
            drainReleases()
        }

    /**
     * A new document is current: binds to [newSession], selects the language from
     * [fileName] and refreshes immediately.
     *
     * The previous session (if different) is cancelled now and released on the
     * worker after its cancelled pass exits; small documents keep their span cache
     * (ADR-0005 §4). [closePrevious] is `true` when the old session is being discarded
     * (the pristine tab was reused for a file); it is `false` for a tab switch, where
     * the old tab stays open.
     */
    fun onDocumentOpened(
        newSession: EditorSessionApi,
        fileName: String?,
        closePrevious: Boolean = false,
    ) {
        val previous = session
        generation += 1
        cancelTimers()
        resetRetryState()
        if (previous !== null && previous !== newSession) {
            previous.cancelHighlight()
            releases.add(
                SessionRelease(
                    session = previous,
                    keepSpanCache = previous.byteLength() <= SMALL_DOCUMENT_KEEP_CACHE_BYTES,
                    close = closePrevious,
                ),
            )
        }
        session = newSession
        currentLanguage = newSession.setLanguageHint(fileName)
        logger("highlight: language=${currentLanguage ?: "none"} for $fileName", null)
        requestNow()
    }

    /**
     * M1-compatible overload: the current session's document was opened or replaced.
     *
     * Only the language hint and the caches change; `open` on the same session has
     * already reset the Rust syntax state.
     */
    fun onDocumentOpened(fileName: String?) {
        val current = session ?: return
        generation += 1
        cancelTimers()
        resetRetryState()
        currentLanguage = current.setLanguageHint(fileName)
        logger("highlight: language=${currentLanguage ?: "none"} for $fileName", null)
        requestNow()
    }

    /**
     * Releases [closed] after its tab is gone; its cache and incremental tree are
     * always dropped and no further pass runs for it (ADR-0005 §4).
     */
    fun onDocumentClosed(closed: EditorSessionApi) {
        generation += 1
        cancelTimers()
        resetRetryState()
        if (session === closed) {
            session = null
            currentLanguage = null
        }
        closed.cancelHighlight()
        releases.add(SessionRelease(session = closed, keepSpanCache = false, close = true))
        // Wake the worker even for plain text, so the release really runs.
        requests.trySend(Unit)
    }

    /** The document's file name changed (save-as): only a language change refreshes. */
    fun onFileNameChanged(fileName: String?) {
        val current = session ?: return
        val language = current.setLanguageHint(fileName)
        if (language == currentLanguage) return
        generation += 1
        cancelTimers()
        resetRetryState()
        currentLanguage = language
        logger("highlight: language=${language ?: "none"} for $fileName", null)
        requestNow()
    }

    /**
     * The document text changed to [version]: schedule one debounced refresh.
     *
     * Nothing is scheduled while the document is plain text (`null` language), and a
     * version already covered by a completed pass is ignored.
     */
    fun onVersionChanged(version: Long) {
        if (currentLanguage == null) return
        if (version == lastPublishedVersion) return
        if (pendingSinceNanos == 0L) pendingSinceNanos = System.nanoTime()
        debounceJob?.cancel()
        val elapsedMillis = (System.nanoTime() - pendingSinceNanos) / NANOS_PER_MILLI
        val remaining = (maxDelayMillis - elapsedMillis).coerceAtLeast(0)
        val wait = minOf(debounceMillis, remaining)
        debounceJob =
            scope.launch {
                delay(wait)
                pendingSinceNanos = 0
                debounceJob = null
                requests.trySend(Unit)
            }
    }

    /** Stops the worker and drops every pending request; called from `onCleared`. */
    fun cancel() {
        generation += 1
        cancelTimers()
        resetRetryState()
        session?.cancelHighlight()
        session = null
        requests.close()
        workerJob.cancel()
    }

    private fun cancelTimers() {
        debounceJob?.cancel()
        debounceJob = null
        pendingSinceNanos = 0
        retryJob?.cancel()
        retryJob = null
    }

    private fun resetRetryState() {
        retriedVersion = -1
        retryCount = 0
        lastPublishedVersion = 0
    }

    private fun requestNow() {
        if (currentLanguage == null && releases.isEmpty()) return
        pendingSinceNanos = 0
        debounceJob?.cancel()
        debounceJob = null
        requests.trySend(Unit)
    }

    /** Runs the releases queued before this pass, oldest first (worker thread only). */
    private fun drainReleases() {
        while (true) {
            val release = releases.poll() ?: return
            try {
                release.session.releaseHighlight(release.keepSpanCache)
            } catch (error: Exception) {
                logger("highlight: releasing a session failed", error)
            }
            if (release.close) {
                try {
                    onSessionClosed(release.session)
                } catch (error: Exception) {
                    logger("highlight: closing a session failed", error)
                }
            }
        }
    }

    /**
     * One parse on the worker.
     *
     * The generation captured before the call is compared afterwards: a document,
     * language or tab change during a long parse makes the result meaningless for the
     * current view, so it is dropped. A pass that is `complete == false` because the
     * text moved on needs no retry (the edit scheduled one); a cancelled pass (tab
     * switched) also needs none; a failed pass for the same version is retried a
     * bounded number of times.
     */
    private suspend fun refreshOnce() {
        val current = session ?: return
        if (currentLanguage == null) return
        val capturedGeneration = generation
        val result =
            try {
                current.refreshHighlight()
            } catch (error: Exception) {
                logger("highlight: refresh failed", error)
                scheduleRetry(capturedGeneration, version = -1)
                return
            }
        if (capturedGeneration != generation) return
        if (result.complete && result.version == current.version()) {
            lastPublishedVersion = result.version
            retryCount = 0
            retriedVersion = -1
            logger(
                "highlight: version=${result.version} spans=${result.spanCount}" +
                    " elapsed=${result.elapsedMillis}ms fallback=${result.fallbackFull}",
                null,
            )
            onHighlighted(result.version)
            return
        }
        val currentVersion = current.version()
        if (currentVersion != result.version) {
            // The text changed while parsing; the edit already scheduled the next pass.
            return
        }
        // Same version but incomplete: a failed or expired pass for this text.
        scheduleRetry(capturedGeneration, result.version)
    }

    /**
     * Retries a failed pass for the same version, at most [MAX_RETRIES] times, so a
     * persistently broken grammar cannot spin the worker.
     */
    private fun scheduleRetry(
        capturedGeneration: Long,
        version: Long,
    ) {
        if (version >= 0) {
            if (version != retriedVersion) {
                retriedVersion = version
                retryCount = 0
            }
            if (retryCount >= MAX_RETRIES) return
            retryCount += 1
        }
        retryJob?.cancel()
        retryJob =
            scope.launch {
                delay(RETRY_DELAY_MILLIS)
                if (capturedGeneration == generation) requests.trySend(Unit)
            }
    }

    private companion object {
        /** Editing debounce: a pause of this long starts a pass (Q-T20-4). */
        const val DEFAULT_DEBOUNCE_MILLIS = 120L

        /** Continuous typing still refreshes at least this often. */
        const val DEFAULT_MAX_DELAY_MILLIS = 500L

        /** Wait before retrying a failed or incomplete pass for the same version. */
        const val RETRY_DELAY_MILLIS = 500L

        /** Bound for the retry loop of a broken pass. */
        const val MAX_RETRIES = 2

        /** Documents up to this size keep their span cache across a tab switch (Q17). */
        const val SMALL_DOCUMENT_KEEP_CACHE_BYTES: Int = 1 shl 20

        const val NANOS_PER_MILLI = 1_000_000L
    }
}
