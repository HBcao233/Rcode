package com.hbcao.rcode.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.hbcao.rcode.R
import com.hbcao.rcode.state.MainUiState
import com.hbcao.rcode.state.MainViewModel

/** Duration of the settings page cross-fade; the navigation default (700 ms) felt slow. */
private const val SETTINGS_TRANSITION_MILLIS = 300

/** Routes of the T-0049/T-0050 settings overlay; no arguments, so plain strings suffice. */
private object SettingsRoutes {
    const val HOME: String = "settings"
    const val EDITOR: String = "settings/editor"
    const val THEME: String = "settings/theme"
}

/**
 * T-0049: the settings overlay.
 *
 * The editor stays composed **under** this route on purpose: navigating by replacing
 * the editor would detach its `AndroidView`, and `detachEditorViewport()` does not
 * capture the live scroll position, which would violate V6 ("the editor content and
 * caret do not change while the page is open"). `MainActivity` stacks this overlay
 * above [MainScreen]; a `NavHost` only handles the settings pages.
 *
 * The page reads [MainViewModel.persistedSettings] (the global layer) and never the
 * effective value of the active tab, so opening the page cannot write a temporary
 * `Edit`-menu value back to DataStore (ADR-0008 §2).
 */
@Composable
fun SettingsRoute(
    viewModel: MainViewModel,
    onClose: () -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val coreStatus = coreStatusText(state)
    val settings by viewModel.persistedSettings.collectAsStateWithLifecycle()
    val sessionOverrides by viewModel.activeTabSettingsOverrides.collectAsStateWithLifecycle()
    val navController = rememberNavController()

    // The editor stays composed under this page, so it must stop taking input: a
    // hardware keyboard or an IME could otherwise edit the hidden document (V6).
    DisposableEffect(viewModel) {
        viewModel.setEditorInputSuppressed(true)
        onDispose { viewModel.setEditorInputSuppressed(false) }
    }

    NavHost(
        navController = navController,
        startDestination = SettingsRoutes.HOME,
        modifier = Modifier.fillMaxSize(),
        enterTransition = { fadeIn(tween(SETTINGS_TRANSITION_MILLIS)) },
        exitTransition = { fadeOut(tween(SETTINGS_TRANSITION_MILLIS)) },
        popEnterTransition = { fadeIn(tween(SETTINGS_TRANSITION_MILLIS)) },
        popExitTransition = { fadeOut(tween(SETTINGS_TRANSITION_MILLIS)) },
    ) {
        composable(SettingsRoutes.HOME) {
            SettingsHomeScreen(
                coreStatus = coreStatus,
                onBack = onClose,
                onOpenEditorSettings = {
                    navController.navigate(SettingsRoutes.EDITOR) { launchSingleTop = true }
                },
                onOpenTheme = {
                    navController.navigate(SettingsRoutes.THEME) { launchSingleTop = true }
                },
            )
        }
        composable(SettingsRoutes.EDITOR) {
            EditorSettingsScreen(
                settings = settings,
                hasSessionOverrides = !sessionOverrides.isEmpty,
                onBack = { navController.popBackStack() },
                onFontSizeStep = viewModel::stepGlobalTextSizeSp,
                onLineNumbersChange = viewModel::setGlobalLineNumbers,
                onSoftWrapChange = viewModel::setGlobalSoftWrap,
                onTabWidthStep = viewModel::stepGlobalTabWidth,
                onSoftTabsChange = viewModel::setGlobalSoftTabs,
            )
        }
        composable(SettingsRoutes.THEME) {
            ThemeSettingsScreen(
                settings = settings,
                onBack = { navController.popBackStack() },
                onThemeModeChange = viewModel::setGlobalThemeMode,
            )
        }
    }

    // Composed after `NavHost`, so this callback wins the dispatcher's LIFO order: the
    // overlay closes at the start destination instead of falling through to the app's
    // double-Back exit.
    BackHandler {
        if (navController.previousBackStackEntry != null) {
            navController.popBackStack()
        } else {
            onClose()
        }
    }
}

@Composable
private fun coreStatusText(state: MainUiState): String =
    when (state) {
        MainUiState.Loading -> ""
        is MainUiState.Ready -> state.coreVersion
        is MainUiState.Error -> stringResource(R.string.editor_core_error, state.message)
    }
