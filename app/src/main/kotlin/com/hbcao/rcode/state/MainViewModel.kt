package com.hbcao.rcode.state

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.hbcao.rcode.bridge.CoreBridge
import com.hbcao.rcode.editor.DocumentFormat
import com.hbcao.rcode.editor.DocumentOpenException
import com.hbcao.rcode.editor.EditorSessionApi
import com.hbcao.rcode.editor.EncodedDocument
import com.hbcao.rcode.editor.OpenedDocumentState
import com.hbcao.rcode.platform.document.DocumentIo
import com.hbcao.rcode.platform.document.DocumentKey
import com.hbcao.rcode.platform.document.DocumentReadException
import com.hbcao.rcode.platform.document.DocumentSaver
import com.hbcao.rcode.platform.document.SavableDocument
import com.hbcao.rcode.platform.document.SaveResult
import com.hbcao.rcode.platform.document.WritableDocument
import com.hbcao.rcode.platform.draft.DraftKey
import com.hbcao.rcode.platform.draft.DraftMetadata
import com.hbcao.rcode.platform.draft.DraftRecord
import com.hbcao.rcode.platform.draft.DraftStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Owns the editing session and the "open file" / "save" flows (T-0012, T-0013).
 *
 * Text itself stays in Rust; this view model keeps only the document handle
 * (`uri` + display name + [SavableDocument]) and the version the text had when it was
 * loaded or last saved, which is how `dirty` is derived (`architecture.md` §3.1,
 * Q-T12-4).
 */
class MainViewModel(
    private val bridge: CoreBridge,
    /** Authoritative editing session; survives configuration changes with this ViewModel. */
    val editorSession: EditorSessionApi,
    private val documentIo: DocumentIo,
    /** Save transaction (T-0013); [com.hbcao.rcode.platform.document.AtomicDocumentSaver] in production. */
    private val documentSaver: DocumentSaver,
    private val workDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    /** Files larger than this ask for confirmation before opening (Q6). */
    private val largeFileThresholdBytes: Long = LARGE_FILE_THRESHOLD_BYTES,
    /** Receives open timings and failures for logcat; never shown to the user. */
    private val logger: (String, Throwable?) -> Unit = { _, _ -> },
    /**
     * Application-private draft storage (T-0022); `null` disables draft autosave, as
     * in most JVM tests. The production activity passes a `FileDraftStore`.
     */
    private val draftStore: DraftStore? = null,
) : ViewModel() {
    private val _state = MutableStateFlow<MainUiState>(MainUiState.Loading)
    val state: StateFlow<MainUiState> = _state.asStateFlow()

    private val _documentState = MutableStateFlow<DocumentUiState>(DocumentUiState.Untitled)
    val documentState: StateFlow<DocumentUiState> = _documentState.asStateFlow()

    /** Non-null while a confirmation dialog (or a read) is in flight. */
    private val _openRequest = MutableStateFlow<OpenRequest?>(null)
    val openRequest: StateFlow<OpenRequest?> = _openRequest.asStateFlow()

    /** One-shot failure of the last open attempt; dismissed by the UI. */
    private val _openError = MutableStateFlow<OpenFailure?>(null)
    val openError: StateFlow<OpenFailure?> = _openError.asStateFlow()

    /** Transient save state: a running transaction or a pending "save as" picker. */
    private val _saveRequest = MutableStateFlow<SaveRequest?>(null)
    val saveRequest: StateFlow<SaveRequest?> = _saveRequest.asStateFlow()

    /** One-shot result of the last save; dismissed by the UI after it is shown. */
    private val _saveOutcome = MutableStateFlow<SaveOutcome?>(null)
    val saveOutcome: StateFlow<SaveOutcome?> = _saveOutcome.asStateFlow()

    /** `true` while a save transaction runs; open/save-as entries are ignored meanwhile (Q-T13-7). */
    val isSaving: Boolean get() = _saveRequest.value is SaveRequest.Saving

    /** Startup draft recovery (T-0023): non-idle only while the newest draft is restored. */
    private val _draftRecovery = MutableStateFlow<DraftRecoveryState>(DraftRecoveryState.Idle)
    val draftRecovery: StateFlow<DraftRecoveryState> = _draftRecovery.asStateFlow()

    /** One-shot result of the startup recovery; dismissed by the UI after it is shown. */
    private val _recoveryOutcome = MutableStateFlow<RecoveryOutcome?>(null)
    val recoveryOutcome: StateFlow<RecoveryOutcome?> = _recoveryOutcome.asStateFlow()

    /** `session.version() != lastSavedVersion`: unsaved edits (Q-T12-4, Q-T13-5). */
    private val _dirty = MutableStateFlow(false)
    val dirty: StateFlow<Boolean> = _dirty.asStateFlow()

    /** Ctrl / Shift toggles of the bottom action bar (T-0028, Q-T28-1). */
    private val _actionBarState = MutableStateFlow(ActionBarState())
    val actionBarState: StateFlow<ActionBarState> = _actionBarState.asStateFlow()

    /** Physical Ctrl/Shift held on a hardware keyboard (T-0029, Q-T29-5). */
    private val _hardwareModifiers = MutableStateFlow(HardwareModifiersState())
    val hardwareModifiers: StateFlow<HardwareModifiersState> = _hardwareModifiers.asStateFlow()

    /**
     * Bottom-bar button lit by a non-modifier hardware key (T-0033), e.g. the Tab
     * button while the physical Tab is held. `null` means nothing is highlighted.
     */
    private val _hardwareAction = MutableStateFlow<ActionBarItemId?>(null)
    val hardwareAction: StateFlow<ActionBarItemId?> = _hardwareAction.asStateFlow()

    private var hardwareActionClearJob: Job? = null

    /** Undo / Redo availability of the bottom action bar (T-0028, E1). */
    private val _editHistoryState = MutableStateFlow(EditHistoryState())
    val editHistoryState: StateFlow<EditHistoryState> = _editHistoryState.asStateFlow()

    /**
     * Session-only editor view settings (T-0021, Q-T21-5): font size and line numbers.
     * They survive rotation with this view model and reset when the process dies, like
     * Q8 asks; nothing is persisted.
     */
    private val _editorViewSettings = MutableStateFlow(EditorViewSettings())
    val editorViewSettings: StateFlow<EditorViewSettings> = _editorViewSettings.asStateFlow()

    /** Document the next in-place save writes to; `null` until a file is opened (T-0013). */
    var currentDocument: SavableDocument? = null
        private set

    private var currentKey: DocumentKey? = null

    /** Version of the text that is on disk: the open result or the last successful save. */
    private var lastSavedVersion: Long = editorSession.version()
    private var documentId: Long = 0
    private var openJob: Job? = null

    /** Format detected by the last `open`; drafts encode with it (Q-T22-2). */
    private var currentFormat: DocumentFormat = DocumentFormat.NEW_FILE

    /** Draft autosave (T-0022); `null` when no [draftStore] was injected. */
    private val draftAutosave: DraftAutosaveController? =
        draftStore?.let { store ->
            DraftAutosaveController(
                store = store,
                session = editorSession,
                scope = viewModelScope,
                workDispatcher = workDispatcher,
                ioDispatcher = ioDispatcher,
                logger = logger,
            )
        }

    /** Identifies the active save, so a cancelled job cannot clear a newer request. */
    private var saveJob: Job? = null
    private var saveToken: Long = 0

    /** Distinguishes repeated "save as" requests for the UI's one-shot picker launch. */
    private var saveAsToken: Long = 0

    /** Identifies the active open, so a cancelled job cannot clear a newer request. */
    private var openToken: Long = 0
    private var pendingConfirmation: CompletableDeferred<Boolean>? = null

    /**
     * Document version whose syntax spans are cached and ready to draw (T-0020).
     * `0` means "plain text"; the editor view redraws when it changes.
     */
    private val _highlightVersion = MutableStateFlow(0L)
    val highlightVersion: StateFlow<Long> = _highlightVersion.asStateFlow()

    /**
     * Serialised background highlighting (T-0020 Q-T20-4). One worker parses, so the
     * `Send + !Sync` Rust session is never used concurrently; edits only enqueue and
     * never wait for a parse.
     */
    private val syntaxHighlight =
        SyntaxHighlightController(
            session = editorSession,
            scope = viewModelScope,
            // One worker coroutine serialises the `Send + !Sync` Rust session; a single
            // parse runs at a time even on a multi-threaded dispatcher.
            workerDispatcher = workDispatcher,
            logger = logger,
            onHighlighted = { version -> _highlightVersion.value = version },
        )

    init {
        viewModelScope.launch { refresh() }
        refreshEditHistory()
        // V1/V5 (T-0023): once the core version is on its way, restore the newest draft
        // off the main thread; startup never waits for the draft I/O.
        draftStore?.let { store -> viewModelScope.launch { recoverLatestDraft(store) } }
    }

    /** Calls the Rust core off the main thread and publishes the result. */
    suspend fun refresh() {
        _state.value =
            try {
                val version = withContext(workDispatcher) { bridge.ping() }
                MainUiState.Ready(version)
            } catch (e: Exception) {
                MainUiState.Error(e.message ?: e::class.java.simpleName)
            }
    }

    // region open flow

    /**
     * Starts opening [key]. Requests during an in-flight open are ignored, so the
     * provider is read and Rust loads at most one document at a time (V8).
     *
     * Opening is refused while a save is pending or running: releasing the target
     * URI's grant in the middle of a save transaction would break it (Q-T13-7, V9).
     */
    fun openDocument(key: DocumentKey) {
        if (openJob?.isActive == true) return
        if (_saveRequest.value != null || saveJob?.isActive == true) {
            logger("open: ignored while a save is pending (${key.uri})", null)
            return
        }
        val token = ++openToken
        _openError.value = null
        openJob = viewModelScope.launch { runOpen(key, token) }
    }

    /** Accepts the dialog described by [openRequest]: discard edits or open the large file. */
    fun confirmOpen() {
        pendingConfirmation?.complete(true)
    }

    /** Dismisses [openRequest] or cancels the in-flight read, keeping the current document. */
    fun cancelOpen() {
        // A pending prompt resumes with `false` so the coroutine can release the grant
        // it already took; only a read in progress is cancelled outright.
        val confirmation = pendingConfirmation
        if (confirmation != null) {
            confirmation.complete(false)
        } else {
            openJob?.cancel()
        }
    }

    /** Hides the one-shot [openError]. */
    fun dismissOpenError() {
        _openError.value = null
    }

    /**
     * Called by the editor view whenever the document version changes, which is the
     * main source of `dirty` (Q-T12-4). A successful save does not change the version,
     * so [runSave] recomputes it as well.
     */
    fun onDocumentVersionChanged(version: Long) {
        val dirty = version != lastSavedVersion
        if (_dirty.value != dirty) _dirty.value = dirty
        refreshEditHistory()
        if (dirty) scheduleDraft(version)
        // T-0020: coalesces edits and parses on the background worker; scrolling and
        // caret moves never reach this method.
        syntaxHighlight.onVersionChanged(version)
    }

    /** Writes a pending draft immediately; `MainActivity.onStop` calls this (Q-T22-1). */
    fun flushDraftNow() {
        draftAutosave?.flushNow()
    }

    private fun currentDraftKey(): DraftKey = currentKey?.let { DraftKey(it.uri) } ?: DraftKey.UNTITLED

    /** Hands the current version to the debounced autosave, off no thread (V7). */
    private fun scheduleDraft(version: Long) {
        val autosave = draftAutosave ?: return
        val document = _documentState.value
        val displayName =
            when (document) {
                DocumentUiState.Untitled -> DraftKey.UNTITLED_DISPLAY_NAME
                is DocumentUiState.Opened -> document.fileName
            }
        val path = (document as? DocumentUiState.Opened)?.path
        autosave.onVersionChanged(version, currentDraftKey(), currentFormat, path, displayName)
    }

    // region bottom action bar (T-0028)

    /** Turns Ctrl on or off; Shift is untouched (Q-T28-1). */
    fun toggleCtrl() {
        _actionBarState.update { it.toggledCtrl() }
    }

    /** Turns Shift on or off; Ctrl is untouched (Q-T28-1). */
    fun toggleShift() {
        _actionBarState.update { it.toggledShift() }
    }

    /** A non-modifier bottom-bar button released both modifiers (Q-T28-2). */
    fun onActionBarButtonPressed() {
        _actionBarState.update { it.otherButtonPressed() }
    }

    /** IME or hardware-key input in the editor releases Ctrl, not Shift (Q-T28-7). */
    fun onEditorInteraction() {
        _actionBarState.update { it.editorInputReceived() }
    }

    /**
     * Mirrors a physical Ctrl/Shift press or release (Q-T29-5). Only the visual
     * highlight changes: the touch toggles in [actionBarState] are untouched, so a
     * touch-activated Ctrl stays active after the physical key is released.
     */
    fun onHardwareModifiersChanged(
        ctrl: Boolean,
        shift: Boolean,
    ) {
        val state = HardwareModifiersState(ctrl = ctrl, shift = shift)
        if (_hardwareModifiers.value != state) _hardwareModifiers.value = state
    }

    /**
     * Lights [item] for a physical key the editor consumed (T-0033). `null` means the
     * key went up: the tint stays for [ACTION_BAR_TINT_MILLIS] after the release, the
     * same minimum as the touch feedback (T-0032), so a quick keypress is seen.
     *
     * A new key cancels a pending clear immediately, so only the current key lights.
     */
    fun onHardwareActionChanged(item: ActionBarItemId?) {
        hardwareActionClearJob?.cancel()
        hardwareActionClearJob = null
        if (item != null) {
            if (_hardwareAction.value != item) _hardwareAction.value = item
            return
        }
        if (_hardwareAction.value == null) return
        hardwareActionClearJob =
            viewModelScope.launch {
                delay(ACTION_BAR_TINT_MILLIS)
                _hardwareAction.value = null
            }
    }

    /** Recomputes [editHistoryState] from the session (T-0028, E1). */
    private fun refreshEditHistory() {
        val state = EditHistoryState(canUndo = editorSession.canUndo(), canRedo = editorSession.canRedo())
        if (_editHistoryState.value != state) _editHistoryState.value = state
    }

    // endregion

    // region editor view settings (T-0021)

    /** `A−` in the Edit menu: one point smaller, clamped at 8 sp (Q-T21-1). */
    fun decreaseTextSize() {
        _editorViewSettings.update { it.decreasedTextSize() }
    }

    /** `A+` in the Edit menu: one point larger, clamped at 32 sp. */
    fun increaseTextSize() {
        _editorViewSettings.update { it.increasedTextSize() }
    }

    /** Sets the font size from an arbitrary value; normalized by [EditorViewSettings]. */
    fun setTextSizeSp(textSizeSp: Float) {
        _editorViewSettings.update { it.withTextSize(textSizeSp) }
    }

    /** Shows or hides the line-number gutter (Q-T21-2). */
    fun setLineNumbersVisible(visible: Boolean) {
        _editorViewSettings.update { it.withLineNumbers(visible) }
    }

    /**
     * Turns soft wrap on or off (T-0034, Q7).
     *
     * Turning it off installs `columns_per_row = 0` synchronously in a background
     * coroutine. Turning it on waits for the editor view to report the display width
     * (it owns the `Paint` metrics) through [requestWrapColumns], which then rebuilds
     * the Rust visual index off the UI thread (ADR-0003 §5).
     */
    fun setSoftWrap(enabled: Boolean) {
        val wasEnabled = _editorViewSettings.value.softWrap
        _editorViewSettings.update { it.withSoftWrap(enabled) }
        if (wasEnabled && !enabled) requestWrapColumns(0)
    }

    /**
     * Rebuilds the visual index for [columnsPerRow] on the background dispatcher and
     * publishes the installed width (ADR-0003 §5, Q-T34-6).
     *
     * The editor view computes the column count from its text area width and calls this
     * when the width, the font size or the gutter changes; `0` disables wrapping. While
     * the rebuild runs, [EditorViewSettings.wrapBuilding] is `true` and the menu keeps
     * the checkbox disabled; the old index stays valid.
     */
    fun requestWrapColumns(columnsPerRow: Int) {
        val requested = if (_editorViewSettings.value.softWrap) columnsPerRow.coerceAtLeast(0) else 0
        if (requested == _editorViewSettings.value.wrapColumns && !_editorViewSettings.value.wrapBuilding) return
        _editorViewSettings.update { it.withWrapBuilding(true) }
        viewModelScope.launch {
            val result =
                try {
                    withContext(workDispatcher) { editorSession.setWrapColumns(requested) }
                } catch (error: RuntimeException) {
                    logger("setWrapColumns($requested) failed", error)
                    _editorViewSettings.update { it.withWrapBuilding(false) }
                    return@launch
                }
            _editorViewSettings.update {
                it.withWrapColumns(result.installedColumnsPerRow).withWrapBuilding(!result.complete)
            }
            if (!result.complete) {
                // The text changed during every attempt; try again when idle (ADR-0003 §5.3).
                delay(WRAP_RETRY_DELAY_MS)
                requestWrapColumns(requested)
            }
        }
    }

    // endregion

    private suspend fun runOpen(
        key: DocumentKey,
        token: Long,
    ) {
        var discardedDraftKey: DraftKey? = null
        try {
            if (editorSession.version() != lastSavedVersion) {
                _openRequest.value = OpenRequest.ConfirmDiscard
                if (!awaitConfirmation()) return
                discardedDraftKey = currentDraftKey()
            }
            // V5: once the read starts, draft I/O must not overlap it.
            draftAutosave?.pause()
            _openRequest.value = OpenRequest.Reading

            val readStarted = System.nanoTime()
            val document =
                try {
                    withContext(ioDispatcher) { documentIo.open(key) }
                } catch (e: DocumentReadException) {
                    publishFailure(readFailure(e), e)
                    return
                }
            val readNanos = System.nanoTime() - readStarted

            if (document.bytes.size > largeFileThresholdBytes) {
                _openRequest.value =
                    OpenRequest.ConfirmLargeFile(document.displayName, document.bytes.size.toLong())
                if (!awaitConfirmation()) {
                    releaseQuietly(key)
                    return
                }
            }

            val openStarted = System.nanoTime()
            val opened =
                try {
                    withContext(workDispatcher) { editorSession.open(document.bytes) }
                } catch (e: DocumentOpenException) {
                    publishFailure(openFailure(e), e)
                    releaseQuietly(key)
                    return
                }
            val openNanos = System.nanoTime() - openStarted

            val previousKey = currentKey
            currentKey = key
            currentDocument = document.savable
            lastSavedVersion = opened.version
            currentFormat = opened.format
            _dirty.value = false
            refreshEditHistory()
            documentId += 1
            _documentState.value =
                DocumentUiState.Opened(document.displayName, document.path, document.canWrite, documentId)
            // Q-T22-5: only after the new document really opened is the discarded
            // text's draft removed; a failed open keeps the draft for recovery.
            discardedDraftKey?.let { oldKey -> draftAutosave?.onDiscarded(oldKey) }
            // T-0020 Q-T20-2: the language follows the file name, never the path; the
            // first frame is already painted as plain text, spans arrive asynchronously.
            syntaxHighlight.onDocumentOpened(document.displayName)
            logger(
                "open: read=${readNanos / NANOS_PER_MILLI}ms" +
                    " decode=${openNanos / NANOS_PER_MILLI}ms" +
                    " bytes=${document.bytes.size} format=${opened.format}",
                null,
            )
            if (previousKey != null && previousKey != key) {
                // Q-T12-5: drop the grant of the replaced document.
                releaseQuietly(previousKey)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Never swallow: the stack trace goes to logcat and the UI gets a generic
            // message; the current document stays untouched (architecture.md §3.5).
            logger("open: unexpected failure for ${key.uri}", e)
            publishFailure(OpenFailure.Internal, e)
        } finally {
            draftAutosave?.resume()
            if (token == openToken) {
                _openRequest.value = null
                // Accept the next request as soon as the body is done, instead of
                // waiting for the job to be collected.
                openJob = null
            }
        }
    }

    private suspend fun awaitConfirmation(): Boolean {
        val confirmation = CompletableDeferred<Boolean>()
        pendingConfirmation = confirmation
        try {
            return confirmation.await()
        } finally {
            pendingConfirmation = null
        }
    }

    private suspend fun releaseQuietly(key: DocumentKey) {
        if (key == currentKey) return
        try {
            // A cancelled open must still drop the grant it took.
            withContext(NonCancellable + ioDispatcher) { documentIo.release(key) }
        } catch (e: Exception) {
            logger("open: releasing ${key.uri} failed", e)
        }
    }

    private fun publishFailure(
        failure: OpenFailure,
        cause: Throwable,
    ) {
        _openError.value = failure
        logger("open failed: $failure", cause)
    }

    private fun readFailure(e: DocumentReadException): OpenFailure =
        when (e) {
            is DocumentReadException.NotFound -> OpenFailure.FileNotFound
            is DocumentReadException.PermissionDenied -> OpenFailure.PermissionDenied
            is DocumentReadException.TooLarge -> OpenFailure.TooLarge(e.limitBytes)
            is DocumentReadException.Io -> OpenFailure.ReadFailed
        }

    private fun openFailure(e: DocumentOpenException): OpenFailure =
        when (e) {
            is DocumentOpenException.NotUtf8 -> OpenFailure.NotUtf8(e.offset)
            is DocumentOpenException.UnsupportedEncoding -> OpenFailure.UnsupportedEncoding(e.kind)
        }

    // endregion

    // region save flow (T-0013)

    /**
     * Saves the current document in place.
     *
     * Without a writable document (the in-memory `untitled.txt`, or a file opened
     * read-only) this only asks for a location: the request becomes
     * [SaveRequest.SaveAs] and [saveAs] performs the write once the picker returns a
     * URI (Q-T13-2/3/4). Repeated triggers during a save are ignored (V9).
     */
    fun saveDocument() {
        if (!beginSave()) return
        val reason = saveAsReason()
        if (reason != null) {
            requestSaveAs(reason)
            return
        }
        startSave(key = null)
    }

    /** Menu "Save as": always asks for a new location, even for a writable document. */
    fun saveAsNewDocument() {
        if (!beginSave()) return
        requestSaveAs(saveAsReason() ?: SaveAsReason.Manual)
    }

    /** Writes the buffer into [key], the URI returned by `ACTION_CREATE_DOCUMENT` (Q-T13-4). */
    fun saveAs(key: DocumentKey) {
        // A pending SaveAs request is exactly what this call answers, so it does not
        // block: only an open or a running transaction does.
        if (openJob?.isActive == true || saveJob?.isActive == true || isSaving) {
            logger("save as: ignored, another document operation is running", null)
            return
        }
        startSave(key)
    }

    /** Drops a pending [SaveRequest.SaveAs] (picker cancelled); a running save is never cancelled. */
    fun cancelSave() {
        if (isSaving) return
        _saveRequest.value = null
    }

    /** Hides the one-shot [saveOutcome]. */
    fun dismissSaveOutcome() {
        _saveOutcome.value = null
    }

    /** Hides the one-shot [recoveryOutcome] (T-0023, V12). */
    fun dismissRecoveryOutcome() {
        _recoveryOutcome.value = null
    }

    // region draft recovery (T-0023)

    /**
     * Restores the draft T-0022 wrote last, without asking: M1 shows the recovered text
     * as the current dirty document (Q-T23-1, Q-T23-2).
     *
     * Draft I/O is paused for the whole attempt so autosave cannot overwrite the draft
     * that is being read (V5, Q-T23-6); [DraftAutosaveController.resume] runs in
     * `finally`, including on failure and cancellation.
     */
    private suspend fun recoverLatestDraft(store: DraftStore) {
        val autosave = draftAutosave ?: return
        autosave.pause()
        try {
            val startupVersion = editorSession.version()
            val drafts =
                try {
                    withContext(ioDispatcher) {
                        // V1: strict order, expired drafts and stale .tmp files are gone
                        // before the candidates are listed.
                        store.deleteExpired(System.currentTimeMillis())
                        store.list()
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    logger("draft: listing for recovery failed", e)
                    return
                }
            // V5: no draft of any kind means the normal startup document stays; the older
            // drafts of other keys are kept untouched for M2 (V6).
            val latest = drafts.maxByOrNull { it.savedAtMillis } ?: return
            restoreDraft(store, latest, startupVersion)
        } finally {
            autosave.resume()
        }
    }

    /** Reads [metadata]'s payload, loads it into the session and publishes the outcome. */
    private suspend fun restoreDraft(
        store: DraftStore,
        metadata: DraftMetadata,
        startupVersion: Long,
    ) {
        _draftRecovery.value = DraftRecoveryState.Restoring(metadata.key)
        try {
            val record = readDraftForRecovery(store, metadata.key) ?: return
            val writable = adoptDraftDocument(record.key)
            // V8: the user typed or opened a file while the draft was being read; the
            // draft stays on disk and the user's text is untouched.
            if (!canApplyRecovery(startupVersion)) {
                logger("draft: recovery of ${record.key.value} abandoned, the document changed meanwhile", null)
                return
            }
            val opened = openDraftPayload(store, record) ?: return
            commitRestoredDraft(record, writable, opened)
            _recoveryOutcome.value = RecoveryOutcome.Restored(currentDisplayName(record.displayName))
            logger("draft: restored ${record.key.value} version=${record.documentVersion} format=${opened.format}", null)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Never swallow: the stack trace goes to logcat and the UI stays usable.
            logger("draft: restoring ${metadata.key.value} failed", e)
            _recoveryOutcome.value = RecoveryOutcome.Failed(DraftRecoveryFailure.Internal)
        } finally {
            _draftRecovery.value = DraftRecoveryState.Idle
        }
    }

    /**
     * The payload of [key], or `null` after publishing [DraftRecoveryFailure.Unreadable].
     * Q-T23-5: a draft that cannot be read is deleted so the next start does not fail again.
     */
    private suspend fun readDraftForRecovery(
        store: DraftStore,
        key: DraftKey,
    ): DraftRecord? {
        val record =
            try {
                withContext(ioDispatcher) { store.read(key) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger("draft: reading ${key.value} for recovery failed", e)
                _recoveryOutcome.value = RecoveryOutcome.Failed(DraftRecoveryFailure.Internal)
                return null
            }
        if (record != null) return record
        logger("draft: ${key.value} is unreadable; deleting it", null)
        deleteDraftQuietly(store, key)
        _recoveryOutcome.value = RecoveryOutcome.Failed(DraftRecoveryFailure.Unreadable)
        return null
    }

    /**
     * Handle for an opened file's draft: adopted without reading the original bytes, so a
     * file changed while the process was dead is never mistaken for the user's text
     * (Q-T23-3). `null` means read-only recovery (lost grant, or the `untitled` draft).
     */
    private suspend fun adoptDraftDocument(key: DraftKey): WritableDocument? {
        if (key == DraftKey.UNTITLED) return null
        return try {
            withContext(ioDispatcher) { documentIo.adopt(DocumentKey(key.value)) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // V4: losing the grant is not a failure of the recovery itself.
            logger("draft: adopting ${key.value} failed; restoring read-only", e)
            null
        }
    }

    /**
     * V8: recovery may only touch the session while it still holds the untouched startup
     * document and no file was opened meanwhile.
     */
    private fun canApplyRecovery(startupVersion: Long): Boolean =
        editorSession.version() == startupVersion && currentKey == null && !_dirty.value

    /**
     * Loads [record]'s payload, or `null` after publishing [DraftRecoveryFailure.InvalidPayload].
     * Q-T23-5: an unopenable payload is deleted as well.
     */
    private suspend fun openDraftPayload(
        store: DraftStore,
        record: DraftRecord,
    ): OpenedDocumentState? =
        try {
            withContext(workDispatcher) { editorSession.open(record.payload) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: DocumentOpenException) {
            logger("draft: payload of ${record.key.value} cannot be opened; deleting it", e)
            deleteDraftQuietly(store, record.key)
            _recoveryOutcome.value = RecoveryOutcome.Failed(DraftRecoveryFailure.InvalidPayload)
            null
        }

    /**
     * Publishes the restored document: dirty on purpose, because nothing was written to
     * the file yet (Q-T23-6). The draft itself is kept until a save or the discard path
     * removes it.
     *
     * `lastSavedVersion = opened.version - 1` makes `dirty` true without faking a save;
     * the version moved by `open` cannot change during this synchronous block, and
     * `open` always returns at least 2 (the session starts at 1), so this is not stale.
     */
    private fun commitRestoredDraft(
        record: DraftRecord,
        writable: WritableDocument?,
        opened: OpenedDocumentState,
    ) {
        currentFormat = opened.format
        documentId += 1
        if (record.key == DraftKey.UNTITLED) {
            currentKey = null
            currentDocument = null
            _documentState.value = DocumentUiState.Untitled
        } else {
            currentKey = DocumentKey(record.key.value)
            currentDocument = writable?.savable
            _documentState.value =
                DocumentUiState.Opened(
                    fileName = writable?.displayName ?: record.displayName,
                    path = writable?.path ?: record.path ?: record.key.value,
                    canWrite = writable?.canWrite == true,
                    documentId = documentId,
                )
        }
        lastSavedVersion = opened.version - 1
        _dirty.value = true
        // `open` clears the Rust history, so Undo/Redo are disabled for the restored text.
        refreshEditHistory()
        // T-0020: highlight the restored file by its name; an untitled draft is plain text.
        syntaxHighlight.onDocumentOpened(
            if (record.key == DraftKey.UNTITLED) null else (writable?.displayName ?: record.displayName),
        )
    }

    /** Title of the restored document, used by the one-shot [RecoveryOutcome.Restored]. */
    private fun currentDisplayName(fallback: String): String =
        when (val document = _documentState.value) {
            DocumentUiState.Untitled -> DraftKey.UNTITLED_DISPLAY_NAME
            is DocumentUiState.Opened -> document.fileName
        }.ifEmpty { fallback }

    /** Deletes a corrupt draft; a failure only logs, it must not fail the startup. */
    private suspend fun deleteDraftQuietly(
        store: DraftStore,
        key: DraftKey,
    ) {
        try {
            withContext(NonCancellable + ioDispatcher) { store.delete(key) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger("draft: deleting ${key.value} failed", e)
        }
    }

    // endregion

    /** `true` when this save trigger may start: nothing else is opening, saving or picking. */
    private fun beginSave(): Boolean {
        if (openJob?.isActive == true || saveJob?.isActive == true || _saveRequest.value != null) {
            logger("save: ignored, another document operation is running", null)
            return false
        }
        return true
    }

    /** Save target when no new location is needed; `null` means the save must ask for one. */
    private fun saveAsReason(): SaveAsReason? =
        when (val documentState = _documentState.value) {
            DocumentUiState.Untitled -> SaveAsReason.Untitled
            is DocumentUiState.Opened ->
                if (documentState.canWrite && currentDocument != null) {
                    null
                } else {
                    SaveAsReason.ReadOnly
                }
        }

    private fun requestSaveAs(reason: SaveAsReason) {
        _saveRequest.value = SaveRequest.SaveAs(reason, ++saveAsToken)
    }

    private fun startSave(key: DocumentKey?) {
        val token = ++saveToken
        _saveRequest.value = SaveRequest.Saving
        saveJob = viewModelScope.launch { runSave(key, token) }
    }

    /**
     * Encodes the text in Rust, writes it through [documentSaver] and publishes the
     * result. Failures leave the document, the saved version and `dirty` untouched
     * (V4, V6).
     */
    private suspend fun runSave(
        key: DocumentKey?,
        token: Long,
    ) {
        // V5: draft I/O must not overlap a 10 MB save transaction.
        draftAutosave?.pause()
        val previousDraftKey = currentDraftKey()
        var needsDraftWrite = false
        try {
            val target =
                if (key != null) {
                    adoptTarget(key) ?: return
                } else {
                    inPlaceTarget() ?: return publishInternal("save: no document to write")
                }

            // Encoding a 10 MB document allocates and runs the codec in Rust: never on
            // the UI thread (architecture.md §3.4, V10).
            val encodeStarted = System.nanoTime()
            val encoded =
                try {
                    withContext(workDispatcher) { editorSession.encode(editorSession.format()) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    logger("save: encoding failed", e)
                    _saveOutcome.value = SaveOutcome.Failed(SaveFailure.Internal)
                    return
                }
            val encodeNanos = System.nanoTime() - encodeStarted

            val saveStarted = System.nanoTime()
            val result = documentSaver.save(target.savable, encoded.bytes)
            val saveNanos = System.nanoTime() - saveStarted

            when (result) {
                SaveResult.Success ->
                    needsDraftWrite = onSaved(target, encoded, encodeNanos, saveNanos, previousDraftKey)
                is SaveResult.Failure ->
                    publishSaveFailure(result)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Never swallow: the stack trace goes to logcat and the UI gets a generic
            // message; the current document stays untouched (architecture.md §3.5).
            logger("save: unexpected failure for ${key?.uri}", e)
            _saveOutcome.value = SaveOutcome.Failed(SaveFailure.Internal)
        } finally {
            if (token == saveToken) {
                _saveRequest.value = null
                saveJob = null
            }
            draftAutosave?.resume()
            // Q-T13-5: edits made while the save ran still need a draft, now that the
            // saved-version marker moved (V5).
            if (needsDraftWrite && _dirty.value) scheduleDraft(editorSession.version())
        }
    }

    private suspend fun adoptTarget(key: DocumentKey): SaveTarget? =
        try {
            SaveTarget.of(withContext(ioDispatcher) { documentIo.adopt(key) })
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger("save: adopting ${key.uri} failed", e)
            _saveOutcome.value = SaveOutcome.Failed(SaveFailure.Internal)
            null
        }

    private fun inPlaceTarget(): SaveTarget? {
        val savable = currentDocument ?: return null
        val documentState = _documentState.value as? DocumentUiState.Opened ?: return null
        return SaveTarget(
            displayName = documentState.fileName,
            path = documentState.path,
            canWrite = documentState.canWrite,
            savable = savable,
            adopted = null,
        )
    }

    private suspend fun onSaved(
        target: SaveTarget,
        encoded: EncodedDocument,
        encodeNanos: Long,
        saveNanos: Long,
        previousDraftKey: DraftKey,
    ): Boolean {
        val adopted = target.adopted
        if (adopted != null) {
            // Q-T13-3/7: the text did not change, so the editor keeps its viewport and
            // the old grant is dropped only after the new document is the current one.
            switchTo(adopted)
        }
        lastSavedVersion = encoded.version
        refreshDirty()
        refreshEditHistory()
        // T-0020: "save as" may give the document its first (or a new) extension.
        syntaxHighlight.onFileNameChanged(target.displayName)
        val stillDirty = _dirty.value
        draftAutosave?.let { autosave ->
            // Q-T22-5: the bytes on disk are current, so the draft is redundant. A
            // save-as also discards the old document's draft.
            val savedKey = currentDraftKey()
            autosave.onSaved(savedKey, encoded.version)
            if (savedKey != previousDraftKey) autosave.onSaved(previousDraftKey, encoded.version)
        }
        logger(
            "save: encode=${encodeNanos / NANOS_PER_MILLI}ms" +
                " save=${saveNanos / NANOS_PER_MILLI}ms" +
                " bytes=${encoded.bytes.size} version=${encoded.version} stillDirty=$stillDirty",
            null,
        )
        _saveOutcome.value = SaveOutcome.Saved(target.displayName, stillDirty)
        return stillDirty
    }

    private suspend fun switchTo(adopted: WritableDocument) {
        val previousKey = currentKey
        currentKey = adopted.key
        currentDocument = adopted.savable
        // Same `documentId`: the text is unchanged, so the editor must not reset its
        // viewport, caret or scroll position on a save-as.
        _documentState.value =
            DocumentUiState.Opened(adopted.displayName, adopted.path, adopted.canWrite, documentId)
        if (previousKey != null && previousKey != adopted.key) {
            releaseQuietly(previousKey)
        }
    }

    /**
     * `dirty` after a save: the version on disk versus the version in the buffer. They
     * differ when the user edited during the save (version drift, Q-T13-5, V8).
     */
    private fun refreshDirty() {
        val dirty = editorSession.version() != lastSavedVersion
        if (_dirty.value != dirty) _dirty.value = dirty
    }

    private fun publishSaveFailure(failure: SaveResult.Failure) {
        val backupPath = failure.backupPath
        val mapped =
            if (!failure.originalPreserved && backupPath != null) {
                SaveFailure.BackupLost(failure.stage, backupPath)
            } else {
                // `originalPreserved = false` without a path cannot happen for
                // AtomicDocumentSaver; treat it as a normal write failure.
                SaveFailure.WriteFailed(failure.stage)
            }
        _saveOutcome.value = SaveOutcome.Failed(mapped)
        logger("save failed: stage=${failure.stage} originalPreserved=${failure.originalPreserved}", failure.cause)
        failure.restoreCause?.let { logger("save: restoring the original failed", it) }
    }

    private fun publishInternal(message: String) {
        logger(message, null)
        _saveOutcome.value = SaveOutcome.Failed(SaveFailure.Internal)
    }

    /** Resolved save target: the current document or a freshly created one. */
    private class SaveTarget(
        val displayName: String,
        val path: String,
        val canWrite: Boolean,
        val savable: SavableDocument,
        /** Non-null when the target came from `ACTION_CREATE_DOCUMENT`. */
        val adopted: WritableDocument?,
    ) {
        companion object {
            fun of(document: WritableDocument): SaveTarget =
                SaveTarget(
                    displayName = document.displayName,
                    path = document.path,
                    canWrite = document.canWrite,
                    savable = document.savable,
                    adopted = document,
                )
        }
    }

    // endregion

    override fun onCleared() {
        syntaxHighlight.cancel()
        editorSession.close()
    }

    companion object {
        /** Q6/Q-T12-3: files above 10 MiB ask before opening. */
        const val LARGE_FILE_THRESHOLD_BYTES: Long = 10L * 1024 * 1024

        private const val NANOS_PER_MILLI = 1_000_000L

        /** Q-T34-6: wait this long before retrying a rebuild whose version moved on. */
        private const val WRAP_RETRY_DELAY_MS = 500L
    }
}
