package com.hbcao.rcode.state

import com.hbcao.rcode.editor.EditorSessionApi
import com.hbcao.rcode.editor.SyntaxLanguage
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Schedules syntax highlighting for one [EditorSessionApi] (T-0020 Q-T20-4).
 *
 * The Rust session is `Send + !Sync`, so exactly one worker coroutine calls
 * [EditorSessionApi.refreshHighlight], on a single-threaded dispatcher the caller
 * provides ([MainViewModel] passes `workDispatcher.limitedParallelism(1)`). Requests
 * are conflated ("latest wins"), so a burst of edits cannot queue up several parses.
 *
 * Triggers:
 * - a document opens or its language hint changes: an immediate refresh;
 * - the document version changes: a debounced refresh ([debounceMillis]), with a
 *   hard upper bound ([maxDelayMillis]) so continuous typing still updates colours;
 * - scrolling, caret and selection moves never trigger anything.
 *
 * The worker only calls the session; it publishes through [onHighlighted] when a
 * pass completed for the version it started from. Results of a stale generation
 * (document or language changed meanwhile) are dropped. Failures are logged and
 * retried a bounded number of times, and never reach the UI: editing, opening and
 * saving are unaffected (ADR-0004 §7).
 *
 * Tests drive it with `kotlinx-coroutines-test`; production owns it from
 * [MainViewModel] and cancels it in `onCleared`.
 */
internal class SyntaxHighlightController(
    private val session: EditorSessionApi,
    private val scope: CoroutineScope,
    /** Single-threaded background dispatcher for the Rust parse. */
    private val workerDispatcher: CoroutineDispatcher,
    private val logger: (String, Throwable?) -> Unit = { _, _ -> },
    /** Called with the completed document version; the view redraws its runs. */
    private val onHighlighted: (Long) -> Unit = {},
    private val debounceMillis: Long = DEFAULT_DEBOUNCE_MILLIS,
    private val maxDelayMillis: Long = DEFAULT_MAX_DELAY_MILLIS,
) {
    /** Conflated: many edits while a parse runs collapse into one more pass. */
    private val requests = Channel<Unit>(Channel.CONFLATED)

    private var debounceJob: Job? = null
    private var retryJob: Job? = null

    /** Invalidates in-flight results when the document or the language changes. */
    @Volatile
    private var generation: Long = 0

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
                refreshOnce()
            }
        }

    /**
     * A new document is current: selects the language from [fileName] and refreshes
     * immediately. Drops pending work and in-flight results of the previous document.
     */
    fun onDocumentOpened(fileName: String?) {
        generation += 1
        debounceJob?.cancel()
        debounceJob = null
        pendingSinceNanos = 0
        retryJob?.cancel()
        retryJob = null
        retriedVersion = -1
        retryCount = 0
        lastPublishedVersion = 0
        currentLanguage = session.setLanguageHint(fileName)
        logger("highlight: language=${currentLanguage ?: "none"} for $fileName", null)
        requestNow()
    }

    /** The document's file name changed (save-as): only a language change refreshes. */
    fun onFileNameChanged(fileName: String?) {
        val language = session.setLanguageHint(fileName)
        if (language == currentLanguage) return
        generation += 1
        debounceJob?.cancel()
        debounceJob = null
        pendingSinceNanos = 0
        retryJob?.cancel()
        retryJob = null
        retriedVersion = -1
        retryCount = 0
        lastPublishedVersion = 0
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
        debounceJob?.cancel()
        debounceJob = null
        retryJob?.cancel()
        retryJob = null
        requests.close()
        workerJob.cancel()
    }

    private fun requestNow() {
        if (currentLanguage == null) return
        pendingSinceNanos = 0
        debounceJob?.cancel()
        debounceJob = null
        requests.trySend(Unit)
    }

    /**
     * One parse on the worker.
     *
     * The generation captured before the call is compared afterwards: a document or
     * language change during a long parse makes the result meaningless for the
     * current view, so it is dropped. A pass that is `complete == false` because the
     * text moved on needs no retry (the edit scheduled one); a failed pass for the
     * same version is retried a bounded number of times.
     */
    private suspend fun refreshOnce() {
        if (currentLanguage == null) return
        val capturedGeneration = generation
        val result =
            try {
                session.refreshHighlight()
            } catch (error: Exception) {
                logger("highlight: refresh failed", error)
                scheduleRetry(capturedGeneration, version = -1)
                return
            }
        if (capturedGeneration != generation) return
        if (result.complete && result.version == session.version()) {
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
        val currentVersion = session.version()
        if (currentVersion != result.version) {
            // The text changed while parsing; the edit already scheduled the next pass.
            return
        }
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

        const val NANOS_PER_MILLI = 1_000_000L
    }
}
