package com.hbcao.rcode.state.workspace

import com.hbcao.rcode.platform.workspace.MAX_TREE_NAME_BYTES
import com.hbcao.rcode.platform.workspace.TreeEntryKind
import com.hbcao.rcode.platform.workspace.WorkspaceKey

/** Maximum display-name length in Unicode code points. */
internal const val MAX_TREE_NAME_CHARS: Int = 255

/** Why a new or renamed tree entry name is rejected. */
enum class TreeNameError {
    EMPTY,
    INVALID_CHARACTERS,
    TOO_LONG,
    RESERVED,
    DUPLICATE,
}

/**
 * One workspace-local clipboard entry for copy/cut/paste of a tree entry.
 *
 * Only one entry is retained in memory. It never touches the system clipboard and is
 * cleared when the workspace switches or closes.
 */
data class WorkspaceClipboardEntry(
    val treeKey: WorkspaceKey,
    val documentId: String,
    val parentDocumentId: String,
    val relativePath: String,
    val name: String,
    val kind: TreeEntryKind,
    val isCut: Boolean,
)

/** Validates a tree entry name against the fixed rules and sibling names. */
internal fun validateTreeEntryName(
    raw: String,
    existingNames: Set<String>? = null,
    excludeName: String? = null,
): TreeNameError? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return TreeNameError.EMPTY
    if (trimmed == "." || trimmed == "..") return TreeNameError.RESERVED
    if (trimmed.any { it == '/' || it == '\\' || it == ':' || it == '\u0000' }) {
        return TreeNameError.INVALID_CHARACTERS
    }
    val codePoints = trimmed.codePointCount(0, trimmed.length)
    val bytes = trimmed.encodeToByteArray().size
    if (codePoints > MAX_TREE_NAME_CHARS || bytes > MAX_TREE_NAME_BYTES) return TreeNameError.TOO_LONG
    if (existingNames != null && trimmed in existingNames && trimmed != excludeName) {
        return TreeNameError.DUPLICATE
    }
    return null
}

/** Returns [baseName] when free, otherwise appends ` (1)`, ` (2)`, ... until unique. */
internal fun uniquePastedName(
    baseName: String,
    existingNames: Set<String>,
): String {
    if (baseName !in existingNames) return baseName
    var suffix = 1
    while (true) {
        val candidate = "$baseName ($suffix)"
        if (candidate !in existingNames) return candidate
        suffix += 1
    }
}

internal fun parentRelativePath(relativePath: String): String {
    val index = relativePath.lastIndexOf('/')
    return if (index < 0) "" else relativePath.substring(0, index)
}

internal fun childRelativePath(
    parent: String,
    name: String,
): String = if (parent.isEmpty()) name else "$parent/$name"
