package com.hbcao.rcode.state.workspace

import com.hbcao.rcode.platform.workspace.ClassifiedTreeEntry
import com.hbcao.rcode.platform.workspace.DirectoryListResult
import com.hbcao.rcode.platform.workspace.WorkspaceDirectory

/**
 * Lazily lists directories of one SAF workspace tree.
 *
 * The production implementation is [WorkspaceEnumerationSession]; JVM tests inject a
 * fake. Implementations keep all provider queries on an IO dispatcher and isolate
 * failures to the requested directory.
 */
interface WorkspaceTreeSource : AutoCloseable {
    /** Lists the workspace root. */
    suspend fun listRoot(): DirectoryListResult

    /** Lists the child directory [child] of an already listed [parent]. */
    suspend fun listChild(
        parent: WorkspaceDirectory,
        child: ClassifiedTreeEntry,
    ): DirectoryListResult
}
