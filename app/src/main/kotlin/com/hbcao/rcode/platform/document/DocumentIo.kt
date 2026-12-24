package com.hbcao.rcode.platform.document

import com.hbcao.rcode.platform.workspace.WorkspaceKey

/**
 * Opaque identifier of a document the user picked; a SAF URI string in production.
 *
 * `state` and the JVM unit tests must not depend on `android.net.Uri`, so the key is
 * a plain string and only the `platform` layer converts it back to a URI.
 */
@JvmInline
value class DocumentKey(
    val uri: String,
)

/**
 * Where the persisted URI permission of a document comes from.
 *
 * [SingleFile] is the M1 model: the document URI itself carries a persisted grant that
 * `open`/`adopt` take and `release` drops. [Tree] is a document inside a SAF directory
 * tree: the root [treeUri] holds a prefix grant that covers every descendant, so a
 * tree document never takes or releases a grant of its own.
 */
sealed interface GrantSource {
    /** A single document picked by `ACTION_OPEN_DOCUMENT` / `ACTION_CREATE_DOCUMENT`. */
    data object SingleFile : GrantSource

    /** A document inside the SAF tree named by [treeUri]. */
    data class Tree(
        val treeUri: WorkspaceKey,
    ) : GrantSource
}

/**
 * A document read from a SAF URI, ready to hand to `EditorSession.open`.
 *
 * Deliberately not part of any UI state: [bytes] is only held while the open is in
 * flight, and the view model drops the instance after the Rust session loaded it
 * ([bytes] can be tens of MiB).
 *
 * @property displayName provider display name, or the URI's last path segment.
 * @property path best-effort readable location (see [documentPath]); shown in the header.
 * @property canWrite `true` when a persisted **write** grant was obtained, so the
 * save flow can overwrite the document in place.
 * @property savable handle for the save transaction, backed by the same URI.
 * @property baseline external-change baseline computed from [bytes] and the provider's
 *   metadata; never computed by an extra full read.
 */
class ReadDocument(
    val key: DocumentKey,
    val displayName: String,
    val path: String,
    val bytes: ByteArray,
    val canWrite: Boolean,
    val savable: SavableDocument,
    val baseline: DocumentBaseline = DocumentBaseline.fromBytes(bytes),
)

/**
 * A document just created by SAF (`ACTION_CREATE_DOCUMENT`), ready to be saved into.
 *
 * Unlike [ReadDocument] this carries no bytes: the created document is empty, and the
 * current text is written by the save transaction instead of being read back.
 *
 * @property displayName provider display name, or the URI's last path segment.
 * @property path best-effort readable location (see [documentPath]); shown in the header.
 * @property canWrite `true` when a persisted **write** grant was obtained.
 * @property savable handle for the save transaction, backed by the same URI.
 */
class WritableDocument(
    val key: DocumentKey,
    val displayName: String,
    val path: String,
    val canWrite: Boolean,
    val savable: SavableDocument,
)

/**
 * Why a document could not be read from its URI.
 *
 * Mirrors the provider failures the open flow maps to UI states; the cause of
 * [Io] is kept for logcat, never shown to the user.
 */
sealed class DocumentReadException(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause) {
    /** The provider has no document for the URI (moved or deleted). */
    class NotFound(
        description: String,
    ) : DocumentReadException("document not found: $description")

    /** The app does not hold a read grant for the URI. */
    class PermissionDenied(
        description: String,
    ) : DocumentReadException("no read permission for $description")

    /** The stream is longer than [limitBytes]; the reader stops before loading it. */
    class TooLarge(
        val limitBytes: Long,
    ) : DocumentReadException("document exceeds the $limitBytes-byte read limit")

    /** Any other provider/stream failure; [cause] carries the platform exception. */
    class Io(
        description: String,
        cause: Throwable,
    ) : DocumentReadException("reading $description failed", cause)
}

/**
 * Reads whole documents by URI and manages the persisted URI grants.
 *
 * Implementations perform I/O; callers must invoke both methods off the main
 * thread. Cancellation propagates as `CancellationException` and is not reported as
 * a [DocumentReadException].
 */
interface DocumentIo {
    /**
     * Reads all bytes of [key], capped by the implementation's size limit.
     *
     * @throws DocumentReadException when the bytes cannot be read.
     */
    @Throws(DocumentReadException::class)
    suspend fun open(key: DocumentKey): ReadDocument

    /**
     * Reads all bytes of [key] using an explicit permission [source].
     *
     * The default delegates to [open] so existing single-file implementations keep
     * working. Production implementations override this to skip taking a per-document
     * grant for [GrantSource.Tree] and to read `canWrite` from the tree grant instead.
     *
     * @throws DocumentReadException when the bytes cannot be read or the tree grant is gone.
     */
    @Throws(DocumentReadException::class)
    suspend fun open(
        key: DocumentKey,
        source: GrantSource,
    ): ReadDocument = open(key)

    /**
     * Takes the persisted grant of a URI returned by `ACTION_CREATE_DOCUMENT` and
     * wraps it in a [WritableDocument] without reading its (empty) contents.
     *
     * @throws DocumentReadException when the provider cannot describe the document.
     */
    @Throws(DocumentReadException::class)
    suspend fun adopt(key: DocumentKey): WritableDocument

    /**
     * Adopts [key] using an explicit permission [source] without reading its contents.
     *
     * @throws DocumentReadException when the provider cannot describe the document or
     *   the tree grant is gone.
     */
    @Throws(DocumentReadException::class)
    suspend fun adopt(
        key: DocumentKey,
        source: GrantSource,
    ): WritableDocument = adopt(key)

    /**
     * Releases the persisted grant taken for [key]. A no-op when none is held, so
     * it is safe to call for URIs that were never opened.
     */
    suspend fun release(key: DocumentKey)

    /**
     * `true` when the app still holds a persisted read grant for [key].
     *
     * A restored tab consults this **before** [open]: a grant that did not survive an
     * app update or a reinstall must be reported as a permission problem, not as an
     * empty document (some providers answer a revoked URI with an empty stream). An
     * implementation that has no grant layer returns `true`.
     */
    suspend fun holdsReadGrant(key: DocumentKey): Boolean

    /**
     * Compares the current provider state of [key] with [baseline].
     *
     * Production implementations query `SIZE`/`LAST_MODIFIED` first and only read the
     * first 128 KiB through `openInputStream` when the metadata is missing, unavailable
     * or not comparable. Implementations that do not model external changes return
     * [DocumentProbeResult.Unchanged] so in-memory test doubles keep working.
     */
    suspend fun probe(
        key: DocumentKey,
        source: GrantSource,
        baseline: DocumentBaseline?,
    ): DocumentProbeResult = DocumentProbeResult.Unchanged

    /**
     * Best-effort provider metadata (`SIZE`/`LAST_MODIFIED`), or `null` when it cannot
     * be queried. Used to stamp a baseline after a successful save without failing it.
     */
    suspend fun metadata(
        key: DocumentKey,
        source: GrantSource,
    ): DocumentMetadata? = null
}
