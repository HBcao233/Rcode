package com.hbcao.rcode.state.session

import com.hbcao.rcode.editor.DocumentFormat
import com.hbcao.rcode.editor.EditorSessionApi
import com.hbcao.rcode.platform.document.DocumentBaseline
import com.hbcao.rcode.platform.document.DocumentKey
import com.hbcao.rcode.platform.document.SavableDocument
import com.hbcao.rcode.state.DocumentUiState
import com.hbcao.rcode.state.DraftAutosaveController
import com.hbcao.rcode.state.EditorViewSettings
import kotlinx.coroutines.sync.Mutex

/**
 * Pure view state of one tab; Rust owns text, caret and selection.
 *
 * @property caretByte UTF-8 byte offset of the caret, persisted with the session
 *   snapshot; restored only after the payload was opened.
 * @property scrollX horizontal scroll in pixels as last seen by the active tab.
 * @property scrollY vertical scroll in pixels as last seen by the active tab.
 */
data class TabViewState(
    val caretByte: Int = 0,
    val scrollX: Float = 0f,
    val scrollY: Float = 0f,
)

/**
 * Immutable snapshot of one tab for the UI.
 *
 * @property tabId stable tab identity; never changes during the tab's life.
 * @property documentId identity of the bound `EditorSession`; changes only when a new
 *   session is installed, so `EditorView.showDocument` resets its layout cache.
 * @property displayName file name or [UNTITLED_DISPLAY_NAME].
 * @property dirty `session.version() != lastSavedVersion`.
 * @property documentKey backing SAF URI, or `null` when the tab has no persisted
 *   document (a user-given name such as `a.txt` is [displayName], never a key).
 * @property byteLength decoded UTF-8 size in bytes; summed for the 200 MiB soft hint
 *   and shown per tab in the "manage tabs" list.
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
 * One tab: the Rust session plus everything Kotlin owns about its document.
 *
 * The session is authoritative for text, version, undo/redo, caret, selection and
 * format. Kotlin keeps only the file handle, the draft identity (the `tabId`), the
 * saved-version marker and pure view state. Mutable fields are written on the main
 * thread; [mutex] serialises the long operations (`open`, save-as, close, history
 * trim) of this tab so they never overlap.
 */
class DocumentSession(
    /** Stable tab identity. */
    val tabId: Long,
    /** Identity of [session] for `EditorView`; changes only with a new session. */
    var documentId: Long,
    /** Authoritative Rust session; replaced when a blank tab is reused for a file. */
    var session: EditorSessionApi,
    /** SAF URI of a file-backed tab; `null` when the tab has no persisted document. */
    var documentKey: DocumentKey?,
    /** File name shown in the header and the tab strip. */
    var displayName: String,
    /** Version of the text that is on disk: `open` result or last successful save. */
    var lastSavedVersion: Long,
    /** Format detected by the last `open`; drafts and saves encode with it. */
    var format: DocumentFormat,
    /** Readable location shown as the header subtitle; `null` when there is none. */
    var path: String? = null,
    /** `false` when only a read grant was obtained (read-only file). */
    var canWrite: Boolean = false,
    /** Handle for an in-place save; `null` for untitled or read-only documents. */
    var document: SavableDocument? = null,
    /** Scroll position restored when the tab becomes active. */
    var viewState: TabViewState = TabViewState(),
    /**
     * Tab width the Rust visual index of this tab is currently built with.
     * A new session starts at the Rust default; a background tab keeps the width of its
     * last activation until the activation path installs the current setting.
     *
     * Main thread only: written by `MainViewModel` after an install result and read by
     * the activation path, both on the main dispatcher. Do not write it from
     * `workDispatcher`.
     */
    var installedTabWidth: Int = EditorViewSettings.DEFAULT_TAB_WIDTH,
    /**
     * `columns_per_row` installed in this tab's Rust index; `0` means wrap off.
     *
     * Main thread only, for the same reason as [installedTabWidth].
     */
    var installedWrapColumns: Int = 0,
    /** Workspace-relative path when opened from a tree; `null` when unknown or single-file. */
    var treeRelativePath: String? = null,
    /** External-file baseline used for change detection; `null` for untitled tabs/v2 drafts. */
    var baseline: DocumentBaseline? = null,
    /**
     * Monotonic generation of the document identity, metadata and baseline.
     *
     * Bumped by every open, save, reload, rename or detach so an asynchronous
     * external-change probe can discard results computed for an older document state.
     */
    var documentGeneration: Long = 0L,
) {
    /** Serialises `open`/save-as/close/history trimming of this tab. */
    val mutex = Mutex()

    /** Last time the user edited this tab; the history budget trims the oldest first. */
    @Volatile
    var lastEditedAtMillis: Long = 0L

    /** `true` while an IME composition is open; such a history is never trimmed. */
    @Volatile
    var isComposing: Boolean = false

    /**
     * `true` for a tab restored from the session snapshot whose content was not loaded
     * yet. The first activation reads its draft or file.
     */
    var unloaded: Boolean = false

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
     * `true` for a tab that can be reused when a file is opened: default name, no URI,
     * empty buffer and no unsaved edits.
     *
     * A tab the user named (for example `a.txt`) stays out even without a URI, because
     * its name is visible state; `documentKey == null` alone cannot tell them apart.
     */
    val isReusableBlank: Boolean
        get() =
            displayName == UNTITLED_DISPLAY_NAME &&
                documentKey == null &&
                document == null &&
                !dirty &&
                session.byteLength() == 0

    /** History trimming must skip a tab that is composing or saving. */
    val isBusy: Boolean get() = isComposing || isSaving

    /** Projection shown by the editor header for the active tab. */
    val documentState: DocumentUiState
        get() =
            DocumentUiState(
                fileName = displayName,
                path = path ?: documentKey?.uri,
                canWrite = canWrite,
                documentId = documentId,
            )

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

    companion object {
        /** Display name of a tab that has no user-given name. */
        const val UNTITLED_DISPLAY_NAME = "untitled.txt"
    }
}
