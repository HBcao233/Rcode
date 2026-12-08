package com.hbcao.rcode.state

/** The three answers to "close this tab with unsaved edits" (ADR-0005 §2, Q-T38-6). */
enum class CloseTabAction {
    /** Write the tab's text, then close it; a cancelled picker or a failure aborts. */
    Save,

    /** Throw the edits away and close the tab. */
    Discard,

    /** Leave the tab, its draft and the active tab untouched. */
    Cancel,
}

/**
 * One-shot request published by `MainViewModel.requestCloseTab` for a dirty tab.
 *
 * The UI shows one dialog per [id]; a repeated request for the same tab while one is
 * pending is ignored, so the state machine cannot run twice for one tab (T-0038).
 *
 * @property id distinguishes repeated requests for the UI's one-shot dialog.
 * @property tabId tab the user asked to close.
 * @property displayName name shown in the dialog.
 * @property actions the choices the dialog offers; all three by default.
 */
data class CloseRequest(
    val id: Long,
    val tabId: Long,
    val displayName: String,
    val actions: List<CloseTabAction> = CloseTabAction.entries,
)
