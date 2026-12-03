package com.hbcao.rcode.ui.theme

import com.hbcao.rcode.editor.HighlightKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/** T-0020 V10: every category has a colour; the mapping is exhaustive by type. */
class SyntaxColorsTest {
    @Test
    fun everyHighlightKindHasAnOpaqueColour() {
        val colors = SyntaxColors()
        for (kind in HighlightKind.entries) {
            val color = colors.colorFor(kind)
            assertEquals("alpha of $kind", 0xFF, (color ushr 24) and 0xFF)
        }
        // 18 categories exist; adding one must update this test and the palette.
        assertEquals(18, HighlightKind.entries.size)
    }

    @Test
    fun categoriesUseDistinctColoursWhereItMatters() {
        val colors = SyntaxColors()
        assertNotEquals(colors.colorFor(HighlightKind.Keyword), colors.colorFor(HighlightKind.String))
        assertNotEquals(colors.colorFor(HighlightKind.Comment), colors.fallback)
        // "Other" is plain text by default.
        assertEquals(colors.fallback, colors.colorFor(HighlightKind.Other))
    }

    @Test
    fun fallbackFollowsTheThemeTextColour() {
        val themed = SyntaxColors(fallback = 0xFF123456.toInt())
        assertEquals(0xFF123456.toInt(), themed.fallback)
        assertEquals(0xFF123456.toInt(), themed.colorFor(HighlightKind.Other))
        // A M1 palette's own categories are unaffected by the theme fallback.
        assertEquals(SyntaxColors().keyword, themed.keyword)
    }
}
