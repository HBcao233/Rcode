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
     * The menu opens just below and right of the pointer, like a desktop context menu,
     * and flips above the pointer when there is no room below. It is clamped inside the
     * view and never overlaps the padding, so it cannot cover the bottom bar or leave
     * the window. Deliberately not centred on the pointer: the click point must stay
     * visible, and the menu must not sit under the cursor.
     *
     * @param pointX pointer x in view coordinates.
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
        val x = (pointX + margin).coerceIn(margin, maxX)
        val maxY = (viewHeight - paddingBottom - height).coerceAtLeast(paddingTop.toFloat())
        val below = pointY + margin
        val y =
            if (below <= maxY) {
                below
            } else {
                (pointY - margin - height).coerceIn(paddingTop.toFloat(), maxY)
            }
        return Placement(x, y, below = y >= pointY)
    }
}
