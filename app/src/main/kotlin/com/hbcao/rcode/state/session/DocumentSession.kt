package com.hbcao.rcode.state.session

import com.hbcao.rcode.editor.DocumentFormat
import com.hbcao.rcode.editor.EditorSessionApi
import com.hbcao.rcode.platform.document.DocumentKey
import com.hbcao.rcode.platform.document.SavableDocument
import com.hbcao.rcode.platform.draft.DraftKey
import com.hbcao.rcode.state.DocumentUiState
import com.hbcao.rcode.state.DraftAutosaveController
import kotlinx.coroutines.sync.Mutex

/**
 * Pure view state of one tab (ADR-0005 §3); Rust owns text, caret and selection.
 *
 * @property scrollX horizontal scroll in pixels as last seen by the active tab.
 * @property scrollY vertical scroll in pixels as last seen by the active tab.
 */
data class TabViewState(
    val scrollX: Float = 0f,
    val scrollY: Float = 0f,
)

/**
 * Immutable snapshot of one tab for the UI (T-0038 renders the tab strip).
 *
 * @property tabId stable tab identity; never changes during the tab's life.
 * @property documentId identity of the bound `EditorSession`; changes only when a new
 *   session is installed, so `EditorView.showDocument` resets its layout cache.
 * @property displayName file name or `untitled.txt`.
 * @property dirty `session.version() != lastSavedVersion`.
 * @property documentKey backing URI, or `null` for an untitled tab.
 * @property byteLength decoded UTF-8 size in bytes; summed for the 200 MiB soft hint
 *   and shown per tab in the "manage tabs" list (ADR-0005 §6).
 */
data class TabUiState(
    val tabId: Long,
    val documentId: Long,
    val displayName: String,
    val dirty: Boolean,
    val documentKey: DocumentKey?,
    val byteLength: Long = 0L,
)

/**
 * One tab: the Rust session plus everything Kotlin owns about its document
 * (ADR-0005 §1).
 *
 * The session is authoritative for text, version, undo/redo, caret, selection and
 * format. Kotlin keeps only the file handle, the draft identity, the saved-version
 * marker and pure view state. Mutable fields are written on the main thread;
 * [mutex] serialises the long operations (`open`, save-as, close, history trim) of
 * this tab so they never overlap.
 */
class DocumentSession(
    /** Stable tab identity; persisted by T-0039. */
    val tabId: Long,
    /** Identity of [session] for `EditorView`; changes only with a new session. */
    var documentId: Long,
    /** Authoritative Rust session; replaced when a blank tab is reused for a file. */
    var session: EditorSessionApi,
    /** SAF URI of a file-backed tab; `null` for an untitled tab. */
    var documentKey: DocumentKey?,
    /** File name shown in the header and the tab strip. */
    var displayName: String,
    /** Draft identity; unique among tabs (ADR-0005 §1). */
    var draftKey: DraftKey,
    /** Version of the text that is on disk: `open` result or last successful save. */
    var lastSavedVersion: Long,
    /** Format detected by the last `open`; drafts and saves encode with it. */
    var format: DocumentFormat,
    /** Readable location shown as the header subtitle; empty for untitled tabs. */
    var path: String = "",
    /** `false` when only a read grant was obtained (read-only file). */
    var canWrite: Boolean = false,
    /** Handle for an in-place save; `null` for untitled or read-only documents. */
    var document: SavableDocument? = null,
    /** Scroll position restored when the tab becomes active (ADR-0005 §3). */
    var viewState: TabViewState = TabViewState(),
) {
    /** Serialises `open`/save-as/close/history trimming of this tab (ADR-0005 §7). */
    val mutex = Mutex()

    /** Last time the user edited this tab; the history budget trims the oldest first. */
    @Volatile
    var lastEditedAtMillis: Long = 0L

    /** `true` while an IME composition is open; such a history is never trimmed. */
    @Volatile
    var isComposing: Boolean = false

    /** `true` while a save transaction targets this tab; never trimmed. */
    @Volatile
    var isSaving: Boolean = false

    /** Draft autosave of this tab; only the active tab has one with pending work. */
    @Volatile
    var draftAutosave: DraftAutosaveController? = null

    /** `session.version() != lastSavedVersion`: the tab has unsaved edits. */
    val dirty: Boolean get() = session.version() != lastSavedVersion

    /** Decoded UTF-8 size used by the global memory soft hint. */
    val byteLength: Int get() = session.byteLength()

    /**
     * `true` for a tab that can be reused when a file is opened: never saved, no URI,
     * empty buffer and no unsaved edits ("原始空白未命名标签", ADR-0005 §2).
     */
    val isPristineUntitled: Boolean
        get() = documentKey == null && document == null && !dirty && session.byteLength() == 0

    /** History trimming must skip a tab that is composing or saving (ADR-0005 §5). */
    val isBusy: Boolean get() = isComposing || isSaving

    /** Projection shown by the editor header for the active tab. */
    val documentState: DocumentUiState
        get() =
            documentKey?.let { key ->
                DocumentUiState.Opened(
                    fileName = displayName,
                    path = path.ifEmpty { key.uri },
                    canWrite = canWrite,
                    documentId = documentId,
                )
            } ?: DocumentUiState.Untitled

    /** Snapshot for the tab strip / `tabs` flow. */
    fun uiState(): TabUiState =
        TabUiState(
            tabId = tabId,
            documentId = documentId,
            displayName = displayName,
            dirty = dirty,
            documentKey = documentKey,
            byteLength = byteLength.toLong(),
        )

    /** Records a user edit for the "oldest background tab first" trimming order. */
    fun markEdited(nowMillis: Long) {
        lastEditedAtMillis = nowMillis
    }
}
