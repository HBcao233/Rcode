package com.hbcao.rcode.editor

/**
 * The "soft keyboard is up" rule shared by the editor and the Compose screen.
 *
 * `getWindowVisibleDisplayFrame` shrinks with `adjustResize` on every supported API,
 * unlike `WindowInsets.ime`, which is only reported from API 30. The threshold ignores
 * the status and navigation bars: they cover far less than a quarter of the display,
 * while any keyboard covers more.
 *
 * Pure math so the threshold is JVM-testable; callers pass the display height and the
 * bottom of their window's visible frame.
 */
internal object ImeVisibility {
    /** The window must lose more than 1/[MIN_COVERAGE_DENOMINATOR] of its height. */
    private const val MIN_COVERAGE_DENOMINATOR = 4

    /**
     * `true` when the bottom of the window is covered as by an open keyboard.
     *
     * @param displayHeightPx full height of the display in px.
     * @param visibleFrameBottomPx bottom of the window's visible frame in px, measured
     *   from the top of the display.
     */
    fun isVisible(
        displayHeightPx: Int,
        visibleFrameBottomPx: Int,
    ): Boolean {
        if (displayHeightPx <= 0) return false
        return displayHeightPx - visibleFrameBottomPx > displayHeightPx / MIN_COVERAGE_DENOMINATOR
    }
}
