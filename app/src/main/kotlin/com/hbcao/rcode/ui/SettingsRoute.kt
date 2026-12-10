package com.hbcao.rcode.ui

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.hbcao.rcode.state.MainViewModel

/** Routes of the T-0049 settings overlay; no arguments, so plain string routes are enough. */
private object SettingsRoutes {
    const val HOME: String = "settings"
    const val EDITOR: String = "settings/editor"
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
    val settings by viewModel.persistedSettings.collectAsStateWithLifecycle()
    val sessionOverrides by viewModel.activeTabSettingsOverrides.collectAsStateWithLifecycle()
    val navController = rememberNavController()

    NavHost(
        navController = navController,
        startDestination = SettingsRoutes.HOME,
    ) {
        composable(SettingsRoutes.HOME) {
            SettingsHomeScreen(
                onBack = onClose,
                onOpenEditorSettings = {
                    navController.navigate(SettingsRoutes.EDITOR) { launchSingleTop = true }
                },
            )
        }
        composable(SettingsRoutes.EDITOR) {
            EditorSettingsScreen(
                settings = settings,
                hasSessionOverrides = !sessionOverrides.isEmpty,
                onBack = { navController.popBackStack() },
                onFontSizeChange = viewModel::setGlobalTextSizeSp,
                onLineNumbersChange = viewModel::setGlobalLineNumbers,
                onSoftWrapChange = viewModel::setGlobalSoftWrap,
                onTabWidthChange = viewModel::setGlobalTabWidth,
                onSoftTabsChange = viewModel::setGlobalSoftTabs,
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
