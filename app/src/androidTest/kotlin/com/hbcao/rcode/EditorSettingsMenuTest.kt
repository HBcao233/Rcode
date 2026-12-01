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
import com.hbcao.rcode.ui.EDIT_MENU_BUTTON_TAG
import com.hbcao.rcode.ui.FONT_DECREASE_TAG
import com.hbcao.rcode.ui.FONT_INCREASE_TAG
import com.hbcao.rcode.ui.FONT_VALUE_TAG
import com.hbcao.rcode.ui.LINE_NUMBERS_CHECKBOX_TAG
import com.hbcao.rcode.ui.LINE_NUMBERS_ITEM_TAG
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * T-0021 U1 / U3 / U4: the `Edit` settings menu of the real screen.
 *
 * The assertions use the menu's test tags instead of its text, so they do not depend
 * on the device language. Font values are compared through the same string resource
 * the UI uses.
 */
@RunWith(AndroidJUnit4::class)
class EditorSettingsMenuTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun editButtonShowsTheSessionSettings() {
        openMenu()

        composeRule.onNodeWithTag(LINE_NUMBERS_ITEM_TAG).assertExists()
        composeRule.onNodeWithTag(FONT_DECREASE_TAG).assertIsEnabled()
        composeRule.onNodeWithTag(FONT_INCREASE_TAG).assertIsEnabled()
        composeRule.onNodeWithTag(FONT_VALUE_TAG).assertTextEquals(sizeText(14))
    }

    /** Q-T21-1: the stepper moves one point per tap and keeps the menu open. */
    @Test
    fun stepperStepsOnePointAtATime() {
        openMenu()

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
        composeRule.onNodeWithTag(FONT_INCREASE_TAG).performClick()
        composeRule.onNodeWithTag(FONT_INCREASE_TAG).performClick()
        composeRule.onNodeWithTag(LINE_NUMBERS_ITEM_TAG).performClick()
        composeRule.onNodeWithTag(FONT_VALUE_TAG).assertTextEquals(sizeText(16))
        composeRule.onNodeWithTag(LINE_NUMBERS_CHECKBOX_TAG, useUnmergedTree = true).assertIsOn()

        composeRule.activityRule.scenario.recreate()

        openMenu()
        composeRule.onNodeWithTag(FONT_VALUE_TAG).assertTextEquals(sizeText(16))
        composeRule.onNodeWithTag(LINE_NUMBERS_CHECKBOX_TAG, useUnmergedTree = true).assertIsOn()
    }

    /** U1: the checkbox mirrors the setting it toggles. */
    @Test
    fun lineNumbersCheckboxFollowsTheSetting() {
        openMenu()
        composeRule.onNodeWithTag(LINE_NUMBERS_CHECKBOX_TAG, useUnmergedTree = true).assertIsOff()

        composeRule.onNodeWithTag(LINE_NUMBERS_ITEM_TAG).performClick()
        composeRule.onNodeWithTag(LINE_NUMBERS_CHECKBOX_TAG, useUnmergedTree = true).assertIsOn()

        composeRule.onNodeWithTag(LINE_NUMBERS_ITEM_TAG).performClick()
        composeRule.onNodeWithTag(LINE_NUMBERS_CHECKBOX_TAG, useUnmergedTree = true).assertIsOff()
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

    private fun sizeText(sizeSp: Int): String = composeRule.activity.getString(R.string.editor_settings_font_size_value, sizeSp)
}
