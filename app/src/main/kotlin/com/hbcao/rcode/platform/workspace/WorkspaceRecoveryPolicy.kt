package com.hbcao.rcode.platform.workspace

/** Outcome of restoring the persisted workspace at startup. */
internal sealed interface WorkspaceRestoreOutcome {
    /** Nothing was stored or the stored record was invalid. */
    data object None : WorkspaceRestoreOutcome

    /** The stored workspace is usable; [state] carries the verified access level. */
    data class Active(
        val state: WorkspaceState,
    ) : WorkspaceRestoreOutcome

    /** The stored workspace is kept but cannot be used until it is selected again. */
    data class Unavailable(
        val state: WorkspaceState,
        val failure: WorkspaceFailure,
    ) : WorkspaceRestoreOutcome
}

/**
 * Pure startup decision for the stored workspace.
 *
 * A missing tree grant or a root that cannot be listed keeps the stored state (so the
 * user can pick it again and open tabs/drafts are untouched) but marks it unavailable;
 * it never clears the workspace or crashes. An unverifiable grant snapshot keeps the
 * stored access level rather than downgrading it.
 */
internal object WorkspaceRecoveryPolicy {
    fun decide(
        stored: WorkspaceState?,
        grant: TreeGrant?,
        root: RootCheck?,
    ): WorkspaceRestoreOutcome {
        if (stored == null) return WorkspaceRestoreOutcome.None
        if (grant == TreeGrant.UNAVAILABLE) {
            return WorkspaceRestoreOutcome.Unavailable(
                state = stored.copy(canWrite = false),
                failure = WorkspaceFailure.PermissionDenied,
            )
        }
        val rootFailure = root?.failure
        if (rootFailure != null) {
            return WorkspaceRestoreOutcome.Unavailable(
                state = stored.copy(canWrite = false),
                failure = rootFailure,
            )
        }
        val canWrite = grant?.canWrite ?: stored.canWrite
        return WorkspaceRestoreOutcome.Active(stored.copy(canWrite = canWrite))
    }
}
