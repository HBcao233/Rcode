package com.hbcao.rcode

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hbcao.rcode.ui.DOCUMENT_TITLE_TAG
import com.hbcao.rcode.ui.TAB_NEW_TAG
import com.hbcao.rcode.ui.TAB_STRIP_TAG
import com.hbcao.rcode.ui.tabTag
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A0 with the tab strip (T-0038, V7): cold start still lands directly on the untitled
 * editor, and the title is addressed by tag so the duplicate `untitled.txt` text on
 * the first tab cannot make the assertion ambiguous.
 */
@RunWith(AndroidJUnit4::class)
class EditorScreenTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun coldStartShowsUntitledEditor() {
        composeRule.onNodeWithTag(DOCUMENT_TITLE_TAG).assertTextEquals("untitled.txt")
        composeRule.onNodeWithTag(DOCUMENT_TITLE_TAG).assertIsDisplayed()
    }

    @Test
    fun coldStartShowsTheTabStripWithOneActiveTab() {
        composeRule.onNodeWithTag(TAB_STRIP_TAG).assertIsDisplayed()
        // The host allocates the first tab id from 1.
        composeRule.onNodeWithTag(tabTag(1L)).assertIsDisplayed()
        composeRule.onNodeWithTag(TAB_NEW_TAG).assertIsDisplayed()
    }
}
