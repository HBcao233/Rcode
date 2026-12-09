package com.hbcao.rcode.editor

import com.hbcao.rcode.state.EditorViewSettings

/**
 * The single source of the text a Tab key press inserts (T-0064, ADR-0007 §1).
 *
 * Both the bottom-bar Tab button and a hardware `KEYCODE_TAB` go through this
 * function, so they can never disagree about the inserted text. The policy only
 * affects **new input**: switching [softTabs] or [tabWidth] never rewrites, converts
 * or re-indents existing `\t` / space characters.
 */
internal object TabPolicy {
    /** Character inserted when [softTabs] is off. */
    const val HARD_TAB: String = "\t"

    /**
     * Text to insert for one Tab press.
     *
     * @param softTabs `true` for spaces, `false` for a literal `\t`.
     * @param tabWidth number of spaces when [softTabs] is on; clamped to 1..8.
     */
    fun text(
        softTabs: Boolean,
        tabWidth: Int,
    ): String =
        if (softTabs) {
            " ".repeat(EditorViewSettings.normalizeTabWidth(tabWidth))
        } else {
            HARD_TAB
        }
}
