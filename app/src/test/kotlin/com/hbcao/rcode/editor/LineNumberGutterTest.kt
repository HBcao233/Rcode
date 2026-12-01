package com.hbcao.rcode.editor

import org.junit.Assert.assertEquals
import org.junit.Test

/** T-0021 U7–U9: gutter width follows the decimal digit count only. */
class LineNumberGutterTest {
    private val digitWidth = 10f
    private val paddingStart = 8f
    private val paddingEnd = 12f

    private fun width(
        lineCount: Int,
        visible: Boolean = true,
    ) = LineNumberGutter.widthPx(
        lineCount = lineCount,
        digitWidthPx = digitWidth,
        paddingStartPx = paddingStart,
        paddingEndPx = paddingEnd,
        visible = visible,
    )

    @Test
    fun `digit count follows the highest line number`() {
        assertEquals(1, LineNumberGutter.digitCount(0))
        assertEquals(1, LineNumberGutter.digitCount(-3))
        assertEquals(1, LineNumberGutter.digitCount(1))
        assertEquals(1, LineNumberGutter.digitCount(9))
        assertEquals(2, LineNumberGutter.digitCount(10))
        assertEquals(2, LineNumberGutter.digitCount(99))
        assertEquals(3, LineNumberGutter.digitCount(100))
        assertEquals(4, LineNumberGutter.digitCount(9_999))
        assertEquals(5, LineNumberGutter.digitCount(10_000))
    }

    @Test
    fun `width grows by one digit at a time`() {
        assertEquals(10f * 1 + paddingStart + paddingEnd, width(9), 0f)
        assertEquals(10f * 2 + paddingStart + paddingEnd, width(10), 0f)
        assertEquals(10f * 3 + paddingStart + paddingEnd, width(100), 0f)
        assertEquals(10f * 4 + paddingStart + paddingEnd, width(1_000), 0f)
        assertEquals(10f * 5 + paddingStart + paddingEnd, width(10_000), 0f)
    }

    @Test
    fun `empty and negative line counts reserve one digit`() {
        assertEquals(width(1), width(0), 0f)
        assertEquals(width(1), width(-5), 0f)
    }

    @Test
    fun `a hidden gutter takes no width`() {
        assertEquals(0f, width(1_000, visible = false), 0f)
        assertEquals(0f, width(0, visible = false), 0f)
    }

    @Test
    fun `text origin is the view padding plus the gutter`() {
        assertEquals(8f, LineNumberGutter.textOriginX(8f, 0f), 0f)
        assertEquals(8f + width(100), LineNumberGutter.textOriginX(8f, width(100)), 0f)
        assertEquals(0f, LineNumberGutter.textOriginX(0f, 0f), 0f)
    }

    @Test
    fun `a wider digit widens the gutter without changing the paddings`() {
        val narrow = LineNumberGutter.widthPx(100, 6f, paddingStart, paddingEnd)
        val wide = LineNumberGutter.widthPx(100, 12f, paddingStart, paddingEnd)

        assertEquals(paddingStart + paddingEnd, narrow - 3 * 6f, 0f)
        assertEquals(18f, wide - narrow, 0f)
    }
}
