package com.hbcao.rcode.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.text.format.Formatter
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BasicAlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hbcao.rcode.R
import com.hbcao.rcode.editor.EditorView
import com.hbcao.rcode.editor.UnsupportedEncodingKind
import com.hbcao.rcode.icons.Close
import com.hbcao.rcode.icons.Documents
import com.hbcao.rcode.icons.Menu
import com.hbcao.rcode.icons.Save
import com.hbcao.rcode.platform.CrashLog
import com.hbcao.rcode.platform.document.SaveStage
import com.hbcao.rcode.platform.document.toDocumentKey
import com.hbcao.rcode.platform.workspace.WorkspaceKey
import com.hbcao.rcode.state.CloseRequest
import com.hbcao.rcode.state.CloseTabAction
import com.hbcao.rcode.state.DocumentUiState
import com.hbcao.rcode.state.DraftRecoveryFailure
import com.hbcao.rcode.state.DraftRecoveryState
import com.hbcao.rcode.state.MainViewModel
import com.hbcao.rcode.state.OpenFailure
import com.hbcao.rcode.state.OpenRequest
import com.hbcao.rcode.state.RecoveryOutcome
import com.hbcao.rcode.state.SaveFailure
import com.hbcao.rcode.state.SaveOutcome
import com.hbcao.rcode.state.SaveRequest
import com.hbcao.rcode.state.UnavailableDocument
import com.hbcao.rcode.state.WorkspaceUiState
import com.hbcao.rcode.state.isBlankTabNameValid
import com.hbcao.rcode.state.session.TabUiState
import com.hbcao.rcode.state.workspace.parentRelativePath
import com.hbcao.rcode.ui.sidebar.SidebarDrawer
import com.hbcao.rcode.ui.sidebar.WorkspaceTab
import com.hbcao.rcode.ui.sidebar.treeNameErrorText
import com.hbcao.rcode.ui.theme.LocalEditorColors
import com.hbcao.rcode.ui.theme.actionBarColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** How long to wait for the IME to finish hiding before opening the menu anyway. */
const val IME_HIDE_TIMEOUT_MILLIS = 400L

/** Polling interval while waiting for the IME to hide. */
const val IME_HIDE_POLL_MILLIS = 16L

/** No MIME filter; the Rust UTF-8 check rejects non-text documents with a message. */
private val ANY_MIME_TYPE = arrayOf("*/*")

/** `CreateDocument` keeps the extension the user types in the suggested name. */
private const val SAVE_MIME_TYPE = "*/*"

/** Plain text for the crash-report Save as picker. */
private const val CRASH_LOG_MIME_TYPE = "text/plain"

/** Dirty-dot geometry (range item 3). */
val DIRTY_DOT_SIZE_DP = 6.dp

private val TITLE_DIRTY_DOT_SIZE_DP = 6.dp
private val TITLE_DIRTY_DOT_GAP_DP = 6.dp

/** Gap between the name field and its error text. */
private val NEW_FILE_ERROR_GAP_DP = 4.dp

/** Test tags for the two dirty dots (V1); the Save dot keeps the button size. */
internal const val DIRTY_DOT_TAG = "dirty_dot"
internal const val TITLE_DIRTY_DOT_TAG = "title_dirty_dot"

/** Test tags for the settings menu (Compose UI tests). */
internal const val EDIT_MENU_BUTTON_TAG = "editor_settings_button"
internal const val LINE_NUMBERS_ITEM_TAG = "editor_settings_line_numbers"
internal const val LINE_NUMBERS_CHECKBOX_TAG = "editor_settings_line_numbers_checkbox"

/** Soft-wrap checkbox (disabled while the index rebuilds). */
internal const val SOFT_WRAP_ITEM_TAG = "editor_settings_soft_wrap"
internal const val SOFT_WRAP_CHECKBOX_TAG = "editor_settings_soft_wrap_checkbox"
internal const val FONT_DECREASE_TAG = "editor_settings_font_decrease"
internal const val FONT_VALUE_TAG = "editor_settings_font_value"
internal const val FONT_INCREASE_TAG = "editor_settings_font_increase"

/** Test tags for the dirty-close dialog and the memory hint. */
internal const val DOCUMENT_TITLE_TAG = "document_title"
internal const val TABS_CLOSE_SAVE_TAG = "tabs_close_save"
internal const val TABS_CLOSE_DISCARD_TAG = "tabs_close_discard"
internal const val TABS_CLOSE_CANCEL_TAG = "tabs_close_cancel"
internal const val TABS_MEMORY_CONTINUE_TAG = "tabs_memory_continue"
internal const val TABS_MEMORY_MANAGE_TAG = "tabs_memory_manage"

/** The banner's "pick the file again" action (Compose UI tests). */
internal const val UNAVAILABLE_RELINK_TAG = "unavailable_relink"

/** Drawer entry point in the top app bar (Compose UI tests). */
internal const val WORKSPACE_DRAWER_OPEN_TAG: String = "workspace_drawer_open"

/** Test tags for file-tree name/delete dialogs. */
internal const val WORKSPACE_NAME_DIALOG_TAG: String = "workspace_name_dialog"
internal const val WORKSPACE_NAME_INPUT_TAG: String = "workspace_name_input"
internal const val WORKSPACE_NAME_ERROR_TAG: String = "workspace_name_error"
internal const val WORKSPACE_NAME_CONFIRM_TAG: String = "workspace_name_confirm"
internal const val WORKSPACE_NAME_CANCEL_TAG: String = "workspace_name_cancel"
internal const val WORKSPACE_DELETE_DIALOG_TAG: String = "workspace_delete_dialog"
internal const val WORKSPACE_DELETE_CONFIRM_TAG: String = "workspace_delete_confirm"
internal const val WORKSPACE_DELETE_CANCEL_TAG: String = "workspace_delete_cancel"

/**
 * Main (and currently only) screen: the M1 editor.
 *
 * The document session lives in [MainViewModel] so it survives rotation; the custom
 * [EditorView] only owns rendering state and is re-created from the Rust session. The
 * SAF picker entry point, the document title and the open-flow prompts live here.
 *
 * @param onExit closes the screen; wires the "Exit" menu item to `MainActivity.finish()`.
 *   The default keeps the existing Compose tests unchanged.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(
    viewModel: MainViewModel,
    onExit: () -> Unit = {},
    /** Opens the settings overlay; the editor stays composed underneath. */
    onOpenSettings: () -> Unit = {},
    /** Overrides the folder picker for Compose tests; `null` uses the system tree picker. */
    onPickWorkspace: (() -> Unit)? = null,
) {
    val documentState by viewModel.documentState.collectAsStateWithLifecycle()
    val openRequest by viewModel.openRequest.collectAsStateWithLifecycle()
    val openError by viewModel.openError.collectAsStateWithLifecycle()
    val saveRequest by viewModel.saveRequest.collectAsStateWithLifecycle()
    // The persistent banner of a restored-but-unreadable tab and its picker.
    val unavailableDocument by viewModel.unavailableDocument.collectAsStateWithLifecycle()
    val relinkRequest by viewModel.relinkRequest.collectAsStateWithLifecycle()
    val saveOutcome by viewModel.saveOutcome.collectAsStateWithLifecycle()
    val draftRecovery by viewModel.draftRecovery.collectAsStateWithLifecycle()
    val recoveryOutcome by viewModel.recoveryOutcome.collectAsStateWithLifecycle()
    val dirty by viewModel.dirty.collectAsStateWithLifecycle()
    // Changes when the background worker cached spans for the current version.
    val highlightVersion by viewModel.highlightVersion.collectAsStateWithLifecycle()
    val actionBarState by viewModel.actionBarState.collectAsStateWithLifecycle()
    val hardwareModifiers by viewModel.hardwareModifiers.collectAsStateWithLifecycle()
    val hardwareAction by viewModel.hardwareAction.collectAsStateWithLifecycle()
    val editHistoryState by viewModel.editHistoryState.collectAsStateWithLifecycle()
    val editorViewSettings by viewModel.editorViewSettings.collectAsStateWithLifecycle()
    // The tab strip, the dirty-close dialog and the 200 MiB soft hint.
    val tabs by viewModel.tabs.collectAsStateWithLifecycle()
    val activeTabId by viewModel.activeTabId.collectAsStateWithLifecycle()
    val closeRequest by viewModel.closeRequest.collectAsStateWithLifecycle()
    val memoryPressure by viewModel.memoryPressure.collectAsStateWithLifecycle()
    val workspaceUiState by viewModel.workspaceUiState.collectAsStateWithLifecycle()
    val workspaceFailure by viewModel.workspaceFailure.collectAsStateWithLifecycle()
    val fileTreeState by viewModel.fileTreeState.collectAsStateWithLifecycle()
    val fileOperationNotice by viewModel.fileOperationNotice.collectAsStateWithLifecycle()
    // The palette of the active theme; `EditorView.setColors` applies it.
    val editorColors = LocalEditorColors.current
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    var drawerOpen by rememberSaveable { mutableStateOf(false) }
    val fileTreeListState = rememberLazyListState()
    val isSaving = saveRequest is SaveRequest.Saving
    // A pending close dialog or a save freezes activation, closing and "+".
    val tabStripEnabled = closeRequest == null && saveRequest == null
    val openDocumentLauncher =
        rememberLauncherForActivityResult(OpenDocumentWithWriteAccess()) { uri ->
            if (uri != null) viewModel.openDocument(uri.toDocumentKey())
        }
    val saveAsLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(SAVE_MIME_TYPE)) { uri ->
            // A cancelled picker leaves the document untouched.
            if (uri != null) viewModel.saveAs(uri.toDocumentKey()) else viewModel.cancelSave()
        }
    // The banner's "pick the file again" re-reads the chosen file into the same
    // tab; a cancelled picker only drops the request.
    val relinkLauncher =
        rememberLauncherForActivityResult(OpenDocumentWithWriteAccess()) { uri ->
            val request = viewModel.relinkRequest.value
            if (uri != null && request != null) {
                viewModel.relinkDocument(request.tabId, uri.toDocumentKey())
            } else {
                viewModel.cancelRelink()
            }
        }
    val workspaceLauncher =
        rememberLauncherForActivityResult(OpenFolderWithTreeAccess()) { uri ->
            if (uri != null) viewModel.openWorkspace(WorkspaceKey(uri.toString()))
        }
    val pickWorkspace: () -> Unit = {
        if (onPickWorkspace != null) onPickWorkspace() else workspaceLauncher.launch(null)
    }
    val failureMessage = openError?.let { openFailureText(it, context) }
    val saveMessage = saveOutcome?.let { saveOutcomeText(it) }
    val recoveryMessage = recoveryOutcome?.let { recoveryOutcomeText(it) }
    val suggestedSaveName = documentState.fileName

    // Crash reports are written by CrashLog when there is no adb; show the newest
    // unseen one with Copy / Save as (release builds included).
    val crashReport = remember { CrashLog.pendingReport(context) }
    var shownCrashReport by remember { mutableStateOf(crashReport) }
    var pendingCrashText by remember { mutableStateOf<String?>(null) }
    val crashSaveLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(CRASH_LOG_MIME_TYPE)) { uri ->
            val text = pendingCrashText
            pendingCrashText = null
            if (uri == null || text == null) return@rememberLauncherForActivityResult
            scope.launch {
                val saved =
                    withContext(Dispatchers.IO) {
                        runCatching {
                            context.contentResolver.openOutputStream(uri)?.use { stream ->
                                stream.write(text.toByteArray())
                            } ?: error("no output stream for $uri")
                        }.isSuccess
                    }
                Toast
                    .makeText(
                        context,
                        if (saved) R.string.crash_report_saved else R.string.crash_report_save_failed,
                        Toast.LENGTH_SHORT,
                    ).show()
            }
        }

    // Open failures are one-shot: show them, then let the view model drop them so a
    // rotation does not re-show a stale message.
    LaunchedEffect(openError) {
        val message = failureMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(message)
        viewModel.dismissOpenError()
    }

    // Workspace prompts live in the drawer only; a stale selection failure is dropped
    // when the drawer closes so it is not shown again on the next open. An active
    // workspace that appears while the drawer is already open still lists its root.
    LaunchedEffect(drawerOpen, workspaceUiState) {
        if (!drawerOpen) {
            viewModel.dismissWorkspaceFailure()
            viewModel.dismissFileOperationNotice()
        } else {
            val active = workspaceUiState as? WorkspaceUiState.Active
            if (active != null && active.failure == null) {
                viewModel.onFileTreeDrawerOpened()
            }
        }
    }
    BackHandler(enabled = drawerOpen) {
        drawerOpen = false
    }

    // The recovery result is one-shot as well; a rotation must not re-show it.
    LaunchedEffect(recoveryOutcome) {
        val message = recoveryMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(message)
        viewModel.dismissRecoveryOutcome()
    }

    // Save results are one-shot too; a lost backup is a dialog instead of a snackbar
    // because the user must not delete the file it names (V5).
    var backupLostPath by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(saveOutcome) {
        val failure = (saveOutcome as? SaveOutcome.Failed)?.failure
        if (failure is SaveFailure.BackupLost) {
            backupLostPath = failure.backupPath
            return@LaunchedEffect
        }
        val message = saveMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(message)
        viewModel.dismissSaveOutcome()
    }

    // One picker launch per request: a rotation must not re-open it, a repeated
    // request (new id) must.
    var launchedSaveAsId by rememberSaveable { mutableStateOf(0L) }
    LaunchedEffect(saveRequest) {
        val request = saveRequest as? SaveRequest.SaveAs ?: return@LaunchedEffect
        if (request.id == launchedSaveAsId) return@LaunchedEffect
        launchedSaveAsId = request.id
        saveAsLauncher.launch(suggestedSaveName)
    }

    // Same one-shot rule for the relink picker.
    var launchedRelinkId by rememberSaveable { mutableStateOf(0L) }
    LaunchedEffect(relinkRequest) {
        val request = relinkRequest ?: return@LaunchedEffect
        if (request.id == launchedRelinkId) return@LaunchedEffect
        launchedRelinkId = request.id
        relinkLauncher.launch(ANY_MIME_TYPE)
    }

    // The bottom bar drives the editor through the current view instance.
    // A plain holder (not snapshot state) is enough: callbacks read it on click only.
    val editorHolder = remember { EditorViewHolder() }
    // The view model drives the tab hand-over through the live view; drop the
    // handle when the `AndroidView` leaves the composition so no destroyed view leaks.
    DisposableEffect(viewModel) {
        onDispose { editorHolder.view?.let(viewModel::detachEditorViewport) }
    }

    val moveHorizontal: (Int) -> Unit = { delta -> editorHolder.view?.moveCaretHorizontalBarAction(delta) }
    val moveVertical: (Int) -> Unit = { delta -> editorHolder.view?.moveCaretVerticalBarAction(delta) }
    val insertText: (String) -> Unit = { text -> editorHolder.view?.insertTextBarAction(text) }
    // The bar asks the view for the current Tab text, so soft tabs / width
    // have one implementation shared with the hardware Tab key.
    val insertTab: () -> Unit = { editorHolder.view?.insertTabBarAction() }
    val undo: () -> Unit = { editorHolder.view?.undoBarAction() }
    val redo: () -> Unit = { editorHolder.view?.redoBarAction() }

    // The named new-file dialog keeps its text across a rotation; an empty
    // name is never confirmed, so the field cannot create a blank-named tab.
    var showNewFileDialog by rememberSaveable { mutableStateOf(false) }
    var newFileName by rememberSaveable { mutableStateOf("") }

    // Workspace file-tree dialogs also survive rotation through rememberSaveable.
    var treeDialogMode by rememberSaveable { mutableStateOf("") }
    var treeDialogInput by rememberSaveable { mutableStateOf("") }
    var treeDialogParentPath by rememberSaveable { mutableStateOf("") }
    var treeDialogParentDocId by rememberSaveable { mutableStateOf("") }
    var treeDialogTargetPath by rememberSaveable { mutableStateOf("") }
    var treeDialogTargetDocId by rememberSaveable { mutableStateOf("") }
    var treeDialogTargetParentDocId by rememberSaveable { mutableStateOf("") }
    var treeDialogTargetName by rememberSaveable { mutableStateOf("") }
    var treeDialogTargetIsDirectory by rememberSaveable { mutableStateOf(false) }
    var deleteDialogOpen by rememberSaveable { mutableStateOf(false) }
    var deleteDialogPath by rememberSaveable { mutableStateOf("") }
    var deleteDialogDocId by rememberSaveable { mutableStateOf("") }
    var deleteDialogParentPath by rememberSaveable { mutableStateOf("") }
    var deleteDialogParentDocId by rememberSaveable { mutableStateOf("") }
    var deleteDialogName by rememberSaveable { mutableStateOf("") }
    var deleteDialogIsDirectory by rememberSaveable { mutableStateOf(false) }

    val clipboard = LocalClipboard.current

    val copyFilename = {
        scope.launch {
            clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("label", documentState.fileName)))
            Toast.makeText(context, "已复制文件名", Toast.LENGTH_SHORT).show()
        }
        Unit
    }
    val copyPath = copyPath@{
        val path = documentState.path ?: return@copyPath
        scope.launch {
            clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("label", path)))
            Toast.makeText(context, "已复制路径", Toast.LENGTH_SHORT).show()
        }
        Unit
    }

    SidebarDrawer(
        isOpen = drawerOpen,
        onOpenChange = { isOpen -> drawerOpen = isOpen },
        drawerContent = {
            Row(modifier = Modifier.fillMaxSize()) {
                Column(
                    modifier =
                        Modifier
                            .width(45.dp)
                            .fillMaxHeight()
                            .background(MaterialTheme.colorScheme.surface)
                            .padding(top = 20.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .height(40.dp)
                                .clickable(onClick = {}),
                    ) {
                        Box(
                            modifier =
                                Modifier
                                    .width(5.dp)
                                    .fillMaxHeight()
                                    .padding(top = 5.dp, bottom = 5.dp)
                                    .background(MaterialTheme.colorScheme.onSurface, shape = RoundedCornerShape(10.dp)),
                        )

                        Box(
                            modifier =
                                Modifier
                                    .weight(1f)
                                    .fillMaxHeight(),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                Documents,
                                contentDescription = "",
                                modifier = Modifier.size(25.dp),
                            )
                        }
                    }
                }

                Box(
                    modifier =
                        Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .background(MaterialTheme.colorScheme.surfaceContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    WorkspaceTab(
                        workspaceState = workspaceUiState,
                        workspaceFailure = workspaceFailure,
                        treeState = fileTreeState,
                        operationNotice = fileOperationNotice,
                        listState = fileTreeListState,
                        onOpenFolder = pickWorkspace,
                        onReselect = pickWorkspace,
                        onToggleRoot = viewModel::toggleFileTreeRoot,
                        onRefresh = viewModel::refreshFileTree,
                        onCancelRefresh = viewModel::cancelFileTreeRefresh,
                        onHideIgnoredChange = viewModel::setHideIgnoredFiles,
                        onToggleDirectory = viewModel::toggleFileTreeDirectory,
                        onOpenFile = { row ->
                            row.documentId?.let { id -> viewModel.openTreeDocument(id, row.relativePath) }
                            drawerOpen = false
                        },
                        onRetry = viewModel::retryFileTreeDirectory,
                        onCopyEntry = { row ->
                            val id = row.documentId
                            val parentId = row.parentDocumentId
                            if (id != null && parentId != null) {
                                viewModel.copyTreeEntry(row.relativePath, id, parentId, row.name, row.isDirectory)
                            }
                        },
                        onCutEntry = { row ->
                            val id = row.documentId
                            val parentId = row.parentDocumentId
                            if (id != null && parentId != null) {
                                viewModel.cutTreeEntry(row.relativePath, id, parentId, row.name, row.isDirectory)
                            }
                        },
                        onPasteInto = { row ->
                            row.documentId?.let { id -> viewModel.pasteTreeEntry(row.relativePath, id) }
                        },
                        onCreateFileIn = { row ->
                            val id = row.documentId ?: return@WorkspaceTab
                            treeDialogMode = CREATE_FILE_MODE
                            treeDialogParentPath = row.relativePath
                            treeDialogParentDocId = id
                            treeDialogTargetPath = ""
                            treeDialogTargetDocId = ""
                            treeDialogTargetParentDocId = ""
                            treeDialogTargetName = ""
                            treeDialogTargetIsDirectory = false
                            treeDialogInput = ""
                        },
                        onCreateFolderIn = { row ->
                            val id = row.documentId ?: return@WorkspaceTab
                            treeDialogMode = CREATE_FOLDER_MODE
                            treeDialogParentPath = row.relativePath
                            treeDialogParentDocId = id
                            treeDialogTargetPath = ""
                            treeDialogTargetDocId = ""
                            treeDialogTargetParentDocId = ""
                            treeDialogTargetName = ""
                            treeDialogTargetIsDirectory = true
                            treeDialogInput = ""
                        },
                        onRenameEntry = { row ->
                            val id = row.documentId ?: return@WorkspaceTab
                            val parentId = row.parentDocumentId ?: return@WorkspaceTab
                            treeDialogMode = RENAME_MODE
                            treeDialogParentPath = parentRelativePath(row.relativePath)
                            treeDialogParentDocId = parentId
                            treeDialogTargetPath = row.relativePath
                            treeDialogTargetDocId = id
                            treeDialogTargetParentDocId = parentId
                            treeDialogTargetName = row.name
                            treeDialogTargetIsDirectory = row.isDirectory
                            treeDialogInput = row.name
                        },
                        onDeleteEntry = { row ->
                            val id = row.documentId ?: return@WorkspaceTab
                            val parentId = row.parentDocumentId ?: return@WorkspaceTab
                            deleteDialogPath = row.relativePath
                            deleteDialogDocId = id
                            deleteDialogParentPath = parentRelativePath(row.relativePath)
                            deleteDialogParentDocId = parentId
                            deleteDialogName = row.name
                            deleteDialogIsDirectory = row.isDirectory
                            deleteDialogOpen = true
                        },
                        onCloseFolder = viewModel::closeWorkspaceFolder,
                    )
                }
            }
        },
    ) {
        Scaffold(
            // Material's default snackbar uses `inverseSurface`, which is light in
            // the dark theme. Follow the active scheme instead, so the dark theme shows a
            // dark snackbar (and keep the action/dismiss tint readable on it).
            snackbarHost = {
                SnackbarHost(snackbarHostState) { data ->
                    Snackbar(
                        snackbarData = data,
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                        actionContentColor = MaterialTheme.colorScheme.primary,
                        dismissActionContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            topBar = {
                Column {
                    TopAppBar(
                        colors =
                            TopAppBarDefaults.topAppBarColors(
                                containerColor = MaterialTheme.colorScheme.surfaceContainer,
                                scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                                titleContentColor = MaterialTheme.colorScheme.onSurface,
                                navigationIconContentColor = MaterialTheme.colorScheme.onSurface,
                                actionIconContentColor = MaterialTheme.colorScheme.onSurface,
                            ),
                        title = {
                            Column {
                                DocumentTitle(
                                    documentState,
                                    onLongClick = copyFilename,
                                )
                                DocumentSubtitle(
                                    openRequest = openRequest,
                                    saveRequest = saveRequest,
                                    draftRecovery = draftRecovery,
                                    documentState = documentState,
                                    onLongClick = copyPath,
                                )
                            }
                        },
                        navigationIcon = {
                            IconButton(
                                onClick = {
                                    viewModel.onFileTreeDrawerOpened()
                                    drawerOpen = true
                                },
                                modifier = Modifier.testTag(WORKSPACE_DRAWER_OPEN_TAG),
                            ) {
                                Icon(
                                    imageVector = Menu,
                                    contentDescription = stringResource(R.string.workspace_drawer_open),
                                )
                            }
                        },
                        actions = {
                            EditorMenuButton(
                                settings = editorViewSettings,
                                onDecreaseTextSize = viewModel::decreaseTextSize,
                                onIncreaseTextSize = viewModel::increaseTextSize,
                                onLineNumbersChange = viewModel::setLineNumbersVisible,
                                onSoftWrapChange = viewModel::setSoftWrap,
                            )
                            MoreMenuButton(
                                saveEnabled = !isSaving,
                                onNewTab = {
                                    newFileName = ""
                                    showNewFileDialog = true
                                },
                                onSave = viewModel::saveDocument,
                                onSaveAs = viewModel::saveAsNewDocument,
                                openEnabled = openRequest == null && saveRequest == null && closeRequest == null,
                                onOpenFile = { openDocumentLauncher.launch(ANY_MIME_TYPE) },
                                // The same freeze as the strip; closing the active
                                // tab goes through the state machine unchanged.
                                closeEnabled = tabStripEnabled,
                                onCloseFile = { viewModel.requestCloseTab(activeTabId) },
                                onExit = onExit,
                                onSettings = onOpenSettings,
                            )
                        },
                        expandedHeight = 48.dp,
                        windowInsets = WindowInsets.statusBars.only(WindowInsetsSides.Top),
                    )

                    // Tthe strip is always visible below the app bar and
                    // above the editor; it is part of the top bar, so `innerPadding` keeps
                    // the editor content out from under it.
                    TabStrip(
                        tabs = tabs,
                        activeTabId = activeTabId,
                        enabled = tabStripEnabled,
                        onSelect = viewModel::requestActivateTab,
                        onClose = viewModel::requestCloseTab,
                    )
                    // A restored tab whose file is unreachable keeps a persistent
                    // banner. It lives in the top bar (pure Compose, like the tab strip) so
                    // the `AndroidView` of the editor can never be drawn over it.
                    unavailableDocument?.let { unavailable ->
                        UnavailableDocumentBanner(
                            unavailable = unavailable,
                            context = context,
                            // One request at a time: a second tap while the picker runs is dropped.
                            onRelink = { if (relinkRequest == null) viewModel.requestRelink(unavailable.tabId) },
                            onCloseTab = { viewModel.requestCloseTab(unavailable.tabId) },
                        )
                    }
                }
            },
            bottomBar = {
                BottomActionBar(
                    row1Items =
                        row1Items(
                            state = actionBarState,
                            hardwareModifiers = hardwareModifiers,
                            hardwareAction = hardwareAction,
                            history = editHistoryState,
                            dirty = dirty,
                            saveEnabled = !isSaving,
                            onToggleCtrl = viewModel::toggleCtrl,
                            onToggleShift = viewModel::toggleShift,
                            onOtherButton = viewModel::onActionBarButtonPressed,
                            onTab = insertTab,
                            onUndo = undo,
                            onRedo = redo,
                            onSave = viewModel::saveDocument,
                        ),
                    row2Items =
                        row2Items(
                            hardwareAction = hardwareAction,
                            onOtherButton = viewModel::onActionBarButtonPressed,
                            onMoveHorizontal = moveHorizontal,
                            onMoveVertical = moveVertical,
                            onInsertText = insertText,
                        ),
                    modifier =
                        Modifier
                            .navigationBarsPadding() // 避让导航栏
                            .imePadding(),
                    // 输入法避让
                )
            },
        ) { innerPadding ->
            AndroidView(
                factory = { viewContext ->
                    EditorView(
                        viewContext,
                        viewModel.editorSession,
                        editorColors,
                        onVersionChanged = viewModel::onDocumentVersionChanged,
                        onSaveRequested = viewModel::saveDocument,
                        onEditorInteraction = viewModel::onEditorInteraction,
                        onHardwareModifiersChanged = viewModel::onHardwareModifiersChanged,
                        onHardwareActionChanged = viewModel::onHardwareActionChanged,
                        // The view owns the font metrics; the view model rebuilds the
                        // Rust row index off the UI thread.
                        onWrapColumnsRequested = viewModel::requestWrapColumns,
                    ).also { view ->
                        editorHolder.view = view
                        // Bind to the active tab and restore its viewport; a switch
                        // later goes through `requestActivateTab`.
                        viewModel.attachEditorViewport(view)
                    }
                },
                update = { view ->
                    // Switching light/dark repaints in place; the view keeps its
                    // document, selection, viewport and IME state.
                    view.setColors(editorColors)
                    // The session/document binding happens in `attachEditorViewport`
                    // and on a tab switch, never per recomposition (that would reset the
                    // restored viewport).
                    if (editorHolder.view !== view) {
                        editorHolder.view = view
                        viewModel.attachEditorViewport(view)
                    }
                    // Rebuild the row runs without re-laying out the text; a no-op
                    // until the worker reports a completed pass for the loaded version.
                    view.applyHighlightedVersion(highlightVersion)
                    // Idempotent: the view records the anchor only when Shift turns on.
                    view.setShiftSelecting(actionBarState.shiftActive)
                    // Font size and line numbers, applied only when they changed.
                    view.applySettings(editorViewSettings)
                },
                modifier = Modifier.fillMaxSize().padding(innerPadding),
            )
        }
    }

    OpenRequestDialogs(openRequest = openRequest, viewModel = viewModel, context = context)

    CloseDirtyTabDialog(closeRequest = closeRequest, viewModel = viewModel)

    NewFileDialog(
        open = showNewFileDialog,
        name = newFileName,
        onNameChange = { newFileName = it },
        onDismiss = {
            showNewFileDialog = false
            newFileName = ""
        },
        onConfirm = {
            showNewFileDialog = false
            viewModel.newTab(newFileName)
            newFileName = ""
        },
    )

    TreeNameDialog(
        mode = treeDialogMode,
        name = treeDialogInput,
        onNameChange = { treeDialogInput = it },
        error = {
            if (treeDialogMode.isEmpty()) {
                null
            } else {
                viewModel.validateTreeName(
                    parentPath = treeDialogParentPath,
                    rawName = treeDialogInput,
                    excludeName = if (treeDialogMode == RENAME_MODE) treeDialogTargetName else null,
                )
            }
        },
        onDismiss = {
            treeDialogMode = ""
            treeDialogInput = ""
        },
        onConfirm = {
            val trimmed = treeDialogInput.trim()
            when (treeDialogMode) {
                CREATE_FILE_MODE ->
                    viewModel.createTreeEntry(
                        parentPath = treeDialogParentPath,
                        parentDocumentId = treeDialogParentDocId,
                        name = trimmed,
                        isDirectory = false,
                    )

                CREATE_FOLDER_MODE ->
                    viewModel.createTreeEntry(
                        parentPath = treeDialogParentPath,
                        parentDocumentId = treeDialogParentDocId,
                        name = trimmed,
                        isDirectory = true,
                    )

                RENAME_MODE ->
                    viewModel.renameTreeEntry(
                        relativePath = treeDialogTargetPath,
                        documentId = treeDialogTargetDocId,
                        parentDocumentId = treeDialogTargetParentDocId,
                        currentName = treeDialogTargetName,
                        isDirectory = treeDialogTargetIsDirectory,
                        newName = trimmed,
                    )
            }
            treeDialogMode = ""
            treeDialogInput = ""
        },
    )

    DeleteTreeEntryDialog(
        open = deleteDialogOpen,
        name = deleteDialogName,
        isDirectory = deleteDialogIsDirectory,
        onDismiss = { deleteDialogOpen = false },
        onConfirm = {
            deleteDialogOpen = false
            viewModel.deleteTreeEntry(
                relativePath = deleteDialogPath,
                documentId = deleteDialogDocId,
                parentDocumentId = deleteDialogParentDocId,
                name = deleteDialogName,
                isDirectory = deleteDialogIsDirectory,
            )
        },
    )

    MemoryPressureDialogs(
        visible = memoryPressure,
        viewModel = viewModel,
        tabs = tabs,
        activeTabId = activeTabId,
    )

    shownCrashReport?.let { report ->
        // Resolve strings in composition; `Context.getString` in a click callback would
        // go stale on a configuration change (lint LocalContextGetResourceValueCall).
        val reportTitle = stringResource(R.string.crash_report_title)
        AlertDialog(
            onDismissRequest = {
                CrashLog.markSeen(context, report)
                shownCrashReport = null
            },
            title = { Text(reportTitle) },
            text = {
                SelectionContainer {
                    Text(
                        text = report.text,
                        style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 11.sp),
                        modifier =
                            Modifier
                                .heightIn(max = 320.dp)
                                .verticalScroll(rememberScrollState()),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val clipboard =
                            context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        clipboard?.setPrimaryClip(
                            ClipData.newPlainText(
                                reportTitle,
                                report.text,
                            ),
                        )
                        Toast.makeText(context, R.string.crash_report_copied, Toast.LENGTH_SHORT).show()
                    },
                ) {
                    Text(stringResource(R.string.action_copy))
                }
            },
            dismissButton = {
                Row {
                    TextButton(
                        onClick = {
                            pendingCrashText = report.text
                            crashSaveLauncher.launch(report.fileName)
                        },
                    ) {
                        Text(stringResource(R.string.crash_report_save_as))
                    }
                    TextButton(
                        onClick = {
                            CrashLog.markSeen(context, report)
                            shownCrashReport = null
                        },
                    ) {
                        Text(stringResource(R.string.crash_report_close))
                    }
                }
            },
        )
    }

    backupLostPath?.let { path ->
        AlertDialog(
            onDismissRequest = {
                backupLostPath = null
                viewModel.dismissSaveOutcome()
            },
            title = { Text(stringResource(R.string.editor_save_backup_lost_title)) },
            text = { Text(stringResource(R.string.editor_save_backup_lost_message, path)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        backupLostPath = null
                        viewModel.dismissSaveOutcome()
                    },
                ) {
                    Text(stringResource(R.string.editor_save_backup_lost_confirm))
                }
            },
        )
    }
}

/** `OpenDocument` that also asks for a write grant so the picked file can be saved in place. */
private class OpenDocumentWithWriteAccess : ActivityResultContracts.OpenDocument() {
    override fun createIntent(
        context: Context,
        input: Array<String>,
    ): Intent = super.createIntent(context, input).addFlags(GRANT_FLAGS)

    private companion object {
        // Without this the app can read the file but never save into it.
        val GRANT_FLAGS =
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    }
}

/** `OpenDocumentTree` that asks for persisted read/write prefix access to the tree. */
private class OpenFolderWithTreeAccess : ActivityResultContracts.OpenDocumentTree() {
    override fun createIntent(
        context: Context,
        input: Uri?,
    ): Intent = super.createIntent(context, input).addFlags(TREE_GRANT_FLAGS)

    private companion object {
        val TREE_GRANT_FLAGS =
            Intent.FLAG_GRANT_READ_URI_PERMISSION or
                Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
                Intent.FLAG_GRANT_PREFIX_URI_PERMISSION
    }
}

@Composable
private fun OpenRequestDialogs(
    openRequest: OpenRequest?,
    viewModel: MainViewModel,
    context: Context,
) {
    when (openRequest) {
        OpenRequest.ConfirmDiscard ->
            AlertDialog(
                onDismissRequest = viewModel::cancelOpen,
                title = { Text(stringResource(R.string.editor_discard_title)) },
                text = { Text(stringResource(R.string.editor_discard_message)) },
                confirmButton = {
                    TextButton(onClick = viewModel::confirmOpen) {
                        Text(stringResource(R.string.editor_discard_confirm))
                    }
                },
                dismissButton = {
                    TextButton(onClick = viewModel::cancelOpen) {
                        Text(stringResource(R.string.action_cancel))
                    }
                },
            )

        is OpenRequest.ConfirmLargeFile ->
            AlertDialog(
                onDismissRequest = viewModel::cancelOpen,
                title = { Text(stringResource(R.string.editor_large_file_title)) },
                text = {
                    Text(
                        stringResource(
                            R.string.editor_large_file_message,
                            openRequest.fileName,
                            Formatter.formatShortFileSize(context, openRequest.sizeBytes),
                        ),
                    )
                },
                confirmButton = {
                    TextButton(onClick = viewModel::confirmOpen) {
                        Text(stringResource(R.string.editor_large_file_confirm))
                    }
                },
                dismissButton = {
                    TextButton(onClick = viewModel::cancelOpen) {
                        Text(stringResource(R.string.action_cancel))
                    }
                },
            )

        OpenRequest.Reading, null -> Unit
    }
}

@Composable
private fun DocumentTitle(
    documentState: DocumentUiState,
    onLongClick: () -> Unit = {},
) {
    LongPressTextButton(
        onLongClick = onLongClick,
    ) {
        Text(
            text = documentState.fileName,
            style = MaterialTheme.typography.titleMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.testTag(DOCUMENT_TITLE_TAG),
        )
    }
}

@Composable
private fun DocumentSubtitle(
    openRequest: OpenRequest?,
    saveRequest: SaveRequest?,
    draftRecovery: DraftRecoveryState,
    documentState: DocumentUiState,
    onLongClick: () -> Unit = {},
) {
    val style = MaterialTheme.typography.bodySmall
    when {
        draftRecovery is DraftRecoveryState.Restoring ->
            Text(text = stringResource(R.string.editor_restoring_draft), style = style, maxLines = 1)

        openRequest == OpenRequest.Reading ->
            Text(text = stringResource(R.string.editor_reading), style = style, maxLines = 1)

        saveRequest is SaveRequest.Saving ->
            Text(text = stringResource(R.string.editor_saving), style = style, maxLines = 1)

        saveRequest is SaveRequest.SaveAs ->
            Text(text = stringResource(R.string.editor_save_picking), style = style, maxLines = 1)

        documentState.path != null ->
            Row {
                // The marker keeps its own Text so the ellipsis can never eat it.
                if (!documentState.canWrite) {
                    Text(
                        text = stringResource(R.string.editor_read_only_prefix),
                        style = style,
                        maxLines = 1,
                    )
                }
                PathText(
                    path = documentState.path ?: "",
                    style = style,
                    modifier = Modifier.weight(1f, fill = false),
                    onLongClick = onLongClick,
                )
            }
    }
}

/** Front-ellipsized document location: long paths keep their end (the file name). */
@Composable
private fun PathText(
    path: String,
    style: TextStyle,
    onLongClick: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    LongPressTextButton(
        onLongClick = onLongClick,
    ) {
        Text(
            text = path,
            style = style,
            maxLines = 1,
            overflow = TextOverflow.StartEllipsis,
            modifier = modifier,
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun LongPressTextButton(
    onClick: () -> Unit = {},
    onLongClick: () -> Unit = {},
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    // 长按时添加震动反馈
    val haptics = LocalHapticFeedback.current

    Box(
        modifier =
            modifier
                .clip(CircleShape)
                .combinedClickable(
                    onClick = onClick,
                    onLongClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        onLongClick()
                    },
                ),
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}

/** Message for a save result; `null` when the backup-lost dialog shows it instead. */
@Composable
private fun saveOutcomeText(outcome: SaveOutcome): String? =
    when (outcome) {
        is SaveOutcome.Saved ->
            if (outcome.stillDirty) {
                stringResource(R.string.editor_saved_dirty, outcome.fileName)
            } else {
                stringResource(R.string.editor_saved_named, outcome.fileName)
            }

        is SaveOutcome.Failed -> saveFailureText(outcome.failure)
    }

/** One-shot snackbar text for the startup draft recovery. */
@Composable
private fun recoveryOutcomeText(outcome: RecoveryOutcome): String =
    when (outcome) {
        is RecoveryOutcome.Restored -> stringResource(R.string.editor_draft_restored)
        is RecoveryOutcome.Failed ->
            when (outcome.failure) {
                // A corrupt draft is deleted, so the next start stays quiet.
                DraftRecoveryFailure.Unreadable, DraftRecoveryFailure.InvalidPayload ->
                    stringResource(R.string.editor_draft_recovery_corrupt)

                DraftRecoveryFailure.Internal -> stringResource(R.string.editor_draft_recovery_failed)
            }
    }

/** Stage-level wording; exception details stay in logcat. */
@Composable
private fun saveFailureText(failure: SaveFailure): String? =
    when (failure) {
        is SaveFailure.WriteFailed ->
            when (failure.stage) {
                SaveStage.WRITE_TEMP, SaveStage.READ_ORIGINAL ->
                    stringResource(R.string.editor_save_failed_untouched)

                SaveStage.WRITE_ORIGINAL, SaveStage.VERIFY ->
                    stringResource(R.string.editor_save_failed_restored)

                SaveStage.RESTORE -> stringResource(R.string.editor_save_failed_internal)
            }

        is SaveFailure.BackupLost -> null
        SaveFailure.Internal -> stringResource(R.string.editor_save_failed_internal)
    }

@Composable
private fun openFailureText(
    failure: OpenFailure,
    context: Context,
): String =
    when (failure) {
        OpenFailure.FileNotFound -> stringResource(R.string.editor_open_failed_not_found)
        OpenFailure.PermissionDenied -> stringResource(R.string.editor_open_failed_permission)
        is OpenFailure.TooLarge ->
            stringResource(
                R.string.editor_open_failed_too_large,
                Formatter.formatShortFileSize(context, failure.limitBytes),
            )
        OpenFailure.ReadFailed -> stringResource(R.string.editor_open_failed_read)
        is OpenFailure.NotUtf8 -> stringResource(R.string.editor_open_failed_not_utf8)
        is OpenFailure.UnsupportedEncoding ->
            stringResource(R.string.editor_open_failed_unsupported, encodingName(failure.kind))
        OpenFailure.Internal -> stringResource(R.string.editor_open_failed_internal)
    }

/** Encoding names are technical identifiers, not translated prose. */
private fun encodingName(kind: UnsupportedEncodingKind): String =
    when (kind) {
        UnsupportedEncodingKind.Utf16Le -> "UTF-16 LE"
        UnsupportedEncodingKind.Utf16Be -> "UTF-16 BE"
        UnsupportedEncodingKind.Utf32Le -> "UTF-32 LE"
        UnsupportedEncodingKind.Utf32Be -> "UTF-32 BE"
        is UnsupportedEncodingKind.Binary -> "binary"
    }

/** Holds the editor view for the bottom-bar callbacks; not observable state. */
private class EditorViewHolder {
    var view: EditorView? = null
}

/**
 * Persistent banner for a tab whose file could not be read at restore time.
 *
 * A SAF grant does not survive every app update/reinstall, so the tab would otherwise
 * stay empty with only a one-shot snackbar: an empty tab that looks like an empty file
 * is a data-loss trap. The banner stays until the file is picked again or the tab is
 * closed, and both actions are one tap away.
 */
@Composable
private fun UnavailableDocumentBanner(
    unavailable: UnavailableDocument,
    context: Context,
    onRelink: () -> Unit,
    onCloseTab: () -> Unit,
) {
    val message = openFailureText(unavailable.failure, context)

    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp),
            ) {
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            Row {
                TextButton(
                    onClick = { onCloseTab() },
                    modifier = Modifier.weight(1f),
                ) {
                    Text(stringResource(R.string.editor_close_tab))
                }
                TextButton(
                    onClick = { onRelink() },
                    modifier =
                        Modifier
                            .weight(1f)
                            .testTag(UNAVAILABLE_RELINK_TAG),
                ) {
                    Text(stringResource(R.string.editor_relink_pick))
                }
            }
        }
    }
}

/**
 * Save / Discard / Cancel dialog for a dirty tab.
 *
 * Dismissing it (outside tap or back) means Cancel, so no state can leak: the tab
 * keeps its text, its draft and the active selection.
 */
@Composable
private fun CloseDirtyTabDialog(
    closeRequest: CloseRequest?,
    viewModel: MainViewModel,
) {
    val request = closeRequest ?: return
    AlertDialog(
        onDismissRequest = { viewModel.resolveCloseRequest(CloseTabAction.Cancel) },
        title = { Text(stringResource(R.string.tabs_close_dirty_title)) },
        text = { Text(stringResource(R.string.tabs_close_dirty_message, request.displayName)) },
        confirmButton = {
            if (CloseTabAction.Save in request.actions) {
                TextButton(
                    onClick = { viewModel.resolveCloseRequest(CloseTabAction.Save) },
                    modifier = Modifier.testTag(TABS_CLOSE_SAVE_TAG),
                ) {
                    Text(stringResource(R.string.tabs_close_save))
                }
            }
        },
        dismissButton = {
            Row {
                if (CloseTabAction.Discard in request.actions) {
                    TextButton(
                        onClick = { viewModel.resolveCloseRequest(CloseTabAction.Discard) },
                        modifier = Modifier.testTag(TABS_CLOSE_DISCARD_TAG),
                    ) {
                        Text(stringResource(R.string.tabs_close_discard))
                    }
                }
                TextButton(
                    onClick = { viewModel.resolveCloseRequest(CloseTabAction.Cancel) },
                    modifier = Modifier.testTag(TABS_CLOSE_CANCEL_TAG),
                ) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        },
    )
}

private const val CREATE_FILE_MODE = "create_file"
private const val CREATE_FOLDER_MODE = "create_folder"
private const val RENAME_MODE = "rename"

/** Name dialog for creating a file/folder in the tree or renaming an entry. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TreeNameDialog(
    mode: String,
    name: String,
    onNameChange: (String) -> Unit,
    error: () -> com.hbcao.rcode.state.workspace.TreeNameError?,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    if (mode.isEmpty()) return
    val validation = error()
    val title =
        when (mode) {
            CREATE_FILE_MODE -> stringResource(R.string.workspace_name_title_create_file)
            CREATE_FOLDER_MODE -> stringResource(R.string.workspace_name_title_create_folder)
            else -> stringResource(R.string.workspace_name_title_rename)
        }
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag(WORKSPACE_NAME_DIALOG_TAG),
        title = { Text(title) },
        text = {
            Column {
                OutlinedTextField(
                    value = name,
                    onValueChange = onNameChange,
                    label = { Text(stringResource(R.string.workspace_name_label)) },
                    singleLine = true,
                    isError = validation != null,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag(WORKSPACE_NAME_INPUT_TAG),
                )
                if (validation != null) {
                    Text(
                        text = treeNameErrorText(validation),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier =
                            Modifier
                                .padding(top = NEW_FILE_ERROR_GAP_DP)
                                .testTag(WORKSPACE_NAME_ERROR_TAG),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                enabled = validation == null,
                modifier = Modifier.testTag(WORKSPACE_NAME_CONFIRM_TAG),
            ) {
                Text(stringResource(R.string.menu_new_file_confirm))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag(WORKSPACE_NAME_CANCEL_TAG),
            ) {
                Text(stringResource(R.string.action_cancel))
            }
        },
    )
}

/** Confirmation dialog shown before deleting a file or folder. */
@Composable
private fun DeleteTreeEntryDialog(
    open: Boolean,
    name: String,
    isDirectory: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    if (!open) return
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag(WORKSPACE_DELETE_DIALOG_TAG),
        title = {
            Text(
                stringResource(
                    if (isDirectory) {
                        R.string.workspace_delete_title_folder
                    } else {
                        R.string.workspace_delete_title_file
                    },
                ),
            )
        },
        text = {
            Text(
                stringResource(
                    if (isDirectory) {
                        R.string.workspace_delete_message_folder
                    } else {
                        R.string.workspace_delete_message_file
                    },
                    name,
                ),
            )
        },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                modifier = Modifier.testTag(WORKSPACE_DELETE_CONFIRM_TAG),
            ) {
                Text(stringResource(R.string.workspace_action_delete))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag(WORKSPACE_DELETE_CANCEL_TAG),
            ) {
                Text(stringResource(R.string.action_cancel))
            }
        },
    )
}

/**
 * Name dialog of the menu's "New file".
 *
 * Creating a tab here only gives it a name; no SAF document is created and the tab
 * keeps `documentKey == null` until it is saved. The confirm button stays disabled
 * while the name is blank and while it contains a path separator, so a tab can never
 * be named `/`, `\` or `:` in a way that suggests a location it does not have.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NewFileDialog(
    open: Boolean,
    name: String,
    onNameChange: (String) -> Unit,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    if (!open) return
    val trimmed = name.trim()
    val invalid = trimmed.isNotEmpty() && !isBlankTabNameValid(trimmed)
    val canConfirm = trimmed.isNotEmpty() && !invalid

    val focusRequester = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        focusRequester.requestFocus()
    }

    BasicAlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag(MORE_MENU_NEW_FILE_DIALOG_TAG),
    ) {
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 6.dp,
        ) {
            Column(
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 8.dp),
            ) {
                Text(
                    stringResource(R.string.menu_new_file_title),
                    style = MaterialTheme.typography.titleLarge,
                )

                Spacer(modifier = Modifier.height(8.dp))

                Column {
                    OutlinedTextField(
                        value = name,
                        onValueChange = onNameChange,
                        label = { Text(stringResource(R.string.menu_new_file_label)) },
                        singleLine = true,
                        isError = invalid,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .focusRequester(focusRequester)
                                .testTag(MORE_MENU_NEW_FILE_INPUT_TAG),
                    )
                    if (invalid) {
                        Text(
                            text = stringResource(R.string.menu_new_file_invalid),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(top = NEW_FILE_ERROR_GAP_DP),
                        )
                    }
                }

                Row {
                    TextButton(
                        onClick = onDismiss,
                        colors =
                            ButtonDefaults.textButtonColors(
                                contentColor = MaterialTheme.colorScheme.onSurface,
                            ),
                        modifier = Modifier.weight(1f).testTag(MORE_MENU_NEW_FILE_CANCEL_TAG),
                    ) {
                        Text(stringResource(R.string.action_cancel))
                    }

                    TextButton(
                        onClick = onConfirm,
                        enabled = canConfirm,
                        colors =
                            ButtonDefaults.textButtonColors(
                                contentColor = MaterialTheme.colorScheme.onSurface,
                                // disabledContentColor = Color.Gray,
                            ),
                        modifier = Modifier.weight(1f).testTag(MORE_MENU_NEW_FILE_CONFIRM_TAG),
                    ) {
                        Text(stringResource(R.string.menu_new_file_confirm))
                    }
                }
            }
        }
    }
}

/**
 * 200 MiB soft hint and its "manage tabs" sheet.
 *
 * The hint appears once per crossing of the threshold; "Continue" only closes it and
 * does not reset the hysteresis, so it comes back only after the total drops below
 * 180 MiB and rises again. The sheet lists every tab with its size, dirty dot and
 * close button; selecting and closing go through the same view-model actions as the
 * strip, so the dirty-close dialog works from here too.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MemoryPressureDialogs(
    visible: Boolean,
    viewModel: MainViewModel,
    tabs: List<TabUiState>,
    activeTabId: Long,
) {
    val context = LocalContext.current
    var dismissed by rememberSaveable { mutableStateOf(false) }
    var managing by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(visible) {
        if (!visible) dismissed = false
    }

    if (visible && !dismissed) {
        val total = remember(visible, tabs) { viewModel.totalTabBytes() }
        AlertDialog(
            onDismissRequest = { dismissed = true },
            title = { Text(stringResource(R.string.tabs_memory_title)) },
            text = {
                Text(
                    stringResource(
                        R.string.tabs_memory_message,
                        Formatter.formatShortFileSize(context, total),
                    ),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = { dismissed = true },
                    modifier = Modifier.testTag(TABS_MEMORY_CONTINUE_TAG),
                ) {
                    Text(stringResource(R.string.tabs_memory_continue))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        dismissed = true
                        managing = true
                    },
                    modifier = Modifier.testTag(TABS_MEMORY_MANAGE_TAG),
                ) {
                    Text(stringResource(R.string.tabs_memory_manage))
                }
            },
        )
    }

    if (managing) {
        ModalBottomSheet(onDismissRequest = { managing = false }) {
            ManageTabsSheet(
                tabs = tabs,
                activeTabId = activeTabId,
                onSelect = viewModel::requestActivateTab,
                onClose = { tabId ->
                    // Close the sheet first so the dirty-close dialog is not covered.
                    managing = false
                    viewModel.requestCloseTab(tabId)
                },
            )
        }
    }
}

/** Rows of the "manage tabs" sheet: name, size, dirty dot, active marker, close. */
@Composable
private fun ManageTabsSheet(
    tabs: List<TabUiState>,
    activeTabId: Long,
    onSelect: (Long) -> Unit,
    onClose: (Long) -> Unit,
) {
    val context = LocalContext.current
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = stringResource(R.string.tabs_manage_title),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
        )
        LazyColumn(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .testTag(TABS_MANAGE_LIST_TAG),
        ) {
            items(tabs, key = { it.tabId }) { tab ->
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .clickable { onSelect(tab.tabId) }
                            .testTag(manageTabTag(tab.tabId))
                            .padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (tab.dirty) {
                        val colors = actionBarColors()
                        Box(
                            modifier =
                                Modifier
                                    .padding(end = TITLE_DIRTY_DOT_GAP_DP)
                                    .size(TITLE_DIRTY_DOT_SIZE_DP)
                                    .background(colors.dirtyDot, CircleShape),
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = tab.displayName,
                            style = MaterialTheme.typography.bodyLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text =
                                stringResource(
                                    R.string.tabs_manage_size,
                                    Formatter.formatShortFileSize(context, tab.byteLength),
                                ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (tab.tabId == activeTabId) {
                        Text(
                            text = stringResource(R.string.tabs_current),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(end = 4.dp),
                        )
                    }
                    IconButton(
                        onClick = { onClose(tab.tabId) },
                        modifier = Modifier.testTag(manageCloseTag(tab.tabId)),
                    ) {
                        Icon(
                            imageVector = Close,
                            contentDescription = stringResource(R.string.tabs_close, tab.displayName),
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }
    }
}
