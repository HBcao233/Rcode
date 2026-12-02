package com.hbcao.rcode.state

import com.hbcao.rcode.platform.draft.DraftKey

/**
 * State of the automatic draft recovery that runs at startup (T-0023, A8).
 *
 * M1 restores at most one draft and never asks the user: the newest draft becomes the
 * current document in a dirty state, and the user saves or abandons it through the
 * normal entries. Multiple drafts, tabs and file-change detection are M2.
 */
sealed interface DraftRecoveryState {
    /** No draft to restore, and nothing in flight; the normal startup document is shown. */
    data object Idle : DraftRecoveryState

    /**
     * [key] is being read and handed to the Rust session. The editor keeps drawing;
     * the header shows "restoring draft" until this becomes [Idle] again.
     */
    data class Restoring(
        val key: DraftKey,
    ) : DraftRecoveryState
}

/**
 * User-facing classification of a failed automatic recovery.
 *
 * The exception itself goes to logcat only; the UI maps these variants to
 * `strings.xml` (`architecture.md` §3.5).
 */
sealed interface DraftRecoveryFailure {
    /** `DraftStore.read` returned `null`: the file vanished, failed its CRC or cannot be parsed. */
    data object Unreadable : DraftRecoveryFailure

    /** `EditorSession.open` rejected the stored payload (should not happen: it is `encode` output). */
    data object InvalidPayload : DraftRecoveryFailure

    /** Unexpected failure (I/O outside `read`, a broken session); logged with its stack trace. */
    data object Internal : DraftRecoveryFailure
}

/** One-shot result of the startup recovery; dismissed by the UI after it is shown. */
sealed interface RecoveryOutcome {
    /**
     * The draft became the current document, still unsaved.
     *
     * @property displayName title of the restored document.
     */
    data class Restored(
        val displayName: String,
    ) : RecoveryOutcome

    data class Failed(
        val failure: DraftRecoveryFailure,
    ) : RecoveryOutcome
}
