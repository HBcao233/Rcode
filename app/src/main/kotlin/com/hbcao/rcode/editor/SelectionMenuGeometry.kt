package com.hbcao.rcode.editor

/**
 * Where the floating Copy/Cut/Paste menu goes, in view coordinates (T-0031, Q-T31-4).
 *
 * Pure math so the "flip below when there is no room above" rule and the horizontal
 * clamping are JVM-testable. `EditorView` measures the popup content and passes the
 * resulting size in px.
 */
internal object SelectionMenuGeometry {
    /** Menu placement: top-left corner in view coordinates. */
    data class Placement(
        val x: Float,
        val y: Float,
        /** `true` when the menu was placed below the selection after a flip. */
        val below: Boolean,
    )

    /**
     * Placement for a menu above (preferred) or below the selected rows.
     *
     * @param anchorLeft left edge of the selection in view coordinates.
     * @param anchorRight right edge of the selection in view coordinates.
     * @param anchorTop top of the selection block in view coordinates.
     * @param anchorBottom bottom of the selection block in view coordinates.
     * @param menuWidth measured menu width.
     * @param menuHeight measured menu height.
     * @param viewWidth content width of the view.
     * @param viewHeight content height of the view.
     * @param paddingTop top padding of the view (the menu never goes above it).
     * @param paddingBottom bottom padding of the view.
     * @param margin gap between the selection and the menu, and the minimum inset
     *   from the view edges.
     */
    @Suppress("LongParameterList")
    fun placement(
        anchorLeft: Float,
        anchorRight: Float,
        anchorTop: Float,
        anchorBottom: Float,
        menuWidth: Int,
        menuHeight: Int,
        viewWidth: Int,
        viewHeight: Int,
        paddingTop: Int,
        paddingBottom: Int,
        margin: Float,
    ): Placement {
        val width = menuWidth.coerceAtLeast(1).toFloat()
        val height = menuHeight.coerceAtLeast(1).toFloat()
        val center = (anchorLeft + anchorRight) / 2f
        val maxX = (viewWidth - margin - width).coerceAtLeast(margin)
        val x = (center - width / 2f).coerceIn(margin, maxX)

        val above = anchorTop - margin - height
        val bottomLimit = (viewHeight - paddingBottom - height).coerceAtLeast(paddingTop.toFloat())
        val below = anchorBottom + margin
        return if (above >= paddingTop) {
            Placement(x, above, below = false)
        } else {
            Placement(x, below.coerceIn(paddingTop.toFloat(), bottomLimit), below = true)
        }
    }
}
