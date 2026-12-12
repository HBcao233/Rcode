package com.hbcao.rcode

import android.content.res.Configuration
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hbcao.rcode.editor.EditorView
import com.hbcao.rcode.platform.settings.ThemeLaunchHint
import com.hbcao.rcode.state.SettingsRepository
import com.hbcao.rcode.state.ThemeMode
import com.hbcao.rcode.ui.MORE_MENU_BUTTON_TAG
import com.hbcao.rcode.ui.MORE_MENU_SETTINGS_TAG
import com.hbcao.rcode.ui.settings.SETTINGS_BACK_TAG
import com.hbcao.rcode.ui.settings.SETTINGS_HOME_THEME_TAG
import com.hbcao.rcode.ui.settings.SETTINGS_ROOT_TAG
import com.hbcao.rcode.ui.settings.SETTINGS_THEME_CUSTOM_TAG
import com.hbcao.rcode.ui.settings.SETTINGS_THEME_DARK_TAG
import com.hbcao.rcode.ui.settings.SETTINGS_THEME_LIGHT_TAG
import com.hbcao.rcode.ui.settings.SETTINGS_THEME_SYSTEM_TAG
import com.hbcao.rcode.ui.theme.DarkEditorColors
import com.hbcao.rcode.ui.theme.LightEditorColors
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * T-0050 on a device: `MoreMenu -> Settings -> Theme`, live palette switching and the
 * rotation lifecycle.
 *
 * The assertions use `testTag` and `SemanticsProperties.Selected`, so they do not depend
 * on the device language. The palette is read from the live `EditorView` instead of a
 * screenshot, which also proves the view instance is reused (a rebuild would lose the
 * viewport and the IME composing state).
 *
 * Device execution is blocked while no emulator/device is attached (Q32); this class
 * must at least compile with `:app:compileDebugAndroidTestKotlin`.
 */
@RunWith(AndroidJUnit4::class)
class ThemeInstrumentedTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    private lateinit var repository: SettingsRepository

    @Before
    fun resetGlobalSettings() {
        repository = SettingsBaseline.resetGlobalSettings()
    }

    @Test
    fun theThemePageOpensFromSettingsAndShowsTheStoredMode() {
        openThemeSettings()

        composeRule.onNodeWithTag(SETTINGS_THEME_SYSTEM_TAG).assertExists()
        composeRule.onNodeWithTag(SETTINGS_THEME_LIGHT_TAG).assertExists()
        composeRule.onNodeWithTag(SETTINGS_THEME_DARK_TAG).assertExists()
        composeRule.onNodeWithTag(SETTINGS_THEME_CUSTOM_TAG).assertExists()
        composeRule.waitUntil(TIMEOUT_MILLIS) {
            SettingsBaseline.isSelected(composeRule, SETTINGS_THEME_SYSTEM_TAG) == true
        }
    }

    @Test
    fun selectingDarkRepaintsTheEditorWithoutRebuildingIt() {
        openThemeSettings()
        val before = editorView()

        composeRule.onNodeWithTag(SETTINGS_THEME_DARK_TAG).performClick()
        composeRule.waitUntil(TIMEOUT_MILLIS) {
            SettingsBaseline.isSelected(composeRule, SETTINGS_THEME_DARK_TAG) == true
        }
        composeRule.waitUntil(TIMEOUT_MILLIS) {
            editorView().colorsForTest() == DarkEditorColors
        }

        // The same view instance is reused: a new EditorView would drop the viewport and
        // the composing IME state (V4), and `setColors` never calls the session.
        assertSame(before, editorView())
        composeRule.onNodeWithTag(SETTINGS_ROOT_TAG).assertIsDisplayed()
        // The choice is in the global layer, so it survives a process restart (V5).
        runBlocking {
            withTimeout(TIMEOUT_MILLIS) { repository.settings.first { it.themeMode == ThemeMode.DARK } }
        }
    }

    @Test
    fun aStoredThemeAlsoRefreshesTheLaunchHint() {
        openThemeSettings()
        val context = InstrumentationRegistry.getInstrumentation().targetContext

        composeRule.onNodeWithTag(SETTINGS_THEME_DARK_TAG).performClick()
        // T-0086: the view model mirrors every stored mode into the hint, so the next
        // cold start paints DARK before DataStore answers (T-0050).
        composeRule.waitUntil(TIMEOUT_MILLIS) { ThemeLaunchHint(context).read() == ThemeMode.DARK }

        // A stale hint is corrected by the source of truth: a mode stored elsewhere (or
        // before this process started) must reach the mirror as well.
        composeRule.onNodeWithTag(SETTINGS_THEME_LIGHT_TAG).performClick()
        composeRule.waitUntil(TIMEOUT_MILLIS) { ThemeLaunchHint(context).read() == ThemeMode.LIGHT }

        // The mirror is process-wide; leave the default for the next test class.
        ThemeLaunchHint(context).write(ThemeMode.SYSTEM)
    }

    @Test
    fun rotatingKeepsTheThemePageAndTheSelection() {
        openThemeSettings()
        composeRule.onNodeWithTag(SETTINGS_THEME_DARK_TAG).performClick()
        composeRule.waitUntil(TIMEOUT_MILLIS) {
            SettingsBaseline.isSelected(composeRule, SETTINGS_THEME_DARK_TAG) == true
        }

        composeRule.activityRule.scenario.recreate()

        composeRule.waitUntil(TIMEOUT_MILLIS) {
            SettingsBaseline.isSelected(composeRule, SETTINGS_THEME_DARK_TAG) == true
        }
        composeRule.onNodeWithTag(SETTINGS_THEME_DARK_TAG).assertIsSelected()
    }

    @Test
    fun followingTheSystemUsesTheSystemPalette() {
        openThemeSettings()
        composeRule.onNodeWithTag(SETTINGS_THEME_DARK_TAG).performClick()
        composeRule.waitUntil(TIMEOUT_MILLIS) {
            SettingsBaseline.isSelected(composeRule, SETTINGS_THEME_DARK_TAG) == true
        }

        composeRule.onNodeWithTag(SETTINGS_THEME_SYSTEM_TAG).performClick()
        val expected = if (systemInDarkTheme()) DarkEditorColors else LightEditorColors
        composeRule.waitUntil(TIMEOUT_MILLIS) {
            editorView().colorsForTest() == expected
        }
        composeRule.onNodeWithTag(SETTINGS_THEME_SYSTEM_TAG).assertIsSelected()
    }

    @Test
    fun backReturnsFromTheThemePageToTheSettingsHome() {
        openThemeSettings()
        composeRule.onNodeWithTag(SETTINGS_BACK_TAG).performClick()
        composeRule.waitUntil(TIMEOUT_MILLIS) {
            composeRule.onAllNodesWithTag(SETTINGS_HOME_THEME_TAG).fetchSemanticsNodes().isNotEmpty()
        }
        // The landing page is not the theme page: the theme title row is gone.
        assertTrue(
            composeRule.onAllNodesWithTag(SETTINGS_THEME_SYSTEM_TAG).fetchSemanticsNodes().isEmpty(),
        )
    }

    private fun openThemeSettings() {
        composeRule.onNodeWithTag(MORE_MENU_BUTTON_TAG).performClick()
        composeRule.waitUntil(TIMEOUT_MILLIS) {
            composeRule.onAllNodesWithTag(MORE_MENU_SETTINGS_TAG).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag(MORE_MENU_SETTINGS_TAG).performClick()
        composeRule.waitUntil(TIMEOUT_MILLIS) {
            composeRule.onAllNodesWithTag(SETTINGS_HOME_THEME_TAG).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag(SETTINGS_HOME_THEME_TAG).performClick()
        composeRule.waitUntil(TIMEOUT_MILLIS) {
            composeRule.onAllNodesWithTag(SETTINGS_THEME_SYSTEM_TAG).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun systemInDarkTheme(): Boolean =
        (composeRule.activity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES

    /** Finds the live editor view in the activity's hierarchy (the only one). */
    private fun editorView(): EditorView =
        findEditorView(composeRule.activity.window.decorView)
            ?: error("no EditorView in the activity hierarchy")

    private fun findEditorView(root: View): EditorView? {
        if (root is EditorView) return root
        if (root is ViewGroup) {
            for (index in 0 until root.childCount) {
                findEditorView(root.getChildAt(index))?.let { return it }
            }
        }
        return null
    }

    private companion object {
        val TIMEOUT_MILLIS: Long = SettingsBaseline.TIMEOUT_MILLIS
    }
}
