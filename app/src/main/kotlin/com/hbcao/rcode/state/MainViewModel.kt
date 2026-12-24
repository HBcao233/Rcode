package com.hbcao.rcode.state

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.hbcao.rcode.bridge.CoreBridge
import com.hbcao.rcode.editor.DocumentFormat
import com.hbcao.rcode.editor.DocumentOpenException
import com.hbcao.rcode.editor.EditorSessionApi
import com.hbcao.rcode.editor.EditorViewport
import com.hbcao.rcode.editor.EncodedDocument
import com.hbcao.rcode.editor.OpenedDocumentState
import com.hbcao.rcode.platform.document.DocumentBaseline
import com.hbcao.rcode.platform.document.DocumentFingerprint
import com.hbcao.rcode.platform.document.DocumentIo
import com.hbcao.rcode.platform.document.DocumentKey
import com.hbcao.rcode.platform.document.DocumentProbeFailure
import com.hbcao.rcode.platform.document.DocumentProbeResult
import com.hbcao.rcode.platform.document.DocumentReadException
import com.hbcao.rcode.platform.document.DocumentSaver
import com.hbcao.rcode.platform.document.ReadDocument
import com.hbcao.rcode.platform.document.SavableDocument
import com.hbcao.rcode.platform.document.SaveResult
import com.hbcao.rcode.platform.document.WritableDocument
import com.hbcao.rcode.platform.draft.DraftMetadata
import com.hbcao.rcode.platform.draft.DraftRecord
import com.hbcao.rcode.platform.draft.DraftStore
import com.hbcao.rcode.platform.draft.DraftWriteResult
import com.hbcao.rcode.platform.draft.NoOpDraftStore
import com.hbcao.rcode.platform.session.SessionSnapshot
import com.hbcao.rcode.platform.session.SessionSnapshotStore
import com.hbcao.rcode.platform.session.SessionTab
import com.hbcao.rcode.platform.settings.ThemeLaunchHint
import com.hbcao.rcode.platform.workspace.RootCheck
import com.hbcao.rcode.platform.workspace.TreeEntryKind
import com.hbcao.rcode.platform.workspace.TreeGrant
import com.hbcao.rcode.platform.workspace.TreePermissions
import com.hbcao.rcode.platform.workspace.WorkspaceFailure
import com.hbcao.rcode.platform.workspace.WorkspaceFileOperations
import com.hbcao.rcode.platform.workspace.WorkspaceGrantRefs
import com.hbcao.rcode.platform.workspace.WorkspaceKey
import com.hbcao.rcode.platform.workspace.WorkspaceOperationError
import com.hbcao.rcode.platform.workspace.WorkspaceRecoveryPolicy
import com.hbcao.rcode.platform.workspace.WorkspaceRestoreOutcome
import com.hbcao.rcode.platform.workspace.WorkspaceRootProbe
import com.hbcao.rcode.platform.workspace.WorkspaceState
import com.hbcao.rcode.platform.workspace.WorkspaceStore
import com.hbcao.rcode.platform.workspace.grantSourceFor
import com.hbcao.rcode.platform.workspace.treeDocumentKey
import com.hbcao.rcode.platform.workspace.treeKeyOf
import com.hbcao.rcode.state.session.DocumentSession
import com.hbcao.rcode.state.session.DocumentSessionHost
import com.hbcao.rcode.state.session.EditorSessionFactory
import com.hbcao.rcode.state.session.HistoryBudgetController
import com.hbcao.rcode.state.session.MemoryPressureController
import com.hbcao.rcode.state.session.SessionSnapshotWriter
import com.hbcao.rcode.state.session.TabUiState
import com.hbcao.rcode.state.session.TabViewState
import com.hbcao.rcode.state.workspace.FileTreeController
import com.hbcao.rcode.state.workspace.FileTreeState
import com.hbcao.rcode.state.workspace.TreeNameError
import com.hbcao.rcode.state.workspace.WorkspaceClipboardEntry
import com.hbcao.rcode.state.workspace.WorkspaceTreeSource
import com.hbcao.rcode.state.workspace.childRelativePath
import com.hbcao.rcode.state.workspace.parentRelativePath
import com.hbcao.rcode.state.workspace.uniquePastedName
import com.hbcao.rcode.state.workspace.validateTreeEntryName
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Owns the editing session and the "open file" / "save" flows.
 *
 * Text itself stays in Rust; this view model keeps only the document handle
 * (`uri` + display name + [SavableDocument]) and the version the text had when it was
 * loaded or last saved, which is how `dirty` is derived.
 */
class MainViewModel(
    private val bridge: CoreBridge,
    /** Creates the Rust session of a new tab; fake in JVM tests. */
    private val sessionFactory: EditorSessionFactory,
    private val documentIo: DocumentIo,
    /** Save transaction; [com.hbcao.rcode.platform.document.AtomicDocumentSaver] in production. */
    private val documentSaver: DocumentSaver,
    private val workDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    /** Files larger than this ask for confirmation before opening (Q6). */
    private val largeFileThresholdBytes: Long = LARGE_FILE_THRESHOLD_BYTES,
    /** Soft hint threshold over all tabs; overridable for JVM tests. */
    private val memoryPressureThresholdBytes: Long = MemoryPressureController.DEFAULT_THRESHOLD_BYTES,
    /** Hysteresis reset; overridable for JVM tests. */
    private val memoryPressureResetBytes: Long = MemoryPressureController.DEFAULT_RESET_BYTES,
    /** Receives open timings and failures for logcat; never shown to the user. */
    private val logger: (String, Throwable?) -> Unit = { _, _ -> },
    /**
     * Application-private draft storage; `null` disables draft autosave, as
     * in most JVM tests. The production activity passes a `FileDraftStore`.
     */
    private val draftStore: DraftStore? = null,
    /**
     * Application-private tab set of the previous process; `null` disables the
     * snapshot, as in most JVM tests. The production activity passes a
     * `FileSessionSnapshotStore`.
     */
    private val snapshotStore: SessionSnapshotStore? = null,
    /**
     * Persisted settings. Reads the whole global layer and merges it
     * with the active tab's in-memory overrides; the editor still never calls a setter,
     * only the settings page does. `null` keeps the in-memory defaults, which is what
     * most JVM tests use.
     */
    private val settingsRepository: SettingsRepository? = null,
    /**
     * Independent DataStore for the single current workspace; `null` disables workspace
     * persistence, as in most JVM tests.
     */
    private val workspaceStore: WorkspaceStore? = null,
    /** Tree-root grant policy; `null` disables workspace selection. */
    private val treePermissions: TreePermissions? = null,
    /** One-shot root listing check; `null` disables workspace selection. */
    private val workspaceRootProbe: WorkspaceRootProbe? = null,
    /** Creates lazy directory-listing sessions for the active workspace tree. */
    private val workspaceTreeSessionFactory: ((WorkspaceKey) -> WorkspaceTreeSource)? = null,
    /** Builds a tree document URI for a directory entry's provider document id. */
    private val workspaceDocumentKeyBuilder: (WorkspaceKey, String) -> DocumentKey = ::treeDocumentKey,
    /** SAF file-tree mutations; `null` disables file operations in JVM tests. */
    private val workspaceFileOperations: WorkspaceFileOperations? = null,
    /**
     * Synchronous mirror of `theme_mode` for the first frame. `null` in most
     * JVM tests; the activity injects a file-backed hint so a dark setting does not
     * flash the light palette before DataStore emits.
     */
    private val themeLaunchHint: ThemeLaunchHint? = null,
    /**
     * Theme mode read from [themeLaunchHint] before the settings Flow arrives.
     * It only seeds [persistedSettings]; the Flow overwrites it (and fixes a stale
     * hint) as soon as DataStore answers.
     */
    initialThemeMode: ThemeMode = ThemeMode.DEFAULT,
) : ViewModel() {
    /** Tabs in display order and the active one. */
    private val documentHost = DocumentSessionHost(sessionFactory, logger = logger)

    /** Immutable tab snapshots for the (future) tab strip. */
    val tabs: StateFlow<List<TabUiState>> = documentHost.tabs

    /** Stable identity of the active tab. */
    val activeTabId: StateFlow<Long> = documentHost.activeTabId

    /** The tab the editor, open and save flows operate on. */
    private val activeDocument: DocumentSession get() = documentHost.activeSession

    /** Session of the active tab; survives configuration changes with this ViewModel. */
    val editorSession: EditorSessionApi get() = activeDocument.session

    /** Coalesced session-snapshot writes; `null` when no store was injected. */
    private val snapshotWriter =
        snapshotStore?.let { store ->
            SessionSnapshotWriter(store = store, scope = viewModelScope, ioDispatcher = ioDispatcher, logger = logger)
        }

    private val _state = MutableStateFlow<MainUiState>(MainUiState.Loading)
    val state: StateFlow<MainUiState> = _state.asStateFlow()

    private val _documentState = MutableStateFlow<DocumentUiState>(documentHost.activeDocumentState())
    val documentState: StateFlow<DocumentUiState> = _documentState.asStateFlow()

    /** Non-null while a confirmation dialog (or a read) is in flight. */
    private val _openRequest = MutableStateFlow<OpenRequest?>(null)
    val openRequest: StateFlow<OpenRequest?> = _openRequest.asStateFlow()

    /** One-shot failure of the last open attempt; dismissed by the UI. */
    private val _openError = MutableStateFlow<OpenFailure?>(null)
    val openError: StateFlow<OpenFailure?> = _openError.asStateFlow()

    /**
     * Restored tabs whose file could not be read, keyed by tab id.
     *
     * The map is the single source of truth: the published banner is derived from it and
     * the active tab, so a write while the tab is active is always visible.
     */
    private val unavailableDocuments =
        MutableStateFlow<Map<Long, UnavailableDocument>>(emptyMap())
    val unavailableDocument: StateFlow<UnavailableDocument?> =
        combine(activeTabId, unavailableDocuments) { tabId, docs -> docs[tabId] }
            .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** Pending "pick the file again" for an [UnavailableDocument]; the UI opens the picker. */
    private val _relinkRequest = MutableStateFlow<RelinkRequest?>(null)
    val relinkRequest: StateFlow<RelinkRequest?> = _relinkRequest.asStateFlow()

    /** Per-tab unresolved external conflicts; the UI only shows the active tab's one. */
    private val externalConflicts = MutableStateFlow<Map<Long, ExternalConflict>>(emptyMap())
    val externalConflict: StateFlow<ExternalConflict?> =
        combine(activeTabId, externalConflicts) { tabId, conflicts -> conflicts[tabId] }
            .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** One-shot notice for a failed probe or reload; dismissed by the UI. */
    private val _externalChangeNotice = MutableStateFlow<ExternalChangeNotice?>(null)
    val externalChangeNotice: StateFlow<ExternalChangeNotice?> = _externalChangeNotice.asStateFlow()

    /** Fingerprints the user already dismissed with Cancel, keyed by tab id. */
    private val dismissedExternalFingerprints = mutableMapOf<Long, DocumentFingerprint>()

    /** Active overwrite attempts, restored as unresolved conflicts if the write fails. */
    private val pendingOverwriteConflicts = mutableMapOf<Long, ExternalConflict>()

    /** One in-flight probe per tab, shared only for the same document snapshot. */
    private val probeJobs = mutableMapOf<Long, InFlightProbe>()

    /** Tabs with an in-place reload currently applying its result. */
    private val reloadingTabs = mutableSetOf<Long>()

    /** Tabs whose probe already reported their deleted backing file. */
    private val deletedBackingFiles = mutableSetOf<Long>()

    /** Transient save state: a running transaction or a pending "save as" picker. */
    private val _saveRequest = MutableStateFlow<SaveRequest?>(null)
    val saveRequest: StateFlow<SaveRequest?> = _saveRequest.asStateFlow()

    /** One-shot result of the last save; dismissed by the UI after it is shown. */
    private val _saveOutcome = MutableStateFlow<SaveOutcome?>(null)
    val saveOutcome: StateFlow<SaveOutcome?> = _saveOutcome.asStateFlow()

    /** `true` while a save transaction runs; open/save-as entries are ignored meanwhile. */
    val isSaving: Boolean get() = _saveRequest.value is SaveRequest.Saving

    /** Startup draft recovery: non-idle only while the newest draft is restored. */
    private val _draftRecovery = MutableStateFlow<DraftRecoveryState>(DraftRecoveryState.Idle)
    val draftRecovery: StateFlow<DraftRecoveryState> = _draftRecovery.asStateFlow()

    /** One-shot result of the startup recovery; dismissed by the UI after it is shown. */
    private val _recoveryOutcome = MutableStateFlow<RecoveryOutcome?>(null)
    val recoveryOutcome: StateFlow<RecoveryOutcome?> = _recoveryOutcome.asStateFlow()

    /** `session.version() != lastSavedVersion`: unsaved edits. */
    private val _dirty = MutableStateFlow(false)
    val dirty: StateFlow<Boolean> = _dirty.asStateFlow()

    /** Ctrl / Shift toggles of the bottom action bar. */
    private val _actionBarState = MutableStateFlow(ActionBarState())
    val actionBarState: StateFlow<ActionBarState> = _actionBarState.asStateFlow()

    /** Physical Ctrl/Shift held on a hardware keyboard. */
    private val _hardwareModifiers = MutableStateFlow(HardwareModifiersState())
    val hardwareModifiers: StateFlow<HardwareModifiersState> = _hardwareModifiers.asStateFlow()

    /**
     * Bottom-bar button lit by a non-modifier hardware key, e.g. the Tab
     * button while the physical Tab is held. `null` means nothing is highlighted.
     */
    private val _hardwareAction = MutableStateFlow<ActionBarItemId?>(null)
    val hardwareAction: StateFlow<ActionBarItemId?> = _hardwareAction.asStateFlow()

    private var hardwareActionClearJob: Job? = null

    /** Undo / Redo availability of the bottom action bar. */
    private val _editHistoryState = MutableStateFlow(EditHistoryState())
    val editHistoryState: StateFlow<EditHistoryState> = _editHistoryState.asStateFlow()

    /**
     * Effective editor view settings of the active tab.
     *
     * They are the merge of the code defaults, the global layer and the active tab's
     * in-memory overrides; the runtime visual-index fields
     * (`wrapColumns`, `wrapBuilding`, `installedTabWidth`) are preserved by the merge.
     * Rotation keeps them with this view model, a process restart falls back to the
     * global layer.
     */
    private val _editorViewSettings = MutableStateFlow(EditorViewSettings())
    val editorViewSettings: StateFlow<EditorViewSettings> = _editorViewSettings.asStateFlow()

    /**
     * Per-tab session overrides. The `Edit` menu writes here;
     * the settings page never does. The container is memory-only and keyed by `tabId`.
     */
    private val tabSettingsOverrides = TabSettingsOverrides()

    /**
     * Global settings as stored: what the settings page shows and edits.
     *
     * It never contains a session override, so opening the page cannot accidentally
     * write a temporary `Edit`-menu value back to DataStore.
     */
    private val _persistedSettings = MutableStateFlow(PersistedSettings(themeMode = initialThemeMode))
    val persistedSettings: StateFlow<PersistedSettings> = _persistedSettings.asStateFlow()

    /**
     * Value of the last global font-size write the Flow has not echoed yet.
     *
     * Without it a stepper tapped faster than the DataStore round trip would base every
     * tap on the same displayed value and drop the extra steps.
     */
    private var pendingTextSizeSp: Int? = null

    /** Same as [pendingTextSizeSp], for the global tab width. */
    private var pendingTabWidth: Int? = null

    /** Document the next in-place save writes to; `null` until a file is opened. */
    val currentDocument: SavableDocument? get() = activeDocument.document

    private val currentKey: DocumentKey? get() = activeDocument.documentKey

    /** Version of the text that is on disk: the open result or the last successful save. */
    private var lastSavedVersion: Long
        get() = activeDocument.lastSavedVersion
        set(value) {
            activeDocument.lastSavedVersion = value
        }

    /** Identity of the active `EditorSession`; assigned by the host, never incremented here. */
    private val documentId: Long get() = activeDocument.documentId
    private var openJob: Job? = null

    /** Load of an unloaded restored tab; freezes the tab strip while it runs. */
    private var loadJob: Job? = null

    /** Read of a re-picked file into an unavailable tab. */
    private var relinkJob: Job? = null

    /** Distinguishes repeated relink requests for the UI's one-shot picker launch. */
    private var relinkToken: Long = 0

    /**
     * `true` once the startup recovery decided what the tab set is. Snapshot writes are
     * suppressed before that: an early `onStop` must not overwrite the saved tab set
     * with the single startup placeholder.
     */
    private var sessionRecoveryFinished = false

    /**
     * `true` once the startup recovery attempt settled (succeeded or failed).
     *
     * Snapshot writes stay gated by [sessionRecoveryFinished] so a failed recovery
     * cannot overwrite the saved tab set, while foreground external checks only wait
     * for the attempt itself.
     */
    private var sessionRecoverySettled = false

    /** Format detected by the last `open`; drafts encode with it. */
    private var currentFormat: DocumentFormat
        get() = activeDocument.format
        set(value) {
            activeDocument.format = value
        }

    /** Draft autosave of the active tab; `null` when no store was injected. */
    private val draftAutosave: DraftAutosaveController? get() = activeDocument.draftAutosave

    /** Identifies the active save, so a cancelled job cannot clear a newer request. */
    private var saveJob: Job? = null
    private var saveToken: Long = 0

    /** Distinguishes repeated "save as" requests for the UI's one-shot picker launch. */
    private var saveAsToken: Long = 0

    /** Identifies the active open, so a cancelled job cannot clear a newer request. */
    private var openToken: Long = 0
    private var pendingConfirmation: CompletableDeferred<Boolean>? = null

    /**
     * Document version whose syntax spans are cached and ready to draw.
     * `0` means "plain text"; the editor view redraws when it changes.
     */
    private val _highlightVersion = MutableStateFlow(0L)
    val highlightVersion: StateFlow<Long> = _highlightVersion.asStateFlow()

    /**
     * Serialised background highlighting. One worker parses, so the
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
            // Closing a tab is deferred to the worker, after its cancelled pass exits
            // and its span cache was released. Only sessions that no tab
            // references any more are closed, so `onCleared` cannot close twice.
            // Only sessions that no tab references are closed by the worker callback;
            // `closingSessions` lets `onCleared` avoid closing one twice.
            onSessionClosed = { closed ->
                closingSessions.remove(closed)
                closed.close()
            },
        )

    /** Sessions queued for a close by the highlight worker; see `onCleared`. */
    private val closingSessions =
        java.util.concurrent.ConcurrentHashMap
            .newKeySet<EditorSessionApi>()

    /** Global 128 MiB undo budget across all tabs. */
    private val historyBudget =
        HistoryBudgetController(
            scope = viewModelScope,
            workDispatcher = workDispatcher,
            sessions = { documentHost.allSessions() },
            activeTabId = { documentHost.activeTabId.value },
            logger = logger,
            onTrimmed = { trimmed ->
                viewModelScope.launch {
                    if (trimmed.contains(documentHost.activeTabId.value)) refreshEditHistory()
                    documentHost.refresh()
                }
            },
        )

    /** 200 MiB / 180 MiB soft hint over all tabs. */
    private val memoryPressureController =
        MemoryPressureController(
            sessions = { documentHost.allSessions() },
            thresholdBytes = memoryPressureThresholdBytes,
            resetBytes = memoryPressureResetBytes,
        )

    /**
     * `true` while the total decoded size of all tabs is at or above 200 MiB.
     * The UI offers the soft hint once per crossing and never blocks
     * opening or editing; dropping below 180 MiB resets it (hysteresis).
     */
    val memoryPressure: StateFlow<Boolean> = memoryPressureController.pressure

    /** One-shot request to close a dirty tab with Save / Discard / Cancel. */
    private val _closeRequest = MutableStateFlow<CloseRequest?>(null)
    val closeRequest: StateFlow<CloseRequest?> = _closeRequest.asStateFlow()

    /** The current workspace and whether its tree grant/root is still usable. */
    private val _workspaceUiState = MutableStateFlow<WorkspaceUiState>(WorkspaceUiState.None)
    val workspaceUiState: StateFlow<WorkspaceUiState> = _workspaceUiState.asStateFlow()

    /** One-shot failure of the last workspace selection; dismissed by the UI. */
    private val _workspaceFailure = MutableStateFlow<WorkspaceFailure?>(null)
    val workspaceFailure: StateFlow<WorkspaceFailure?> = _workspaceFailure.asStateFlow()

    /** Retained old tree grants and the tabs still referencing them. */
    private val workspaceGrantRefs = WorkspaceGrantRefs(logger = logger)

    /** In-flight workspace selection; ignored requests while active. */
    private var workspaceJob: Job? = null

    /** Serialises workspace recovery, selection and tree-grant release. */
    private val workspaceMutex = Mutex()

    /** Lazy file-tree state of the active workspace; memory only except expanded paths. */
    private val fileTreeController =
        FileTreeController(
            scope = viewModelScope,
            sessionFactory = workspaceTreeSessionFactory,
            store = workspaceStore,
            ioDispatcher = ioDispatcher,
            documentUriFor = { key, documentId -> workspaceDocumentKeyBuilder(key, documentId).uri },
            logger = logger,
        )

    /** File-tree drawer state (rows, loading/errors, ignore toggle, active highlight). */
    val fileTreeState: StateFlow<FileTreeState> = fileTreeController.state

    /** One-shot result of the last file-tree operation. */
    private val _fileOperationNotice = MutableStateFlow<FileOperationNotice?>(null)
    val fileOperationNotice: StateFlow<FileOperationNotice?> = _fileOperationNotice.asStateFlow()

    /** In-flight file-tree mutation; cancelled on workspace change, close or clear. */
    private var fileOperationJob: Job? = null
    private var fileOperationToken: Long = 0L
    private var fileOperationRunning = false

    /** Completion of a tab-close dialog opened by a folder operation. */
    private var operationCloseCompletion: CompletableDeferred<Boolean>? = null
    private var operationCloseTabId: Long? = null

    /** Distinguishes repeated close requests for the UI's one-shot dialog. */
    private var closeToken = 0L

    /**
     * Tab whose close is waiting for its save transaction to finish.
     * Non-null while the tab strip is frozen for that close.
     */
    private var pendingCloseTabId: Long? = null

    /**
     * The editor view that receives the tab hand-over, attached by
     * `MainScreen` and detached when the `AndroidView` leaves the composition.
     */
    private var viewport: EditorViewport? = null

    /**
     * `true` while the settings overlay covers the editor.
     *
     * Kept here so a re-created editor view (rotation with the page open) is suppressed
     * again in [attachEditorViewport] before it can take focus.
     */
    private var editorInputSuppressed: Boolean = false

    /**
     * Width installs that are in flight, keyed by tab, so the merge and the editor
     * view cannot start the same rebuild twice in one frame.
     */
    private var pendingWrapRequest: Pair<Long, Int>? = null
    private var pendingTabWidthRequest: Pair<Long, Int>? = null

    /** Debounced low-frequency memory check while editing. */
    private var memoryCheckJob: Job? = null

    /**
     * Serialises visual-index installs (`setWrapColumns` / `setTabWidth`). The Rust
     * calls are lock-free during their rebuild but install under the document lock;
     * serialising them here keeps the last install consistent with the latest text,
     * wrap width and tab width. The Rust side also checks a visual generation, so a
     * concurrent call cannot install a stale pair.
     */
    private val visualIndexMutex = Mutex()

    init {
        attachDraftAutosave(activeDocument)
        viewModelScope.launch { refresh() }
        refreshEditHistory()
        documentHost.refresh()
        memoryPressureController.check()
        observeSettings()
        // Once the core version is on its way, restore the saved
        // tab set (or the newest draft on first upgrade) off the main thread; startup
        // never waits for the draft I/O.
        if (draftStore != null || snapshotStore != null) {
            viewModelScope.launch { recoverSession() }
        }
        if (workspaceStore != null) {
            viewModelScope.launch { restoreWorkspace() }
        }
        viewModelScope.launch {
            combine(tabs, activeTabId) { tabList, activeId ->
                tabList.firstOrNull { it.tabId == activeId }?.documentKey?.uri
            }.distinctUntilChanged()
                .collect { uri -> fileTreeController.setActiveDocumentUri(uri) }
        }
    }

    /**
     * Wires the settings layers.
     *
     * The global layer arrives asynchronously from DataStore; the session layer is a
     * per-tab in-memory map. The merge is recomputed for the **active** tab, so a
     * session change and a global change both become the effective
     * [editorViewSettings]. The editor never writes the repository: only the settings
     * page does.
     */
    private fun observeSettings() {
        settingsRepository?.let { repository ->
            viewModelScope.launch {
                while (true) {
                    repository.settings.collect { stored ->
                        _persistedSettings.value = stored
                        // Keep the first-frame hint in sync with the source of truth,
                        // so the next cold start does not flash the wrong palette.
                        themeLaunchHint?.write(stored.themeMode)
                        // A write this session made is now visible, so the steppers
                        // rebase on it instead of on their own pending value.
                        pendingTextSizeSp = null
                        pendingTabWidth = null
                    }
                    // Repository emits the defaults once and then completes
                    // when a read failed; without a re-collect the page would stay
                    // frozen on those defaults for the rest of the process.
                    logger("settings: global flow ended, re-reading", null)
                    delay(SETTINGS_REREAD_DELAY_MS)
                }
            }
        }
        viewModelScope.launch {
            combine(
                _persistedSettings,
                tabSettingsOverrides.overrides,
                documentHost.activeTabId,
            ) { global, overrides, tabId ->
                SettingsMerge.merge(
                    defaults = PersistedSettings(),
                    global = global,
                    overrides = overrides[tabId],
                )
            }.distinctUntilChanged()
                .collect { merged -> applyEffectiveSettings(merged) }
        }
    }

    /**
     * Projects [merged] onto the active tab's settings.
     *
     * The runtime visual-index fields are kept by [SettingsMerge.applyTo]. A soft-wrap
     * change that turns wrapping off releases the Rust row index even when no editor
     * view is attached (JVM tests, background tabs); a tab-width change goes through
     * [requestTabWidth] so existing `\t` characters are laid out with the new width.
     * Turning soft wrap on waits for the attached view to report its
     * display width.
     */
    private fun applyEffectiveSettings(merged: PersistedSettings) {
        val previous = _editorViewSettings.value
        val next = SettingsMerge.applyTo(previous, merged)
        if (next == previous) return
        _editorViewSettings.value = next
        if (previous.softWrap && !next.softWrap) requestWrapColumns(0)
        if (next.tabWidth != activeDocument.installedTabWidth) requestTabWidth(next.tabWidth)
    }

    /**
     * Covers or uncovers the editor with the settings page.
     *
     * The overlay keeps the editor in the composition, so its `EditorView` must stop
     * taking keyboard input; otherwise a hardware keyboard or an IME could edit the
     * hidden document while the page is open (V6).
     */
    fun setEditorInputSuppressed(suppressed: Boolean) {
        editorInputSuppressed = suppressed
        viewport?.setInputSuppressed(suppressed)
    }

    /** Creates the per-tab autosave controller after the session was installed. */
    private fun attachDraftAutosave(tab: DocumentSession) {
        tab.draftAutosave =
            draftStore?.let { store ->
                DraftAutosaveController(
                    store = store,
                    session = tab.session,
                    scope = viewModelScope,
                    workDispatcher = workDispatcher,
                    ioDispatcher = ioDispatcher,
                    logger = logger,
                )
            }
    }

    /** Republishes the active tab's projection after a tab switch or identity change. */
    private fun publishActive() {
        val tab = activeDocument
        _documentState.value = tab.documentState
        _dirty.value = tab.dirty
        refreshEditHistory()
        documentHost.refresh()
    }

    /** Debounces a memory check to about once every two seconds while editing. */
    private fun scheduleMemoryCheck() {
        memoryCheckJob?.cancel()
        memoryCheckJob =
            viewModelScope.launch {
                delay(MEMORY_CHECK_DELAY_MS)
                memoryPressureController.check()
            }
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
     * provider is read and Rust loads at most one document at a time.
     *
     * Opening is refused while a save is pending or running: releasing the target
     * URI's grant in the middle of a save transaction would break it.
     */
    fun openDocument(
        key: DocumentKey,
        treeRelativePath: String? = null,
    ) {
        if (openJob?.isActive == true) return
        if (reloadingTabs.isNotEmpty()) {
            logger("open: ignored while a tab is reloading (${key.uri})", null)
            return
        }
        if (loadJob?.isActive == true) {
            logger("open: ignored while another tab is loading (${key.uri})", null)
            return
        }
        if (_saveRequest.value != null || saveJob?.isActive == true) {
            logger("open: ignored while a save is pending (${key.uri})", null)
            return
        }
        // the close dialog (or the save that answers it) owns the tabs; opening
        // a file would switch tabs behind it and break the "close the active tab" rule.
        if (_closeRequest.value != null || pendingCloseTabId != null) {
            logger("open: ignored while a close is pending (${key.uri})", null)
            return
        }
        // a URI that is already open activates its tab; it is not read
        // or opened a second time, so it cannot get two drafts or two writers.
        documentHost.findByUri(key.uri)?.let { existing ->
            activateSession(existing.tabId)
            return
        }
        val token = ++openToken
        _openError.value = null
        openJob = viewModelScope.launch { runOpen(key, token, treeRelativePath) }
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

    // region external change detection

    /** Hides the one-shot [externalChangeNotice]. */
    fun dismissExternalChangeNotice() {
        _externalChangeNotice.value = null
    }

    /**
     * Called when the activity returns to the foreground (`MainActivity.onStart`).
     *
     * Only the active tab is checked, and only once startup recovery and other
     * document operations have settled; rotation-driven repeats merge with an
     * in-flight probe. The file tree is deliberately not refreshed.
     */
    fun onAppForeground() {
        if ((draftStore != null || snapshotStore != null) && !sessionRecoverySettled) return
        if (reloadingTabs.isNotEmpty() || anotherOperationRunning()) {
            logger("external: foreground check skipped while another operation runs", null)
            return
        }
        launchExternalCheck(activeDocument)
    }

    private fun anotherOperationRunning(): Boolean =
        openJob?.isActive == true ||
            loadJob?.isActive == true ||
            relinkJob?.isActive == true ||
            saveJob?.isActive == true ||
            _saveRequest.value != null ||
            _openRequest.value != null ||
            _closeRequest.value != null ||
            pendingCloseTabId != null ||
            workspaceJob?.isActive == true ||
            fileOperationRunning

    /**
     * `true` while an operation owns the document identity or its backing file, so an
     * asynchronous probe result must be dropped instead of acting on stale state.
     */
    private fun externalResultBlocked(tab: DocumentSession): Boolean =
        tab.isSaving ||
            openJob?.isActive == true ||
            relinkJob?.isActive == true ||
            saveJob?.isActive == true ||
            _saveRequest.value != null ||
            _closeRequest.value != null ||
            pendingCloseTabId != null ||
            reloadingTabs.isNotEmpty() ||
            workspaceJob?.isActive == true ||
            fileOperationRunning

    /**
     * `true` when an in-place reload must not start. [fromSave] allows the clean-save
     * path in `runSave`, which already owns the save/request flags for this tab.
     */
    private fun reloadBlocked(
        tab: DocumentSession,
        fromSave: Boolean,
    ): Boolean =
        (!fromSave && (tab.isSaving || saveJob?.isActive == true || _saveRequest.value != null)) ||
            openJob?.isActive == true ||
            relinkJob?.isActive == true ||
            _closeRequest.value != null ||
            pendingCloseTabId != null ||
            reloadingTabs.isNotEmpty() ||
            workspaceJob?.isActive == true ||
            fileOperationRunning

    /** Applies the user's choice from the modal [ExternalConflict] dialog. */
    fun resolveExternalConflict(action: ExternalConflictAction) {
        val tabId = activeTabId.value
        val conflict = externalConflicts.value[tabId] ?: return
        if (action == ExternalConflictAction.Diff) return
        val tab = documentHost.find(tabId)
        if (tab == null) {
            externalConflicts.update { it - tabId }
            return
        }
        when (action) {
            ExternalConflictAction.Cancel -> {
                externalConflicts.update { it - tabId }
                dismissedExternalFingerprints[tabId] = conflict.fingerprint
            }

            ExternalConflictAction.Reload -> {
                if (tabId in reloadingTabs || anotherOperationRunning()) {
                    logger("external: reload ignored while another operation runs", null)
                    return
                }
                externalConflicts.update { it - tabId }
                dismissedExternalFingerprints.remove(tabId)
                viewModelScope.launch { reloadTab(tab) }
            }

            ExternalConflictAction.Overwrite -> {
                val reason = saveAsReasonFor(tab)
                if (!beginSave()) return
                externalConflicts.update { it - tabId }
                dismissedExternalFingerprints.remove(tabId)
                pendingOverwriteConflicts[tabId] = conflict
                if (reason != null) {
                    requestSaveAs(reason)
                } else {
                    startSave(key = null, skipConflictCheck = true)
                }
            }

            ExternalConflictAction.Diff -> Unit
        }
    }

    private data class ExternalCheckSnapshot(
        val tabId: Long,
        val documentId: Long,
        val key: DocumentKey,
        val baseline: DocumentBaseline,
        val generation: Long,
    )

    private class InFlightProbe(
        val snapshot: ExternalCheckSnapshot,
        val job: Deferred<DocumentProbeResult>,
    )

    private fun snapshotForCheck(tab: DocumentSession): ExternalCheckSnapshot? {
        if (tab.unloaded) return null
        if (unavailableDocuments.value.containsKey(tab.tabId)) return null
        val key = tab.documentKey ?: return null
        val baseline = tab.baseline ?: return null
        return ExternalCheckSnapshot(
            tabId = tab.tabId,
            documentId = tab.documentId,
            key = key,
            baseline = baseline,
            generation = tab.documentGeneration,
        )
    }

    private fun isStillCurrent(
        tab: DocumentSession,
        snapshot: ExternalCheckSnapshot,
    ): Boolean {
        if (documentHost.find(snapshot.tabId) !== tab) return false
        if (tab.documentId != snapshot.documentId) return false
        if (tab.documentKey != snapshot.key) return false
        if (tab.baseline != snapshot.baseline) return false
        if (tab.documentGeneration != snapshot.generation) return false
        return true
    }

    private fun launchExternalCheck(tab: DocumentSession) {
        val snapshot = snapshotForCheck(tab) ?: return
        val existing = probeJobs[snapshot.tabId]
        if (existing != null && existing.job.isActive && existing.snapshot == snapshot) return
        viewModelScope.launch {
            val result = probeSafely(snapshot)
            val current = documentHost.find(snapshot.tabId) ?: return@launch
            if (current !== tab || !isStillCurrent(current, snapshot)) return@launch
            if (documentHost.activeSession !== current) return@launch
            if (externalResultBlocked(current)) {
                logger("external: dropping probe result for tab=${current.tabId}; another operation runs", null)
                return@launch
            }
            when (result) {
                DocumentProbeResult.NoBaseline, DocumentProbeResult.Unchanged -> {
                    deletedBackingFiles.remove(current.tabId)
                }
                is DocumentProbeResult.Failed -> {
                    if (result.failure == DocumentProbeFailure.NotFound) {
                        logger("external: ${snapshot.key.uri} was deleted", null)
                        val firstObservation = deletedBackingFiles.add(current.tabId)
                        markFileDeletedDirty(current)
                        if (firstObservation) {
                            _externalChangeNotice.value = ExternalChangeNotice.FileDeleted
                        }
                    } else {
                        logger("external: probing ${snapshot.key.uri} failed: ${result.failure}", null)
                        _externalChangeNotice.value = ExternalChangeNotice.ProbeFailed
                    }
                }
                is DocumentProbeResult.Changed -> {
                    deletedBackingFiles.remove(current.tabId)
                    if (current.dirty) {
                        showConflictIfNeeded(current, result.fingerprint)
                    } else {
                        reloadTab(current)
                    }
                }
            }
        }
    }

    private suspend fun probeSafely(snapshot: ExternalCheckSnapshot): DocumentProbeResult =
        try {
            probeExternal(snapshot)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger("external: probing ${snapshot.key.uri} threw", e)
            DocumentProbeResult.Failed(DocumentProbeFailure.Io)
        }

    private suspend fun probeExternal(snapshot: ExternalCheckSnapshot): DocumentProbeResult {
        val existing = probeJobs[snapshot.tabId]
        if (existing != null && existing.job.isActive) {
            if (existing.snapshot == snapshot) return existing.job.await()
            existing.job.cancel()
        }
        val created =
            viewModelScope.async(ioDispatcher) {
                documentIo.probe(snapshot.key, grantSourceFor(snapshot.key), snapshot.baseline)
            }
        val entry = InFlightProbe(snapshot, created)
        probeJobs[snapshot.tabId] = entry
        return try {
            created.await()
        } finally {
            if (probeJobs[snapshot.tabId] === entry) probeJobs.remove(snapshot.tabId)
        }
    }

    /** Makes [tab] dirty after its backing file disappeared so saving falls back to Save as. */
    private fun markFileDeletedDirty(tab: DocumentSession) {
        if (!tab.dirty) {
            tab.lastSavedVersion = tab.session.version() - 1
            documentHost.refresh()
            if (documentHost.activeSession === tab) publishActive()
            scheduleSnapshot()
        }
        if (documentHost.activeSession === tab) scheduleDraft(tab.session.version())
    }

    private fun showConflictIfNeeded(
        tab: DocumentSession,
        fingerprint: DocumentFingerprint,
    ) {
        if (dismissedExternalFingerprints[tab.tabId] == fingerprint) return
        externalConflicts.update {
            it + (tab.tabId to ExternalConflict(tab.tabId, tab.displayName, fingerprint))
        }
    }

    private fun showConflictForced(
        tab: DocumentSession,
        fingerprint: DocumentFingerprint,
    ) {
        dismissedExternalFingerprints.remove(tab.tabId)
        externalConflicts.update {
            it + (tab.tabId to ExternalConflict(tab.tabId, tab.displayName, fingerprint))
        }
    }

    private suspend fun currentFingerprint(
        tab: DocumentSession,
        key: DocumentKey,
        baseline: DocumentBaseline,
    ): DocumentFingerprint {
        val probe =
            probeSafely(
                ExternalCheckSnapshot(
                    tabId = tab.tabId,
                    documentId = tab.documentId,
                    key = key,
                    baseline = baseline,
                    generation = tab.documentGeneration,
                ),
            )
        if (probe is DocumentProbeResult.Changed) return probe.fingerprint
        return DocumentFingerprint(
            size = baseline.size,
            lastModifiedMillis = baseline.lastModifiedMillis,
            headSha256 = baseline.headSha256,
        )
    }

    /**
     * Replaces the whole buffer of [tab] with the file on disk as one undoable edit,
     * keeping its `tabId`, `documentId`, undo history, caret position (clamped/snapped),
     * selection collapse and scroll offsets.
     */
    private suspend fun reloadTab(
        tab: DocumentSession,
        fromSave: Boolean = false,
    ): Boolean {
        val key = tab.documentKey ?: return false
        if (reloadBlocked(tab, fromSave)) return false
        if (!reloadingTabs.add(tab.tabId)) return false
        val isActive = documentHost.activeSession === tab
        var reloadingSet = false
        if (isActive) {
            viewport?.takeIf { it.isComposing() }?.commitComposition()
            leaveActiveTab()
            viewport?.setReloading(true)
            reloadingSet = true
        }
        try {
            val beforeView = tab.viewState
            val beforeDocumentId = tab.documentId
            val beforeKey = tab.documentKey
            val beforeBaseline = tab.baseline
            val beforeGeneration = tab.documentGeneration
            val beforeVersion = tab.session.version()
            val document =
                try {
                    readDocument(key)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: DocumentReadException) {
                    logger("external: reloading ${key.uri} failed", e)
                    _externalChangeNotice.value = ExternalChangeNotice.ReloadFailed
                    return false
                } catch (e: Exception) {
                    logger("external: reloading ${key.uri} threw", e)
                    _externalChangeNotice.value = ExternalChangeNotice.ReloadFailed
                    return false
                }
            val stillCurrent =
                documentHost.find(tab.tabId) === tab &&
                    tab.documentId == beforeDocumentId &&
                    tab.documentKey == beforeKey &&
                    tab.baseline == beforeBaseline &&
                    tab.documentGeneration == beforeGeneration &&
                    tab.session.version() == beforeVersion
            if (!stillCurrent) return false
            val opened =
                try {
                    withContext(workDispatcher) { tab.session.replaceDocument(document.bytes) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: DocumentOpenException) {
                    logger("external: decoding ${key.uri} for reload failed", e)
                    _externalChangeNotice.value = ExternalChangeNotice.ReloadFailed
                    return false
                } catch (e: Exception) {
                    logger("external: replacing ${key.uri} for reload failed", e)
                    _externalChangeNotice.value = ExternalChangeNotice.ReloadFailed
                    return false
                }
            val stillSameDocument =
                documentHost.find(tab.tabId) === tab &&
                    tab.documentId == beforeDocumentId &&
                    tab.documentKey == beforeKey &&
                    tab.baseline == beforeBaseline &&
                    tab.documentGeneration == beforeGeneration
            if (!stillSameDocument) {
                logger("external: reload of ${key.uri} was superseded while replacing text", null)
                return false
            }
            val concurrentEdit = tab.session.version() != opened.version
            if (concurrentEdit) {
                logger("external: reload of ${key.uri} kept a concurrent edit", null)
            }
            val selection = tab.session.setSelection(beforeView.caretByte, beforeView.caretByte)
            tab.viewState = beforeView.copy(caretByte = selection.endByte)
            documentHost.updateDocumentMetadata(
                tab = tab,
                documentKey = key,
                displayName = document.displayName,
                path = document.path,
                canWrite = document.canWrite,
                document = document.savable,
                version = opened.version,
                format = opened.format,
                baseline = document.baseline,
            )
            unavailableDocuments.update { it - tab.tabId }
            externalConflicts.update { it - tab.tabId }
            dismissedExternalFingerprints.remove(tab.tabId)
            pendingOverwriteConflicts.remove(tab.tabId)
            val autosave = tab.draftAutosave
            if (autosave != null) {
                autosave.onDiscarded(tab.tabId)
            } else {
                deleteDraftQuietly(draftStore ?: NoOpDraftStore, tab.tabId)
            }
            if (documentHost.activeSession === tab) {
                if (reloadingSet) {
                    viewport?.setReloading(false)
                    reloadingSet = false
                }
                tab.session.setLanguageHint(null)
                _highlightVersion.value = 0L
                syntaxHighlight.onDocumentOpened(tab.session, tab.displayName)
                prepareActiveVisualSettings(tab)
                viewport?.applyInstalledVisualState(tab.installedTabWidth, tab.installedWrapColumns)
                viewport?.reloadDocument(tab.viewState.scrollX, tab.viewState.scrollY)
                publishActive()
            } else {
                documentHost.refresh()
            }
            if (concurrentEdit && tab.dirty && documentHost.activeSession === tab) {
                scheduleDraft(tab.session.version())
            }
            historyBudget.checkSoon()
            memoryPressureController.check()
            scheduleSnapshot()
            logger(
                "external: reloaded tab=${tab.tabId} version=${opened.version}" +
                    " format=${opened.format} baselineSize=${document.baseline.size}",
                null,
            )
            return true
        } finally {
            if (reloadingSet) viewport?.setReloading(false)
            reloadingTabs.remove(tab.tabId)
        }
    }

    // endregion

    // region workspace

    /** Hides the one-shot [workspaceFailure]. */
    fun dismissWorkspaceFailure() {
        _workspaceFailure.value = null
    }

    /** Lists the workspace root the first time the file-tree drawer opens. */
    fun onFileTreeDrawerOpened() {
        fileTreeController.onDrawerOpened()
    }

    /** Expands or collapses the tree directory at [relativePath]. */
    fun toggleFileTreeDirectory(relativePath: String) {
        fileTreeController.toggleDirectory(relativePath)
    }

    /** Retries a failed tree directory listing; `""` retries the root. */
    fun retryFileTreeDirectory(relativePath: String) {
        fileTreeController.retry(relativePath)
    }

    /** Session-only switch that hides ignored entries from the tree. */
    fun setHideIgnoredFiles(hide: Boolean) {
        fileTreeController.setHideIgnored(hide)
    }

    /** Reloads the workspace tree from the root, restoring expanded directories. */
    fun refreshFileTree() {
        fileTreeController.refresh()
    }

    /** Cancels an in-flight file-tree refresh. */
    fun cancelFileTreeRefresh() {
        fileTreeController.cancelRefresh()
    }

    /**
     * Opens the tree document [documentId] of the active workspace through the normal
     * open flow, reusing its tree grant and the existing tab rules.
     */
    fun openTreeDocument(
        documentId: String,
        relativePath: String? = null,
    ) {
        val active = _workspaceUiState.value as? WorkspaceUiState.Active ?: return
        openDocument(workspaceDocumentKeyBuilder(active.workspace.key, documentId), relativePath)
    }

    /** Hides the one-shot file operation notice. */
    fun dismissFileOperationNotice() {
        _fileOperationNotice.value = null
    }

    /** Validates a create/rename name against format rules and cached siblings. */
    fun validateTreeName(
        parentPath: String,
        rawName: String,
        excludeName: String? = null,
    ): TreeNameError? =
        validateTreeEntryName(
            raw = rawName,
            existingNames = fileTreeController.siblingNames(parentPath),
            excludeName = excludeName,
        )

    /** Copies a tree entry reference into the in-memory workspace clipboard. */
    fun copyTreeEntry(
        relativePath: String,
        documentId: String,
        parentDocumentId: String,
        name: String,
        isDirectory: Boolean,
    ) {
        val active = _workspaceUiState.value as? WorkspaceUiState.Active ?: return
        if (active.failure != null || fileOperationRunning) return
        fileTreeController.setClipboard(
            WorkspaceClipboardEntry(
                treeKey = active.workspace.key,
                documentId = documentId,
                parentDocumentId = parentDocumentId,
                relativePath = relativePath,
                name = name,
                kind = if (isDirectory) TreeEntryKind.DIRECTORY else TreeEntryKind.FILE,
                isCut = false,
            ),
        )
    }

    /** Marks a tree entry as cut in the in-memory workspace clipboard. */
    fun cutTreeEntry(
        relativePath: String,
        documentId: String,
        parentDocumentId: String,
        name: String,
        isDirectory: Boolean,
    ) {
        val active = _workspaceUiState.value as? WorkspaceUiState.Active ?: return
        if (active.failure != null || !active.workspace.canWrite || fileOperationRunning) return
        fileTreeController.setClipboard(
            WorkspaceClipboardEntry(
                treeKey = active.workspace.key,
                documentId = documentId,
                parentDocumentId = parentDocumentId,
                relativePath = relativePath,
                name = name,
                kind = if (isDirectory) TreeEntryKind.DIRECTORY else TreeEntryKind.FILE,
                isCut = true,
            ),
        )
    }

    /** Creates a file or folder under [parentPath] and refreshes that directory. */
    fun createTreeEntry(
        parentPath: String,
        parentDocumentId: String,
        name: String,
        isDirectory: Boolean,
    ) {
        val trimmed = name.trim()
        val kind = if (isDirectory) TreeEntryKind.DIRECTORY else TreeEntryKind.FILE
        val noticeKind = if (isDirectory) FileOperationKind.CREATE_FOLDER else FileOperationKind.CREATE_FILE
        launchTreeOperation(noticeKind, trimmed) { workspace, token, ops ->
            val existing = ops.entryNames(workspace.key, parentDocumentId)
            if (validateTreeEntryName(trimmed, existing) != null) {
                throw WorkspaceOperationError.Io()
            }
            val created = ops.create(workspace.key, parentDocumentId, trimmed, kind)
            if (!isCurrentOperation(token, workspace.key)) return@launchTreeOperation
            fileTreeController.invalidateAfterCreate(parentPath)
            val newPath = childRelativePath(parentPath, created.name)
            if (kind == TreeEntryKind.FILE) openDocument(created.key, newPath)
            _fileOperationNotice.value = FileOperationNotice.Success(noticeKind, created.name)
        }
    }

    /** Renames a file or folder and keeps affected tabs consistent. */
    fun renameTreeEntry(
        relativePath: String,
        documentId: String,
        parentDocumentId: String,
        currentName: String,
        isDirectory: Boolean,
        newName: String,
    ) {
        val trimmed = newName.trim()
        val parentPath = parentRelativePath(relativePath)
        val kind = if (isDirectory) TreeEntryKind.DIRECTORY else TreeEntryKind.FILE
        launchTreeOperation(FileOperationKind.RENAME, trimmed) { workspace, token, ops ->
            val existing = ops.entryNames(workspace.key, parentDocumentId)
            if (validateTreeEntryName(trimmed, existing, excludeName = currentName) != null) {
                throw WorkspaceOperationError.Io()
            }
            val newPath = childRelativePath(parentPath, trimmed)
            if (isDirectory) {
                if (!closeAffectedFolderTabs(workspace.key, relativePath, FileOperationKind.RENAME)) {
                    return@launchTreeOperation
                }
                if (!isCurrentOperation(token, workspace.key)) return@launchTreeOperation
            }
            val renamed =
                ops.rename(
                    tree = workspace.key,
                    parentDocumentId = parentDocumentId,
                    documentId = documentId,
                    currentName = currentName,
                    kind = kind,
                    newName = trimmed,
                )
            if (!isCurrentOperation(token, workspace.key)) return@launchTreeOperation
            if (kind == TreeEntryKind.FILE) {
                val oldKey = workspaceDocumentKeyBuilder(workspace.key, documentId)
                updateOpenTabAfterRename(workspace.key, oldKey, renamed, newPath)
            }
            fileTreeController.invalidateAfterRename(relativePath, newPath, isDirectory)
            _fileOperationNotice.value = FileOperationNotice.Success(FileOperationKind.RENAME, renamed.name)
        }
    }

    /** Deletes a file or folder; affected tabs become dirty drafts. */
    fun deleteTreeEntry(
        relativePath: String,
        documentId: String,
        parentDocumentId: String,
        name: String,
        isDirectory: Boolean,
    ) {
        val parentPath = parentRelativePath(relativePath)
        val kind = if (isDirectory) TreeEntryKind.DIRECTORY else TreeEntryKind.FILE
        launchTreeOperation(FileOperationKind.DELETE, name) { workspace, token, ops ->
            ops.delete(workspace.key, documentId, kind)
            if (!isCurrentOperation(token, workspace.key)) return@launchTreeOperation
            val targetKey = workspaceDocumentKeyBuilder(workspace.key, documentId)
            val affected =
                documentHost.allSessions().filter { tab ->
                    val key = tab.documentKey ?: return@filter false
                    if (treeKeyOf(key) != workspace.key) return@filter false
                    if (!isDirectory) return@filter key == targetKey
                    val path = tab.treeRelativePath ?: return@filter false
                    path == relativePath || path.startsWith("$relativePath/")
                }
            for (tab in affected) convertTabToDraft(tab)
            fileTreeController.invalidateAfterDelete(parentPath, relativePath, isDirectory)
            publishActive()
            scheduleSnapshot()
            _fileOperationNotice.value = FileOperationNotice.Success(FileOperationKind.DELETE, name)
        }
    }

    /** Pastes the workspace clipboard into the target folder or root. */
    fun pasteTreeEntry(
        targetPath: String,
        targetDocumentId: String,
    ) {
        val clipboard = fileTreeState.value.clipboard ?: return
        val noticeKind = if (clipboard.isCut) FileOperationKind.MOVE else FileOperationKind.COPY
        launchTreeOperation(noticeKind, clipboard.name) { workspace, token, ops ->
            if (clipboard.treeKey != workspace.key) return@launchTreeOperation
            if (clipboard.isCut && clipboard.parentDocumentId == targetDocumentId) {
                logger("workspace: same-directory cut/paste ignored", null)
                return@launchTreeOperation
            }
            if (clipboard.kind == TreeEntryKind.DIRECTORY &&
                (targetPath == clipboard.relativePath || targetPath.startsWith("${clipboard.relativePath}/"))
            ) {
                throw WorkspaceOperationError.Io()
            }
            val existing = ops.entryNames(workspace.key, targetDocumentId)
            val targetName = uniquePastedName(clipboard.name, existing)
            val targetRelative = childRelativePath(targetPath, targetName)
            if (clipboard.isCut) {
                val moved =
                    ops.move(
                        tree = workspace.key,
                        sourceParentDocumentId = clipboard.parentDocumentId,
                        sourceDocumentId = clipboard.documentId,
                        sourceName = clipboard.name,
                        sourceKind = clipboard.kind,
                        targetParentDocumentId = targetDocumentId,
                        targetName = targetName,
                    )
                if (!isCurrentOperation(token, workspace.key)) return@launchTreeOperation
                if (clipboard.kind == TreeEntryKind.FILE) {
                    val oldKey = workspaceDocumentKeyBuilder(workspace.key, clipboard.documentId)
                    updateOpenTabAfterRename(workspace.key, oldKey, moved, targetRelative)
                }
                fileTreeController.invalidateAfterMove(
                    sourceParentPath = parentRelativePath(clipboard.relativePath),
                    targetParentPath = targetPath,
                    sourcePath = clipboard.relativePath,
                    targetPath = targetRelative,
                    isDirectory = clipboard.kind == TreeEntryKind.DIRECTORY,
                )
                if (fileTreeState.value.clipboard == clipboard) fileTreeController.clearClipboard()
                _fileOperationNotice.value = FileOperationNotice.Success(noticeKind, moved.name)
            } else {
                val copied =
                    ops.copy(
                        tree = workspace.key,
                        sourceDocumentId = clipboard.documentId,
                        sourceName = clipboard.name,
                        sourceKind = clipboard.kind,
                        targetParentDocumentId = targetDocumentId,
                        targetName = targetName,
                    )
                if (!isCurrentOperation(token, workspace.key)) return@launchTreeOperation
                fileTreeController.invalidateAfterCreate(targetPath)
                _fileOperationNotice.value = FileOperationNotice.Success(noticeKind, copied.name)
            }
        }
    }

    /** Closes the current folder, keeping tabs as dirty drafts. */
    fun closeWorkspaceFolder() {
        if (reloadingTabs.isNotEmpty()) {
            logger("workspace: ignored close folder while a tab is reloading", null)
            return
        }
        val active = _workspaceUiState.value as? WorkspaceUiState.Active ?: return
        val workspaceKey = active.workspace.key
        cancelFileOperation()
        workspaceJob?.cancel()
        workspaceJob = null
        _workspaceFailure.value = null
        _fileOperationNotice.value = null
        val token = ++fileOperationToken
        fileOperationRunning = true
        fileTreeController.setOperationInProgress(true)
        fileOperationJob =
            viewModelScope.launch {
                try {
                    val store = workspaceStore
                    if (store != null) {
                        try {
                            withContext(NonCancellable + ioDispatcher) { store.clear() }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            logger("workspace: clearing the stored workspace failed", e)
                        }
                    }
                    val affected =
                        documentHost.allSessions().filter { tab ->
                            tab.documentKey?.let { treeKeyOf(it) == workspaceKey } == true
                        }
                    for (tab in affected) convertTabToDraft(tab)
                    workspaceMutex.withLock {
                        val documents = documentHost.allSessions().mapNotNull { it.documentKey?.uri }
                        val release = workspaceGrantRefs.deactivate(documents)
                        if (token == fileOperationToken) {
                            publishWorkspaceState(WorkspaceUiState.None)
                        }
                        val permissions = treePermissions
                        if (permissions != null) releaseTreeGrantsLocked(permissions, release)
                    }
                    if (token == fileOperationToken) {
                        publishActive()
                        scheduleSnapshot()
                        _fileOperationNotice.value =
                            FileOperationNotice.Success(
                                FileOperationKind.CLOSE_FOLDER,
                                active.workspace.displayName,
                            )
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    logger("workspace: closing the folder failed", e)
                    if (token == fileOperationToken) {
                        _fileOperationNotice.value =
                            FileOperationNotice.Failure(
                                FileOperationKind.CLOSE_FOLDER,
                                WorkspaceOperationError.Io(e),
                            )
                    }
                } finally {
                    if (token == fileOperationToken) {
                        fileOperationRunning = false
                        fileOperationJob = null
                        fileTreeController.setOperationInProgress(false)
                    }
                }
            }
    }

    private fun launchTreeOperation(
        kind: FileOperationKind,
        name: String,
        block: suspend (WorkspaceState, Long, WorkspaceFileOperations) -> Unit,
    ) {
        val ops = workspaceFileOperations ?: return
        if (fileOperationJob?.isActive == true || fileOperationRunning) {
            logger("workspace: ignored $kind while another file operation is running", null)
            return
        }
        val active = _workspaceUiState.value as? WorkspaceUiState.Active ?: return
        if (active.failure != null || !active.workspace.canWrite) return
        if (openJob?.isActive == true ||
            loadJob?.isActive == true ||
            relinkJob?.isActive == true ||
            saveJob?.isActive == true ||
            _saveRequest.value != null ||
            _closeRequest.value != null ||
            pendingCloseTabId != null ||
            workspaceJob?.isActive == true ||
            reloadingTabs.isNotEmpty()
        ) {
            logger("workspace: ignored $kind of $name while another operation is running", null)
            return
        }
        _fileOperationNotice.value = null
        val token = ++fileOperationToken
        val workspace = active.workspace
        fileOperationRunning = true
        fileTreeController.setOperationInProgress(true)
        fileOperationJob =
            viewModelScope.launch {
                try {
                    if (token != fileOperationToken) return@launch
                    block(workspace, token, ops)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: WorkspaceOperationError) {
                    logger("workspace: $kind of $name failed: ${e.message}", e)
                    if (isCurrentOperation(token, workspace.key)) {
                        _fileOperationNotice.value = FileOperationNotice.Failure(kind, e)
                    }
                } catch (e: Exception) {
                    logger("workspace: unexpected failure during $kind of $name", e)
                    if (isCurrentOperation(token, workspace.key)) {
                        _fileOperationNotice.value =
                            FileOperationNotice.Failure(kind, WorkspaceOperationError.Io(e))
                    }
                } finally {
                    if (token == fileOperationToken) {
                        fileOperationRunning = false
                        fileOperationJob = null
                        fileTreeController.setOperationInProgress(false)
                    }
                }
            }
    }

    private fun isCurrentOperation(
        token: Long,
        workspaceKey: WorkspaceKey,
    ): Boolean {
        if (token != fileOperationToken) return false
        val active = _workspaceUiState.value as? WorkspaceUiState.Active ?: return false
        return active.failure == null && active.workspace.key == workspaceKey
    }

    private fun cancelFileOperation() {
        fileOperationToken++
        val wasOperationClose = operationCloseCompletion != null
        val operationTabId = operationCloseTabId
        operationCloseCompletion?.complete(false)
        operationCloseCompletion = null
        operationCloseTabId = null
        if (wasOperationClose && _closeRequest.value?.tabId == operationTabId) {
            _closeRequest.value = null
        }
        fileOperationJob?.cancel()
        fileOperationJob = null
        fileOperationRunning = false
        fileTreeController.setOperationInProgress(false)
    }

    private suspend fun closeAffectedFolderTabs(
        treeKey: WorkspaceKey,
        folderPath: String,
        kind: FileOperationKind,
    ): Boolean {
        val sameTree =
            documentHost.allSessions().filter { tab ->
                tab.documentKey?.let { treeKeyOf(it) == treeKey } == true
            }
        val unknown = sameTree.filter { it.treeRelativePath == null }
        if (unknown.isNotEmpty()) {
            logger("workspace: cannot determine whether ${unknown.size} open tab(s) are in $folderPath", null)
            _fileOperationNotice.value =
                FileOperationNotice.Failure(kind, WorkspaceOperationError.Io())
            return false
        }
        val prefix = "$folderPath/"
        val affected =
            sameTree.filter { tab ->
                val path = tab.treeRelativePath ?: return@filter false
                path == folderPath || path.startsWith(prefix)
            }
        for (tab in affected) {
            if (!closeTabForOperation(tab.tabId)) return false
        }
        return true
    }

    private suspend fun closeTabForOperation(tabId: Long): Boolean {
        var tab = documentHost.find(tabId) ?: return true
        val pendingLoad = loadJob
        if (pendingLoad?.isActive == true) pendingLoad.join()
        tab = documentHost.find(tabId) ?: return true
        if (tab.unloaded) {
            activateSession(tabId)
            val load = loadJob
            if (load?.isActive == true) load.join()
            tab = documentHost.find(tabId) ?: return true
        }
        if (!tab.dirty) {
            closeTab(tabId)
            return true
        }
        if (documentHost.activeSession !== tab) {
            activateSession(tabId) ?: return false
        }
        val waiter = CompletableDeferred<Boolean>()
        operationCloseCompletion = waiter
        operationCloseTabId = tabId
        _closeRequest.value =
            CloseRequest(id = ++closeToken, tabId = tabId, displayName = tab.displayName)
        return waiter.await()
    }

    private suspend fun updateOpenTabAfterRename(
        treeKey: WorkspaceKey,
        oldKey: DocumentKey,
        renamed: com.hbcao.rcode.platform.workspace.WorkspaceEntryRef,
        newRelativePath: String,
    ) {
        val tab = documentHost.allSessions().firstOrNull { it.documentKey == oldKey } ?: return
        val adopted =
            try {
                withContext(ioDispatcher) { documentIo.adopt(renamed.key, grantSourceFor(renamed.key)) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger("workspace: adopting renamed document ${renamed.key.uri} failed", e)
                null
            }
        tab.documentKey = renamed.key
        tab.displayName = adopted?.displayName ?: renamed.name
        tab.path = adopted?.path ?: renamed.key.uri
        tab.canWrite = adopted?.canWrite == true
        tab.document = adopted?.savable
        tab.treeRelativePath = newRelativePath
        tab.baseline?.let { oldBaseline ->
            val metadata =
                try {
                    withContext(ioDispatcher) { documentIo.metadata(renamed.key, grantSourceFor(renamed.key)) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    logger("workspace: reading metadata of ${renamed.key.uri} failed", e)
                    null
                }
            tab.baseline = oldBaseline.copy(lastModifiedMillis = metadata?.lastModifiedMillis)
        }
        tab.documentGeneration += 1
        if (oldKey != renamed.key) {
            documentHost.retainDocument(renamed.key)
            releaseTabDocument(oldKey)
        }
        documentHost.refresh()
        if (documentHost.activeSession === tab) {
            _documentState.value = tab.documentState
        }
        clearExternalStateForTab(tab.tabId)
        tab.draftAutosave?.refreshDraftMetadata(
            tabId = tab.tabId,
            documentKey = tab.documentKey,
            format = tab.format,
            path = tab.path,
            displayName = tab.displayName,
            baseline = tab.baseline,
        )
        tab.draftAutosave?.flushNow()
        syncWorkspaceReferences()
        scheduleSnapshot()
        publishActive()
    }

    private suspend fun convertTabToDraft(tab: DocumentSession) {
        val oldKey = tab.documentKey ?: return
        if (tab.unloaded) {
            val store = draftStore
            if (store != null) {
                val record =
                    try {
                        withContext(ioDispatcher) { store.read(tab.tabId) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        logger("draft: reading ${tab.tabId} before detaching failed", e)
                        null
                    }
                if (record != null) {
                    try {
                        withContext(ioDispatcher) {
                            store.write(
                                DraftRecord(
                                    tabId = record.tabId,
                                    documentKey = null,
                                    path = null,
                                    displayName = record.displayName,
                                    documentVersion = record.documentVersion,
                                    savedAtMillis = System.currentTimeMillis(),
                                    format = record.format,
                                    payload = record.payload,
                                ),
                            )
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        logger("draft: detaching ${tab.tabId} failed", e)
                    }
                } else {
                    tab.unloaded = false
                }
            } else {
                tab.unloaded = false
            }
        }
        tab.documentKey = null
        tab.document = null
        tab.path = null
        tab.canWrite = false
        tab.treeRelativePath = null
        tab.baseline = null
        tab.documentGeneration += 1
        tab.lastSavedVersion = tab.session.version() - 1
        val draftTabId = tab.tabId
        unavailableDocuments.update { it - draftTabId }
        clearExternalStateForTab(draftTabId)
        releaseTabDocument(oldKey)
        documentHost.refresh()
        if (documentHost.activeSession === tab) {
            _documentState.value = tab.documentState
            _dirty.value = tab.dirty
        }
        tab.draftAutosave?.refreshDraftMetadata(
            tabId = tab.tabId,
            documentKey = null,
            format = tab.format,
            path = null,
            displayName = tab.displayName,
            baseline = null,
        )
        tab.draftAutosave?.flushNow()
        scheduleSnapshot()
    }

    /**
     * Selects [key] as the single current workspace.
     *
     * The tree grant is persisted and verified first, then one root listing query
     * confirms the provider can list the directory. Only after both succeed is the
     * stored workspace replaced; a failed selection leaves the previous workspace and
     * all open tabs untouched. Old tree grants stay alive while tabs reference them.
     */
    fun openWorkspace(key: WorkspaceKey) {
        if (workspaceStore == null || treePermissions == null || workspaceRootProbe == null) {
            logger("workspace: selection unavailable (no workspace dependencies)", null)
            return
        }
        if (workspaceJob?.isActive == true) {
            logger("workspace: ignored while another selection is running", null)
            return
        }
        if (openJob?.isActive == true ||
            loadJob?.isActive == true ||
            relinkJob?.isActive == true ||
            saveJob?.isActive == true ||
            _saveRequest.value != null ||
            _closeRequest.value != null ||
            pendingCloseTabId != null ||
            reloadingTabs.isNotEmpty()
        ) {
            logger("workspace: ignored while another document operation is running", null)
            return
        }
        _workspaceFailure.value = null
        workspaceJob =
            viewModelScope.launch {
                try {
                    runOpenWorkspace(key)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    logger("workspace: unexpected failure selecting ${key.treeUri}", e)
                    publishWorkspaceFailure(WorkspaceFailure.Internal)
                } finally {
                    workspaceJob = null
                }
            }
    }

    private suspend fun runOpenWorkspace(key: WorkspaceKey) {
        val store = workspaceStore ?: return
        val permissions = treePermissions ?: return
        val probe = workspaceRootProbe ?: return
        workspaceMutex.withLock {
            val addedAt = System.currentTimeMillis()
            var grantPending = false
            var committed = false
            try {
                grantPending = true
                val grant = withContext(ioDispatcher) { permissions.take(key) }
                if (grant == TreeGrant.UNAVAILABLE) {
                    grantPending = false
                    publishWorkspaceFailure(WorkspaceFailure.PermissionDenied)
                    return@withLock
                }
                val root = withContext(ioDispatcher) { probe.probe(key) }
                if (!root.ok) {
                    releaseTemporaryTreeGrant(key, permissions)
                    grantPending = false
                    publishWorkspaceFailure(root.failure ?: WorkspaceFailure.Io)
                    return@withLock
                }
                val state =
                    WorkspaceState(
                        key = key,
                        displayName = root.displayName.ifBlank { key.treeUri },
                        canWrite = grant.canWrite,
                        addedAtMillis = addedAt,
                    )
                val saved =
                    try {
                        withContext(NonCancellable + ioDispatcher) { store.save(state) }
                        true
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        logger("workspace: saving ${key.treeUri} failed", e)
                        false
                    }
                if (!saved) {
                    releaseTemporaryTreeGrant(key, permissions)
                    grantPending = false
                    publishWorkspaceFailure(WorkspaceFailure.Internal)
                    return@withLock
                }
                cancelFileOperation()
                val documents = documentHost.allSessions().mapNotNull { it.documentKey?.uri }
                val release = workspaceGrantRefs.switchTo(key, addedAt, documents)
                publishWorkspaceState(WorkspaceUiState.Active(state))
                committed = true
                grantPending = false
                releaseTreeGrantsLocked(permissions, release)
                logger("workspace: opened ${key.treeUri} name=${state.displayName} canWrite=${state.canWrite}", null)
            } catch (e: CancellationException) {
                if (grantPending && !committed) releaseTemporaryTreeGrant(key, permissions)
                throw e
            } catch (e: Exception) {
                if (grantPending && !committed) releaseTemporaryTreeGrant(key, permissions)
                throw e
            }
        }
    }

    private suspend fun restoreWorkspace() {
        val store = workspaceStore ?: return
        val permissions = treePermissions
        workspaceMutex.withLock {
            val stored =
                try {
                    withContext(ioDispatcher) { store.state.first() }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    logger("workspace: reading stored workspace failed", e)
                    null
                }
            if (stored == null) {
                publishWorkspaceState(WorkspaceUiState.None)
                syncWorkspaceReferencesLocked(permissions)
                return@withLock
            }
            val grant =
                if (permissions == null) {
                    TreeGrant.UNAVAILABLE
                } else {
                    withContext(ioDispatcher) { permissions.check(stored.key) }
                }
            val outcome =
                if (permissions == null || grant == TreeGrant.UNAVAILABLE) {
                    WorkspaceRecoveryPolicy.decide(stored, grant ?: TreeGrant.UNAVAILABLE, null)
                } else {
                    val root: RootCheck =
                        workspaceRootProbe?.let { withContext(ioDispatcher) { it.probe(stored.key) } }
                            ?: RootCheck(displayName = stored.displayName)
                    WorkspaceRecoveryPolicy.decide(stored, grant, root)
                }
            when (outcome) {
                WorkspaceRestoreOutcome.None -> {
                    publishWorkspaceState(WorkspaceUiState.None)
                }

                is WorkspaceRestoreOutcome.Active -> {
                    if (outcome.state != stored) saveWorkspaceQuietly(store, outcome.state)
                    workspaceGrantRefs.addActive(outcome.state.key, outcome.state.addedAtMillis)
                    publishWorkspaceState(WorkspaceUiState.Active(outcome.state))
                    logger(
                        "workspace: restored ${outcome.state.key.treeUri} canWrite=${outcome.state.canWrite}",
                        null,
                    )
                }

                is WorkspaceRestoreOutcome.Unavailable -> {
                    if (grant != TreeGrant.UNAVAILABLE) {
                        workspaceGrantRefs.addActive(outcome.state.key, outcome.state.addedAtMillis)
                    }
                    publishWorkspaceState(WorkspaceUiState.Active(outcome.state, outcome.failure))
                    logger("workspace: stored workspace is unavailable (${outcome.failure})", null)
                }
            }
            syncWorkspaceReferencesLocked(permissions)
        }
    }

    private suspend fun saveWorkspaceQuietly(
        store: WorkspaceStore,
        state: WorkspaceState,
    ) {
        try {
            withContext(ioDispatcher) { store.save(state) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger("workspace: updating stored access level failed", e)
        }
    }

    private suspend fun releaseTemporaryTreeGrant(
        key: WorkspaceKey,
        permissions: TreePermissions,
    ) {
        if (workspaceGrantRefs.isTracked(key)) return
        try {
            withContext(NonCancellable + ioDispatcher) { permissions.release(key) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger("workspace: releasing failed selection grant ${key.treeUri} failed", e)
        }
    }

    private fun publishWorkspaceState(state: WorkspaceUiState) {
        _workspaceUiState.value = state
        fileTreeController.onWorkspaceState(state)
    }

    private fun publishWorkspaceFailure(failure: WorkspaceFailure) {
        _workspaceFailure.value = failure
        logger("workspace selection failed: $failure", null)
    }

    /** Releases inactive tree grants that lost their last open tab reference. */
    private fun syncWorkspaceReferences() {
        if (workspaceStore == null && treePermissions == null) return
        val permissions = treePermissions
        viewModelScope.launch {
            workspaceMutex.withLock { syncWorkspaceReferencesLocked(permissions) }
        }
    }

    /** Reconciles references and releases expired old grants; caller holds [workspaceMutex]. */
    private suspend fun syncWorkspaceReferencesLocked(permissions: TreePermissions?) {
        val documents = documentHost.allSessions().mapNotNull { it.documentKey?.uri }
        val release = workspaceGrantRefs.syncReferences(documents)
        if (permissions == null || release.isEmpty()) return
        releaseTreeGrantsLocked(permissions, release)
    }

    /** Releases [keys] that are still untracked; caller holds [workspaceMutex]. */
    private suspend fun releaseTreeGrantsLocked(
        permissions: TreePermissions,
        keys: List<WorkspaceKey>,
    ) {
        val release = keys.filter { !workspaceGrantRefs.isTracked(it) }
        if (release.isEmpty()) return
        try {
            withContext(NonCancellable + ioDispatcher) {
                release.forEach { permissions.release(it) }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger("workspace: releasing tree grants failed", e)
        }
    }

    // endregion

    // region relink

    /**
     * Asks the UI to open the file picker for [tabId], which must still be unavailable.
     *
     * The request is published synchronously (id included) so a rotation does not launch
     * the picker twice, exactly like [SaveRequest.SaveAs]. It is refused while another
     * document operation runs: one URI operation at a time.
     */
    fun requestRelink(tabId: Long) {
        val unavailable = unavailableDocuments.value[tabId]
        if (unavailable == null) {
            logger("relink: tab=$tabId is not unavailable", null)
            return
        }
        if (_relinkRequest.value != null) return
        if (openJob?.isActive == true || loadJob?.isActive == true || relinkJob?.isActive == true) {
            logger("relink: ignored while another tab is loading", null)
            return
        }
        if (_saveRequest.value != null || saveJob?.isActive == true) {
            logger("relink: ignored while a save is pending", null)
            return
        }
        if (_closeRequest.value != null || pendingCloseTabId != null) {
            logger("relink: ignored while a close is pending", null)
            return
        }

        _relinkRequest.value =
            RelinkRequest(id = ++relinkToken, tabId = tabId, displayName = unavailable.displayName)
    }

    /** Drops a [relinkRequest] the user cancelled in the picker. */
    fun cancelRelink() {
        _relinkRequest.value = null
    }

    /**
     * Reads the file the user picked for an unavailable tab back into that same tab
     * id, place in the strip, viewport and draft autosave are kept, so the
     * banner simply disappears instead of the tab being replaced.
     *
     * The grant of the URI that could not be read is dropped only when the pick chose
     * another file (or the read failed and no other tab holds it).
     */
    fun relinkDocument(
        tabId: Long,
        key: DocumentKey,
    ) {
        _relinkRequest.value = null
        val tab = documentHost.find(tabId) ?: return
        if (!unavailableDocuments.value.containsKey(tabId)) {
            // The banner is the only entry point; a stale picker result falls back to a
            // normal open instead of overwriting a readable tab.
            logger("relink: tab=$tabId is available again, opening ${key.uri} as a new file", null)
            openDocument(key)
            return
        }
        if (tab.isSaving || relinkJob?.isActive == true) {
            logger("relink: ignored while tab=$tabId is busy", null)
            return
        }
        if (openJob?.isActive == true || loadJob?.isActive == true) {
            logger("relink: ignored while another tab is loading", null)
            return
        }
        if (_saveRequest.value != null || saveJob?.isActive == true) {
            logger("relink: ignored while a save is pending", null)
            return
        }
        if (_closeRequest.value != null || pendingCloseTabId != null) {
            logger("relink: ignored while a close is pending", null)
            return
        }
        _openError.value = null
        relinkJob =
            viewModelScope.launch {
                try {
                    runRelink(tab, key)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    logger("relink: unexpected failure for ${key.uri}", e)
                    markUnavailable(tab, tab.displayName, OpenFailure.Internal)
                } finally {
                    relinkJob = null
                }
            }
    }

    /** Reads [key] into [tab]; the tab's own session is reused, never replaced. */
    private suspend fun runRelink(
        tab: DocumentSession,
        key: DocumentKey,
    ) {
        val document =
            try {
                readDocument(key)
            } catch (e: DocumentReadException) {
                logger("relink: reading ${key.uri} for tab=${tab.tabId} failed", e)
                markUnavailable(tab, tab.displayName, readFailure(e))
                return
            }

        val opened =
            try {
                withContext(workDispatcher) { tab.session.open(document.bytes) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: DocumentOpenException) {
                logger("relink: opening ${key.uri} for tab=${tab.tabId} failed", e)
                releaseUnheldDocument(key)
                markUnavailable(tab, document.displayName, openFailure(e))
                return
            }

        val previousKey = tab.documentKey
        val previousName = tab.displayName
        documentHost.retainDocument(key)
        applyLoadedContent(
            tab = tab,
            documentKey = key,
            displayName = document.displayName,
            path = document.path,
            canWrite = document.canWrite,
            document = document.savable,
            opened = opened,
            savedVersion = opened.version,
            caret = tab.viewState.caretByte,
            baseline = document.baseline,
        )
        unavailableDocuments.update { it - tab.tabId }
        clearExternalStateForTab(tab.tabId)
        attachDraftAutosaveIfMissing(tab)
        if (documentHost.activeSession === tab) {
            bindActiveTabToView()
            publishActive()
            // The session object is kept and only its content changed, so nothing is
            // closed on the highlight worker (unlike the open flow).
            syntaxHighlight.onDocumentOpened(tab.session, document.displayName)
        } else {
            // A background tab: it gets its highlight when it is activated, exactly like
            // a restored tab that was loaded in the background.
            documentHost.refresh()
        }
        // The unusable grant goes away last: only now is the tab on the new file.
        if (previousKey != null && previousKey != key) releaseTabDocument(previousKey)
        syncWorkspaceReferences()
        historyBudget.checkSoon()
        memoryPressureController.check()
        scheduleSnapshot()
        logger("relink: tab=${tab.tabId} was $previousName, now ${key.uri}", null)
    }

    // endregion

    /**
     * Called by the editor view whenever the document version changes, which is the
     * main source of `dirty`. A successful save does not change the version,
     * so [runSave] recomputes it as well.
     */
    fun onDocumentVersionChanged(version: Long) {
        val tab = activeDocument
        tab.markEdited(System.currentTimeMillis())
        val dirty = tab.dirty
        if (_dirty.value != dirty) _dirty.value = dirty
        refreshEditHistory()
        documentHost.refresh()
        if (dirty) scheduleDraft(version)
        scheduleSnapshot()
        // Coalesces edits and parses on the background worker; scrolling and
        // caret moves never reach this method.
        syntaxHighlight.onVersionChanged(version)
        historyBudget.scheduleCheck()
        scheduleMemoryCheck()
    }

    /** Writes a pending draft immediately; `MainActivity.onStop` calls this. */
    fun flushDraftNow() {
        draftAutosave?.flushNow()
    }

    /** Hands the active tab's version to its debounced autosave (V7). */
    private fun scheduleDraft(version: Long) {
        val tab = activeDocument
        val autosave = tab.draftAutosave ?: return

        autosave.onVersionChanged(
            version = version,
            tabId = tab.tabId,
            documentKey = tab.documentKey,
            format = tab.format,
            path = tab.path,
            displayName = tab.displayName,
            baseline = tab.baseline,
        )
    }

    // region bottom action bar

    /** Turns Ctrl on or off; Shift is untouched. */
    fun toggleCtrl() {
        _actionBarState.update { it.toggledCtrl() }
    }

    /** Turns Shift on or off; Ctrl is untouched. */
    fun toggleShift() {
        _actionBarState.update { it.toggledShift() }
    }

    /** A non-modifier bottom-bar button released both modifiers. */
    fun onActionBarButtonPressed() {
        _actionBarState.update { it.otherButtonPressed() }
    }

    /** IME or hardware-key input in the editor releases Ctrl, not Shift. */
    fun onEditorInteraction() {
        _actionBarState.update { it.editorInputReceived() }
    }

    /**
     * Mirrors a physical Ctrl/Shift press or release. Only the visual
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
     * Lights [item] for a physical key the editor consumed. `null` means the
     * key went up: the tint stays for [ACTION_BAR_TINT_MILLIS] after the release, the
     * same minimum as the touch feedback, so a quick keypress is seen.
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

    /** Recomputes [editHistoryState] from the session. */
    private fun refreshEditHistory() {
        val state = EditHistoryState(canUndo = editorSession.canUndo(), canRedo = editorSession.canRedo())
        if (_editHistoryState.value != state) _editHistoryState.value = state
    }

    // endregion

    // region editor view settings

    /** `A−` in the Edit menu: one point smaller, clamped at 8 sp. */
    fun decreaseTextSize() {
        val tabId = activeTabId.value
        // Without an override the base is the **stored** global value, not the merged
        // state: the merge is asynchronous and may still hold the previous value.
        val current = tabSettingsOverrides.of(tabId).textSizeSp ?: _persistedSettings.value.textSizeSp
        tabSettingsOverrides.setTextSizeSp(tabId, current - 1)
    }

    /** `A+` in the Edit menu: one point larger, clamped at 32 sp. */
    fun increaseTextSize() {
        val tabId = activeTabId.value
        val current = tabSettingsOverrides.of(tabId).textSizeSp ?: _persistedSettings.value.textSizeSp
        tabSettingsOverrides.setTextSizeSp(tabId, current + 1)
    }

    /**
     * Session layer: sets the font size of the active tab only.
     * The settings page uses [setGlobalTextSizeSp] instead.
     */
    fun setTextSizeSp(textSizeSp: Float) {
        tabSettingsOverrides.setTextSizeSp(activeTabId.value, PersistedSettings.normalizeTextSize(textSizeSp))
    }

    /** Session layer: shows or hides the line-number gutter of the active tab. */
    fun setLineNumbersVisible(visible: Boolean) {
        tabSettingsOverrides.setLineNumbers(activeTabId.value, visible)
    }

    /**
     * Session layer: turns soft wrap of the active tab on or off.
     *
     * Turning it off releases the Rust row index in [applyEffectiveSettings]; turning
     * it on waits for the editor view to report the display width.
     */
    fun setSoftWrap(enabled: Boolean) {
        tabSettingsOverrides.setSoftWrap(activeTabId.value, enabled)
    }

    // endregion

    // region settings page

    /**
     * Settings-page writes. Each call changes exactly one **global** key
     * through the repository; the page always displays the stored Flow value, so a
     * failed write leaves the old value visible instead of an optimistic wrong one.
     * None of these touch the session overrides.
     *
     * `pending*` remembers the value of the last write the Flow has not echoed yet, so a
     * stepper that is tapped faster than the DataStore round trip still adds every step
     * instead of writing the same value twice (see [stepGlobalTextSizeSp]).
     */
    fun setGlobalTextSizeSp(textSizeSp: Int) {
        val normalized = PersistedSettings.normalizeTextSize(textSizeSp.toFloat())
        pendingTextSizeSp = normalized
        writeSettings(onFailure = { clearPendingTextSize(normalized) }) { it.setTextSizeSp(normalized) }
    }

    /**
     * Settings page: one step of the font-size stepper.
     *
     * The base is the stored global value, or the value of a write that is still in
     * flight; the page keeps displaying the Flow value either way.
     */
    fun stepGlobalTextSizeSp(delta: Int) {
        val base = pendingTextSizeSp ?: _persistedSettings.value.textSizeSp
        setGlobalTextSizeSp(base + delta)
    }

    /** Settings page: stores the global line-number visibility. */
    fun setGlobalLineNumbers(enabled: Boolean) = writeSettings { it.setLineNumbers(enabled) }

    /** Settings page: stores the global soft-wrap flag. */
    fun setGlobalSoftWrap(enabled: Boolean) = writeSettings { it.setSoftWrap(enabled) }

    /** Settings page: stores the global tab width. */
    fun setGlobalTabWidth(tabWidth: Int) {
        val normalized = PersistedSettings.normalizeTabWidth(tabWidth)
        pendingTabWidth = normalized
        writeSettings(onFailure = { clearPendingTabWidth(normalized) }) { it.setTabWidth(normalized) }
    }

    /** Settings page: one step of the tab-width stepper, same rules as the font size. */
    fun stepGlobalTabWidth(delta: Int) {
        val base = pendingTabWidth ?: _persistedSettings.value.tabWidth
        setGlobalTabWidth(base + delta)
    }

    /** Settings page: stores the global Tab-key policy. */
    fun setGlobalSoftTabs(enabled: Boolean) = writeSettings { it.setSoftTabs(enabled) }

    /** Settings page: stores the global whitespace-mark visibility. */
    fun setGlobalShowWhitespace(enabled: Boolean) = writeSettings { it.setShowWhitespace(enabled) }

    /**
     * Settings page: stores the global theme selection.
     *
     * Only this key is written, and only to the global layer: the theme
     * has no per-tab override, and the editor applies it from the Flow, so nothing is
     * changed optimistically here.
     */
    fun setGlobalThemeMode(mode: ThemeMode) = writeSettings { it.setThemeMode(mode) }

    private fun clearPendingTextSize(value: Int) {
        if (pendingTextSizeSp == value) pendingTextSizeSp = null
    }

    private fun clearPendingTabWidth(value: Int) {
        if (pendingTabWidth == value) pendingTabWidth = null
    }

    /** Runs one repository write off the UI thread; failures are logged, never fatal. */
    private fun writeSettings(
        onFailure: () -> Unit = {},
        write: suspend (SettingsRepository) -> Unit,
    ) {
        val repository = settingsRepository ?: return
        viewModelScope.launch {
            try {
                write(repository)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger("settings: write failed", e)
                // The stored value did not change, so drop the pending step value; the
                // next tap rebases on the Flow value instead of the failed one.
                onFailure()
            }
        }
    }

    // endregion

    /**
     * Rebuilds the visual index for [columnsPerRow] on the background dispatcher and
     * publishes the installed width.
     *
     * The editor view computes the column count from its text area width and calls this
     * when the width, the font size or the gutter changes; `0` disables wrapping. While
     * the rebuild runs, [EditorViewSettings.wrapBuilding] is `true` and the menu keeps
     * the checkbox disabled; the old index stays valid.
     */
    fun requestWrapColumns(columnsPerRow: Int) {
        val requested = if (_editorViewSettings.value.softWrap) columnsPerRow.coerceAtLeast(0) else 0
        val tab = activeDocument
        if (requested == tab.installedWrapColumns && !_editorViewSettings.value.wrapBuilding) return
        // Turning soft wrap off reaches this method twice (merge + editor view);
        // an equal in-flight request makes the second call a no-op.
        if (pendingWrapRequest == tab.tabId to requested) return
        pendingWrapRequest = tab.tabId to requested
        _editorViewSettings.update { it.withWrapBuilding(true) }
        viewModelScope.launch {
            val result =
                try {
                    withContext(workDispatcher) {
                        visualIndexMutex.withLock { tab.session.setWrapColumns(requested) }
                    }
                } catch (error: RuntimeException) {
                    logger("setWrapColumns($requested) failed", error)
                    clearPendingWrap(tab.tabId, requested)
                    if (activeDocument === tab) {
                        _editorViewSettings.update { it.withWrapBuilding(false) }
                    }
                    return@launch
                }
            clearPendingWrap(tab.tabId, requested)
            tab.installedWrapColumns = result.installedColumnsPerRow
            if (activeDocument === tab) {
                _editorViewSettings.update {
                    it.withWrapColumns(result.installedColumnsPerRow).withWrapBuilding(!result.complete)
                }
                if (!result.complete) {
                    // The text changed during every attempt; try again when idle.
                    delay(WRAP_RETRY_DELAY_MS)
                    requestWrapColumns(requested)
                }
            }
        }
    }

    private fun clearPendingWrap(
        tabId: Long,
        requested: Int,
    ) {
        if (pendingWrapRequest == tabId to requested) pendingWrapRequest = null
    }

    /**
     * Installs [tabWidth] in the active session's Rust visual index off the UI thread.
     *
     * Only the active tab is updated immediately; a background tab keeps its current
     * width until it is activated. Until the result arrives, the editor
     * keeps using [EditorViewSettings.installedTabWidth], so the drawn geometry cannot
     * disagree with the Rust index. The background call is `O(1)` while soft wrap is
     * off and `O(document)` otherwise; failure leaves the old index active and the
     * caller retries with the same value when idle.
     *
     * This is the only entry that installs a width: must call it after a
     * session-level override changes `EditorViewSettings.tabWidth`, otherwise the new
     * value would only change what the Tab key inserts.
     */
    fun requestTabWidth(tabWidth: Int) {
        val requested = EditorViewSettings.normalizeTabWidth(tabWidth)
        val tab = activeDocument
        if (requested == tab.installedTabWidth) return
        // The merge and the tab-activation path may ask for the same width.
        if (pendingTabWidthRequest == tab.tabId to requested) return
        pendingTabWidthRequest = tab.tabId to requested
        viewModelScope.launch {
            val result =
                try {
                    withContext(workDispatcher) {
                        visualIndexMutex.withLock { tab.session.setTabWidth(requested) }
                    }
                } catch (error: RuntimeException) {
                    logger("setTabWidth($requested) failed", error)
                    clearPendingTabWidthRequest(tab.tabId, requested)
                    return@launch
                }
            clearPendingTabWidthRequest(tab.tabId, requested)
            tab.installedTabWidth = result.installedTabWidth
            if (activeDocument !== tab) return@launch
            _editorViewSettings.update { it.withInstalledTabWidth(result.installedTabWidth) }
            if (!result.complete && _editorViewSettings.value.tabWidth == requested) {
                delay(WRAP_RETRY_DELAY_MS)
                requestTabWidth(requested)
            }
        }
    }

    private fun clearPendingTabWidthRequest(
        tabId: Long,
        requested: Int,
    ) {
        if (pendingTabWidthRequest == tabId to requested) pendingTabWidthRequest = null
    }

    // endregion

    private suspend fun runOpen(
        key: DocumentKey,
        token: Long,
        treeRelativePath: String? = null,
    ) {
        val target = activeDocument
        var created: EditorSessionApi? = null
        try {
            // Opening never replaces the active tab unless it is still the
            // pristine untitled one, so unsaved edits are not a reason to ask. The new
            // file becomes its own tab and the edited tab stays open behind it.
            // V5: once the read starts, draft I/O must not overlap it.
            target.draftAutosave?.pause()
            _openRequest.value = OpenRequest.Reading

            val readStarted = System.nanoTime()
            val document =
                try {
                    readDocument(key)
                } catch (e: DocumentReadException) {
                    publishFailure(readFailure(e), e)
                    return
                }
            val readNanos = System.nanoTime() - readStarted

            if (document.bytes.size > largeFileThresholdBytes) {
                _openRequest.value =
                    OpenRequest.ConfirmLargeFile(document.displayName, document.bytes.size.toLong())
                if (!awaitConfirmation()) {
                    releaseUnheldDocument(key)
                    return
                }
            }

            // Decide whether the pristine untitled tab may be reused before the new
            // session replaces it. The version check after `open` catches
            // the user typing into the tab while the file was loading.
            val reuse = target.isReusableBlank && documentHost.activeSession === target
            val targetVersion = target.session.version()

            // A new session per tab; the document stays authoritative in
            // Rust, Kotlin only chooses which tab receives it.
            val session = sessionFactory.create()
            created = session
            val openStarted = System.nanoTime()
            val opened =
                try {
                    withContext(workDispatcher) { session.open(document.bytes) }
                } catch (e: DocumentOpenException) {
                    publishFailure(openFailure(e), e)
                    releaseUnheldDocument(key)
                    return
                }
            val openNanos = System.nanoTime() - openStarted

            // A test factory may return the tab's own session; that is the same document
            // and keeps the reuse decision valid.
            val stillReusable =
                reuse && (session === target.session || target.session.version() == targetVersion)
            // The file becomes a tab of its own (or replaces the pristine one): save the
            // viewport of the tab that is left behind before the editor is rebound.
            leaveActiveTab()
            val tab =
                if (stillReusable) {
                    documentHost.replaceSession(
                        tab = target,
                        session = session,
                        documentKey = key,
                        displayName = document.displayName,
                        path = document.path,
                        canWrite = document.canWrite,
                        document = document.savable,
                        version = opened.version,
                        format = opened.format,
                        treeRelativePath = treeRelativePath,
                        baseline = document.baseline,
                    )
                } else {
                    documentHost.appendOpenedTab(
                        session = session,
                        documentKey = key,
                        displayName = document.displayName,
                        path = document.path,
                        canWrite = document.canWrite,
                        document = document.savable,
                        version = opened.version,
                        format = opened.format,
                        treeRelativePath = treeRelativePath,
                        baseline = document.baseline,
                    )
                }
            // The session is owned by the tab now; every failure path below is past.
            created = null
            documentHost.retainDocument(key)
            syncWorkspaceReferences()
            attachDraftAutosave(tab)
            bindActiveTabToView()
            publishActive()
            // the language follows the file name, never the path; the
            // first frame is already painted as plain text, spans arrive asynchronously.
            syntaxHighlight.onDocumentOpened(session, document.displayName, closePrevious = stillReusable)
            historyBudget.checkSoon()
            memoryPressureController.check()
            scheduleSnapshot()
            logger(
                "open: read=${readNanos / NANOS_PER_MILLI}ms" +
                    " decode=${openNanos / NANOS_PER_MILLI}ms" +
                    " bytes=${document.bytes.size} format=${opened.format}" +
                    " tab=${tab.tabId} document=${tab.documentId} reuse=$stillReusable",
                null,
            )
        } catch (e: CancellationException) {
            created?.close()
            throw e
        } catch (e: Exception) {
            // Never swallow: the stack trace goes to logcat and the UI gets a generic
            // message; the current document stays untouched (architecture.md §3.5).
            created?.close()
            logger("open: unexpected failure for ${key.uri}", e)
            publishFailure(OpenFailure.Internal, e)
        } finally {
            target.draftAutosave?.resume()
            // the tab that was just left writes its pending draft in the
            // background; switching never waits for the disk.
            target.draftAutosave?.flushNow()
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

    /** Releases the persisted grant of [key]; the caller has already decided that it is unused. */
    private suspend fun releaseQuietly(key: DocumentKey) {
        try {
            // A cancelled open must still drop the grant it took.
            withContext(NonCancellable + ioDispatcher) { documentIo.release(key) }
        } catch (e: Exception) {
            logger("open: releasing ${key.uri} failed", e)
        }
    }

    /**
     * Drops one tab's reference to [key] and releases the grant when it was the last.
     *
     * the reference count is defensive (M2 opens a URI in at most one
     * tab), but save-as and future workspace switching can share grants.
     */
    private suspend fun releaseTabDocument(key: DocumentKey) {
        if (!documentHost.releaseDocument(key)) return
        releaseQuietly(key)
    }

    // region tab actions

    /**
     * `true` while the tab strip must not act on a tab.
     *
     * A pending close dialog, a close that is waiting for its save, and any save in
     * flight all freeze activation, closing and "new tab", so the tab being closed
     * stays the active tab (the save flow only writes the active tab) and a second
     * tap cannot start a second close.
     */
    val isTabStripFrozen: Boolean
        get() =
            _closeRequest.value != null ||
                pendingCloseTabId != null ||
                _saveRequest.value != null ||
                fileOperationRunning ||
                loadJob?.isActive == true ||
                relinkJob?.isActive == true ||
                reloadingTabs.isNotEmpty()

    /** Sum of the decoded sizes of all tabs, for the 200 MiB hint. */
    fun totalTabBytes(): Long = documentHost.allSessions().sumOf { it.byteLength.toLong() }

    /**
     * Appends an empty tab with [displayName] and activates it.
     *
     * The default is the unnamed `untitled.txt` of the strip's `+`. A user-given name
     * only changes what the tab is called: `documentKey` stays `null`, no SAF
     * file is created and saving still goes through the M1 save-as flow. The name is
     * trimmed and clamped to the snapshot/draft limits ([normalizeBlankTabName]).
     *
     * The editor is handed over to the new session, so the old tab's composition is
     * committed and its viewport saved first. Focus stays on the editor; the soft
     * keyboard is not opened on purpose (the user may be reading).
     */
    fun newTab(displayName: String = DocumentSession.UNTITLED_DISPLAY_NAME) {
        if (isTabStripFrozen) {
            logger("new tab: ignored while the tab strip is frozen", null)
            return
        }
        val name = normalizeBlankTabName(displayName)
        leaveActiveTab()
        val tab = documentHost.appendBlankTab(name)
        attachDraftAutosaveIfMissing(tab)
        bindActiveTabToView()
        publishActive()
        // An extension on the name binds the language immediately, exactly
        // like opening a file; the parser only sees an empty buffer.
        syntaxHighlight.onDocumentOpened(tab.session, name)
        historyBudget.checkSoon()
        memoryPressureController.check()
        scheduleSnapshot()
    }

    /** Tab-strip click: activates [tabId] unless the strip is frozen. */
    fun requestActivateTab(tabId: Long) {
        if (isTabStripFrozen) {
            logger("activate: ignored while the tab strip is frozen", null)
            return
        }
        activateSession(tabId)
    }

    /**
     * Tab-strip close: closes [tabId] immediately when it has no unsaved edits, and
     * publishes a [CloseRequest] for the Save / Discard / Cancel dialog otherwise.
     *
     * A dirty tab is activated before the dialog opens: the save branch of the dialog
     * reuses the M1 save flow, which only ever writes the active tab. Repeated
     * requests while a dialog or a close-save is pending are ignored (防重入).
     */
    fun requestCloseTab(tabId: Long) {
        if (isTabStripFrozen) {
            logger("close: ignored while the tab strip is frozen", null)
            return
        }
        val tab = documentHost.find(tabId) ?: return
        if (tab.isSaving) {
            logger("close: ignored while tab=$tabId is saving", null)
            return
        }
        if (!tab.dirty) {
            closeTab(tabId)
            return
        }
        if (documentHost.activeSession !== tab && activateSession(tabId) == null) return

        _closeRequest.value = CloseRequest(id = ++closeToken, tabId = tabId, displayName = tab.displayName)
    }

    /** Applies the user's choice from [closeRequest]. */
    fun resolveCloseRequest(action: CloseTabAction) {
        val request = _closeRequest.value ?: return
        _closeRequest.value = null
        val completion = operationCloseCompletion?.takeIf { operationCloseTabId == request.tabId }
        val tab = documentHost.find(request.tabId)
        when (action) {
            CloseTabAction.Cancel -> {
                clearOperationClose(request.tabId, false)
            }

            CloseTabAction.Discard -> {
                if (tab != null) closeTab(tab.tabId)
                clearOperationClose(request.tabId, true)
            }

            CloseTabAction.Save -> {
                if (tab != null) saveBeforeClose(tab)
                if (completion != null && pendingCloseTabId != tab?.tabId) {
                    clearOperationClose(request.tabId, false)
                }
            }
        }
    }

    private fun clearOperationClose(
        tabId: Long,
        closed: Boolean,
    ) {
        if (operationCloseTabId != tabId) return
        val completion = operationCloseCompletion
        operationCloseCompletion = null
        operationCloseTabId = null
        completion?.complete(closed)
    }

    /**
     * Steps 1–2 of the tab hand-over: commit the IME composition of the
     * active tab and record its pixel viewport, **before** the host switches.
     *
     * Reading the offsets after the commit matters: committing can change the text
     * length and therefore the scroll range.
     */
    private fun leaveActiveTab() {
        val tab = activeDocument
        val view = viewport
        if (view == null) {
            tab.viewState = tab.viewState.copy(caretByte = tab.session.cursor().byteOffset)
            return
        }
        if (view.isComposing()) view.commitComposition()
        val (x, y) = view.scrollOffsets()
        tab.viewState =
            TabViewState(
                caretByte = tab.session.cursor().byteOffset,
                scrollX = x,
                scrollY = y,
            )
    }

    /** Steps 3–5: rebind the editor to the active tab, restore its viewport, restart IME. */
    private fun bindActiveTabToView() {
        val tab = activeDocument
        prepareActiveVisualSettings(tab)
        val view = viewport ?: return
        view.applyInstalledVisualState(tab.installedTabWidth, tab.installedWrapColumns)
        view.rebindSession(tab.session, tab.documentId, tab.viewState.scrollX, tab.viewState.scrollY)
    }

    /**
     * Publishes the **installed** visual state of [tab] and schedules the missing
     * install.
     *
     * A background tab may have been built with another tab width or wrap width; the
     * activation path therefore starts its rebuild in the background before the tab is
     * presented, instead of reusing the previous tab's values. The editor lays out with
     * the published `installed*` values only, so a rebuild in flight cannot show a
     * geometry that disagrees with the Rust index.
     */
    private fun prepareActiveVisualSettings(tab: DocumentSession) {
        _editorViewSettings.update {
            it
                .withInstalledTabWidth(tab.installedTabWidth)
                .withWrapColumns(tab.installedWrapColumns)
                .withWrapBuilding(false)
        }
        val desired = _editorViewSettings.value.tabWidth
        if (desired != tab.installedTabWidth) requestTabWidth(desired)
    }

    /**
     * Binds the editor view that receives the tab hand-over.
     *
     * `MainScreen` calls this from the `AndroidView` factory, so a re-created view (after
     * a configuration change, or when the composition re-creates the `AndroidView`) is
     * immediately bound to the active session with its saved viewport instead of
     * starting at the top of the document.
     */
    fun attachEditorViewport(viewport: EditorViewport) {
        this.viewport = viewport
        // A re-created view (rotation with the settings page open) must not
        // steal focus back from the overlay; `onAttachedToWindow` also checks the flag.
        viewport.setInputSuppressed(editorInputSuppressed)
        val tab = activeDocument
        prepareActiveVisualSettings(tab)
        viewport.applyInstalledVisualState(tab.installedTabWidth, tab.installedWrapColumns)
        viewport.rebindSession(tab.session, tab.documentId, tab.viewState.scrollX, tab.viewState.scrollY)
    }

    /** Drops the handle when the `AndroidView` leaves the composition; never a new view. */
    fun detachEditorViewport(viewport: EditorViewport) {
        if (this.viewport === viewport) this.viewport = null
    }

    /**
     * Switches the editor to [tabId]: commit the IME composition,
     * save the old `scrollX`/`scrollY`, flush the old draft, rebind to the
     * new session, restore and clamp its viewport, then `restartInput`.
     *
     * @return the new active tab, or `null` when the switch was refused (unknown tab,
     *   or the previous tab is still saving).
     */
    fun activateSession(tabId: Long): DocumentSession? {
        if (loadJob?.isActive == true) {
            logger("activate: ignored while tab=${loadJob?.isActive} is loading", null)
            return null
        }
        if (reloadingTabs.isNotEmpty()) {
            logger("activate: ignored while a tab is reloading", null)
            return null
        }
        val previous = activeDocument
        if (previous.tabId == tabId) return previous
        if (previous.isSaving) {
            logger("activate: ignored while tab=${previous.tabId} is saving", null)
            return null
        }
        if (documentHost.find(tabId) == null) return null
        leaveActiveTab()
        previous.draftAutosave?.flushNow()

        val next = documentHost.activate(tabId) ?: return null
        attachDraftAutosaveIfMissing(next)
        if (next.unloaded) {
            // The first activation reads the draft or the file.
            beginLoad(next)
            scheduleSnapshot()
            return next
        }
        bindActiveTabToView()
        publishActive()
        // The name decides the language, not the presence of a URI; a named
        // blank tab must keep its highlight when it is switched back to.
        syntaxHighlight.onDocumentOpened(next.session, next.displayName)
        historyBudget.checkSoon()
        memoryPressureController.check()
        scheduleSnapshot()
        launchExternalCheck(next)
        return next
    }

    /**
     * Loads an unloaded tab off the main thread, freezing the tab strip meanwhile.
     * The header shows the existing "reading" state; the tab is kept with
     * empty content when the load fails.
     */
    private fun beginLoad(tab: DocumentSession) {
        if (loadJob?.isActive == true) return
        _openRequest.value = OpenRequest.Reading
        loadJob =
            viewModelScope.launch {
                try {
                    loadTabContent(tab)
                    if (documentHost.activeSession === tab) {
                        bindActiveTabToView()
                        publishActive()
                        syntaxHighlight.onDocumentOpened(tab.session, tab.displayName)
                        historyBudget.checkSoon()
                        memoryPressureController.check()
                        launchExternalCheck(tab)
                    }
                } finally {
                    if (documentHost.activeSession === tab) _openRequest.value = null
                    loadJob = null
                }
                scheduleSnapshot()
            }
    }

    /**
     * Closes [tabId] for real: the discarded content, its draft and its URI grant go
     * away. The tab strip reaches this through [requestCloseTab];
     * tests and the confirmed branches call it directly.
     *
     * A composing IME is **abandoned**, not committed: the composing text belongs to
     * the document that is being thrown away. A saving tab is never closed: its
     * transaction may still write to the URI.
     */
    fun closeTab(tabId: Long) {
        val tab = documentHost.find(tabId) ?: return
        if (loadJob?.isActive == true) {
            logger("close: ignored while a tab is loading", null)
            return
        }
        if (tabId in reloadingTabs) {
            logger("close: ignored while tab=$tabId is reloading", null)
            return
        }
        if (tab.isSaving) {
            logger("close: ignored while tab=$tabId is saving", null)
            return
        }

        val wasActive = documentHost.activeTabId.value == tabId
        if (wasActive) {
            // The composing span dies with this tab; nothing is written anywhere else.
            viewport?.takeIf { it.isComposing() }?.abandonComposition()
        }
        // Cancel the highlight and let the worker release + close the session after
        // the cancelled pass exits. The draft is deleted below, so the
        // autosave timer is cancelled instead of being allowed to rewrite it.
        tab.draftAutosave?.pause()
        // Session overrides die with the tab; owns the
        // switch/restore UI acceptance for them.
        tabSettingsOverrides.clear(tabId)
        closingSessions += tab.session
        val draftTabId = tab.tabId
        val documentKey = tab.documentKey
        val next = documentHost.close(tabId)
        // Rebind the editor to the neighbour **before** the closed session is
        // handed to the highlight worker. That worker may close the session on its own
        // thread immediately, and a view still bound to it crashes on the next layout
        // ("EditorSession object has already been destroyed").
        if (wasActive) bindActiveTabToView()
        syntaxHighlight.onDocumentClosed(tab.session)
        if (next != null && documentHost.activeSession === next) {
            // The closed tab was active: rebind highlighting to the neighbour.
            attachDraftAutosaveIfMissing(next)
            syntaxHighlight.onDocumentOpened(
                next.session,
                next.displayName,
            )
        }
        attachDraftAutosaveIfMissing(activeDocument)
        publishActive()
        viewModelScope.launch {
            try {
                withContext(ioDispatcher) { draftStore?.delete(draftTabId) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger("close: deleting the draft of $draftTabId failed", e)
            }
            if (documentKey != null) releaseTabDocument(documentKey)
        }
        syncWorkspaceReferences()
        historyBudget.checkSoon()
        memoryPressureController.check()
        scheduleSnapshot()
        unavailableDocuments.update { it - tab.tabId }
        clearExternalStateForTab(tab.tabId)
        // A picker opened for this tab must not relink into a closed tab.
        if (_relinkRequest.value?.tabId == tab.tabId) _relinkRequest.value = null
    }

    /**
     * Save branch of the close dialog: in-place when the tab has a writable
     * document, `ACTION_CREATE_DOCUMENT` otherwise. [runSave] closes the tab once the
     * file is written; a cancelled picker or a failed save keeps it open.
     */
    private fun saveBeforeClose(tab: DocumentSession) {
        if (openJob?.isActive == true ||
            saveJob?.isActive == true ||
            loadJob?.isActive == true ||
            reloadingTabs.isNotEmpty() ||
            _saveRequest.value != null
        ) {
            logger("close: save ignored, another document operation is running", null)
            clearOperationClose(tab.tabId, false)
            return
        }
        pendingCloseTabId = tab.tabId
        when (val reason = saveAsReasonFor(tab)) {
            null -> startSave(key = null)
            else -> _saveRequest.value = SaveRequest.SaveAs(reason, ++saveAsToken)
        }
    }

    /**
     * Ends a pending "save then close" once the save transaction is done.
     *
     * Called from [runSave]'s `finally` after `isSaving` is cleared, so closing does
     * not hit its own guard. A failed or still-dirty save keeps the tab open.
     */
    private fun finishPendingClose(
        tab: DocumentSession,
        saved: Boolean,
    ) {
        if (pendingCloseTabId != tab.tabId) return
        pendingCloseTabId = null
        if (saved) closeTab(tab.tabId)
        clearOperationClose(tab.tabId, saved)
    }

    // endregion

    private fun attachDraftAutosaveIfMissing(tab: DocumentSession) {
        if (tab.draftAutosave == null) attachDraftAutosave(tab)
    }

    /** Cancels an in-flight probe of [tabId] without touching conflict state. */
    private fun cancelProbe(tabId: Long) {
        probeJobs.remove(tabId)?.job?.cancel()
    }

    /** Drops in-flight probes and conflict state of [tabId] (close/detach/rename). */
    private fun clearExternalStateForTab(tabId: Long) {
        cancelProbe(tabId)
        pendingOverwriteConflicts.remove(tabId)
        deletedBackingFiles.remove(tabId)
        externalConflicts.update { it - tabId }
        dismissedExternalFingerprints.remove(tabId)
    }

    private fun publishFailure(
        failure: OpenFailure,
        cause: Throwable,
    ) {
        _openError.value = failure
        logger("open failed: $failure", cause)
    }

    /**
     * Marks [tab] as restored-but-unreadable: empty content, no write handle,
     * a persistent banner and the one-shot snackbar, so the failure cannot be missed.
     */
    private fun markUnavailable(
        tab: DocumentSession,
        displayName: String,
        failure: OpenFailure,
    ) {
        tab.unloaded = false
        tab.canWrite = false
        tab.document = null
        tab.lastSavedVersion = tab.session.version()
        tab.documentGeneration += 1
        documentHost.refresh()
        unavailableDocuments.update {
            it + (tab.tabId to UnavailableDocument(tabId = tab.tabId, displayName = displayName, failure = failure))
        }
        _openError.value = failure
    }

    /**
     * Reads [key] off the main thread.
     *
     * `DocumentIo.open` persists the SAF grant **before** it reads, so a read that fails or
     * is cancelled has to drop that grant again; otherwise every failed open would leave a
     * grant in `urigrants.xml`, where each app has a limited number of slots. This is the
     * single place that owns that rule: [releaseUnheldDocument] keeps the grant of a URI a
     * tab still holds, so a restored tab (which already refers to its own key) and a live
     * tab of another document are never touched. Cancellation goes through the same path:
     * [releaseQuietly] runs under `NonCancellable`, so a cancelled open still releases its
     * grant before the exception is rethrown unchanged.
     */
    private suspend fun readDocument(key: DocumentKey): ReadDocument =
        try {
            withContext(ioDispatcher) { documentIo.open(key, grantSourceFor(key)) }
        } catch (e: Exception) {
            releaseUnheldDocument(key)
            throw e
        }

    /**
     * Drops a grant taken by a failed or cancelled read, unless a live tab still needs it.
     *
     * Releasing unconditionally would revoke the persistent permission of a URI another
     * tab holds, and the tab would lose its file for good.
     */
    private suspend fun releaseUnheldDocument(key: DocumentKey) {
        if (documentHost.findByUri(key.uri) != null) return
        releaseQuietly(key)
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

    // region save flow

    /**
     * Saves the current document in place.
     *
     * Without a writable document (the in-memory `untitled.txt`, or a file opened
     * read-only) this only asks for a location: the request becomes
     * [SaveRequest.SaveAs] and [saveAs] performs the write once the picker returns a
     * URI. Repeated triggers during a save are ignored (V9).
     */
    fun saveDocument() {
        if (!beginSave()) return

        val reason = saveAsReason()
        if (reason != null) {
            requestSaveAs(reason)
        } else {
            startSave(key = null)
        }
    }

    /** Menu "Save as": always asks for a new location, even for a writable document. */
    fun saveAsNewDocument() {
        if (!beginSave()) return
        requestSaveAs(saveAsReason() ?: SaveAsReason.Manual)
    }

    /** Writes the buffer into [key], the URI returned by `ACTION_CREATE_DOCUMENT`. */
    fun saveAs(key: DocumentKey) {
        // A pending SaveAs request is exactly what this call answers, so it does not
        // block: only an open or a running transaction does.
        if (openJob?.isActive == true ||
            saveJob?.isActive == true ||
            loadJob?.isActive == true ||
            reloadingTabs.isNotEmpty() ||
            isSaving
        ) {
            logger("save as: ignored, another document operation is running", null)
            return
        }
        startSave(key)
    }

    /** Drops a pending [SaveRequest.SaveAs] (picker cancelled); a running save is never cancelled. */
    fun cancelSave() {
        if (isSaving) return
        // A cancelled "save before close" aborts the close; the tab stays open.
        if (_saveRequest.value is SaveRequest.SaveAs) {
            val overwrite = pendingOverwriteConflicts.remove(activeTabId.value)
            if (overwrite != null) {
                externalConflicts.update { it + (overwrite.tabId to overwrite) }
            }
            val tabId = pendingCloseTabId
            pendingCloseTabId = null
            if (tabId != null) clearOperationClose(tabId, false)
        }
        _saveRequest.value = null
    }

    /** Hides the one-shot [saveOutcome]. */
    fun dismissSaveOutcome() {
        _saveOutcome.value = null
    }

    /** Hides the one-shot [recoveryOutcome]. */
    fun dismissRecoveryOutcome() {
        _recoveryOutcome.value = null
    }

    // region session recovery

    /**
     * Restores the tab set of the previous process, or the newest draft when no
     * snapshot exists (M1 upgrade path), without asking.
     *
     * Strict order: expired drafts and stale `.tmp` files first, then one `list()` and
     * one snapshot read; the active tab is the only payload loaded (Q18). Draft I/O is
     * paused for every tab during the attempt so autosave cannot overwrite what is being
     * read; `resume()` runs in `finally`, including on failure and cancellation.
     */
    private suspend fun recoverSession() {
        val store = draftStore ?: NoOpDraftStore
        val snapshots = snapshotStore
        documentHost.allSessions().forEach { it.draftAutosave?.pause() }
        try {
            val startupVersion = editorSession.version()
            val listing =
                try {
                    withContext(ioDispatcher) {
                        store.deleteExpired(System.currentTimeMillis())
                        Listing(store.list(), snapshots?.read())
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    logger("draft: listing for recovery failed", e)
                    null
                }

            if (listing != null) {
                val snapshot = listing.snapshot
                if (snapshot != null) {
                    installSnapshot(store, snapshot, listing.drafts)
                    sessionRecoveryFinished = true
                } else {
                    // No snapshot (first upgrade or corrupt file): keep the M1 behaviour and
                    // restore the newest draft into the single startup tab. Other drafts stay
                    // on disk for the next start.
                    documentHost.ensureNextTabIdAtLeast((listing.drafts.maxOfOrNull { it.tabId } ?: 0L) + 1)
                    val latest = listing.drafts.maxByOrNull { it.savedAtMillis }
                    if (latest != null) restoreDraft(store, latest, startupVersion)
                    sessionRecoveryFinished = true
                }
                scheduleSnapshot()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Never swallow: a broken restore must not kill the editor surface.
            logger("session: recovery failed", e)
            _recoveryOutcome.value = RecoveryOutcome.Failed(DraftRecoveryFailure.Internal)
        } finally {
            documentHost.allSessions().forEach { it.draftAutosave?.resume() }
            syncWorkspaceReferences()
            sessionRecoverySettled = true
        }
        launchExternalCheck(activeDocument)
    }

    /** The draft list and the snapshot, read together on the I/O dispatcher. */
    private class Listing(
        val drafts: List<DraftMetadata>,
        val snapshot: SessionSnapshot?,
    )

    /**
     * Installs the tab set of [snapshot] and loads **only** the active tab (Q18).
     *
     * The new tab id watermark is above every persisted id and every draft on disk, so a
     * tab created after a crash cannot adopt an orphaned draft. Tabs other than the active
     * one stay [DocumentSession.unloaded] until their first activation.
     */
    private suspend fun installSnapshot(
        store: DraftStore,
        snapshot: SessionSnapshot,
        drafts: List<DraftMetadata>,
    ) {
        val maxDraftId = drafts.maxOfOrNull { it.tabId } ?: 0L
        val watermark = maxOf(snapshot.nextTabId, maxDraftId + 1, (snapshot.tabs.maxOfOrNull { it.tabId } ?: 0L) + 1)
        documentHost.restoreTabs(snapshot, nextTabIdWatermark = watermark)
        documentHost.allSessions().forEach { tab ->
            attachDraftAutosave(tab)
            tab.draftAutosave?.pause()
            tab.documentKey?.let { documentHost.retainDocument(it) }
        }

        val active = documentHost.activeSession
        try {
            loadTabContent(active)
        } finally {
            publishActive()
            // The editor view was created before the restore and still points at the
            // startup session. Rebind it **before** the highlight worker is allowed to
            // close that session, or a later layout would call a destroyed session.
            bindActiveTabToView()
            // The startup session was replaced by the restored tabs; `closePrevious` lets
            // the worker release and close it once any cancelled pass exits.
            syntaxHighlight.onDocumentOpened(active.session, active.displayName, closePrevious = true)
            logger("session: restored ${snapshot.tabs.size} tabs, active=${active.tabId}", null)
        }
    }

    /**
     * Loads the content of an [DocumentSession.unloaded] tab on first activation.
     *
     * A dirty tab reads its draft; a clean file tab reads the file and takes its handle
     * (a lost grant becomes read-only); a tab with neither stays empty without
     * I/O. A missing or corrupt draft falls back to the file, and only when there is no
     * file does the tab stay empty with the one-shot [openError]. The tab itself is kept
     * alive in every failure case.
     *
     * @return `true` when the tab now has content (or nothing to load).
     */
    private suspend fun loadTabContent(tab: DocumentSession): Boolean {
        if (!tab.unloaded) return true
        val record = readDraftForLoad(tab.tabId)
        val caret = tab.viewState.caretByte
        if (record == null) {
            // The snapshot said dirty, so a draft was expected: it is corrupt or
            // vanished. Drop it and fall back to the file (V6).
            if (tab.dirty) deleteDraftQuietly(draftStore ?: NoOpDraftStore, tab.tabId)
            return loadFromDisk(tab, caret)
        }
        try {
            if (record.documentKey != tab.documentKey) {
                // The snapshot and the draft disagree: the draft belongs to another tab
                // generation, so it must not leak across tabs (V6).
                logger("draft: tab=${tab.tabId} has an orphan draft; deleting it", null)
                deleteDraftQuietly(draftStore ?: NoOpDraftStore, record.tabId)
                return loadFromDisk(tab, caret)
            }
            val writable = adoptDraftDocument(record.documentKey)
            val opened = openDraftForLoad(tab, record)
            if (opened == null) {
                deleteDraftQuietly(draftStore ?: NoOpDraftStore, tab.tabId)
                return loadFromDisk(tab, caret)
            }
            applyLoadedContent(
                tab = tab,
                documentKey = record.documentKey,
                displayName = writable?.displayName ?: record.displayName,
                path = writable?.path ?: record.path ?: record.documentKey?.uri.orEmpty(),
                canWrite = writable?.canWrite == true,
                document = writable?.savable,
                opened = opened,
                // Nothing was written to the file yet: keep the tab dirty.
                savedVersion = opened.version - 1,
                caret = caret,
                baseline = baselineFromDraft(record),
            )
            return true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger("session: loading tab=${tab.tabId} failed", e)
            // Same contract as a failed read: the tab is kept, empty, with the banner.
            markUnavailable(tab, tab.displayName, OpenFailure.Internal)
            return false
        }
    }

    /** Loads a tab that has no draft: its file if it has a URI, otherwise nothing. */
    private suspend fun loadFromDisk(
        tab: DocumentSession,
        caret: Int,
    ): Boolean {
        val key = tab.documentKey
        if (key == null) {
            // User-named but never saved: nothing to read, just stop being a placeholder.
            tab.unloaded = false
            tab.lastSavedVersion = tab.session.version()
            documentHost.refresh()
            return true
        }

        if (!withContext(ioDispatcher) { documentIo.holdsReadGrant(key) }) {
            // The persisted SAF grant did not survive; do not ask the
            // provider, whose answer for a revoked URI can look like an empty file.
            logger("session: tab=${tab.tabId} lost the persisted grant of ${key.uri}", null)
            markUnavailable(tab, tab.displayName, OpenFailure.PermissionDenied)
            return false
        }

        val document =
            try {
                readDocument(key)
            } catch (e: DocumentReadException) {
                // Keep the tab with empty content and report the failure.
                logger("session: reading tab=${tab.tabId} failed", e)
                markUnavailable(tab, tab.displayName, readFailure(e))
                return false
            }

        val opened =
            try {
                withContext(workDispatcher) { tab.session.open(document.bytes) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: DocumentOpenException) {
                logger("session: opening tab=${tab.tabId} failed", e)
                markUnavailable(tab, document.displayName, openFailure(e))
                return false
            }

        applyLoadedContent(
            tab = tab,
            documentKey = key,
            displayName = document.displayName,
            path = document.path,
            canWrite = document.canWrite,
            document = document.savable,
            opened = opened,
            savedVersion = opened.version,
            caret = caret,
            baseline = document.baseline,
        )
        return true
    }

    /** Rebuilds the baseline stored in a v3 draft; v2 drafts have none. */
    private fun baselineFromDraft(record: DraftRecord): DocumentBaseline? {
        val size = record.externalSize ?: return null
        val hash = record.externalHash ?: return null
        return DocumentBaseline(
            size = size,
            headSha256 = hash,
            lastModifiedMillis = record.externalMtimeMillis,
        )
    }

    /** Publishes an opened payload into [tab] without replacing its session. */
    private fun applyLoadedContent(
        tab: DocumentSession,
        documentKey: DocumentKey?,
        displayName: String,
        path: String?,
        canWrite: Boolean,
        document: SavableDocument?,
        opened: OpenedDocumentState,
        savedVersion: Long,
        caret: Int,
        baseline: DocumentBaseline? = null,
    ) {
        // A fresh documentId makes the editor reset its layout even when the view was
        // created while this tab was still loading (same session, new content).
        val previousView = tab.viewState
        documentHost.replaceSession(
            tab = tab,
            session = tab.session,
            documentKey = documentKey,
            displayName = displayName,
            path = path,
            canWrite = canWrite,
            document = document,
            version = savedVersion,
            format = opened.format,
            baseline = baseline,
        )
        val clamped = caret.coerceIn(0, tab.session.byteLength())
        tab.viewState = previousView.copy(caretByte = clamped)
        if (clamped > 0) tab.session.setSelection(clamped, clamped)
    }

    /** Reads a draft for lazy loading; a failure is only logged and returns `null`. */
    private suspend fun readDraftForLoad(tabId: Long): DraftRecord? {
        val store = draftStore ?: return null
        return try {
            withContext(ioDispatcher) { store.read(tabId) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger("draft: reading $tabId for loading failed", e)
            null
        }
    }

    /** Opens a draft payload for lazy loading; a failure is only logged. */
    private suspend fun openDraftForLoad(
        tab: DocumentSession,
        record: DraftRecord,
    ): OpenedDocumentState? =
        try {
            withContext(workDispatcher) { tab.session.open(record.payload) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: DocumentOpenException) {
            logger("draft: payload of tab=${record.tabId} cannot be opened; deleting it", e)
            null
        }

    /** Recomputes and requests the session snapshot. */
    private fun scheduleSnapshot() {
        if (!sessionRecoveryFinished) return
        val writer = snapshotWriter ?: return
        if (documentHost.allSessions().isEmpty()) return
        writer.schedule(currentSnapshot())
    }

    /** Writes the snapshot immediately; `Activity.onStop` calls this. */
    fun flushSessionSnapshot() {
        if (!sessionRecoveryFinished) return
        val writer = snapshotWriter ?: return
        // Capture the live caret and viewport first; they only reach `viewState` on a
        // tab switch otherwise.
        leaveActiveTab()
        val snapshot = currentSnapshot()
        viewModelScope.launch { writer.flushNow(snapshot) }
    }

    /** The current tab set in the shape persisted by [SessionSnapshotStore]. */
    private fun currentSnapshot(): SessionSnapshot =
        SessionSnapshot(
            activeTabId = documentHost.activeTabId.value,
            nextTabId = documentHost.nextTabIdValue,
            tabs =
                documentHost.allSessions().map { tab ->
                    SessionTab(
                        tabId = tab.tabId,
                        documentKey = tab.documentKey,
                        displayName = tab.displayName,
                        path = tab.path,
                        dirty = tab.dirty,
                        caretByte = tab.viewState.caretByte,
                        scrollX = tab.viewState.scrollX,
                        scrollY = tab.viewState.scrollY,
                    )
                },
        )

    /** Reads [metadata]'s payload, loads it into the session and publishes the outcome. */
    private suspend fun restoreDraft(
        store: DraftStore,
        metadata: DraftMetadata,
        startupVersion: Long,
    ) {
        _draftRecovery.value = DraftRecoveryState.Restoring(metadata.tabId)
        try {
            val record = readDraftForRecovery(store, metadata.tabId) ?: return
            val writable = adoptDraftDocument(record.documentKey)
            // V8: the user typed or opened a file while the draft was being read; the
            // draft stays on disk and the user's text is untouched.
            if (!canApplyRecovery(startupVersion)) {
                logger("draft: recovery of tab=${record.tabId} abandoned, the document changed meanwhile", null)
                return
            }
            val opened = openDraftPayload(store, record) ?: return
            commitRestoredDraft(record, writable, opened)
            rekeyRestoredDraft(store, record)
            _recoveryOutcome.value = RecoveryOutcome.Restored(currentDisplayName(record.displayName))
            logger("draft: restored tab=${record.tabId} version=${record.documentVersion} format=${opened.format}", null)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Never swallow: the stack trace goes to logcat and the UI stays usable.
            logger("draft: restoring tab=${metadata.tabId} failed", e)
            _recoveryOutcome.value = RecoveryOutcome.Failed(DraftRecoveryFailure.Internal)
        } finally {
            _draftRecovery.value = DraftRecoveryState.Idle
        }
    }

    /**
     * The payload of [tabId], or `null` after publishing [DraftRecoveryFailure.Unreadable].
     * A draft that cannot be read is deleted so the next start does not fail again.
     */
    private suspend fun readDraftForRecovery(
        store: DraftStore,
        tabId: Long,
    ): DraftRecord? {
        val record =
            try {
                withContext(ioDispatcher) { store.read(tabId) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger("draft: reading $tabId for recovery failed", e)
                _recoveryOutcome.value = RecoveryOutcome.Failed(DraftRecoveryFailure.Internal)
                return null
            }
        if (record != null) return record
        logger("draft: $tabId is unreadable; deleting it", null)
        deleteDraftQuietly(store, tabId)
        _recoveryOutcome.value = RecoveryOutcome.Failed(DraftRecoveryFailure.Unreadable)
        return null
    }

    /**
     * Handle for an opened file's draft: adopted without reading the original bytes, so a
     * file changed while the process was dead is never mistaken for the user's text.
     * `null` means read-only recovery: no URI, or the grant was lost.
     */
    private suspend fun adoptDraftDocument(documentKey: DocumentKey?): WritableDocument? {
        if (documentKey == null) return null
        return try {
            withContext(ioDispatcher) { documentIo.adopt(documentKey, grantSourceFor(documentKey)) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // V4: losing the grant is not a failure of the recovery itself.
            logger("draft: adopting ${documentKey.uri} failed; restoring read-only", e)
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
     * An unopenable payload is deleted as well.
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
            logger("draft: payload of tab=${record.tabId} cannot be opened; deleting it", e)
            deleteDraftQuietly(store, record.tabId)
            _recoveryOutcome.value = RecoveryOutcome.Failed(DraftRecoveryFailure.InvalidPayload)
            null
        }

    /**
     * Publishes the restored document: dirty on purpose, because nothing was written to
     * the file yet. The draft itself is kept until a save or the discard path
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
        val tab = activeDocument
        val documentKey = record.documentKey
        val displayName = writable?.displayName ?: record.displayName
        val path = writable?.path ?: record.path ?: documentKey?.uri
        // A restored file draft is a new document identity for the editor (M1
        // reset the viewport on recovery); saving/save-as later keep it.
        documentHost.replaceSession(
            tab = tab,
            session = tab.session,
            documentKey = documentKey,
            displayName = displayName,
            path = path,
            canWrite = writable?.canWrite == true,
            document = writable?.savable,
            version = opened.version - 1,
            format = opened.format,
            baseline = baselineFromDraft(record),
        )
        if (documentKey != null) documentHost.retainDocument(documentKey)
        syncWorkspaceReferences()

        bindActiveTabToView()
        publishActive()

        // Highlight the restored file by its name; an untitled draft is plain text.
        syntaxHighlight.onDocumentOpened(tab.session, displayName)
    }

    /**
     * The M1 fallback restores the newest draft into the single startup tab, whose id may
     * differ from the draft's. Rewrites the payload under the tab's id and only then drops
     * the source draft, so the next snapshot and draft agree and a second crash cannot
     * lose the recovered text.
     */
    private suspend fun rekeyRestoredDraft(
        store: DraftStore,
        record: DraftRecord,
    ) {
        val tab = activeDocument
        if (record.tabId == tab.tabId) return
        val written =
            try {
                val encoded = withContext(workDispatcher) { tab.session.encode(tab.format) }
                val copy =
                    DraftRecord(
                        tabId = tab.tabId,
                        documentKey = record.documentKey,
                        path = record.path,
                        displayName = record.displayName,
                        documentVersion = encoded.version,
                        savedAtMillis = System.currentTimeMillis(),
                        format = tab.format,
                        payload = encoded.bytes,
                        externalSize = record.externalSize,
                        externalMtimeMillis = record.externalMtimeMillis,
                        externalHash = record.externalHash,
                    )
                withContext(ioDispatcher) { store.write(copy) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger("draft: rekeying tab=${record.tabId} failed", e)
                return
            }
        if (written is DraftWriteResult.Written || written is DraftWriteResult.Skipped) {
            deleteDraftQuietly(store, record.tabId)
        }
    }

    /** Title of the restored document, used by the one-shot [RecoveryOutcome.Restored]. */
    private fun currentDisplayName(fallback: String): String = _documentState.value.fileName.ifEmpty { fallback }

    /** Deletes a corrupt draft; a failure only logs, it must not fail the startup. */
    private suspend fun deleteDraftQuietly(
        store: DraftStore,
        tabId: Long,
    ) {
        try {
            withContext(NonCancellable + ioDispatcher) { store.delete(tabId) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger("draft: deleting $tabId failed", e)
        }
    }

    // endregion

    /** `true` when this save trigger may start: nothing else is opening, saving or picking. */
    private fun beginSave(): Boolean {
        if (openJob?.isActive == true ||
            saveJob?.isActive == true ||
            loadJob?.isActive == true ||
            reloadingTabs.isNotEmpty() ||
            _saveRequest.value != null ||
            _closeRequest.value != null ||
            pendingCloseTabId != null
        ) {
            logger("save: ignored, another document operation is running", null)
            return false
        }
        return true
    }

    /** Save target when no new location is needed; `null` means the save must ask for one. */
    private fun saveAsReason(): SaveAsReason? = saveAsReasonFor(activeDocument)

    /**
     * Save-as reason of [tab]: `null` when it can be written in place.
     *
     * An untitled tab, and a tab whose file is read-only or lost its handle, must ask
     * for a location (`ACTION_CREATE_DOCUMENT`).
     */
    private fun saveAsReasonFor(tab: DocumentSession): SaveAsReason? =
        when {
            tab.documentKey == null -> SaveAsReason.Unbacked
            tab.canWrite && tab.document != null -> null
            else -> SaveAsReason.ReadOnly
        }

    private fun requestSaveAs(reason: SaveAsReason) {
        _saveRequest.value = SaveRequest.SaveAs(reason, ++saveAsToken)
    }

    private fun startSave(
        key: DocumentKey?,
        skipConflictCheck: Boolean = false,
    ) {
        val token = ++saveToken
        _saveRequest.value = SaveRequest.Saving
        saveJob = viewModelScope.launch { runSave(key, token, skipConflictCheck) }
    }

    /**
     * Encodes the text in Rust, writes it through [documentSaver] and publishes the
     * result. Failures leave the document, the saved version and `dirty` untouched
     * (V4, V6).
     */
    private suspend fun runSave(
        key: DocumentKey?,
        token: Long,
        skipConflictCheck: Boolean,
    ) {
        // The save belongs to the tab that was active when it started; a later tab
        // switch must not redirect the write or the saved-version marker.
        val tab = activeDocument
        cancelProbe(tab.tabId)
        val overwriteConflict = pendingOverwriteConflicts.remove(tab.tabId)
        tab.isSaving = true
        // V5: draft I/O must not overlap a 10 MB save transaction.
        tab.draftAutosave?.pause()
        var needsDraftWrite = false
        // Only a successful write closes the tab that asked to be closed.
        var saved = false
        var saveAsAfter: SaveAsReason? = null
        try {
            val target =
                if (key != null) {
                    adoptTarget(key) ?: return
                } else {
                    inPlaceTarget(tab) ?: return publishInternal("save: no document to write")
                }

            // In-place saves first probe the backing file: a dirty tab enters the
            // conflict flow, a clean tab silently reloads instead of overwriting.
            var expectedBaseline: DocumentBaseline? = null
            if (key == null && !skipConflictCheck) {
                val baseline = tab.baseline
                val documentKey = tab.documentKey
                if (baseline != null && documentKey != null) {
                    val snapshot =
                        ExternalCheckSnapshot(
                            tabId = tab.tabId,
                            documentId = tab.documentId,
                            key = documentKey,
                            baseline = baseline,
                            generation = tab.documentGeneration,
                        )
                    val probe = probeSafely(snapshot)
                    val stillSame =
                        documentHost.find(tab.tabId) === tab &&
                            tab.documentId == snapshot.documentId &&
                            tab.documentKey == snapshot.key &&
                            tab.baseline == snapshot.baseline &&
                            tab.documentGeneration == snapshot.generation
                    if (!stillSame) return
                    when (probe) {
                        DocumentProbeResult.NoBaseline, DocumentProbeResult.Unchanged -> {
                            expectedBaseline = baseline
                        }

                        is DocumentProbeResult.Failed -> {
                            if (probe.failure == DocumentProbeFailure.NotFound) {
                                logger("save: ${documentKey.uri} disappeared; falling back to save as", null)
                                markFileDeletedDirty(tab)
                                _externalChangeNotice.value = ExternalChangeNotice.FileDeleted
                                saveAsAfter = SaveAsReason.Missing
                            } else {
                                logger("save: probing ${documentKey.uri} failed: ${probe.failure}", null)
                                _externalChangeNotice.value = ExternalChangeNotice.SaveBlocked
                            }
                            return
                        }

                        is DocumentProbeResult.Changed -> {
                            if (tab.dirty) {
                                showConflictForced(tab, probe.fingerprint)
                            } else {
                                reloadTab(tab, fromSave = true).let { reloaded ->
                                    if (!reloaded) {
                                        _externalChangeNotice.value = ExternalChangeNotice.ReloadFailed
                                    }
                                }
                            }
                            return
                        }
                    }
                }
            }

            // Encoding a 10 MB document allocates and runs the codec in Rust: never on
            // the UI thread (architecture.md §3.4, V10).
            val encodeStarted = System.nanoTime()
            val encoded =
                try {
                    withContext(workDispatcher) { tab.session.encode(tab.format) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    logger("save: encoding failed", e)
                    _saveOutcome.value = SaveOutcome.Failed(SaveFailure.Internal)
                    return
                }
            val encodeNanos = System.nanoTime() - encodeStarted

            val saveStarted = System.nanoTime()
            val result = documentSaver.save(target.savable, encoded.bytes, expectedBaseline)
            val saveNanos = System.nanoTime() - saveStarted

            when (result) {
                SaveResult.Success -> {
                    needsDraftWrite = onSaved(tab, target, encoded, encodeNanos, saveNanos)
                    saved = true
                }

                SaveResult.ExternalChanged -> {
                    val baseline = expectedBaseline
                    val documentKey = target.documentKey
                    if (baseline != null && documentKey != null) {
                        val fingerprint = currentFingerprint(tab, documentKey, baseline)
                        if (tab.dirty) {
                            showConflictForced(tab, fingerprint)
                        } else if (!reloadTab(tab, fromSave = true)) {
                            _externalChangeNotice.value = ExternalChangeNotice.ReloadFailed
                        }
                    } else {
                        publishInternal("save: unexpected external change result")
                    }
                }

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
            tab.isSaving = false
            if (token == saveToken) {
                _saveRequest.value = null
                saveJob = null
            }
            tab.draftAutosave?.resume()
            // Edits made while the save ran still need a draft, now that the
            // saved-version marker moved (V5). Only the active tab schedules writes.
            if (needsDraftWrite && tab.dirty && documentHost.activeSession === tab) {
                scheduleDraft(tab.session.version())
            }
            if (overwriteConflict != null && !saved) {
                // A failed overwrite leaves the conflict unresolved and visible again.
                showConflictForced(tab, overwriteConflict.fingerprint)
            }
            // A deleted backing file falls back to the create-document picker; keep a
            // pending "save before close" in that case so the picker result still
            // completes the close after a successful save-as.
            val fallback = saveAsAfter
            if (fallback != null) {
                requestSaveAs(fallback)
            } else {
                // A successful "save before close" closes the tab now that the
                // transaction is over (and `isSaving` is false again); a failure keeps it.
                finishPendingClose(tab, saved)
            }
        }
    }

    private suspend fun adoptTarget(key: DocumentKey): SaveTarget? =
        try {
            SaveTarget.of(withContext(ioDispatcher) { documentIo.adopt(key, grantSourceFor(key)) })
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger("save: adopting ${key.uri} failed", e)
            _saveOutcome.value = SaveOutcome.Failed(SaveFailure.Internal)
            null
        }

    private fun inPlaceTarget(tab: DocumentSession): SaveTarget? {
        val savable = tab.document ?: return null
        val documentKey = tab.documentKey ?: return null
        return SaveTarget(
            displayName = tab.displayName,
            path = tab.path,
            canWrite = tab.canWrite,
            savable = savable,
            adopted = null,
            documentKey = documentKey,
        )
    }

    private suspend fun onSaved(
        tab: DocumentSession,
        target: SaveTarget,
        encoded: EncodedDocument,
        encodeNanos: Long,
        saveNanos: Long,
    ): Boolean {
        val adopted = target.adopted
        if (adopted != null) {
            // The text did not change, so the editor keeps its viewport and
            // the old grant is dropped only after the new document is the current one.
            switchTo(tab, adopted)
        }
        val savedKey = target.documentKey
        val savedBaseline = savedKey?.let { baselineForSavedBytes(it, encoded.bytes) }
        tab.baseline = savedBaseline
        tab.documentGeneration += 1
        clearExternalStateForTab(tab.tabId)
        tab.lastSavedVersion = encoded.version
        if (documentHost.activeSession === tab) {
            refreshDirty()
            refreshEditHistory()
            // "save as" may give the document its first (or a new) extension.
            syntaxHighlight.onFileNameChanged(target.displayName)
        }
        documentHost.refresh()
        val stillDirty = tab.dirty
        tab.draftAutosave?.let { autosave ->
            // The bytes on disk are current, so the draft is redundant. The tab
            // id never changes (a save-as keeps it), so there is exactly one draft slot.
            autosave.onSaved(tab.tabId, encoded.version)
        }
        scheduleSnapshot()
        logger(
            "save: encode=${encodeNanos / NANOS_PER_MILLI}ms" +
                " save=${saveNanos / NANOS_PER_MILLI}ms" +
                " bytes=${encoded.bytes.size} version=${encoded.version} stillDirty=$stillDirty",
            null,
        )
        _saveOutcome.value = SaveOutcome.Saved(target.displayName, stillDirty)
        return stillDirty
    }

    private suspend fun baselineForSavedBytes(
        key: DocumentKey,
        bytes: ByteArray,
    ): DocumentBaseline {
        val metadata =
            try {
                withContext(ioDispatcher) { documentIo.metadata(key, grantSourceFor(key)) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger("save: reading metadata of ${key.uri} failed", e)
                null
            }
        return DocumentBaseline.fromBytes(bytes, metadata?.lastModifiedMillis)
    }

    private suspend fun switchTo(
        tab: DocumentSession,
        adopted: WritableDocument,
    ) {
        val previousKey = tab.documentKey
        tab.documentKey = adopted.key
        tab.document = adopted.savable
        tab.displayName = adopted.displayName
        tab.path = adopted.path
        tab.canWrite = adopted.canWrite
        documentHost.retainDocument(adopted.key)
        // Same `documentId`: the text is unchanged, so the editor must not reset its
        // viewport, caret or scroll position on a save-as.
        if (documentHost.activeSession === tab) {
            _documentState.value = tab.documentState
        }
        if (previousKey != null && previousKey != adopted.key) {
            releaseTabDocument(previousKey)
        }
        syncWorkspaceReferences()
    }

    /**
     * `dirty` after a save: the version on disk versus the version in the buffer. They
     * differ when the user edited during the save (version drift).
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
        val path: String?,
        val canWrite: Boolean,
        val savable: SavableDocument,
        /** Non-null when the target came from `ACTION_CREATE_DOCUMENT`. */
        val adopted: WritableDocument?,
        val documentKey: DocumentKey?,
    ) {
        companion object {
            fun of(document: WritableDocument): SaveTarget =
                SaveTarget(
                    displayName = document.displayName,
                    path = document.path,
                    canWrite = document.canWrite,
                    savable = document.savable,
                    adopted = document,
                    documentKey = document.key,
                )
        }
    }

    // endregion

    override fun onCleared() {
        cancelFileOperation()
        fileTreeController.close()
        // Stop any running parse before closing sessions; closing while a refresh is
        // in flight would race the worker.
        documentHost.allSessions().forEach { it.session.cancelHighlight() }
        syntaxHighlight.cancel()
        historyBudget.cancel()
        memoryCheckJob?.cancel()
        // Sessions queued with a pending worker close are left to the worker; the
        // others are closed here so a finished Activity does not keep native state.
        documentHost.closeAll(except = closingSessions.toSet())
        closingSessions.clear()
        probeJobs.values.forEach { it.job.cancel() }
        probeJobs.clear()
    }

    companion object {
        /** Files above 10 MiB ask before opening. */
        const val LARGE_FILE_THRESHOLD_BYTES: Long = 10L * 1024 * 1024

        private const val NANOS_PER_MILLI = 1_000_000L

        /** Wait this long before retrying a rebuild whose version moved on. */
        private const val WRAP_RETRY_DELAY_MS = 500L

        /** Pause before re-reading the global settings after their Flow ended. */
        private const val SETTINGS_REREAD_DELAY_MS = 1_000L

        /** Low-frequency memory check while editing. */
        private const val MEMORY_CHECK_DELAY_MS = 2_000L
    }
}

/** The longest user-given tab name, in code points. */
internal const val BLANK_TAB_NAME_MAX_CHARS: Int = 255

/**
 * `SessionSnapshotStore.MAX_NAME_BYTES` and `FileDraftStore.MAX_NAME_BYTES`.
 *
 * Both stores **throw** on a longer name instead of truncating, so a name that breaks
 * this limit would lose the whole tab snapshot or draft; the UI clamps to it.
 */
internal const val BLANK_TAB_NAME_MAX_BYTES: Int = 4 * 1024

/**
 * Normalises a user-given tab name (`MainViewModel.newTab`).
 *
 * A blank name falls back to [DocumentSession.UNTITLED_DISPLAY_NAME]. The name is
 * trimmed and clamped to [BLANK_TAB_NAME_MAX_CHARS] code points and
 * [BLANK_TAB_NAME_MAX_BYTES] UTF-8 bytes. The clamp walks whole code points, never
 * UTF-16 units, so a surrogate pair at the limit is kept intact.
 */
internal fun normalizeBlankTabName(raw: String): String {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return DocumentSession.UNTITLED_DISPLAY_NAME
    val clamped = StringBuilder(trimmed.length)
    var bytes = 0
    var codePoints = 0
    var index = 0
    while (index < trimmed.length && codePoints < BLANK_TAB_NAME_MAX_CHARS) {
        val codePoint = trimmed.codePointAt(index)
        val width = Character.charCount(codePoint)
        val encoded = utf8Length(codePoint)
        if (bytes + encoded > BLANK_TAB_NAME_MAX_BYTES) break
        clamped.append(trimmed, index, index + width)
        bytes += encoded
        codePoints += 1
        index += width
    }
    return if (clamped.isEmpty()) DocumentSession.UNTITLED_DISPLAY_NAME else clamped.toString()
}

/**
 * Rejects the path separators Android cannot use in a file name.
 *
 * The name is only a label until the tab is saved, but a name such as `a/b.txt` would
 * suggest a folder that the save-as picker never honours.
 */
internal fun isBlankTabNameValid(name: String): Boolean = name.none { it == '/' || it == '\\' || it == ':' }

/** UTF-8 byte length of one code point (RFC 3629). */
private fun utf8Length(codePoint: Int): Int =
    when {
        codePoint < 0x80 -> 1
        codePoint < 0x800 -> 2
        codePoint < 0x10000 -> 3
        else -> 4
    }
