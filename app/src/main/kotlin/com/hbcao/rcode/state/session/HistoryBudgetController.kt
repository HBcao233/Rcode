package com.hbcao.rcode.state.session

import com.hbcao.rcode.editor.HistoryTrimResult
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Outcome of one global undo-budget check (ADR-0005 §5). */
data class HistoryBudgetResult(
    /** Total history bytes after the check. */
    val totalBytes: Long,
    /** Tabs whose history was trimmed, so the UI can refresh Undo/Redo. */
    val trimmedTabIds: Set<Long>,
)

/**
 * Keeps the undo/redo histories of all tabs under one global budget.
 *
 * The per-document Rust limit (64 MiB) is still active; this controller adds the
 * cross-tab budget of [globalBudgetBytes] (default 128 MiB, ADR-0005 §5):
 *
 * 1. sum `historyBytes()` over every tab;
 * 2. while over budget, trim the background tab that was edited least recently to
 *    zero (the newest group is always kept by Rust);
 * 3. only when all background tabs have been trimmed and the total is still over
 *    budget, trim the active tab.
 *
 * Tabs that are composing IME text or running a save transaction are skipped, because
 * trimming them would drop an undo step the user is still building. Trimming never
 * changes text, version or `dirty`; it can only turn `canUndo`/`canRedo` off, so
 * [onTrimmed] lets the ViewModel refresh the bottom bar.
 *
 * Checks are debounced after edits ([scheduleCheck]) and run immediately through
 * [checkNow] on tab switch, close and open. The actual Rust calls run on
 * [workDispatcher]; the session is safe to use off the main thread.
 */
class HistoryBudgetController(
    private val scope: CoroutineScope,
    /** Background dispatcher for `history_bytes` / `trim_history_to`. */
    private val workDispatcher: CoroutineDispatcher,
    /** All tabs in display order. */
    private val sessions: () -> List<DocumentSession>,
    /** Tab the user is looking at; trimmed only as a last resort. */
    private val activeTabId: () -> Long,
    private val globalBudgetBytes: Long = DEFAULT_GLOBAL_BUDGET_BYTES,
    private val debounceMillis: Long = DEFAULT_DEBOUNCE_MILLIS,
    private val logger: (String, Throwable?) -> Unit = { _, _ -> },
    private val onTrimmed: (Set<Long>) -> Unit = {},
) {
    private var checkJob: Job? = null

    /** Schedules one debounced check; a newer edit replaces the pending one. */
    fun scheduleCheck() {
        checkJob?.cancel()
        checkJob =
            scope.launch {
                delay(debounceMillis)
                checkNow()
            }
    }

    /** Runs one check immediately (tab switch / close / open). */
    fun checkSoon() {
        checkJob?.cancel()
        checkJob = scope.launch { checkNow() }
    }

    /** Cancels a scheduled check; called when the ViewModel is cleared. */
    fun cancel() {
        checkJob?.cancel()
        checkJob = null
    }

    /**
     * Runs one budget check and returns what happened.
     *
     * Never throws: a session failing to report or trim its history is logged and
     * skipped, so one broken tab cannot break tab switching.
     */
    suspend fun checkNow(): HistoryBudgetResult =
        withContext(workDispatcher) {
            val tabs = sessions()
            val total = tabs.sumOf { historyBytesOf(it) }
            if (total <= globalBudgetBytes) {
                return@withContext HistoryBudgetResult(totalBytes = total, trimmedTabIds = emptySet())
            }
            var remaining = total
            val trimmed = mutableSetOf<Long>()
            val activeId = activeTabId()
            val background =
                tabs
                    .filter { it.tabId != activeId && !it.isBusy }
                    .sortedBy { it.lastEditedAtMillis }
            for (tab in background) {
                if (remaining <= globalBudgetBytes) break
                remaining -= trimToZero(tab, trimmed)
            }
            if (remaining > globalBudgetBytes) {
                val active = tabs.firstOrNull { it.tabId == activeId }
                if (active != null && !active.isBusy) {
                    remaining -= trimActive(active, remaining - globalBudgetBytes, trimmed)
                }
            }
            if (trimmed.isNotEmpty()) {
                logger("history: trimmed tabs=$trimmed total=$remaining", null)
                onTrimmed(trimmed.toSet())
            }
            HistoryBudgetResult(totalBytes = remaining, trimmedTabIds = trimmed.toSet())
        }

    private fun historyBytesOf(tab: DocumentSession): Long =
        try {
            tab.session.historyBytes()
        } catch (error: Exception) {
            logger("history: reading ${tab.tabId} failed", error)
            0L
        }

    /** Drops every closed group of [tab] except the newest; returns bytes freed. */
    private suspend fun trimToZero(
        tab: DocumentSession,
        trimmed: MutableSet<Long>,
    ): Long =
        tab.mutex.withLock {
            try {
                val before = tab.session.historyBytes()
                val result = tab.session.trimHistoryTo(0)
                if (result.groupsRemoved > 0) trimmed += tab.tabId
                (before - result.remainingBytes).coerceAtLeast(0)
            } catch (error: Exception) {
                logger("history: trimming tab=${tab.tabId} failed", error)
                0L
            }
        }

    /** Trims [tab] by [excess] bytes, never below its newest group. */
    private suspend fun trimActive(
        tab: DocumentSession,
        excess: Long,
        trimmed: MutableSet<Long>,
    ): Long {
        if (excess <= 0) return 0
        return tab.mutex.withLock {
            try {
                val before = tab.session.historyBytes()
                val result: HistoryTrimResult =
                    tab.session.trimHistoryTo((before - excess).coerceAtLeast(0))
                if (result.groupsRemoved > 0) trimmed += tab.tabId
                (before - result.remainingBytes).coerceAtLeast(0)
            } catch (error: Exception) {
                logger("history: trimming active tab=${tab.tabId} failed", error)
                0L
            }
        }
    }

    companion object {
        /** ADR-0005 §5: cross-tab undo budget. */
        const val DEFAULT_GLOBAL_BUDGET_BYTES: Long = 128L * 1024 * 1024

        /** ADR-0005 §5: check this long after the last edit. */
        const val DEFAULT_DEBOUNCE_MILLIS: Long = 500L
    }
}
