package com.hbcao.rcode.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure character classification and drawing-order rules of whitespace rendering.
 */
class WhitespaceRenderingTest {
    @Test
    fun `space and tab are distinct from other controls`() {
        assertEquals(WhitespaceClass.SPACE, WhitespaceRendering.classifyCodePoint(0x20))
        assertEquals(WhitespaceClass.SPACE, WhitespaceRendering.classifyCodePoint(0x00A0))
        assertEquals(WhitespaceClass.TAB, WhitespaceRendering.classifyCodePoint(0x09))
        for (codePoint in 0x00..0x1F) {
            if (codePoint == 0x09) continue
            assertEquals(
                "C0 U+%04X".format(codePoint),
                WhitespaceClass.C0_CONTROL,
                WhitespaceRendering.classifyCodePoint(codePoint),
            )
        }
        assertEquals(WhitespaceClass.DEL, WhitespaceRendering.classifyCodePoint(0x7F))
    }

    @Test
    fun `C1 controls are always drawn as the red bullet`() {
        for (codePoint in 0x80..0x9F) {
            assertEquals(
                "C1 U+%04X".format(codePoint),
                WhitespaceClass.C1_CONTROL,
                WhitespaceRendering.classifyCodePoint(codePoint),
            )
            assertTrue(WhitespaceRendering.isInvisibleFormat(codePoint))
            assertEquals('\u2022', WhitespaceRendering.replacementFor(WhitespaceClass.C1_CONTROL, codePoint))
        }
    }

    @Test
    fun `invisible format set matches the spec and excludes ZWNJ ZWJ FSI`() {
        val expected =
            listOf(
                0x00AD,
                0x061C,
                0x200B,
                0x200E,
                0x200F,
                0x2028,
                0x2029,
                0x202D,
                0x202E,
                0x2066,
                0x2067,
                0x2069,
                0xFEFF,
                0xFFF9,
                0xFFFA,
                0xFFFB,
                0xFFFC,
            )
        for (codePoint in expected) {
            assertTrue("U+%04X".format(codePoint), WhitespaceRendering.isInvisibleFormat(codePoint))
            assertEquals(
                "U+%04X".format(codePoint),
                WhitespaceClass.INVISIBLE_FORMAT,
                WhitespaceRendering.classifyCodePoint(codePoint),
            )
            assertEquals('\u2022', WhitespaceRendering.replacementFor(WhitespaceClass.INVISIBLE_FORMAT, codePoint))
        }
        for (codePoint in listOf(0x200C, 0x200D, 0x2068)) {
            assertFalse("U+%04X".format(codePoint), WhitespaceRendering.isInvisibleFormat(codePoint))
            assertEquals(
                "U+%04X".format(codePoint),
                WhitespaceClass.NORMAL,
                WhitespaceRendering.classifyCodePoint(codePoint),
            )
            assertNull(WhitespaceRendering.replacementFor(WhitespaceClass.NORMAL, codePoint))
        }
    }

    @Test
    fun `control pictures replace C0 and DEL while replacement and noncharacters stay`() {
        assertEquals('\u2400', WhitespaceRendering.replacementFor(WhitespaceClass.C0_CONTROL, 0x00))
        assertEquals('\u2401', WhitespaceRendering.replacementFor(WhitespaceClass.C0_CONTROL, 0x01))
        assertEquals('\u240A', WhitespaceRendering.replacementFor(WhitespaceClass.C0_CONTROL, 0x0A))
        assertEquals('\u241F', WhitespaceRendering.replacementFor(WhitespaceClass.C0_CONTROL, 0x1F))
        assertEquals('\u2421', WhitespaceRendering.replacementFor(WhitespaceClass.DEL, 0x7F))
        assertNull(WhitespaceRendering.replacementFor(WhitespaceClass.REPLACEMENT, 0xFFFD))
    }

    @Test
    fun `replacement characters lone surrogates and noncharacters are classified`() {
        assertEquals(WhitespaceClass.REPLACEMENT, WhitespaceRendering.classifyCodePoint(0xFFFD))
        for (codePoint in listOf(0xD800, 0xDBFF, 0xDC00, 0xDFFF)) {
            assertEquals(
                "surrogate U+%04X".format(codePoint),
                WhitespaceClass.LONE_SURROGATE,
                WhitespaceRendering.classifyCodePoint(codePoint),
            )
            assertEquals('\uFFFD', WhitespaceRendering.replacementFor(WhitespaceClass.LONE_SURROGATE, codePoint))
        }
        val noncharacters = listOf(0xFDD0, 0xFDEF, 0xFFFE, 0xFFFF, 0x1FFFE, 0x1FFFF, 0x10FFFE, 0x10FFFF)
        for (codePoint in noncharacters) {
            assertTrue("U+%04X".format(codePoint), WhitespaceRendering.isNoncharacter(codePoint))
            assertEquals(
                "U+%04X".format(codePoint),
                WhitespaceClass.NONCHARACTER,
                WhitespaceRendering.classifyCodePoint(codePoint),
            )
        }
        assertFalse(WhitespaceRendering.isNoncharacter(0xFDCF))
        assertFalse(WhitespaceRendering.isNoncharacter(0x10000))
        assertEquals(WhitespaceClass.NORMAL, WhitespaceRendering.classifyCodePoint(0x41))
    }

    @Test
    fun `invalid fallback width rounds near an integer grid and keeps a minimum quarter cell`() {
        val cell = 10f

        assertEquals(10f, WhitespaceRendering.fallbackWidth(9f, cell), 0.0001f)
        assertEquals(10f, WhitespaceRendering.fallbackWidth(11.2f, cell), 0.0001f)
        assertEquals(20f, WhitespaceRendering.fallbackWidth(22f, cell), 0.0001f)
        assertEquals(14f, WhitespaceRendering.fallbackWidth(14f, cell), 0.0001f)
        assertEquals(2.5f, WhitespaceRendering.fallbackWidth(0f, cell), 0.0001f)
        assertEquals(2.5f, WhitespaceRendering.fallbackWidth(1f, cell), 0.0001f)
        assertEquals(0f, WhitespaceRendering.fallbackWidth(0f, 0f), 0.0001f)
    }

    @Test
    fun `trailing whitespace is only trailing U+0020 and U+0009`() {
        assertEquals(-1, WhitespaceRendering.trailingWhitespaceStart(""))
        assertEquals(-1, WhitespaceRendering.trailingWhitespaceStart("abc"))
        assertEquals(3, WhitespaceRendering.trailingWhitespaceStart("abc "))
        assertEquals(3, WhitespaceRendering.trailingWhitespaceStart("abc \t "))
        assertEquals(-1, WhitespaceRendering.trailingWhitespaceStart(" abc"))
        assertEquals(0, WhitespaceRendering.trailingWhitespaceStart(" \t"))
        assertEquals(-1, WhitespaceRendering.trailingWhitespaceStart("a\u00A0"))
        assertEquals(-1, WhitespaceRendering.trailingWhitespaceStart("a\u3000"))
        assertEquals(2, WhitespaceRendering.trailingWhitespaceStart("a\u00A0 "))
    }

    @Test
    fun `soft wrapped segments intersect the logical trailing run`() {
        // "abc  " (length 5, trailing starts at 3) split into [0,3) and [3,5).
        assertEquals(-1, WhitespaceRendering.trailingWhitespaceLocalStart(5, 3, 0, 3))
        assertEquals(0, WhitespaceRendering.trailingWhitespaceLocalStart(5, 3, 3, 5))
        assertEquals(1, WhitespaceRendering.trailingWhitespaceLocalStart(5, 3, 2, 5))
        // A middle segment that ends before the trailing run gets nothing.
        assertEquals(-1, WhitespaceRendering.trailingWhitespaceLocalStart(8, 5, 2, 4))
        // Huge trailing run split into all-whitespace segments.
        assertEquals(0, WhitespaceRendering.trailingWhitespaceLocalStart(10, 0, 4, 8))
        assertEquals(-1, WhitespaceRendering.trailingWhitespaceLocalStart(3, -1, 0, 3))
    }

    @Test
    fun `line break marker only belongs to the last visual row of a non-last line`() {
        assertTrue(WhitespaceRendering.drawsLineBreak(lineIndex = 0, lineCount = 2, isLastVisualRow = true))
        assertTrue(WhitespaceRendering.drawsLineBreak(lineIndex = 0, lineCount = 3, isLastVisualRow = true))
        assertFalse(WhitespaceRendering.drawsLineBreak(lineIndex = 0, lineCount = 2, isLastVisualRow = false))
        assertFalse(WhitespaceRendering.drawsLineBreak(lineIndex = 1, lineCount = 2, isLastVisualRow = true))
        assertFalse(WhitespaceRendering.drawsLineBreak(lineIndex = 0, lineCount = 1, isLastVisualRow = true))
    }

    @Test
    fun `draw layers keep the documented order`() {
        assertEquals(
            listOf(
                WhitespaceDrawLayer.TRAILING_SPACE_BACKGROUND,
                WhitespaceDrawLayer.TEXT,
                WhitespaceDrawLayer.WHITESPACE_MARKS,
                WhitespaceDrawLayer.SPECIAL_CHARACTERS,
                WhitespaceDrawLayer.LINE_BREAK_MARK,
            ),
            WhitespaceRendering.DRAW_ORDER,
        )
    }
}
