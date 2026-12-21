package com.hbcao.rcode.state

import com.hbcao.rcode.platform.workspace.WorkspaceFailure
import com.hbcao.rcode.platform.workspace.WorkspaceState

/**
 * UI projection of the single current workspace.
 *
 * [None] means no folder is open; [Active] carries the workspace and its verified
 * access level; [Unavailable] keeps the stored workspace name but tells the user its
 * tree grant or root directory is gone, together with the reason and the reselect
 * entry point. Open tabs and drafts are never touched by any of these states.
 */
sealed interface WorkspaceUiState {
    data object None : WorkspaceUiState

    data class Active(
        val workspace: WorkspaceState,
    ) : WorkspaceUiState

    data class Unavailable(
        val workspace: WorkspaceState,
        val failure: WorkspaceFailure,
    ) : WorkspaceUiState
}
