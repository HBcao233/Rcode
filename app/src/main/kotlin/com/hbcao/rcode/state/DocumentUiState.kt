package com.hbcao.rcode.state

import com.hbcao.rcode.editor.UnsupportedEncodingKind

/**
 * Which document the editor is showing.
 *
 * Only the stable states live here; reading, confirmations and failures are
 * transient and exposed separately so that cancelling an open leaves this state
 * untouched (V4, V5, V6).
 *
 * @property fileName provider display name, or the URI's last path segment.
 * @property path best-effort readable location, shown as the header subtitle; the UI
 *   front-ellipsizes long values.
 * @property canWrite `false` when only a read grant was obtained (read-only file).
 * @property documentId identity of the bound `EditorSession`, assigned when a new
 *   session is installed, so the editor view resets its viewport and line layout cache.
 *   Saving, save-as and reloading the same file keep it (T-0037, ADR-0005 §1).
 */
data class DocumentUiState(
    val fileName: String,
    val path: String?,
    val canWrite: Boolean,
    val documentId: Long,
)

/** Transient state of an in-flight "open file" request. */
sealed interface OpenRequest {
    /** Reading the URI and/or decoding the bytes in Rust. */
    data object Reading : OpenRequest

    /** The current document has unsaved edits; the user must confirm discarding them. */
    data object ConfirmDiscard : OpenRequest

    /** The picked file exceeds the size threshold; the user must confirm (Q6). */
    data class ConfirmLargeFile(
        val fileName: String,
        val sizeBytes: Long,
    ) : OpenRequest
}

/**
 * What went wrong while opening a document, mapped to a user-facing string by the UI.
 *
 * The original exception is logged, never shown: messages are user text
 * (`strings.xml`), and no exception detail leaks into the screen.
 */
sealed interface OpenFailure {
    /** The provider has no document for the URI. */
    data object FileNotFound : OpenFailure

    /** The app does not hold a read grant for the URI. */
    data object PermissionDenied : OpenFailure

    /** The stream is longer than [limitBytes] (`ContentResolverDocumentIo` hard limit). */
    data class TooLarge(
        val limitBytes: Long,
    ) : OpenFailure

    /** Any other provider/stream failure (cause logged). */
    data object ReadFailed : OpenFailure

    /** The bytes are not valid UTF-8; [offset] indexes the original file bytes. */
    data class NotUtf8(
        val offset: Int,
    ) : OpenFailure

    /** UTF-16/UTF-32 text or binary data; M1 only opens UTF-8 (Q1). */
    data class UnsupportedEncoding(
        val kind: UnsupportedEncodingKind,
    ) : OpenFailure

    /** Unexpected failure; logged with its stack trace and never swallowed silently. */
    data object Internal : OpenFailure
}

/**
 * A tab whose document could not be read when it was restored (Q-T39-3).
 *
 * The tab is kept with empty content instead of being closed, so the tab set and the
 * unsaved state of the other tabs survive. The UI offers [RelinkRequest] so the user can
 * pick the file again: a persisted SAF grant is not guaranteed to survive an app update
 * or a reinstall, and an empty tab must never look like an empty file.
 *
 * @property tabId the affected tab; the banner shows only while it is active.
 * @property displayName name the tab shows, used while the file has no readable name.
 * @property failure why the restore read failed, mapped to a user-facing string.
 */
data class UnavailableDocument(
    val tabId: Long,
    val displayName: String,
    val failure: OpenFailure,
)

/**
 * A pending "pick the file again" for an [UnavailableDocument] (T-0069).
 *
 * The UI opens the SAF picker once per [id], so a rotation does not re-open it while a
 * repeated request (new id) does — the same rule as [SaveRequest.SaveAs].
 *
 * @property id request identity for the one-shot picker launch.
 * @property tabId the unavailable tab that receives the picked file; it keeps its id,
 *   place in the strip and viewport instead of being replaced.
 * @property displayName name the tab shows, used as the picker's suggested file name.
 */
data class RelinkRequest(
    val id: Long,
    val tabId: Long,
    val displayName: String,
)
