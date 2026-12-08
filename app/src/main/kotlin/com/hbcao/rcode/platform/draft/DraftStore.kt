package com.hbcao.rcode.platform.draft

import com.hbcao.rcode.editor.DocumentFormat

/**
 * Identifies the document a draft belongs to.
 *
 * An opened file uses the persisted SAF URI string; the in-memory `untitled.txt`
 * uses the [UNTITLED_VALUE] sentinel, so an unsaved new document still gets crash
 * protection (Q-T22-3, G4).
 */
@JvmInline
value class DraftKey(
    val value: String,
) {
    fun isUntitled(): Boolean = value.startsWith("untitled:")

    companion object {
        /** Key value used before any file is opened. */
        const val UNTITLED_VALUE = "untitled"

        /** Display name stored for the [UNTITLED_VALUE] draft. */
        const val UNTITLED_DISPLAY_NAME = "untitled.txt"

        fun untitled(tabId: Long): DraftKey = DraftKey("untitled:$tabId")

        fun uri(value: String): DraftKey = DraftKey(value)
    }
}

/**
 * One recoverable draft: the encoded document plus the metadata T-0023 needs to
 * offer it back to the user.
 *
 * [payload] is the `EditorSession.encode(format)` output, so restoring it through
 * `EditorSession.open(payload)` keeps the original BOM and line endings
 * (Q-T22-2). Kotlin never derives the bytes from the buffer itself.
 *
 * @property key document this draft belongs to.
 * @property path readable location for the UI; `null` for `untitled.txt`.
 * @property displayName file name shown in the recovery prompt.
 * @property documentVersion Rust session version the payload was encoded from.
 * @property savedAtMillis wall-clock time of the write, in epoch milliseconds.
 * @property format BOM and line ending used by [payload].
 * @property payload encoded document bytes.
 */
class DraftRecord(
    val key: DraftKey,
    val path: String?,
    val displayName: String,
    val documentVersion: Long,
    val savedAtMillis: Long,
    val format: DocumentFormat,
    val payload: ByteArray,
)

/**
 * Header-only view of a stored draft, used to list recovery candidates at startup
 * without loading payloads (T-0023).
 */
class DraftMetadata(
    val key: DraftKey,
    val path: String?,
    val displayName: String,
    val documentVersion: Long,
    val savedAtMillis: Long,
    val format: DocumentFormat,
)

/** Result of [DraftStore.write]; failures are values, not exceptions. */
sealed class DraftWriteResult {
    /** The draft was stored; [version] is the version that is now on disk. */
    data class Written(
        val version: Long,
    ) : DraftWriteResult()

    /**
     * Nothing was written because [version] is not newer than the draft already
     * stored for that key (`version <= last written version`).
     */
    data class Skipped(
        val version: Long,
    ) : DraftWriteResult()

    /**
     * The write failed and the previous draft (if any) is untouched.
     *
     * [cause] is kept for logcat; callers must not surface it to the user.
     */
    class Failure(
        val cause: Throwable,
    ) : DraftWriteResult()
}

/**
 * Application-private storage for recoverable drafts (T-0022, G4).
 *
 * Implementations perform file I/O: callers must invoke them off the UI thread.
 * `CancellationException` propagates; every other failure is reported as a value
 * (`null` from [read], [DraftWriteResult.Failure] from [write]) or logged and
 * ignored ([delete], [deleteExpired]), never thrown at the user.
 */
interface DraftStore {
    /**
     * Stores [record], replacing the previous draft for the same key only after the
     * new bytes are complete on disk. Implementations must be failure-atomic for
     * catchable errors (A9): a failed write leaves the previous draft readable.
     */
    suspend fun write(record: DraftRecord): DraftWriteResult

    /** The draft for [key], or `null` when it is missing, corrupt or fails its checksum. */
    suspend fun read(key: DraftKey): DraftRecord?

    /** Metadata of every readable draft, without payloads. Corrupt files are skipped. */
    suspend fun list(): List<DraftMetadata>

    /** Removes the draft for [key]; a missing draft is not an error. */
    suspend fun delete(key: DraftKey)

    /**
     * Deletes drafts last written before `nowMillis - 7 days` and leftover temporary
     * files older than one hour (Q5). A single failure is logged and the others
     * still run.
     */
    suspend fun deleteExpired(nowMillis: Long)
}

/**
 * [DraftStore] used when no store is injected (JVM tests that do not exercise
 * drafts). Every operation is a no-op and writes report [DraftWriteResult.Skipped].
 */
object NoOpDraftStore : DraftStore {
    override suspend fun write(record: DraftRecord): DraftWriteResult = DraftWriteResult.Skipped(record.documentVersion)

    override suspend fun read(key: DraftKey): DraftRecord? = null

    override suspend fun list(): List<DraftMetadata> = emptyList()

    override suspend fun delete(key: DraftKey) = Unit

    override suspend fun deleteExpired(nowMillis: Long) = Unit
}
