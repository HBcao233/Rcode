package com.hbcao.rcode.state

import com.hbcao.rcode.platform.workspace.WorkspaceOperationError

/** User-facing class of a file-tree operation result. */
enum class FileOperationKind {
    CREATE_FILE,
    CREATE_FOLDER,
    RENAME,
    DELETE,
    COPY,
    MOVE,
    CLOSE_FOLDER,
}

/** One-shot result of a file-tree mutation, mapped to resources by the UI. */
sealed interface FileOperationNotice {
    data class Success(
        val kind: FileOperationKind,
        val name: String,
    ) : FileOperationNotice

    data class Failure(
        val kind: FileOperationKind,
        val error: WorkspaceOperationError,
    ) : FileOperationNotice
}
