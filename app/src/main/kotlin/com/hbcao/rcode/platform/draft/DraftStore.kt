package com.hbcao.rcode.platform.draft

import com.hbcao.rcode.editor.DocumentFormat
import com.hbcao.rcode.platform.document.DocumentKey

/**
 * One recoverable draft: the encoded document plus the metadata recovery needs.
 *
 * @property tabId identity of the tab the draft belongs to. It is the draft primary
 *   key (file name `<tabId>.rcdraft`): stable across processes, persisted with the
 *   session snapshot and never reused, so a draft cannot be attributed to another tab.
 * @property documentKey SAF URI backing the tab, or `null` when the tab has no
 *   persisted document (the display name alone is not a key).
 * @property path readable location for the UI; `null` when there is none.
 * @property displayName file name shown by the recovery UI.
 * @property documentVersion version of the encoded text; recovery marks the restored tab
 *   dirty by loading this payload, and autosave skips versions already written.
 * @property savedAtMillis wall-clock time of the write; the M1 fallback picks the newest.
 * @property format BOM and line ending the payload was encoded with.
 * @property payload encoded document bytes.
 * @property externalSize external baseline byte size, or `null` when there is none.
 * @property externalMtimeMillis external baseline provider mtime, or `null`.
 * @property externalHash external baseline head SHA-256 hex, or `null`.
 */
class DraftRecord(
    val tabId: Long,
    val documentKey: DocumentKey?,
    val path: String?,
    val displayName: String,
    val documentVersion: Long,
    val savedAtMillis: Long,
    val format: DocumentFormat,
    val payload: ByteArray,
    val externalSize: Long? = null,
    val externalMtimeMillis: Long? = null,
    val externalHash: String? = null,
)

/**
 * Metadata of one draft, parsed from its header without loading payloads.
 *
 * Fields mirror [DraftRecord].
 */
class DraftMetadata(
    val tabId: Long,
    val documentKey: DocumentKey?,
    val path: String?,
    val displayName: String,
    val documentVersion: Long,
    val savedAtMillis: Long,
    val format: DocumentFormat,
    val externalSize: Long? = null,
    val externalMtimeMillis: Long? = null,
    val externalHash: String? = null,
)

/**
 * Result of a [DraftStore.write].
 *
 * [Skipped] means a version at least as new was already written in this process, so the
 * file was left untouched; it is not an error.
 */
sealed interface DraftWriteResult {
    data class Written(
        val documentVersion: Long,
    ) : DraftWriteResult

    data class Skipped(
        val documentVersion: Long,
    ) : DraftWriteResult

    data class Failure(
        val cause: Throwable,
    ) : DraftWriteResult
}

/**
 * Stores one draft per tab for crash recovery.
 *
 * Implementations perform file I/O and never throw for a corrupt or missing record:
 * [read] returns `null` instead, so startup recovery can delete it and continue.
 * Cancellation propagates as `CancellationException`.
 */
interface DraftStore {
    /** Writes [record], replacing the draft of the same [DraftRecord.tabId]. */
    suspend fun write(record: DraftRecord): DraftWriteResult

    /**
     * The draft of [tabId], or `null` when it is missing, corrupt or fails its checksum.
     *
     * The stored header must carry the same `tabId`; a mismatch is treated as corrupt.
     */
    suspend fun read(tabId: Long): DraftRecord?

    /** Metadata of every readable draft, without payloads. Corrupt files are skipped. */
    suspend fun list(): List<DraftMetadata>

    /** Removes the draft of [tabId]; a missing draft is not an error. */
    suspend fun delete(tabId: Long)

    /**
     * Deletes drafts last written before `nowMillis - 7 days` and leftover temporary
     * files older than one hour (Q5).
     */
    suspend fun deleteExpired(nowMillis: Long)
}

/** [DraftStore] used when draft autosave is disabled (most JVM tests). */
object NoOpDraftStore : DraftStore {
    override suspend fun write(record: DraftRecord): DraftWriteResult = DraftWriteResult.Skipped(record.documentVersion)

    override suspend fun read(tabId: Long): DraftRecord? = null

    override suspend fun list(): List<DraftMetadata> = emptyList()

    override suspend fun delete(tabId: Long) = Unit

    override suspend fun deleteExpired(nowMillis: Long) = Unit
}
