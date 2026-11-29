package com.hbcao.rcode.state

import androidx.compose.runtime.Immutable

/**
 * Whether the bottom bar's Undo / Redo buttons can act (T-0028, E1).
 *
 * Derived from the Rust session ([com.hbcao.rcode.editor.EditorSessionApi.canUndo] /
 * `canRedo`); the view model recomputes it on every document version change, so an
 * edit, an undo, a redo and an open all refresh the enabled state.
 */
@Immutable
data class EditHistoryState(
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
)
