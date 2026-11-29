package com.hbcao.rcode.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** JVM tests for the floating menu placement (T-0031, M1). */
class SelectionMenuGeometryTest {
    private val margin = 8f

    @Test
    fun menuGoesAboveTheSelectionWhenThereIsRoom() {
        val placement = placement(anchorTop = 200f, anchorBottom = 216f, viewHeight = 600)

        assertFalse(placement.below)
        assertEquals(200f - margin - MENU_HEIGHT, placement.y, 0f)
    }

    @Test
    fun menuFlipsBelowWhenTheSelectionIsAtTheTop() {
        val placement = placement(anchorTop = 4f, anchorBottom = 20f, viewHeight = 600)

        assertTrue(placement.below)
        assertEquals(20f + margin, placement.y, 0f)
    }

    @Test
    fun menuBelowClearsTheSelectionHandles() {
        // The teardrops hang under the last selected line: a menu placed at
        // anchorBottom + margin covered them and swallowed their touches.
        val clearance = 22f
        val placement =
            placement(
                anchorTop = 4f,
                anchorBottom = 20f,
                viewHeight = 600,
                belowClearance = clearance,
            )

        assertTrue(placement.below)
        assertEquals(20f + margin + clearance, placement.y, 0f)
    }

    @Test
    fun handleClearanceDoesNotMoveTheMenuAbove() {
        val placement =
            placement(
                anchorTop = 200f,
                anchorBottom = 216f,
                viewHeight = 600,
                belowClearance = 22f,
            )

        assertFalse(placement.below)
        assertEquals(200f - margin - MENU_HEIGHT, placement.y, 0f)
    }

    @Test
    fun menuIsCenteredOnTheSelectionHorizontally() {
        val placement = placement(anchorLeft = 400f, anchorRight = 600f)

        assertEquals(500f - MENU_WIDTH / 2f, placement.x, 0f)
    }

    @Test
    fun menuIsClampedToTheViewEdges() {
        val left = placement(anchorLeft = 0f, anchorRight = 10f)
        assertEquals(margin, left.x, 0f)

        val right = placement(anchorLeft = 1_070f, anchorRight = 1_080f)
        assertEquals(VIEW_WIDTH - margin - MENU_WIDTH, right.x, 0f)
    }

    @Test
    fun flippedMenuStaysInsideTheBottomPadding() {
        // A tall menu flipped below a selection near the top would overflow the bottom.
        val placement =
            SelectionMenuGeometry.placement(
                anchorLeft = 10f,
                anchorRight = 100f,
                anchorTop = 10f,
                anchorBottom = 200f,
                menuWidth = MENU_WIDTH,
                menuHeight = 500,
                viewWidth = VIEW_WIDTH,
                viewHeight = VIEW_HEIGHT,
                paddingTop = 0,
                paddingBottom = 40,
                margin = margin,
            )

        assertTrue(placement.below)
        assertEquals(60f, placement.y, 0f)
    }

    @Test
    fun menuNeverLeavesTheViewBelowTheTopPadding() {
        val placement =
            SelectionMenuGeometry.placement(
                anchorLeft = 10f,
                anchorRight = 100f,
                anchorTop = 0f,
                anchorBottom = 4f,
                menuWidth = MENU_WIDTH,
                menuHeight = 500,
                viewWidth = VIEW_WIDTH,
                viewHeight = VIEW_HEIGHT,
                paddingTop = 24,
                paddingBottom = 0,
                margin = margin,
            )

        assertEquals(24f, placement.y, 0f)
    }

    private fun placement(
        anchorLeft: Float = 100f,
        anchorRight: Float = 200f,
        anchorTop: Float = 100f,
        anchorBottom: Float = 116f,
        viewHeight: Int = VIEW_HEIGHT,
        belowClearance: Float = 0f,
    ) = SelectionMenuGeometry.placement(
        anchorLeft = anchorLeft,
        anchorRight = anchorRight,
        anchorTop = anchorTop,
        anchorBottom = anchorBottom,
        menuWidth = MENU_WIDTH,
        menuHeight = MENU_HEIGHT,
        viewWidth = VIEW_WIDTH,
        viewHeight = viewHeight,
        paddingTop = 0,
        paddingBottom = 40,
        margin = margin,
        belowClearance = belowClearance,
    )

    private companion object {
        const val VIEW_WIDTH = 1_080
        const val VIEW_HEIGHT = 600
        const val MENU_WIDTH = 276
        const val MENU_HEIGHT = 48
    }
}
