package com.hbcao.rcode.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.os.SystemClock
import android.text.format.Formatter
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hbcao.rcode.R
import com.hbcao.rcode.editor.EditorView
import com.hbcao.rcode.editor.ImeVisibility
import com.hbcao.rcode.editor.UnsupportedEncodingKind
import com.hbcao.rcode.icons.Apps
import com.hbcao.rcode.icons.Close
import com.hbcao.rcode.icons.Code
import com.hbcao.rcode.icons.Edit
import com.hbcao.rcode.icons.ExitToApp
import com.hbcao.rcode.icons.File
import com.hbcao.rcode.icons.FileDownload
import com.hbcao.rcode.icons.FolderOpen
import com.hbcao.rcode.icons.Help
import com.hbcao.rcode.icons.History
import com.hbcao.rcode.icons.KeyboardArrowDown
import com.hbcao.rcode.icons.KeyboardArrowLeft
import com.hbcao.rcode.icons.KeyboardArrowRight
import com.hbcao.rcode.icons.KeyboardArrowUp
import com.hbcao.rcode.icons.KeyboardTab
import com.hbcao.rcode.icons.Menu
import com.hbcao.rcode.icons.MoreHoriz
import com.hbcao.rcode.icons.MoreVert
import com.hbcao.rcode.icons.Redo
import com.hbcao.rcode.icons.Save
import com.hbcao.rcode.icons.Search
import com.hbcao.rcode.icons.Settings
import com.hbcao.rcode.icons.Terminal2
import com.hbcao.rcode.icons.Undo
import com.hbcao.rcode.platform.CrashLog
import com.hbcao.rcode.platform.document.SaveStage
import com.hbcao.rcode.platform.document.toDocumentKey
import com.hbcao.rcode.state.ActionBarItemId
import com.hbcao.rcode.state.ActionBarState
import com.hbcao.rcode.state.CloseRequest
import com.hbcao.rcode.state.CloseTabAction
import com.hbcao.rcode.state.DocumentUiState
import com.hbcao.rcode.state.DraftRecoveryFailure
import com.hbcao.rcode.state.DraftRecoveryState
import com.hbcao.rcode.state.EditHistoryState
import com.hbcao.rcode.state.EditorViewSettings
import com.hbcao.rcode.state.HardwareModifiersState
import com.hbcao.rcode.state.MainUiState
import com.hbcao.rcode.state.MainViewModel
import com.hbcao.rcode.state.OpenFailure
import com.hbcao.rcode.state.OpenRequest
import com.hbcao.rcode.state.RecoveryOutcome
import com.hbcao.rcode.state.SaveFailure
import com.hbcao.rcode.state.SaveOutcome
import com.hbcao.rcode.state.SaveRequest
import com.hbcao.rcode.state.session.TabUiState
import com.hbcao.rcode.ui.theme.ActionBarColors
import com.hbcao.rcode.ui.theme.EditorColors
import com.hbcao.rcode.ui.theme.SyntaxColors
import com.hbcao.rcode.ui.theme.actionBarColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Main (and currently only) screen: the M1 editor.
 *
 * The document session lives in [MainViewModel] so it survives rotation; the custom
 * [EditorView] only owns rendering state and is re-created from the Rust session. The
 * SAF picker entry point, the document title and the open-flow prompts live here
 * (T-0012).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(viewModel: MainViewModel) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val documentState by viewModel.documentState.collectAsStateWithLifecycle()
    val openRequest by viewModel.openRequest.collectAsStateWithLifecycle()
    val openError by viewModel.openError.collectAsStateWithLifecycle()
    val saveRequest by viewModel.saveRequest.collectAsStateWithLifecycle()
    val saveOutcome by viewModel.saveOutcome.collectAsStateWithLifecycle()
    val draftRecovery by viewModel.draftRecovery.collectAsStateWithLifecycle()
    val recoveryOutcome by viewModel.recoveryOutcome.collectAsStateWithLifecycle()
    val dirty by viewModel.dirty.collectAsStateWithLifecycle()
    // T-0020: changes when the background worker cached spans for the current version.
    val highlightVersion by viewModel.highlightVersion.collectAsStateWithLifecycle()
    val actionBarState by viewModel.actionBarState.collectAsStateWithLifecycle()
    val hardwareModifiers by viewModel.hardwareModifiers.collectAsStateWithLifecycle()
    val hardwareAction by viewModel.hardwareAction.collectAsStateWithLifecycle()
    val editHistoryState by viewModel.editHistoryState.collectAsStateWithLifecycle()
    val editorViewSettings by viewModel.editorViewSettings.collectAsStateWithLifecycle()
    // T-0038: the tab strip, the dirty-close dialog and the 200 MiB soft hint.
    val tabs by viewModel.tabs.collectAsStateWithLifecycle()
    val activeTabId by viewModel.activeTabId.collectAsStateWithLifecycle()
    val closeRequest by viewModel.closeRequest.collectAsStateWithLifecycle()
    val memoryPressure by viewModel.memoryPressure.collectAsStateWithLifecycle()
    val coreStatus = coreStatusText(state)
    val editorColors = editorColors()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val isSaving = saveRequest is SaveRequest.Saving
    // Q-T38-6: a pending close dialog or a save freezes activation, closing and "+".
    val tabStripEnabled = closeRequest == null && saveRequest == null
    val openDocumentLauncher =
        rememberLauncherForActivityResult(OpenDocumentWithWriteAccess()) { uri ->
            if (uri != null) viewModel.openDocument(uri.toDocumentKey())
        }
    val saveAsLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(SAVE_MIME_TYPE)) { uri ->
            // Q-T13-4: a cancelled picker leaves the document untouched.
            if (uri != null) viewModel.saveAs(uri.toDocumentKey()) else viewModel.cancelSave()
        }
    val failureMessage = openError?.let { openFailureText(it, context) }
    val saveMessage = saveOutcome?.let { saveOutcomeText(it) }
    val recoveryMessage = recoveryOutcome?.let { recoveryOutcomeText(it) }
    val suggestedSaveName =
        when (val current = documentState) {
            DocumentUiState.Untitled -> stringResource(R.string.editor_title_untitled)
            is DocumentUiState.Opened -> current.fileName
        }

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

    // T-0023: the recovery result is one-shot as well; a rotation must not re-show it.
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

    // T-0028: the bottom bar drives the editor through the current view instance.
    // A plain holder (not snapshot state) is enough: callbacks read it on click only.
    val editorHolder = remember { EditorViewHolder() }
    // T-0038: the view model drives the tab hand-over through the live view; drop the
    // handle when the `AndroidView` leaves the composition so no destroyed view leaks.
    DisposableEffect(viewModel) {
        onDispose { editorHolder.view?.let(viewModel::detachEditorViewport) }
    }
    val readOnly = (documentState as? DocumentUiState.Opened)?.canWrite == false
    val saveEnabled = !isSaving && !readOnly
    val moveHorizontal: (Int) -> Unit = { delta -> editorHolder.view?.moveCaretHorizontalBarAction(delta) }
    val moveVertical: (Int) -> Unit = { delta -> editorHolder.view?.moveCaretVerticalBarAction(delta) }
    val insertText: (String) -> Unit = { text -> editorHolder.view?.insertTextBarAction(text) }
    val undo: () -> Unit = { editorHolder.view?.undoBarAction() }
    val redo: () -> Unit = { editorHolder.view?.redoBarAction() }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            Column {
                TopAppBar(
                    title = {
                        Column {
                            documentTitle(documentState, dirty)
                            documentSubtitle(
                                openRequest = openRequest,
                                saveRequest = saveRequest,
                                draftRecovery = draftRecovery,
                                documentState = documentState,
                            )
                        }
                    },
                    navigationIcon = {
                        IconButton(onClick = { /* do something */ }) {
                            Icon(
                                imageVector = Menu,
                                contentDescription = "Sidebar",
                            )
                        }
                    },
                    actions = {
                        EditorSettingsMenuButton(
                            settings = editorViewSettings,
                            onDecreaseTextSize = viewModel::decreaseTextSize,
                            onIncreaseTextSize = viewModel::increaseTextSize,
                            onLineNumbersChange = viewModel::setLineNumbersVisible,
                            onSoftWrapChange = viewModel::setSoftWrap,
                        )
                        MoreMenuButton(
                            saveEnabled = !isSaving,
                            onSave = viewModel::saveDocument,
                            onSaveAs = viewModel::saveAsNewDocument,
                            openEnabled = openRequest == null && saveRequest == null && closeRequest == null,
                            onOpenFile = { openDocumentLauncher.launch(ANY_MIME_TYPE) },
                        )
                        /*Text(
                            text = coreStatus,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,  // rgb(73, 69, 79)
                            modifier = Modifier.padding(end = 8.dp),
                        )*/
                    },
                )
                // T-0038 / Q-T38-1: the strip is always visible below the app bar and
                // above the editor; it is part of the top bar, so `innerPadding` keeps
                // the editor content out from under it.
                TabStrip(
                    tabs = tabs,
                    activeTabId = activeTabId,
                    enabled = tabStripEnabled,
                    onSelect = viewModel::requestActivateTab,
                    onClose = viewModel::requestCloseTab,
                    onNewTab = viewModel::newTab,
                )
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
                        saveEnabled = saveEnabled,
                        onToggleCtrl = viewModel::toggleCtrl,
                        onToggleShift = viewModel::toggleShift,
                        onOtherButton = viewModel::onActionBarButtonPressed,
                        onTab = { insertText(TAB_INSERT_TEXT) },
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
                    // T-0034: the view owns the font metrics; the view model rebuilds the
                    // Rust row index off the UI thread (ADR-0003 §5).
                    onWrapColumnsRequested = viewModel::requestWrapColumns,
                ).also { view ->
                    editorHolder.view = view
                    // T-0038: bind to the active tab and restore its viewport; a switch
                    // later goes through `requestActivateTab`.
                    viewModel.attachEditorViewport(view)
                }
            },
            update = { view ->
                // T-0038: the session/document binding happens in `attachEditorViewport`
                // and on a tab switch, never per recomposition (that would reset the
                // restored viewport).
                if (editorHolder.view !== view) {
                    editorHolder.view = view
                    viewModel.attachEditorViewport(view)
                }
                // T-0020: rebuild the row runs without re-laying out the text; a no-op
                // until the worker reports a completed pass for the loaded version.
                view.applyHighlightedVersion(highlightVersion)
                // Idempotent: the view records the anchor only when Shift turns on.
                view.setShiftSelecting(actionBarState.shiftActive)
                // T-0021: font size and line numbers, applied only when they changed.
                view.applySettings(editorViewSettings)
            },
            modifier = Modifier.fillMaxSize().padding(innerPadding),
        )
    }

    OpenRequestDialogs(openRequest = openRequest, viewModel = viewModel, context = context)

    CloseDirtyTabDialog(closeRequest = closeRequest, viewModel = viewModel)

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
        // Q-T12-2: without this the app can read the file but never save into it.
        val GRANT_FLAGS =
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    }
}

/** Q-T12-1: no MIME filter; the Rust UTF-8 check rejects non-text documents with a message. */
private val ANY_MIME_TYPE = arrayOf("*/*")

/** Q-T13-4: `CreateDocument` keeps the extension the user types in the suggested name. */
private const val SAVE_MIME_TYPE = "*/*"

/** Plain text for the crash-report Save as picker. */
private const val CRASH_LOG_MIME_TYPE = "text/plain"

/** Q-T15-3: how long to wait for the IME to finish hiding before opening the menu anyway. */
private const val IME_HIDE_TIMEOUT_MILLIS = 400L

/** Q-T15-3: polling interval while waiting for the IME to hide. */
private const val IME_HIDE_POLL_MILLIS = 16L

/**
 * Q-T15-3: whether the soft keyboard currently covers the bottom of the display.
 *
 * The threshold itself lives in [ImeVisibility], which the editor also uses to decide
 * whether a keyboard may come back when the window regains focus.
 */
private fun isImeVisible(view: View): Boolean {
    val frame = Rect()
    view.getWindowVisibleDisplayFrame(frame)
    return ImeVisibility.isVisible(view.resources.displayMetrics.heightPixels, frame.bottom)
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
private fun documentTitle(
    documentState: DocumentUiState,
    dirty: Boolean,
) {
    val name =
        when (documentState) {
            DocumentUiState.Untitled -> stringResource(R.string.editor_title_untitled)
            is DocumentUiState.Opened -> documentState.fileName
        }
    Row(verticalAlignment = Alignment.CenterVertically) {
        // T-0028: the same dot as the Save button replaces the `* ` prefix; it
        // precedes the file name so the name itself stays untouched.
        if (dirty) {
            val colors = actionBarColors()
            Box(
                modifier =
                    Modifier
                        .padding(end = TITLE_DIRTY_DOT_GAP_DP)
                        .size(TITLE_DIRTY_DOT_SIZE_DP)
                        .testTag(TITLE_DIRTY_DOT_TAG)
                        .background(colors.dirtyDot, CircleShape),
            )
        }
        Text(
            text = name,
            style = MaterialTheme.typography.titleMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.testTag(DOCUMENT_TITLE_TAG),
        )
    }
}

@Composable
private fun documentSubtitle(
    openRequest: OpenRequest?,
    saveRequest: SaveRequest?,
    draftRecovery: DraftRecoveryState,
    documentState: DocumentUiState,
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

        documentState is DocumentUiState.Opened && !documentState.canWrite ->
            Row {
                // The marker keeps its own Text so the ellipsis can never eat it.
                Text(
                    text = stringResource(R.string.editor_read_only_prefix),
                    style = style,
                    maxLines = 1,
                )
                PathText(
                    path = documentState.path,
                    style = style,
                    modifier = Modifier.weight(1f, fill = false),
                )
            }

        documentState is DocumentUiState.Opened ->
            PathText(path = documentState.path, style = style)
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

/** T-0023: one-shot snackbar text for the startup draft recovery. */
@Composable
private fun recoveryOutcomeText(outcome: RecoveryOutcome): String =
    when (outcome) {
        is RecoveryOutcome.Restored -> stringResource(R.string.editor_draft_restored)
        is RecoveryOutcome.Failed ->
            when (outcome.failure) {
                // Q-T23-5: a corrupt draft is deleted, so the next start stays quiet.
                DraftRecoveryFailure.Unreadable, DraftRecoveryFailure.InvalidPayload ->
                    stringResource(R.string.editor_draft_recovery_corrupt)

                DraftRecoveryFailure.Internal -> stringResource(R.string.editor_draft_recovery_failed)
            }
    }

/** Q-T13-6: stage-level wording; exception details stay in logcat. */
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

/** Front-ellipsized document location: long paths keep their end (the file name). */
@Composable
private fun PathText(
    path: String,
    style: TextStyle,
    modifier: Modifier = Modifier,
) {
    Text(
        text = path,
        style = style,
        maxLines = 1,
        overflow = TextOverflow.StartEllipsis,
        modifier = modifier,
    )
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

@Composable
private fun coreStatusText(state: MainUiState): String =
    when (state) {
        MainUiState.Loading -> ""
        is MainUiState.Ready -> state.coreVersion
        is MainUiState.Error -> stringResource(R.string.editor_core_error, state.message)
    }

@Composable
private fun editorColors(): EditorColors {
    val scheme = MaterialTheme.colorScheme
    return EditorColors(
        background = scheme.surfaceContainer.toArgb(), // rgb(243, 237, 247)
        text = scheme.onBackground.toArgb(), // rgb(29, 27, 32)
        caret = scheme.primary.toArgb(), // rgb(103, 80, 164)
        composingUnderline = scheme.primary.toArgb(), // rgb(103, 80, 164)
        // T-0031 Q-T31-3: theme primary at 28% opacity, readable on both themes.
        selection = (scheme.primary.toArgb() and 0x00FFFFFF) or (SELECTION_ALPHA shl 24),
        // T-0021 Q-T21-3: line numbers are de-emphasised against the code.
        lineNumber = scheme.onSurfaceVariant.toArgb(),
        // T-0020 Q-T20-8: M1's only theme is the light one; keep the fallback in sync
        // with the body text so unstyled ranges match the surrounding code.
        syntax = SyntaxColors(fallback = scheme.onBackground.toArgb()),
    )
}

/** 28% alpha for the selection highlight (Q-T31-3 window is 24%–32%). */
private const val SELECTION_ALPHA = 72

/**
 * T-0021: the `Edit` top-bar button and its session-only view settings menu.
 *
 * The menu holds the line-number checkbox (Q-T21-2) and the font-size stepper
 * (Q-T21-1: `A−`, the current size in its own size, `A+`, step 1, disabled at the
 * bounds). It stays open while the stepper is used so the size can be adjusted
 * repeatedly; a touch outside, Back or a menu item that closes it dismisses it.
 *
 * The values live in the view model (Q-T21-5), so rotation keeps them; nothing is
 * written to disk.
 */
@Composable
private fun EditorSettingsMenuButton(
    settings: EditorViewSettings,
    onDecreaseTextSize: () -> Unit,
    onIncreaseTextSize: () -> Unit,
    onLineNumbersChange: (Boolean) -> Unit,
    onSoftWrapChange: (Boolean) -> Unit,
) {
    // Saved state: the menu reopens after a rotation with the same settings visible.
    var showMenu by rememberSaveable { mutableStateOf(false) }
    val decreaseLabel = stringResource(R.string.editor_settings_font_decrease)
    val increaseLabel = stringResource(R.string.editor_settings_font_increase)
    IconButton(
        onClick = { showMenu = true },
        modifier = Modifier.testTag(EDIT_MENU_BUTTON_TAG),
    ) {
        Icon(
            imageVector = Edit,
            contentDescription = stringResource(R.string.action_bar_edit),
        )
    }

    DropdownMenu(
        expanded = showMenu,
        onDismissRequest = { showMenu = false },
        modifier = Modifier.width(IntrinsicSize.Max),
    ) {
        DropdownMenuItem(
            text = { Text(stringResource(R.string.editor_settings_line_numbers)) },
            trailingIcon = {
                Checkbox(
                    checked = settings.lineNumbers,
                    onCheckedChange = onLineNumbersChange,
                    modifier = Modifier.testTag(LINE_NUMBERS_CHECKBOX_TAG),
                )
            },
            onClick = { onLineNumbersChange(!settings.lineNumbers) },
            modifier = Modifier.testTag(LINE_NUMBERS_ITEM_TAG),
        )

        // T-0034 / Q-T34-6: while the Rust index rebuilds off the UI thread the box is
        // disabled, so the user cannot queue a second width.
        DropdownMenuItem(
            text = { Text(stringResource(R.string.editor_settings_soft_wrap)) },
            trailingIcon = {
                Checkbox(
                    checked = settings.softWrap,
                    onCheckedChange = onSoftWrapChange,
                    enabled = !settings.wrapBuilding,
                    modifier = Modifier.testTag(SOFT_WRAP_CHECKBOX_TAG),
                )
            },
            onClick = { if (!settings.wrapBuilding) onSoftWrapChange(!settings.softWrap) },
            enabled = !settings.wrapBuilding,
            modifier = Modifier.testTag(SOFT_WRAP_ITEM_TAG),
        )

        DropdownMenuItem(
            text = { Text(stringResource(R.string.editor_settings_font_size)) },
            onClick = {},
        )

        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = MENU_ROW_MIN_HEIGHT_DP.dp)
                    .padding(horizontal = MENU_ROW_PADDING_DP.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            TextButton(
                onClick = onDecreaseTextSize,
                enabled = settings.canDecreaseTextSize,
                modifier =
                    Modifier
                        .testTag(FONT_DECREASE_TAG)
                        .semantics { contentDescription = decreaseLabel },
            ) {
                Text(stringResource(R.string.editor_settings_font_decrease_label))
            }
            Text(
                text = stringResource(R.string.editor_settings_font_size_value, settings.textSizeSp),
                fontSize = settings.textSizeSp.sp,
                modifier =
                    Modifier
                        .testTag(FONT_VALUE_TAG)
                        .padding(horizontal = MENU_VALUE_PADDING_DP.dp),
            )
            TextButton(
                onClick = onIncreaseTextSize,
                enabled = settings.canIncreaseTextSize,
                modifier =
                    Modifier
                        .testTag(FONT_INCREASE_TAG)
                        .semantics { contentDescription = increaseLabel },
            ) {
                Text(stringResource(R.string.editor_settings_font_increase_label))
            }
        }
    }
}

@Composable
private fun MoreMenuButton(
    saveEnabled: Boolean,
    onSave: () -> Unit,
    onSaveAs: () -> Unit,
    openEnabled: Boolean,
    onOpenFile: () -> Unit,
) {
    var showMenu by remember { mutableStateOf(false) }
    var menuPending by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val view = LocalView.current

    // Q-T15-3 (follow-up): the dropdown is measured against the `adjustResize` window.
    // If it is created while the IME is still up it keeps the reduced height and clips
    // its last items even after the keyboard has hidden. Hide the IME first and open the
    // menu only once the keyboard is actually gone (with a timeout, so a stuck IME can
    // never make the button dead).
    LaunchedEffect(menuPending) {
        if (!menuPending) return@LaunchedEffect
        withTimeoutOrNull(IME_HIDE_TIMEOUT_MILLIS) {
            while (isImeVisible(view)) delay(IME_HIDE_POLL_MILLIS)
        }
        // Let the resized window settle before the popup measures its height.
        withFrameNanos { }
        withFrameNanos { }
        menuPending = false
        showMenu = true
    }

    IconButton(onClick = {
        focusManager.clearFocus()
        (context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)
            ?.hideSoftInputFromWindow(view.windowToken, 0)
        menuPending = true
    }) {
        Icon(
            imageVector = MoreVert,
            contentDescription = "更多选项",
        )
    }

    DropdownMenu(
        expanded = showMenu,
        onDismissRequest = { showMenu = false }, // 点击外部/菜单外区域时收起
        modifier = Modifier.width(IntrinsicSize.Max), // 菜单宽度适配内容
    ) {
        DropdownMenuItem(
            text = { Text("创建新文件") },
            onClick = {
                showMenu = false
            },
            trailingIcon = { Icon(File, contentDescription = null) },
        )
        DropdownMenuItem(
            text = { Text("保存") },
            enabled = saveEnabled,
            onClick = {
                showMenu = false
                onSave()
            },
            trailingIcon = { Icon(Save, contentDescription = null) },
        )
        DropdownMenuItem(
            text = { Text("另存为") },
            enabled = saveEnabled,
            onClick = {
                showMenu = false
                onSaveAs()
            },
            trailingIcon = { Icon(FileDownload, contentDescription = null) },
        )
        DropdownMenuItem(
            text = { Text("打开文件") },
            enabled = openEnabled,
            onClick = {
                showMenu = false
                onOpenFile()
            },
            trailingIcon = { Icon(FolderOpen, contentDescription = null) },
        )
        DropdownMenuItem(
            text = { Text("关闭文件") },
            onClick = { showMenu = false },
            trailingIcon = { Icon(Close, contentDescription = null) },
        )
        DropdownMenuItem(
            text = { Text("最近打开") },
            onClick = { showMenu = false },
            trailingIcon = { Icon(History, contentDescription = null) },
        )
        DropdownMenuItem(
            text = { Text("查找文件") },
            onClick = { showMenu = false },
            trailingIcon = { Icon(Search, contentDescription = null) },
        )
        DropdownMenuItem(
            text = { Text("控制台") },
            onClick = { showMenu = false },
            trailingIcon = { Icon(Code, contentDescription = null) },
        )
        DropdownMenuItem(
            text = { Text("终端") },
            onClick = { showMenu = false },
            trailingIcon = { Icon(Terminal2, contentDescription = null) },
        )
        DropdownMenuItem(
            text = { Text("正在运行中的进程") },
            onClick = { showMenu = false },
            trailingIcon = { Icon(Apps, contentDescription = null) },
        )

        HorizontalDivider()

        DropdownMenuItem(
            text = { Text("设置") },
            onClick = { showMenu = false },
            trailingIcon = { Icon(Settings, contentDescription = null) },
        )
        DropdownMenuItem(
            text = { Text("帮助") },
            onClick = { showMenu = false },
            trailingIcon = { Icon(Help, contentDescription = null) },
        )

        HorizontalDivider()

        DropdownMenuItem(
            text = { Text("退出") },
            onClick = { showMenu = false },
            trailingIcon = { Icon(ExitToApp, contentDescription = null) },
        )
    }
}

/** One bottom-bar button; the list is rebuilt whenever the editor state changes (T-0028). */
private data class ActionItem(
    val id: ActionBarItemId,
    val enabled: Boolean = true,
    /** Modifier toggles (Ctrl/Shift) keep the SelectedAction tint while active. */
    val active: Boolean = false,
    /** Save: show the unsaved-changes dot (Q-T28-5). */
    val showDirtyDot: Boolean = false,
    val onClick: () -> Unit,
    val icon: @Composable (Color) -> Unit,
    /**
     * T-0033: action repeated while the button is held (Q-T33-4). Only the four
     * arrows set it; `null` keeps the button a plain tap.
     */
    val onRepeatStep: (() -> Unit)? = null,
)

/** Icon button; [contentDescription] is the TalkBack name and comes from strings.xml. */
private fun iconItem(
    id: ActionBarItemId,
    contentDescription: String,
    imageVector: ImageVector,
    onClick: () -> Unit,
    enabled: Boolean = true,
    active: Boolean = false,
    showDirtyDot: Boolean = false,
    onRepeatStep: (() -> Unit)? = null,
): ActionItem =
    ActionItem(
        id = id,
        enabled = enabled,
        active = active,
        showDirtyDot = showDirtyDot,
        onClick = onClick,
        icon = { tint ->
            Icon(
                imageVector = imageVector,
                contentDescription = contentDescription,
                tint = tint,
                modifier = Modifier.size(20.dp),
            )
        },
        onRepeatStep = onRepeatStep,
    )

/** Text button (CTRL, SHFT, brackets); the visible label also names the button. */
private fun textItem(
    id: ActionBarItemId,
    label: String,
    contentDescription: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    active: Boolean = false,
    showDirtyDot: Boolean = false,
): ActionItem =
    ActionItem(
        id = id,
        enabled = enabled,
        active = active,
        showDirtyDot = showDirtyDot,
        onClick = onClick,
        icon = { tint ->
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                color = tint,
                modifier = Modifier.semantics { this.contentDescription = contentDescription },
            )
        },
    )

@Composable
private fun row1Items(
    state: ActionBarState,
    hardwareModifiers: HardwareModifiersState,
    hardwareAction: ActionBarItemId?,
    history: EditHistoryState,
    dirty: Boolean,
    saveEnabled: Boolean,
    onToggleCtrl: () -> Unit,
    onToggleShift: () -> Unit,
    onOtherButton: () -> Unit,
    onTab: () -> Unit,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onSave: () -> Unit,
): List<ActionItem> =
    listOf(
        textItem(
            id = ActionBarItemId.Ctrl,
            label = stringResource(R.string.action_bar_ctrl_label),
            contentDescription = stringResource(R.string.action_bar_ctrl),
            active = state.ctrlActive || hardwareModifiers.ctrl,
            onClick = onToggleCtrl,
        ),
        iconItem(
            id = ActionBarItemId.Tab,
            contentDescription = stringResource(R.string.action_bar_tab),
            imageVector = KeyboardTab,
            active = hardwareAction == ActionBarItemId.Tab,
            onClick = {
                onOtherButton()
                onTab()
            },
        ),
        textItem(
            id = ActionBarItemId.Shift,
            label = stringResource(R.string.action_bar_shift_label),
            contentDescription = stringResource(R.string.action_bar_shift),
            active = state.shiftActive || hardwareModifiers.shift,
            onClick = onToggleShift,
        ),
        iconItem(
            id = ActionBarItemId.Undo,
            contentDescription = stringResource(R.string.action_bar_undo),
            imageVector = Undo,
            enabled = history.canUndo,
            onClick = {
                onOtherButton()
                onUndo()
            },
        ),
        iconItem(
            id = ActionBarItemId.Redo,
            contentDescription = stringResource(R.string.action_bar_redo),
            imageVector = Redo,
            enabled = history.canRedo,
            onClick = {
                onOtherButton()
                onRedo()
            },
        ),
        iconItem(
            id = ActionBarItemId.Search,
            contentDescription = stringResource(R.string.action_bar_search),
            imageVector = Search,
            onClick = onOtherButton,
        ),
        iconItem(
            id = ActionBarItemId.Save,
            contentDescription = stringResource(R.string.action_bar_save),
            imageVector = Save,
            enabled = saveEnabled,
            showDirtyDot = dirty,
            onClick = {
                onOtherButton()
                onSave()
            },
        ),
        iconItem(
            id = ActionBarItemId.More,
            contentDescription = stringResource(R.string.action_bar_more),
            imageVector = MoreHoriz,
            onClick = onOtherButton,
        ),
    )

@Composable
private fun row2Items(
    hardwareAction: ActionBarItemId?,
    onOtherButton: () -> Unit,
    onMoveHorizontal: (Int) -> Unit,
    onMoveVertical: (Int) -> Unit,
    onInsertText: (String) -> Unit,
): List<ActionItem> {
    val braceOpen = stringResource(R.string.action_bar_brace_open_label)
    val braceClose = stringResource(R.string.action_bar_brace_close_label)
    val bracketOpen = stringResource(R.string.action_bar_bracket_open_label)
    val bracketClose = stringResource(R.string.action_bar_bracket_close_label)
    return listOf(
        iconItem(
            id = ActionBarItemId.MoveLeft,
            contentDescription = stringResource(R.string.action_bar_move_left),
            imageVector = KeyboardArrowLeft,
            active = hardwareAction == ActionBarItemId.MoveLeft,
            onClick = {
                onOtherButton()
                onMoveHorizontal(-1)
            },
            onRepeatStep = {
                onOtherButton()
                onMoveHorizontal(-1)
            },
        ),
        iconItem(
            id = ActionBarItemId.MoveRight,
            contentDescription = stringResource(R.string.action_bar_move_right),
            imageVector = KeyboardArrowRight,
            active = hardwareAction == ActionBarItemId.MoveRight,
            onClick = {
                onOtherButton()
                onMoveHorizontal(1)
            },
            onRepeatStep = {
                onOtherButton()
                onMoveHorizontal(1)
            },
        ),
        iconItem(
            id = ActionBarItemId.MoveUp,
            contentDescription = stringResource(R.string.action_bar_move_up),
            imageVector = KeyboardArrowUp,
            active = hardwareAction == ActionBarItemId.MoveUp,
            onClick = {
                onOtherButton()
                onMoveVertical(-1)
            },
            onRepeatStep = {
                onOtherButton()
                onMoveVertical(-1)
            },
        ),
        iconItem(
            id = ActionBarItemId.MoveDown,
            contentDescription = stringResource(R.string.action_bar_move_down),
            imageVector = KeyboardArrowDown,
            active = hardwareAction == ActionBarItemId.MoveDown,
            onClick = {
                onOtherButton()
                onMoveVertical(1)
            },
            onRepeatStep = {
                onOtherButton()
                onMoveVertical(1)
            },
        ),
        textItem(
            id = ActionBarItemId.BraceOpen,
            label = braceOpen,
            contentDescription = stringResource(R.string.action_bar_brace_open),
            active = hardwareAction == ActionBarItemId.BraceOpen,
            onClick = {
                onOtherButton()
                onInsertText(braceOpen)
            },
        ),
        textItem(
            id = ActionBarItemId.BraceClose,
            label = braceClose,
            contentDescription = stringResource(R.string.action_bar_brace_close),
            active = hardwareAction == ActionBarItemId.BraceClose,
            onClick = {
                onOtherButton()
                onInsertText(braceClose)
            },
        ),
        textItem(
            id = ActionBarItemId.BracketOpen,
            label = bracketOpen,
            contentDescription = stringResource(R.string.action_bar_bracket_open),
            active = hardwareAction == ActionBarItemId.BracketOpen,
            onClick = {
                onOtherButton()
                onInsertText(bracketOpen)
            },
        ),
        textItem(
            id = ActionBarItemId.BracketClose,
            label = bracketClose,
            contentDescription = stringResource(R.string.action_bar_bracket_close),
            active = hardwareAction == ActionBarItemId.BracketClose,
            onClick = {
                onOtherButton()
                onInsertText(bracketClose)
            },
        ),
    )
}

@Composable
private fun BottomActionBar(
    row1Items: List<ActionItem>,
    row2Items: List<ActionItem>,
    modifier: Modifier = Modifier,
) {
    val colors = actionBarColors()
    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surfaceContainerLowest),
        // rgb(255, 255, 255)
    ) {
        ActionBarRow(items = row1Items, colors = colors)
        ActionBarRow(items = row2Items, colors = colors)
    }
}

@Composable
private fun ActionBarRow(
    items: List<ActionItem>,
    colors: ActionBarColors,
) {
    LazyRow(
        modifier = Modifier.fillMaxWidth(),
    ) {
        items(items, key = { it.id }) { item ->
            ActionBarButton(
                item = item,
                colors = colors,
                modifier = Modifier.fillParentMaxWidth(1f / 8f).height(BUTTON_HEIGHT_DP),
            )
        }
    }
}

/**
 * One button: the SelectedAction blue while pressed (every item) or while a modifier
 * toggle is active, the disabled content color when it cannot act (T-0028, B1/E1/V2).
 *
 * The press itself is one `pointerInput` gesture (T-0033, Q-T33-6) instead of
 * `clickable`, because a held arrow has to repeat: the gesture emits
 * [PressInteraction]s manually so the tint still works (T-0032), runs [HoldRepeat]
 * through the four arrows, and exposes `role` + `onClick` semantics so TalkBack and
 * `performClick()` keep working. The press tint is held for
 * [ActionBarFeedback.TINT_AFTER_RELEASE_MILLIS] after the last release (Q-T32-4), so
 * a quick tap does not flash by unseen; the click itself fires on release without
 * extra delay.
 */
@Composable
private fun ActionBarButton(
    item: ActionItem,
    colors: ActionBarColors,
    modifier: Modifier = Modifier,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val momentarilyTinted = rememberPressTint(interactionSource)
    // The rows are rebuilt on every state change; the gesture must keep calling the
    // latest callbacks without restarting mid-press, hence `rememberUpdatedState`
    // instead of `pointerInput` keys.
    val click by rememberUpdatedState(item.onClick)
    val repeatStep by rememberUpdatedState(item.onRepeatStep)
    val tint =
        when {
            !item.enabled -> colors.disabled
            item.active || momentarilyTinted -> colors.selected
            else -> LocalContentColor.current
        }
    Box(
        modifier =
            modifier
                .semantics {
                    role = Role.Button
                    if (item.enabled) {
                        onClick {
                            click()
                            true
                        }
                    } else {
                        disabled()
                    }
                }.pointerInput(item.enabled) {
                    if (!item.enabled) return@pointerInput
                    val touchSlop = viewConfiguration.touchSlop
                    val hold = HoldRepeat()
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val press = PressInteraction.Press(down.position)
                        interactionSource.tryEmit(press)
                        var outcome = HoldOutcome(end = PressEnd.Cancelled, stepped = false)
                        try {
                            outcome = awaitPress(down, hold, touchSlop, repeatStep)
                        } finally {
                            interactionSource.tryEmit(
                                if (outcome.end == PressEnd.Released) {
                                    PressInteraction.Release(press)
                                } else {
                                    PressInteraction.Cancel(press)
                                },
                            )
                        }
                        // Q-T33-5: a hold that already repeated must not click again.
                        if (outcome.end == PressEnd.Released && !outcome.stepped) click()
                    }
                }.testTag(item.id.tag),
        contentAlignment = Alignment.Center,
    ) {
        item.icon(tint)
        if (item.showDirtyDot) {
            // Q-T28-5 (user feedback): the dot sits beside the icon's top-right
            // corner instead of on top of it; it is drawn outside the icon bounds
            // and the button keeps its size.
            Box(
                modifier =
                    Modifier
                        .align(Alignment.TopEnd)
                        .offset(x = -DIRTY_DOT_OFFSET_DP * 2, y = DIRTY_DOT_OFFSET_DP)
                        .size(DIRTY_DOT_SIZE_DP)
                        .testTag(DIRTY_DOT_TAG)
                        .background(colors.dirtyDot, CircleShape),
            )
        }
    }
}

/**
 * `true` while a button should be tinted: during the press and for the rest of the
 * window after the last release (Q-T32-4).
 *
 * The raw interaction stream is collected instead of `collectIsPressedAsState()`:
 * a quick tap delivers Press and Release before the next frame, so the derived
 * `pressed` state may never be `true` in composition and the tint would be lost.
 * Every release restarts the window, so a rapid second tap extends it.
 */
@Composable
private fun rememberPressTint(interactionSource: InteractionSource): Boolean {
    var tinted by remember { mutableStateOf(false) }
    LaunchedEffect(interactionSource) {
        val tint = PressTint()
        var clearJob: Job? = null
        interactionSource.interactions.collect { interaction ->
            when (interaction) {
                is PressInteraction.Press -> {
                    clearJob?.cancel()
                    tint.onPress(SystemClock.elapsedRealtime())
                    tinted = true
                }

                is PressInteraction.Release,
                is PressInteraction.Cancel,
                -> {
                    clearJob?.cancel()
                    val releasedAtMillis = SystemClock.elapsedRealtime()
                    tint.onRelease(releasedAtMillis)
                    clearJob =
                        launch {
                            val remaining = tint.remainingMillis(releasedAtMillis)
                            if (remaining > 0) delay(remaining)
                            tinted = false
                        }
                }
            }
        }
    }
    return tinted
}

/**
 * One bottom-bar press: a tap clicks on release; a held arrow repeats every
 * [HoldRepeat.delayForStep] until the pointer is released or cancelled (T-0033).
 *
 * The waits use [AwaitPointerEventScope.withTimeoutOrNull], the timeout that is
 * allowed inside Compose's restricted pointer coroutine. [onStep] is `null` for
 * buttons that must not repeat: a long press on them still clicks on release.
 */
private suspend fun AwaitPointerEventScope.awaitPress(
    down: PointerInputChange,
    hold: HoldRepeat,
    touchSlop: Float,
    onStep: (() -> Unit)?,
): HoldOutcome {
    var end: PressEnd? = null
    var step = 0
    var stepped = false
    while (end == null) {
        end =
            withTimeoutOrNull(hold.delayForStep(step)) {
                awaitPressEnd(down.id, down.position, touchSlop)
            }
        if (end == null) {
            step += 1
            if (onStep != null) {
                onStep()
                stepped = true
            }
        }
    }
    return HoldOutcome(end = end, stepped = stepped)
}

/**
 * Waits until [pointerId] is released ([PressEnd.Released]) or the press is cancelled
 * ([PressEnd.Cancelled]). A move beyond [touchSlop] from the down position is a
 * cancel: that is how a held arrow stops when the finger slides off the button, and
 * how an unconsumed down lets the parent `LazyRow` take over the drag (T-0033).
 */
private suspend fun AwaitPointerEventScope.awaitPressEnd(
    pointerId: PointerId,
    downPosition: Offset,
    touchSlop: Float,
): PressEnd {
    while (true) {
        val event = awaitPointerEvent()
        val change = event.changes.firstOrNull { it.id == pointerId } ?: return PressEnd.Cancelled
        if (!change.pressed) return PressEnd.Released
        if (change.isConsumed) return PressEnd.Cancelled
        if ((change.position - downPosition).getDistance() > touchSlop) return PressEnd.Cancelled
    }
}

/** Holds the editor view for the bottom-bar callbacks; not observable state. */
private class EditorViewHolder {
    var view: EditorView? = null
}

/** Q-T28-5: dirty-dot geometry and the fixed 4-space Tab insert (range item 3). */
private val DIRTY_DOT_SIZE_DP = 6.dp

/** Distance from the icon's top-right corner; keeps the dot clear of the drawn glyph. */
private val DIRTY_DOT_OFFSET_DP = 5.dp
private val TITLE_DIRTY_DOT_SIZE_DP = 6.dp
private val TITLE_DIRTY_DOT_GAP_DP = 6.dp
private val BUTTON_HEIGHT_DP = 36.dp
private const val TAB_INSERT_TEXT = "    "

/** Test tags for the two dirty dots (V1); the Save dot keeps the button size. */
internal const val DIRTY_DOT_TAG = "dirty_dot"
internal const val TITLE_DIRTY_DOT_TAG = "title_dirty_dot"

/** Test tags for the T-0021 settings menu (Compose UI tests). */
internal const val EDIT_MENU_BUTTON_TAG = "editor_settings_button"
internal const val LINE_NUMBERS_ITEM_TAG = "editor_settings_line_numbers"
internal const val LINE_NUMBERS_CHECKBOX_TAG = "editor_settings_line_numbers_checkbox"

/** T-0034 soft-wrap checkbox (disabled while the index rebuilds, Q-T34-6). */
internal const val SOFT_WRAP_ITEM_TAG = "editor_settings_soft_wrap"
internal const val SOFT_WRAP_CHECKBOX_TAG = "editor_settings_soft_wrap_checkbox"
internal const val FONT_DECREASE_TAG = "editor_settings_font_decrease"
internal const val FONT_VALUE_TAG = "editor_settings_font_value"
internal const val FONT_INCREASE_TAG = "editor_settings_font_increase"

/** Stepper row metrics: a 48 dp tap target and a small gap around the value. */
private const val MENU_ROW_MIN_HEIGHT_DP = 48
private const val MENU_ROW_PADDING_DP = 4
private const val MENU_VALUE_PADDING_DP = 8

/** Test tags for the T-0038 dirty-close dialog and the memory hint (Compose UI tests). */
internal const val DOCUMENT_TITLE_TAG = "document_title"
internal const val TABS_CLOSE_SAVE_TAG = "tabs_close_save"
internal const val TABS_CLOSE_DISCARD_TAG = "tabs_close_discard"
internal const val TABS_CLOSE_CANCEL_TAG = "tabs_close_cancel"
internal const val TABS_MEMORY_CONTINUE_TAG = "tabs_memory_continue"
internal const val TABS_MEMORY_MANAGE_TAG = "tabs_memory_manage"

/**
 * Save / Discard / Cancel dialog for a dirty tab (T-0038, ADR-0005 §2, Q-T38-6).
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

/**
 * 200 MiB soft hint and its "manage tabs" sheet (ADR-0005 §6, Q-T38-4).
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
