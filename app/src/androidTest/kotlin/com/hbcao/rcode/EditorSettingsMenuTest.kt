package com.hbcao.rcode

import android.view.KeyEvent
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hbcao.rcode.state.PersistedSettings
import com.hbcao.rcode.ui.EDIT_MENU_BUTTON_TAG
import com.hbcao.rcode.ui.FONT_DECREASE_TAG
import com.hbcao.rcode.ui.FONT_INCREASE_TAG
import com.hbcao.rcode.ui.FONT_VALUE_TAG
import com.hbcao.rcode.ui.LINE_NUMBERS_CHECKBOX_TAG
import com.hbcao.rcode.ui.LINE_NUMBERS_ITEM_TAG
import com.hbcao.rcode.ui.SOFT_WRAP_CHECKBOX_TAG
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * T-0021 U1 / U3 / U4: the `Edit` settings menu of the real screen.
 *
 * The assertions use the menu's test tags instead of its text, so they do not depend
 * on the device language. Font values are compared through the same string resource
 * the UI uses.
 *
 * T-0068: since T-0049 the menu shows the merged global + session settings, so the
 * DataStore file is part of the baseline. It survives between test cases (and a previous
 * `SettingsPageInstrumentedTest` leaves non-default values behind), therefore every test
 * resets the global layer through [SettingsBaseline] before it starts.
 */
@RunWith(AndroidJUnit4::class)
class EditorSettingsMenuTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Before
    fun resetGlobalSettings() {
        SettingsBaseline.resetGlobalSettings()
    }

    @Test
    fun editButtonShowsTheSessionSettings() {
        openMenu()
        waitForDefaultSettings()

        composeRule.onNodeWithTag(LINE_NUMBERS_ITEM_TAG).assertExists()
        composeRule.onNodeWithTag(FONT_DECREASE_TAG).assertIsEnabled()
        composeRule.onNodeWithTag(FONT_INCREASE_TAG).assertIsEnabled()
        composeRule.onNodeWithTag(FONT_VALUE_TAG).assertTextEquals(sizeText(14))
    }

    /** Q-T21-1: the stepper moves one point per tap and keeps the menu open. */
    @Test
    fun stepperStepsOnePointAtATime() {
        openMenu()
        waitForDefaultSettings()

        composeRule.onNodeWithTag(FONT_DECREASE_TAG).performClick()
        composeRule.onNodeWithTag(FONT_VALUE_TAG).assertTextEquals(sizeText(13))

        composeRule.onNodeWithTag(FONT_INCREASE_TAG).performClick()
        composeRule.onNodeWithTag(FONT_INCREASE_TAG).performClick()
        composeRule.onNodeWithTag(FONT_VALUE_TAG).assertTextEquals(sizeText(15))
    }

    /** U4: 8 and 32 are the bounds, and the matching button is disabled there. */
    @Test
    fun stepperStopsAtTheBounds() {
        openMenu()
        waitForDefaultSettings()

        // 14 -> 8 six steps down; the seventh tap must be impossible.
        repeat(6) { composeRule.onNodeWithTag(FONT_DECREASE_TAG).performClick() }
        composeRule.onNodeWithTag(FONT_VALUE_TAG).assertTextEquals(sizeText(8))
        composeRule.onNodeWithTag(FONT_DECREASE_TAG).assertIsNotEnabled()

        // 8 -> 32; `A+` is disabled at the top too.
        repeat(24) { composeRule.onNodeWithTag(FONT_INCREASE_TAG).performClick() }
        composeRule.onNodeWithTag(FONT_VALUE_TAG).assertTextEquals(sizeText(32))
        composeRule.onNodeWithTag(FONT_INCREASE_TAG).assertIsNotEnabled()
    }

    /** U3: the session setting survives a rotation, because it lives in the view model. */
    @Test
    fun settingsSurviveARecreation() {
        openMenu()
        waitForDefaultSettings()
        composeRule.onNodeWithTag(FONT_INCREASE_TAG).performClick()
        composeRule.onNodeWithTag(FONT_INCREASE_TAG).performClick()
        // T-0068: line numbers start on, so one tap turns the session value off.
        composeRule.onNodeWithTag(LINE_NUMBERS_ITEM_TAG).performClick()
        composeRule.onNodeWithTag(FONT_VALUE_TAG).assertTextEquals(sizeText(16))
        composeRule.onNodeWithTag(LINE_NUMBERS_CHECKBOX_TAG, useUnmergedTree = true).assertIsOff()

        composeRule.activityRule.scenario.recreate()

        openMenu()
        composeRule.onNodeWithTag(FONT_VALUE_TAG).assertTextEquals(sizeText(16))
        composeRule.onNodeWithTag(LINE_NUMBERS_CHECKBOX_TAG, useUnmergedTree = true).assertIsOff()
    }

    /** U1: the checkbox mirrors the setting it toggles; line numbers default to on. */
    @Test
    fun lineNumbersCheckboxFollowsTheSetting() {
        openMenu()
        waitForDefaultSettings()
        // T-0068: 0337fb6 changed the default on both layers; only the assertion was stale.
        composeRule.onNodeWithTag(LINE_NUMBERS_CHECKBOX_TAG, useUnmergedTree = true).assertIsOn()

        composeRule.onNodeWithTag(LINE_NUMBERS_ITEM_TAG).performClick()
        composeRule.onNodeWithTag(LINE_NUMBERS_CHECKBOX_TAG, useUnmergedTree = true).assertIsOff()

        composeRule.onNodeWithTag(LINE_NUMBERS_ITEM_TAG).performClick()
        composeRule.onNodeWithTag(LINE_NUMBERS_CHECKBOX_TAG, useUnmergedTree = true).assertIsOn()
    }

    /** U1: Back closes the menu; the focusable popup receives the key, not the activity. */
    @Test
    fun backClosesTheMenu() {
        openMenu()

        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)

        composeRule.onNodeWithTag(FONT_VALUE_TAG).assertDoesNotExist()
    }

    private fun openMenu() {
        composeRule.onNodeWithTag(EDIT_MENU_BUTTON_TAG).performClick()
        composeRule.waitForIdle()
    }

    /**
     * T-0068: [resetGlobalSettings] runs after the activity created its view model, so the
     * DataStore flow delivers the defaults asynchronously. Wait until the menu shows them
     * before a test asserts a default or steps away from the baseline.
     *
     * Must only be called while the session layer of the tab has no override: a session
     * value wins over the global one (ADR-0008 §1), so an override would keep the menu
     * off the defaults and this wait would time out.
     */
    private fun waitForDefaultSettings() {
        composeRule.waitUntil(SettingsBaseline.TIMEOUT_MILLIS) {
            SettingsBaseline.nodeText(composeRule, FONT_VALUE_TAG) == sizeText(PersistedSettings.DEFAULT_TEXT_SIZE_SP) &&
                SettingsBaseline.isToggleOn(composeRule, LINE_NUMBERS_CHECKBOX_TAG) == PersistedSettings.DEFAULT_LINE_NUMBERS &&
                SettingsBaseline.isToggleOn(composeRule, SOFT_WRAP_CHECKBOX_TAG) == PersistedSettings.DEFAULT_SOFT_WRAP
        }
    }

    private fun sizeText(sizeSp: Int): String = composeRule.activity.getString(R.string.settings_font_size_value, sizeSp)
}
