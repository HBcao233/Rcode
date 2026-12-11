package com.hbcao.rcode.ui.theme

import androidx.compose.ui.graphics.toArgb
import com.hbcao.rcode.editor.HighlightKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow

/**
 * T-0050 V2 / Q-T50-6: WCAG AA contrast of both palettes.
 *
 * Text and the 18 syntax categories must reach 4.5:1 against the canvas; non-text parts
 * (line numbers, caret/handles, IME underline, scrollbar, dirty dot, selected action)
 * must reach 3:1. Disabled content is exempt from WCAG and is not checked.
 *
 * The selection fill is the single documented exception: Q-T31-3 fixes its alpha at
 * 24%–32%, so a 3:1 fill would be an opaque block that hides the selected text. The
 * test pins that exception instead of hiding it: any other category that drops below
 * its threshold fails the suite.
 */
class ThemeContrastTest {
    /** Documented exception, with the reason in `ThemePalettes.kt` and the task record. */
    private val knownExceptions = setOf("selection")

    private data class Sample(
        val name: String,
        val argb: Int,
        val threshold: Double,
    )

    @Test
    fun `light palette meets WCAG AA apart from the documented exception`() {
        assertPalette(light = true, colors = LightEditorColors, actionBar = LightActionBarColors)
    }

    @Test
    fun `dark palette meets WCAG AA apart from the documented exception`() {
        assertPalette(light = false, colors = DarkEditorColors, actionBar = DarkActionBarColors)
    }

    private fun assertPalette(
        light: Boolean,
        colors: EditorColors,
        actionBar: ActionBarColors,
    ) {
        val name = if (light) "light" else "dark"
        val background = colors.background
        val samples =
            buildList {
                add(Sample("text", colors.text, TEXT_CONTRAST))
                add(Sample("fallback", colors.syntax.fallback, TEXT_CONTRAST))
                for (kind in HighlightKind.entries) {
                    if (kind == HighlightKind.Other) continue // same value as the fallback
                    add(Sample("syntax.$kind", colors.syntax.colorFor(kind), TEXT_CONTRAST))
                }
                add(Sample("lineNumber", colors.lineNumber, NON_TEXT_CONTRAST))
                add(Sample("caret", colors.caret, NON_TEXT_CONTRAST))
                add(Sample("composingUnderline", colors.composingUnderline, NON_TEXT_CONTRAST))
                add(Sample("scrollbar", colors.scrollbar, NON_TEXT_CONTRAST))
                add(Sample("selection", colors.selection, NON_TEXT_CONTRAST))
                add(Sample("dirtyDot", actionBar.dirtyDot.toArgb(), NON_TEXT_CONTRAST))
                add(Sample("selectedAction", actionBar.selected.toArgb(), NON_TEXT_CONTRAST))
            }
        val barBackground = actionBar.background.toArgb()

        val misses = mutableSetOf<String>()
        for (sample in samples) {
            val ratio =
                contrast(
                    foreground = sample.argb,
                    background = if (sample.name == "dirtyDot" || sample.name == "selectedAction") barBackground else background,
                )
            if (ratio < sample.threshold) misses += sample.name
            if (sample.name in knownExceptions) {
                // Still visible: the selection tint must not vanish into the canvas.
                assertTrue("$name ${sample.name} ratio %.2f".format(ratio), ratio >= 1.4)
            } else {
                assertTrue(
                    "$name ${sample.name} contrast %.2f < %.1f".format(ratio, sample.threshold),
                    ratio >= sample.threshold,
                )
            }
        }
        // The exception list stays honest: nothing else may drop below its threshold.
        assertEquals(knownExceptions, misses)
    }

    private fun contrast(
        foreground: Int,
        background: Int,
    ): Double {
        val fg = flatten(foreground, background)
        val fgLuminance = relativeLuminance(fg)
        val bgLuminance = relativeLuminance(background)
        val lighter = maxOf(fgLuminance, bgLuminance)
        val darker = minOf(fgLuminance, bgLuminance)
        return (lighter + 0.05) / (darker + 0.05)
    }

    /** Composites a translucent colour over an opaque background. */
    private fun flatten(
        foreground: Int,
        background: Int,
    ): Int {
        val alpha = ((foreground ushr 24) and 0xFF) / 255.0
        if (alpha >= 1.0) return foreground

        fun channel(shift: Int): Int {
            val fg = (foreground shr shift) and 0xFF
            val bg = (background shr shift) and 0xFF
            return (alpha * fg + (1.0 - alpha) * bg).toInt().coerceIn(0, 255) shl shift
        }
        return (0xFF shl 24) or channel(16) or channel(8) or channel(0)
    }

    /** WCAG 2.x relative luminance of an opaque ARGB colour. */
    private fun relativeLuminance(argb: Int): Double {
        fun linear(channel: Int): Double {
            val c = channel / 255.0
            return if (c <= 0.03928) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * linear((argb shr 16) and 0xFF) +
            0.7152 * linear((argb shr 8) and 0xFF) +
            0.0722 * linear(argb and 0xFF)
    }

    private companion object {
        /** WCAG AA for normal-size text. */
        const val TEXT_CONTRAST = 4.5

        /** WCAG AA for non-text content and graphical objects. */
        const val NON_TEXT_CONTRAST = 3.0
    }
}
