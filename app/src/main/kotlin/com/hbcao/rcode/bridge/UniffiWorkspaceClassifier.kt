package com.hbcao.rcode.bridge

import com.hbcao.rcode.platform.workspace.ClassifiedTreeEntry
import com.hbcao.rcode.platform.workspace.IgnoreSource
import com.hbcao.rcode.platform.workspace.TreeEntry
import com.hbcao.rcode.platform.workspace.TreeEntryKind
import com.hbcao.rcode.platform.workspace.WorkspaceClassifierApi
import uniffi.rcode_ffi.ClassifiedEntry as NativeClassifiedEntry
import uniffi.rcode_ffi.IgnoreSource as NativeIgnoreSource
import uniffi.rcode_ffi.TreeEntry as NativeTreeEntry
import uniffi.rcode_ffi.TreeEntryKind as NativeTreeEntryKind
import uniffi.rcode_ffi.WorkspaceClassifier as NativeWorkspaceClassifier

/**
 * Production [WorkspaceClassifierApi] backed by the UniFFI-generated Rust classifier.
 *
 * The mapping keeps the rest of the app on the platform/workspace domain types and
 * converts unsigned FFI fields to Kotlin `Long` with clamping. Errors thrown by the
 * generated class surface as `WorkspaceException`; callers validate paths before
 * calling so they are internal bugs, not user-facing failures.
 */
internal class UniffiWorkspaceClassifier(
    private val native: NativeWorkspaceClassifier = NativeWorkspaceClassifier(),
) : WorkspaceClassifierApi {
    override fun pushScope(
        relativeDir: String,
        ignoreFiles: List<IgnoreSource>,
    ) {
        native.pushScope(
            relativeDir,
            ignoreFiles.map { NativeIgnoreSource(name = it.name, contents = it.contents) },
        )
    }

    override fun popScope() {
        native.popScope()
    }

    override fun classify(entries: List<TreeEntry>): List<ClassifiedTreeEntry> =
        native.classify(entries.map { it.toNative() }).map { it.toDomain() }

    override fun close() {
        native.close()
    }
}

private fun TreeEntry.toNative(): NativeTreeEntry =
    NativeTreeEntry(
        name = name,
        documentId = documentId,
        kind =
            when (kind) {
                TreeEntryKind.FILE -> NativeTreeEntryKind.FILE
                TreeEntryKind.DIRECTORY -> NativeTreeEntryKind.DIRECTORY
            },
        sizeBytes = sizeBytes?.takeIf { it >= 0L }?.toULong(),
        lastModifiedMillis = lastModifiedMillis,
    )

private fun NativeTreeEntry.toDomain(): TreeEntry =
    TreeEntry(
        name = name,
        documentId = documentId,
        kind =
            when (kind) {
                NativeTreeEntryKind.FILE -> TreeEntryKind.FILE
                NativeTreeEntryKind.DIRECTORY -> TreeEntryKind.DIRECTORY
            },
        sizeBytes = sizeBytes.toDomainSize(),
        lastModifiedMillis = lastModifiedMillis,
    )

private fun NativeClassifiedEntry.toDomain(): ClassifiedTreeEntry =
    ClassifiedTreeEntry(
        entry = entry.toDomain(),
        ignored = ignored,
        relativePath = relativePath,
    )

private fun ULong?.toDomainSize(): Long? {
    val value = this ?: return null
    return if (value > Long.MAX_VALUE.toULong()) Long.MAX_VALUE else value.toLong()
}
