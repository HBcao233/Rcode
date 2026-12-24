package com.hbcao.rcode.ui.theme

import com.hbcao.rcode.editor.HighlightKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Both hand-written palettes are complete and honest.
 *
 * The light and dark palettes must define every [HighlightKind] themselves (the dark
 * one cannot lean on the light defaults), keep the fallback in sync with the body text
 * and stay inside the selection-alpha window.
 */
class ThemePalettesTest {
    private val light = LightEditorColors
    private val dark = DarkEditorColors

    @Test
    fun `every highlight kind has its own colour in both palettes`() {
        for (palette in listOf("light" to light, "dark" to dark)) {
            val colors = palette.second.syntax
            for (kind in HighlightKind.entries) {
                val color = colors.colorFor(kind)
                assertEquals("${palette.first} alpha of $kind", 0xFF, (color ushr 24) and 0xFF)
                if (kind != HighlightKind.Other) {
                    assertNotEquals("${palette.first} $kind equals the fallback", colors.fallback, color)
                }
            }
            assertEquals(18, HighlightKind.entries.size)
        }
    }

    @Test
    fun `the syntax fallback is the body text colour`() {
        assertEquals(light.text, light.syntax.fallback)
        assertEquals(light.text, light.syntax.colorFor(HighlightKind.Other))
        assertEquals(dark.text, dark.syntax.fallback)
        assertEquals(dark.text, dark.syntax.colorFor(HighlightKind.Other))
    }

    @Test
    fun `the dark palette does not reuse light values`() {
        assertNotEquals(light.background, dark.background)
        assertNotEquals(light.text, dark.text)
        assertNotEquals(light.syntax.fallback, dark.syntax.fallback)
        for (kind in HighlightKind.entries) {
            assertNotEquals("$kind", light.syntax.colorFor(kind), dark.syntax.colorFor(kind))
        }
    }

    @Test
    fun `the scrollbar is a translucent thumb and the caret is opaque`() {
        for (colors in listOf(light, dark)) {
            val scrollbarAlpha = (colors.scrollbar ushr 24) and 0xFF
            assertTrue("scrollbar alpha $scrollbarAlpha", scrollbarAlpha in 0x60..0xC0)
            assertEquals(0xFF, (colors.caret ushr 24) and 0xFF)
            assertEquals(0xFF, (colors.composingUnderline ushr 24) and 0xFF)
            assertEquals(0xFF, (colors.lineNumber ushr 24) and 0xFF)
        }
    }

    @Test
    fun `whitespace colours follow the documented theme defaults`() {
        assertEquals(0x40, (light.whitespace ushr 24) and 0xFF)
        assertEquals(0x00, (light.whitespace ushr 16) and 0xFF)
        assertEquals(0x38, (dark.whitespace ushr 24) and 0xFF)
        assertEquals(0xFF, (dark.whitespace ushr 16) and 0xFF)
        for (colors in listOf(light, dark)) {
            assertEquals(0x38, (colors.trailingSpace ushr 24) and 0xFF)
            assertEquals(0xFF, (colors.trailingSpace ushr 16) and 0xFF)
            assertEquals(0x4D, (colors.trailingSpace ushr 8) and 0xFF)
            assertEquals(0x4D, colors.trailingSpace and 0xFF)
        }
        assertEquals(0xFFFF0000.toInt(), light.specialChar)
        assertEquals(0xFFFF7788.toInt(), dark.specialChar)
    }

    @Test
    fun `action bar palettes are defined per theme`() {
        for (colors in listOf(LightActionBarColors, DarkActionBarColors)) {
            assertEquals(1f, colors.selected.alpha, 0f)
            assertEquals(1f, colors.dirtyDot.alpha, 0f)
            assertEquals(1f, colors.background.alpha, 0f)
        }
        // Material's disabled content alpha (38%), not a fully hidden colour.
        assertEquals(0.38f, LightActionBarColors.disabled.alpha, 0.01f)
        assertEquals(0.38f, DarkActionBarColors.disabled.alpha, 0.01f)
        assertNotEquals(LightActionBarColors.selected, DarkActionBarColors.selected)
        assertNotEquals(LightActionBarColors.dirtyDot, DarkActionBarColors.dirtyDot)
    }
}
