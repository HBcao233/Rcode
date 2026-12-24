package com.hbcao.rcode

import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.DocumentsContract
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hbcao.rcode.bridge.UniffiCoreBridge
import com.hbcao.rcode.bridge.UniffiEditorSession
import com.hbcao.rcode.bridge.UniffiWorkspaceClassifier
import com.hbcao.rcode.platform.CrashLog
import com.hbcao.rcode.platform.document.AtomicDocumentSaver
import com.hbcao.rcode.platform.document.ContentResolverDocumentIo
import com.hbcao.rcode.platform.document.ResolverGrantApi
import com.hbcao.rcode.platform.draft.FileDraftStore
import com.hbcao.rcode.platform.session.FileSessionSnapshotStore
import com.hbcao.rcode.platform.settings.DataStoreSettingsRepository
import com.hbcao.rcode.platform.settings.SettingsDataStore
import com.hbcao.rcode.platform.settings.ThemeLaunchHint
import com.hbcao.rcode.platform.workspace.ContentResolverDirectoryLister
import com.hbcao.rcode.platform.workspace.ContentResolverWorkspaceDocumentReader
import com.hbcao.rcode.platform.workspace.ContentResolverWorkspaceFileOperations
import com.hbcao.rcode.platform.workspace.ContentResolverWorkspaceRootProbe
import com.hbcao.rcode.platform.workspace.DataStoreWorkspaceStore
import com.hbcao.rcode.platform.workspace.TreePermissions
import com.hbcao.rcode.platform.workspace.WorkspaceDataStore
import com.hbcao.rcode.state.MainViewModel
import com.hbcao.rcode.state.ThemeMode
import com.hbcao.rcode.state.session.EditorSessionFactory
import com.hbcao.rcode.state.workspace.WorkspaceEnumerationSession
import com.hbcao.rcode.ui.MainScreen
import com.hbcao.rcode.ui.settings.SettingsRoute
import com.hbcao.rcode.ui.theme.RcodeTheme
import com.hbcao.rcode.ui.theme.resolveColorScheme
import com.hbcao.rcode.ui.theme.resolveDarkTheme
import kotlinx.coroutines.Dispatchers
import java.io.File

class MainActivity : ComponentActivity() {
    private lateinit var viewModel: MainViewModel

    /** First-frame theme (see [ThemeLaunchHint]), read before Compose starts. */
    private var initialThemeMode: ThemeMode = ThemeMode.DEFAULT

    /** Synchronous mirror of the stored theme mode, written by the view model. */
    private lateinit var themeLaunchHint: ThemeLaunchHint

    /** Timestamp of the first Back press that showed the exit hint. */
    private var lastBackPressedAt = 0L

    private val exitOnBack =
        object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                val now = SystemClock.elapsedRealtime()
                if (now - lastBackPressedAt <= EXIT_CONFIRM_WINDOW_MS) {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                    return
                }
                lastBackPressedAt = now
                Toast.makeText(this@MainActivity, R.string.editor_exit_press_again, Toast.LENGTH_SHORT).show()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        // read the small theme mirror synchronously once per process, before
        // the first composition; the settings Flow keeps it in sync afterwards.
        themeLaunchHint = ThemeLaunchHint(this)
        initialThemeMode = themeLaunchHint.read()

        // For API < 31, override the manifest theme before super.onCreate()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            setTheme(launchThemeStyle(initialThemeMode))
        }

        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        // Debug only: writes uncaught exceptions where a file manager or Termux can
        // read them, so manual testing works without adb (see CrashLog).
        CrashLog.install(this)

        // A single Back shows the hint, a second one within two seconds exits.
        onBackPressedDispatcher.addCallback(this, exitOnBack)

        viewModel = mainViewModel()
        setContent {
            // The stored theme mode drives the palette; `SYSTEM` follows the
            // `uiMode` configuration, so a system light/dark switch recomposes without
            // rebuilding the editor (the palette is applied by `EditorView.setColors`).
            val settings by viewModel.persistedSettings.collectAsStateWithLifecycle()
            val darkTheme = resolveDarkTheme(settings.themeMode, isSystemInDarkTheme())
            val colorScheme = resolveColorScheme(darkTheme)
            var showSettings by rememberSaveable { mutableStateOf(false) }

            RcodeTheme(colorScheme = colorScheme, darkTheme = darkTheme) {
                val view = LocalView.current
                if (!view.isInEditMode) {
                    SideEffect {
                        // 修改 Window 底层背景色，防止输入法收起动画期间露白
                        window.setBackgroundDrawable(
                            ColorDrawable(colorScheme.background.toArgb()),
                        )

                        // the icon polarity.
                        WindowInsetsControllerCompat(window, view).apply {
                            isAppearanceLightStatusBars = !darkTheme
                            isAppearanceLightNavigationBars = !darkTheme
                        }
                    }
                }

                Surface {
                    MainScreen(
                        viewModel = viewModel,
                        onExit = { finish() },
                        onOpenSettings = { showSettings = true },
                    )
                }

                // the settings page is an overlay, so the editor stays
                // composed underneath and keeps its viewport and caret (V6).
                if (showSettings) {
                    // An opaque backdrop is essential. The settings
                    // NavHost fades between its pages; without this Surface
                    // the semi-transparent page would blend with the editor
                    // underneath and reveal it during the transition.
                    Surface(modifier = Modifier.fillMaxSize()) {
                        SettingsRoute(
                            viewModel = viewModel,
                            onClose = { showSettings = false },
                        )
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        // Check the active tab for external changes when returning to the foreground.
        viewModel.onAppForeground()
    }

    override fun onStop() {
        // Persist the tab set (order, active tab, caret, scroll) as well. This
        // first commits a composing IME and captures the live viewport.
        viewModel.flushSessionSnapshot()
        // Leaving the app is a pause, so the pending draft must reach disk.
        viewModel.flushDraftNow()
        super.onStop()
    }

    private fun mainViewModel(): MainViewModel =
        ViewModelProvider(
            this,
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T = newMainViewModel() as T
            },
        )[MainViewModel::class.java]

    private fun newMainViewModel(): MainViewModel =
        MainViewModel(
            bridge = UniffiCoreBridge(),
            // One Rust session per tab; the ViewModel creates the first
            // untitled tab itself.
            sessionFactory = EditorSessionFactory { UniffiEditorSession() },
            // Only the platform layer touches ContentResolver (architecture.md §2).
            documentIo = ContentResolverDocumentIo(contentResolver),
            documentSaver = AtomicDocumentSaver(cacheDir),
            // Drafts live in the private files directory and never leave the device.
            draftStore = FileDraftStore(File(filesDir, DRAFT_DIRECTORY), logger = ::log),
            // The tab set of the previous process (not the folder workspace).
            snapshotStore = FileSessionSnapshotStore(File(filesDir, SESSION_DIRECTORY), logger = ::log),
            // Read the global `tab_width` / `soft_tabs` baseline. The editor
            // never writes here
            settingsRepository = DataStoreSettingsRepository(SettingsDataStore.get(applicationContext, ::log), ::log),
            // The current folder workspace lives in its own DataStore file.
            workspaceStore = DataStoreWorkspaceStore(WorkspaceDataStore.get(applicationContext, ::log), ::log),
            treePermissions = TreePermissions(ResolverGrantApi(contentResolver), ::log),
            workspaceRootProbe = ContentResolverWorkspaceRootProbe(contentResolver, ::log),
            workspaceTreeSessionFactory = { key ->
                WorkspaceEnumerationSession(
                    tree = key,
                    rootDocumentId =
                        DocumentsContract.getTreeDocumentId(Uri.parse(key.treeUri)),
                    lister = ContentResolverDirectoryLister(contentResolver, Dispatchers.IO, ::log),
                    reader = ContentResolverWorkspaceDocumentReader(contentResolver, Dispatchers.IO, ::log),
                    classifierFactory = { UniffiWorkspaceClassifier() },
                    ioDispatcher = Dispatchers.IO,
                    logger = ::log,
                )
            },
            workspaceFileOperations =
                ContentResolverWorkspaceFileOperations(
                    resolver = contentResolver,
                    lister = ContentResolverDirectoryLister(contentResolver, Dispatchers.IO, ::log),
                    ioDispatcher = Dispatchers.IO,
                    logger = ::log,
                ),
            themeLaunchHint = themeLaunchHint,
            initialThemeMode = initialThemeMode,
            logger = ::log,
        )

    /** Platform style of the launch window: it must match the first Compose frame. */
    private fun launchThemeStyle(mode: ThemeMode): Int =
        when (mode) {
            ThemeMode.SYSTEM -> R.style.RcodeTheme
            ThemeMode.LIGHT -> R.style.RcodeTheme_Light
            ThemeMode.DARK -> R.style.RcodeTheme_Dark
        }

    private fun log(
        message: String,
        error: Throwable?,
    ) {
        if (error != null) Log.e(LOG_TAG, message, error) else Log.i(LOG_TAG, message)
    }

    private companion object {
        const val LOG_TAG = "rcode-open"

        /** Directory under `filesDir` that holds draft files. */
        const val DRAFT_DIRECTORY = "drafts"

        /** Directory under `filesDir` that holds the tab-set snapshot. */
        const val SESSION_DIRECTORY = "session"

        /** The second Back press must arrive within this window. */
        const val EXIT_CONFIRM_WINDOW_MS = 2_000L
    }
}
