package com.hbcao.rcode.platform.workspace

import kotlinx.coroutines.CancellationException

/**
 * Reads the ignore files of one workspace directory.
 *
 * The `.gitignore` and `.ignore` entries are taken from the directory listing that
 * was just fetched, so no extra query is needed for them. At the workspace root the
 * repository's `.git/info/exclude` is located through the `.git` directory entry
 * (when present) and read with the same reader. Missing, unreadable or oversize
 * files are treated as absent; failures never abort browsing.
 */
internal class WorkspaceIgnoreLoader(
    private val lister: DirectoryLister,
    private val reader: WorkspaceDocumentReader,
    private val logger: WorkspaceLogger = { _, _ -> },
) {
    suspend fun load(
        tree: WorkspaceKey,
        relativeDirectory: String,
        entries: List<TreeEntry>,
    ): List<IgnoreSource> {
        val sources = mutableListOf<IgnoreSource>()
        readNamedFile(tree, entries, ".gitignore", ".gitignore", sources)
        readNamedFile(tree, entries, ".ignore", ".ignore", sources)
        if (relativeDirectory.isEmpty()) {
            loadRootExclude(tree, entries, sources)
        }
        return sources
    }

    private suspend fun readNamedFile(
        tree: WorkspaceKey,
        entries: List<TreeEntry>,
        entryName: String,
        sourceName: String,
        into: MutableList<IgnoreSource>,
    ) {
        val entry =
            entries.firstOrNull {
                it.name == entryName && it.kind != TreeEntryKind.DIRECTORY
            } ?: return
        val bytes = reader.read(tree, entry.documentId, MAX_IGNORE_FILE_BYTES) ?: return
        into += IgnoreSource(sourceName, bytes)
    }

    private suspend fun loadRootExclude(
        tree: WorkspaceKey,
        entries: List<TreeEntry>,
        into: MutableList<IgnoreSource>,
    ) {
        val gitEntry =
            entries.firstOrNull {
                it.name == ".git" && it.kind == TreeEntryKind.DIRECTORY
            } ?: return
        val info = findChild(tree, gitEntry.documentId, "info", directory = true) ?: return
        val exclude = findChild(tree, info.documentId, "exclude", directory = false) ?: return
        val bytes = reader.read(tree, exclude.documentId, MAX_IGNORE_FILE_BYTES) ?: return
        into += IgnoreSource(".git/info/exclude", bytes)
    }

    private suspend fun findChild(
        tree: WorkspaceKey,
        parentDocumentId: String,
        name: String,
        directory: Boolean,
    ): TreeEntry? {
        val listing =
            try {
                lister.list(tree, parentDocumentId)
            } catch (error: CancellationException) {
                throw error
            } catch (error: TreeError) {
                logger("workspace: reading ignore child $name failed (${error.message})", error)
                return null
            } catch (error: Exception) {
                logger("workspace: reading ignore child $name failed", error)
                return null
            }
        return listing.entries.firstOrNull {
            it.name == name &&
                if (directory) it.kind == TreeEntryKind.DIRECTORY else it.kind != TreeEntryKind.DIRECTORY
        }
    }
}
