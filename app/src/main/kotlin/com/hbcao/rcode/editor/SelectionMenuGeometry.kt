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
        /** `true` when the menu sits below the anchor (pointer or selection block). */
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
     * @param belowClearance extra space below the selection when the menu flips
     *   below it: the teardrops hang under the last selected line, so placing the
     *   menu right under it would cover them and swallow their touches.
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
        belowClearance: Float = 0f,
    ): Placement {
        val width = menuWidth.coerceAtLeast(1).toFloat()
        val height = menuHeight.coerceAtLeast(1).toFloat()
        val center = (anchorLeft + anchorRight) / 2f
        val maxX = (viewWidth - margin - width).coerceAtLeast(margin)
        val x = (center - width / 2f).coerceIn(margin, maxX)

        val above = anchorTop - margin - height
        val bottomLimit = (viewHeight - paddingBottom - height).coerceAtLeast(paddingTop.toFloat())
        val below = anchorBottom + margin + belowClearance.coerceAtLeast(0f)
        return if (above >= paddingTop) {
            Placement(x, above, below = false)
        } else {
            Placement(x, below.coerceIn(paddingTop.toFloat(), bottomLimit), below = true)
        }
    }

    /**
     * Placement for a menu anchored at a pointer (right click, T-0030 Q-T30-5).
     *
     * The menu opens just above the pointer, centred on it, like a desktop context menu;
     * when the top of the view is too close it flips below the pointer, and when neither
     * side has room it is clamped inside the padding so it can never cover the bottom bar
     * or leave the window. Above is preferred because the pointer usually sits on the line
     * of interest: a menu below the click would cover the following lines.
     *
     * @param pointX pointer x in view coordinates; the menu's horizontal midpoint.
     * @param pointY pointer y in view coordinates.
     * @param menuWidth measured menu width.
     * @param menuHeight measured menu height.
     * @param viewWidth width of the view.
     * @param viewHeight height of the view.
     * @param paddingTop top padding of the view (the menu never goes above it).
     * @param paddingBottom bottom padding of the view.
     * @param margin gap between the pointer and the menu, and the minimum inset from
     *   the view edges.
     */
    @Suppress("LongParameterList")
    fun placementForPoint(
        pointX: Float,
        pointY: Float,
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
        val maxX = (viewWidth - margin - width).coerceAtLeast(margin)
        val x = (pointX - width / 2f).coerceIn(margin, maxX)
        val above = pointY - margin - height
        val maxY = (viewHeight - paddingBottom - height).coerceAtLeast(paddingTop.toFloat())
        return if (above >= paddingTop) {
            Placement(x, above, below = false)
        } else {
            Placement(x, (pointY + margin).coerceIn(paddingTop.toFloat(), maxY), below = true)
        }
    }
}
