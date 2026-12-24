package com.hbcao.rcode.state

import com.hbcao.rcode.platform.document.DocumentFingerprint

/**
 * A dirty tab whose file changed externally and waits for the user's decision.
 *
 * The dialog is modal and only shown for the active tab. Dismissing it records
 * [fingerprint] as dismissed so the same external state does not pop up again until
 * the user presses Save (Q-T51-4).
 *
 * @property tabId tab that owns the conflict.
 * @property displayName file name shown in the dialog title/message.
 * @property fingerprint external state observed when the conflict was detected.
 */
data class ExternalConflict(
    val tabId: Long,
    val displayName: String,
    val fingerprint: DocumentFingerprint,
)

/** One-shot user-facing notice for probe/reload failures (Q-T51-5). */
sealed interface ExternalChangeNotice {
    /** The provider could not be queried; no document state changed. */
    data object ProbeFailed : ExternalChangeNotice

    /** The backing file was deleted externally; the tab becomes dirty so it can be saved elsewhere. */
    data object FileDeleted : ExternalChangeNotice

    /** Reloading the externally changed file failed; local text was kept. */
    data object ReloadFailed : ExternalChangeNotice

    /** Saving stopped because the pre-save probe failed (Q-T51-5). */
    data object SaveBlocked : ExternalChangeNotice
}

/** The acting answer to an [ExternalConflict]. */
enum class ExternalConflictAction {
    Cancel,
    Reload,
    Diff,
    Overwrite,
}
