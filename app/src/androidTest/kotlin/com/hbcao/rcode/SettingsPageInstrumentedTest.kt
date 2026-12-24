package com.hbcao.rcode

import android.view.KeyEvent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hbcao.rcode.state.PersistedSettings
import com.hbcao.rcode.state.SettingsRepository
import com.hbcao.rcode.ui.EDIT_MENU_BUTTON_TAG
import com.hbcao.rcode.ui.FONT_INCREASE_TAG
import com.hbcao.rcode.ui.MORE_MENU_BUTTON_TAG
import com.hbcao.rcode.ui.MORE_MENU_SETTINGS_TAG
import com.hbcao.rcode.ui.settings.SETTINGS_FONT_INCREASE_TAG
import com.hbcao.rcode.ui.settings.SETTINGS_FONT_VALUE_TAG
import com.hbcao.rcode.ui.settings.SETTINGS_HOME_EDITOR_TAG
import com.hbcao.rcode.ui.settings.SETTINGS_LINE_NUMBERS_TAG
import com.hbcao.rcode.ui.settings.SETTINGS_RAINBOW_BRACKETS_TAG
import com.hbcao.rcode.ui.settings.SETTINGS_ROOT_TAG
import com.hbcao.rcode.ui.settings.SETTINGS_SHOW_WHITESPACE_TAG
import com.hbcao.rcode.ui.settings.SETTINGS_SOFT_TABS_TAG
import com.hbcao.rcode.ui.settings.SETTINGS_SOFT_WRAP_TAG
import com.hbcao.rcode.ui.settings.SETTINGS_TAB_WIDTH_INCREASE_TAG
import com.hbcao.rcode.ui.settings.SETTINGS_TAB_WIDTH_VALUE_TAG
import com.hbcao.rcode.ui.settings.SETTINGS_TEMPORARY_OVERRIDES_TAG
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * `MoreMenu -> Settings`, the editor settings page and the
 * Back/rotation lifecycle.
 *
 * Every node is addressed by `testTag`, so the assertions do not depend on the device
 * language. The global store is reset to its defaults before each test, because the
 * app's DataStore file survives between test cases.
 *
 * Device execution is blocked while no emulator/device is attached (Q32); this class
 * must at least compile with `:app:compileDebugAndroidTestKotlin`.
 */
@RunWith(AndroidJUnit4::class)
class SettingsPageInstrumentedTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    private lateinit var repository: SettingsRepository

    @Before
    fun resetGlobalSettings() {
        repository = SettingsBaseline.resetGlobalSettings()
    }

    @Test
    fun moreMenuOpensTheSettingsPageAndShowsTheEditorEntry() {
        openSettings()

        composeRule.onNodeWithTag(SETTINGS_HOME_EDITOR_TAG).assertExists()
        composeRule.onNodeWithTag(SETTINGS_HOME_EDITOR_TAG).performClick()
        composeRule.waitUntil(TIMEOUT_MILLIS) {
            valueOf(SETTINGS_FONT_VALUE_TAG) == sizeText(PersistedSettings.DEFAULT_TEXT_SIZE_SP)
        }
        composeRule.onNodeWithTag(SETTINGS_FONT_VALUE_TAG).assertTextEquals(sizeText(14))
    }

    @Test
    fun editorSettingsWriteTheGlobalValues() {
        openEditorSettings()

        composeRule.onNodeWithTag(SETTINGS_FONT_VALUE_TAG).assertTextEquals(sizeText(14))
        composeRule.onNodeWithTag(SETTINGS_FONT_INCREASE_TAG).performClick()
        composeRule.waitUntil(TIMEOUT_MILLIS) {
            valueOf(SETTINGS_FONT_VALUE_TAG) == sizeText(15)
        }

        composeRule.onNodeWithTag(SETTINGS_SOFT_WRAP_TAG).assertIsOff()
        composeRule.onNodeWithTag(SETTINGS_SOFT_WRAP_TAG).performClick()
        composeRule.onNodeWithTag(SETTINGS_SOFT_WRAP_TAG).assertIsOn()

        composeRule.onNodeWithTag(SETTINGS_TAB_WIDTH_VALUE_TAG).assertTextEquals("4")
        composeRule.onNodeWithTag(SETTINGS_TAB_WIDTH_INCREASE_TAG).performClick()
        composeRule.waitUntil(TIMEOUT_MILLIS) {
            valueOf(SETTINGS_TAB_WIDTH_VALUE_TAG) == "5"
        }

        composeRule.onNodeWithTag(SETTINGS_SOFT_TABS_TAG).assertIsOn()
        composeRule.onNodeWithTag(SETTINGS_SOFT_TABS_TAG).performClick()
        composeRule.onNodeWithTag(SETTINGS_SOFT_TABS_TAG).assertIsOff()

        composeRule.onNodeWithTag(SETTINGS_LINE_NUMBERS_TAG).assertIsOn()
        composeRule.onNodeWithTag(SETTINGS_LINE_NUMBERS_TAG).performClick()
        composeRule.onNodeWithTag(SETTINGS_LINE_NUMBERS_TAG).assertIsOff()

        composeRule.onNodeWithTag(SETTINGS_SHOW_WHITESPACE_TAG).performScrollTo()
        composeRule.onNodeWithTag(SETTINGS_SHOW_WHITESPACE_TAG).assertIsOn()
        composeRule.onNodeWithTag(SETTINGS_SHOW_WHITESPACE_TAG).performClick()
        composeRule.onNodeWithTag(SETTINGS_SHOW_WHITESPACE_TAG).assertIsOff()
    }

    @Test
    fun theEditorSettingsPageScrollsToTheLastGroup() {
        openEditorSettings()

        // The page is longer than a phone screen; the last placeholder must be reachable
        // by scrolling. This also guards the bounded-height contract of the NavHost.
        composeRule.onNodeWithTag(SETTINGS_RAINBOW_BRACKETS_TAG).performScrollTo()
        composeRule.onNodeWithTag(SETTINGS_RAINBOW_BRACKETS_TAG).assertIsDisplayed()
    }

    @Test
    fun rotationKeepsTheEditorSettingsPageAndItsValues() {
        openEditorSettings()
        composeRule.onNodeWithTag(SETTINGS_FONT_INCREASE_TAG).performClick()
        composeRule.waitUntil(TIMEOUT_MILLIS) {
            valueOf(SETTINGS_FONT_VALUE_TAG) == sizeText(15)
        }

        composeRule.activityRule.scenario.recreate()

        composeRule.waitUntil(TIMEOUT_MILLIS) {
            valueOf(SETTINGS_FONT_VALUE_TAG) == sizeText(15)
        }
        composeRule.onNodeWithTag(SETTINGS_FONT_VALUE_TAG).assertTextEquals(sizeText(15))
    }

    @Test
    fun showWhitespaceStaysDisabledAcrossRotation() {
        openEditorSettings()
        composeRule.onNodeWithTag(SETTINGS_SHOW_WHITESPACE_TAG).performScrollTo()
        composeRule.onNodeWithTag(SETTINGS_SHOW_WHITESPACE_TAG).assertIsOn()
        composeRule.onNodeWithTag(SETTINGS_SHOW_WHITESPACE_TAG).performClick()
        composeRule.onNodeWithTag(SETTINGS_SHOW_WHITESPACE_TAG).assertIsOff()

        composeRule.activityRule.scenario.recreate()

        composeRule.waitUntil(TIMEOUT_MILLIS) {
            composeRule.onAllNodesWithTag(SETTINGS_SHOW_WHITESPACE_TAG).fetchSemanticsNodes().isNotEmpty() &&
                SettingsBaseline.isToggleOn(composeRule, SETTINGS_SHOW_WHITESPACE_TAG) == false
        }
        composeRule.onNodeWithTag(SETTINGS_SHOW_WHITESPACE_TAG).assertIsOff()
    }

    @Test
    fun backReturnsToTheEditor() {
        openSettings()

        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        composeRule.waitUntil(TIMEOUT_MILLIS) {
            composeRule.onAllNodesWithTag(SETTINGS_ROOT_TAG).fetchSemanticsNodes().isEmpty()
        }

        composeRule.onNodeWithTag(MORE_MENU_BUTTON_TAG).assertExists()
    }

    @Test
    fun aSessionOverrideShowsTheTemporaryHintWhileThePageStillShowsTheGlobalValue() {
        // Edit menu: a session-only font-size change (never persisted).
        composeRule.onNodeWithTag(EDIT_MENU_BUTTON_TAG).performClick()
        composeRule.waitUntil(TIMEOUT_MILLIS) {
            composeRule.onAllNodesWithTag(FONT_INCREASE_TAG).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag(FONT_INCREASE_TAG).performClick()
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)

        openEditorSettings()

        composeRule.onNodeWithTag(SETTINGS_TEMPORARY_OVERRIDES_TAG).assertExists()
        // The page is bound to the global layer, so it still shows 14 sp, not the
        // session override 15 sp.
        composeRule.onNodeWithTag(SETTINGS_FONT_VALUE_TAG).assertTextEquals(sizeText(14))
    }

    private fun openSettings() {
        composeRule.onNodeWithTag(MORE_MENU_BUTTON_TAG).performClick()
        composeRule.waitUntil(TIMEOUT_MILLIS) {
            composeRule.onAllNodesWithTag(MORE_MENU_SETTINGS_TAG).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag(MORE_MENU_SETTINGS_TAG).performClick()
        composeRule.waitUntil(TIMEOUT_MILLIS) {
            composeRule.onAllNodesWithTag(SETTINGS_ROOT_TAG).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun openEditorSettings() {
        openSettings()
        composeRule.onNodeWithTag(SETTINGS_HOME_EDITOR_TAG).performClick()
        // The global store is reset in @Before after the activity has already created
        // its view model; wait for the DataStore flow to deliver the defaults.
        composeRule.waitUntil(TIMEOUT_MILLIS) {
            valueOf(SETTINGS_FONT_VALUE_TAG) == sizeText(PersistedSettings.DEFAULT_TEXT_SIZE_SP)
        }
    }

    private fun valueOf(tag: String): String? = SettingsBaseline.nodeText(composeRule, tag)

    private fun sizeText(sizeSp: Int): String = composeRule.activity.getString(R.string.settings_font_size_value, sizeSp)

    private companion object {
        /** Shared with the other settings test classes, see [SettingsBaseline]. */
        val TIMEOUT_MILLIS: Long = SettingsBaseline.TIMEOUT_MILLIS
    }
}
