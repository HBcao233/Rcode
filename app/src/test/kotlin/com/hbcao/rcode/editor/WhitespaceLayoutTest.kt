package com.hbcao.rcode.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Layout-layer tests for display replacements, fixed widths and marker geometry.
 *
 * The measurer is faked, so every advance and width rule is asserted without Android.
 */
class WhitespaceLayoutTest {
    @Test
    fun `display replacements keep text length and original text intact`() {
        val text = "a\u0001b\u007Fc\u0085d\u00ADe\uD800f"
        val layout = builder().layout(line(text), maxWidthPx = 1_000f)

        assertEquals(text, layout.text)
        assertEquals("a\u2401b\u2421c\u2022d\u2022e\uFFFDf", layout.displayText)
        assertEquals(layout.text.length, layout.displayText.length)
        assertEquals(11f, layout.width, 0f)
        assertEquals(12, layout.xOffsets.size)
        assertFalse(layout.hasTabs)
    }

    @Test
    fun `fixed cell characters ignore the measured advance`() {
        val measurer =
            FakeMeasurer { codePoint ->
                when (codePoint) {
                    0x20 -> 5f
                    0x01, 0x7F, 0x80, 0xAD, 0xD800 -> 99f
                    else -> 1f
                }
            }
        val text = "\u0001\u007F\u0080\u00AD\uD800"
        val layout = LineLayoutBuilder(measurer).layout(line(text), maxWidthPx = 1_000f)

        assertEquals("\u2401\u2421\u2022\u2022\uFFFD", layout.displayText)
        assertEquals(25f, layout.width, 0f)
        assertEquals(6, layout.xOffsets.size)
        for (index in 1..5) assertEquals(index * 5f, layout.xOffsets[index], 0f)
        assertEquals(2, layout.whitespace.specials.size)
        assertEquals(2, layout.whitespace.specials[0])
        assertEquals(3, layout.whitespace.specials[1])
        assertTrue(layout.whitespace.spaces.isEmpty())
        assertTrue(layout.whitespace.tabs.isEmpty())
        assertEquals(-1, layout.whitespace.trailingStart)
        assertEquals(-1, layout.whitespace.trailingEnd)
    }

    @Test
    fun `replacement and noncharacter widths use the fallback rule`() {
        val measurer =
            FakeMeasurer { codePoint ->
                when (codePoint) {
                    0x20 -> 10f
                    0xFFFD -> 9.2f
                    0xFDD0 -> 14f
                    else -> 1f
                }
            }
        val layout = LineLayoutBuilder(measurer).layout(line("\uFFFD\uFDD0"), maxWidthPx = 1_000f)

        assertEquals("\uFFFD\uFDD0", layout.displayText)
        assertEquals(24f, layout.width, 0f)
        assertEquals(0f, layout.xOffsets[0], 0f)
        assertEquals(10f, layout.xOffsets[1], 0f)
        assertEquals(24f, layout.xOffsets[2], 0f)
        assertEquals(-1, layout.whitespace.trailingStart)
    }

    @Test
    fun `a lone surrogate becomes U+FFFD with one fixed cell`() {
        val measurer = FakeMeasurer { if (it == 0x20) 5f else 99f }
        val layout = LineLayoutBuilder(measurer).layout(line("\uD800"), maxWidthPx = 1_000f)

        assertEquals("\uD800", layout.text)
        assertEquals("\uFFFD", layout.displayText)
        assertEquals(5f, layout.width, 0f)
        assertEquals(2, layout.xOffsets.size)
    }

    @Test
    fun `spaces and trailing run produce markers and a trailing range`() {
        val layout = builder().layout(line("a b  "), maxWidthPx = 1_000f)

        assertEquals("a b  ", layout.displayText)
        assertEquals(listOf(1, 3, 4), layout.whitespace.spaces.toList())
        assertTrue(layout.whitespace.tabs.isEmpty())
        assertEquals(3, layout.whitespace.trailingStart)
        assertEquals(5, layout.whitespace.trailingEnd)
    }

    @Test
    fun `tab still expands to the fixed tab width and marks its start`() {
        val layout = builder().layout(line("a\tb"), maxWidthPx = 1_000f, tabWidth = 4)

        assertEquals("a    b", layout.displayText)
        assertTrue(layout.hasTabs)
        assertEquals(listOf(1), layout.whitespace.tabs.toList())
        assertTrue(layout.whitespace.spaces.isEmpty())
        assertEquals(6f, layout.width, 0f)
        assertEquals(-1, layout.whitespace.trailingStart)
    }

    @Test
    fun `a trailing tab expands inside the trailing background range`() {
        val layout = builder().layout(line("x\t "), maxWidthPx = 1_000f, tabWidth = 4)

        assertEquals("x     ", layout.displayText)
        assertEquals(listOf(1), layout.whitespace.tabs.toList())
        assertEquals(listOf(5), layout.whitespace.spaces.toList())
        assertEquals(1, layout.whitespace.trailingStart)
        assertEquals(6, layout.whitespace.trailingEnd)
    }

    @Test
    fun `NBSP is marked like a space but is not trailing whitespace`() {
        val layout = builder().layout(line("a\u00A0 "), maxWidthPx = 1_000f)

        assertEquals("a\u00A0 ", layout.text)
        assertEquals("a  ", layout.displayText)
        assertEquals(listOf(1, 2), layout.whitespace.spaces.toList())
        assertEquals(2, layout.whitespace.trailingStart)
        assertEquals(3, layout.whitespace.trailingEnd)
    }

    @Test
    fun `NBSP uses the font space advance and draws as a plain space`() {
        val measurer =
            FakeMeasurer { codePoint ->
                when (codePoint) {
                    0x20 -> 5f
                    0xA0 -> 99f
                    else -> 1f
                }
            }
        val layout = LineLayoutBuilder(measurer).layout(line("a\u00A0b"), maxWidthPx = 1_000f)

        assertEquals("a\u00A0b", layout.text)
        assertEquals("a b", layout.displayText)
        assertEquals(7f, layout.width, 0f)
        assertArrayEqualsFloats(floatArrayOf(0f, 1f, 6f, 7f), layout.xOffsets)
        assertEquals(listOf(1), layout.whitespace.spaces.toList())
    }

    @Test
    fun `truncated layout keeps only markers inside the measured prefix`() {
        val layout = builder().layout(line("a" + " ".repeat(100)), maxWidthPx = 3f)

        assertTrue(layout.truncated)
        assertEquals("a   ", layout.displayText)
        assertEquals(listOf(1, 2, 3), layout.whitespace.spaces.toList())
        assertEquals(1, layout.whitespace.trailingStart)
        assertEquals(4, layout.whitespace.trailingEnd)
    }

    @Test
    fun `soft wrap segments compute trailing ranges per visual row`() {
        val full = "abc     "
        val trailing = WhitespaceRendering.trailingWhitespaceStart(full)
        assertEquals(3, trailing)

        val firstStart = WhitespaceRendering.trailingWhitespaceLocalStart(full.length, trailing, 0, 3)
        val first = builder().layout(line(full.substring(0, 3)), 1_000f, trailingStartUtf16 = firstStart)
        assertEquals(-1, first.whitespace.trailingStart)

        val secondStart = WhitespaceRendering.trailingWhitespaceLocalStart(full.length, trailing, 2, 5)
        val second =
            builder().layout(
                line(full.substring(2, 5)),
                1_000f,
                trailingStartUtf16 = secondStart,
            )
        assertEquals(1, second.whitespace.trailingStart)
        assertEquals(3, second.whitespace.trailingEnd)

        val thirdStart = WhitespaceRendering.trailingWhitespaceLocalStart(full.length, trailing, 5, 8)
        val third =
            builder().layout(
                line(full.substring(5, 8)),
                1_000f,
                trailingStartUtf16 = thirdStart,
            )
        assertEquals(0, third.whitespace.trailingStart)
        assertEquals(3, third.whitespace.trailingEnd)
    }

    @Test
    fun `metric caches refresh after a font size change`() {
        var spaceWidth = 5f
        val measurer =
            FakeMeasurer { codePoint ->
                when (codePoint) {
                    0x20 -> spaceWidth
                    0x01 -> 99f
                    else -> 1f
                }
            }
        val builder = LineLayoutBuilder(measurer)
        val control = builder.layout(line("\u0001"), maxWidthPx = 1_000f)
        val tab = builder.layout(line("\t"), maxWidthPx = 1_000f, tabWidth = 3)
        assertEquals(5f, control.width, 0f)
        assertEquals(15f, tab.width, 0f)

        spaceWidth = 8f
        builder.clearMetricCaches()
        val resizedControl = builder.layout(line("\u0001"), maxWidthPx = 1_000f)
        val resizedTab = builder.layout(line("\t"), maxWidthPx = 1_000f, tabWidth = 3)
        assertEquals(8f, resizedControl.width, 0f)
        assertEquals(24f, resizedTab.width, 0f)
    }

    @Test
    fun `hit testing and caret offsets stay aligned across tab and control`() {
        val layout = builder().layout(line("a\u0001\tb"), maxWidthPx = 1_000f, tabWidth = 2)

        assertEquals("a\u2401  b", layout.displayText)
        assertArrayEqualsFloats(floatArrayOf(0f, 1f, 2f, 3f, 4f, 5f), layout.xOffsets)
        assertEquals(0f, layout.xForTextIndex(0), 0f)
        assertEquals(1f, layout.xForTextIndex(1), 0f)
        assertEquals(2f, layout.xForTextIndex(2), 0f)
        assertEquals(4f, layout.xForTextIndex(3), 0f)
        assertEquals(5f, layout.xForTextIndex(4), 0f)
        assertEquals(0, layout.textIndexForX(0f))
        assertEquals(1, layout.textIndexForX(1f))
        assertEquals(2, layout.textIndexForX(2f))
        assertEquals(2, layout.textIndexForX(3f))
        assertEquals(3, layout.textIndexForX(4.1f))
        assertEquals(4, layout.textIndexForX(5f))
    }

    @Test
    fun `mixed CJK emoji combining and control keep boundaries aligned`() {
        val text = "a中😀\u0001e\u0301"
        val layout = builder().layout(line(text), maxWidthPx = 1_000f)

        assertEquals("a中😀\u2401e\u0301", layout.displayText)
        assertArrayEqualsFloats(
            floatArrayOf(0f, 1f, 3f, 5f, 5f, 6f, 7f, 8f),
            layout.xOffsets,
        )
        assertEquals(8f, layout.width, 0f)
        assertEquals(0f, layout.xForTextIndex(0), 0f)
        assertEquals(1f, layout.xForTextIndex(1), 0f)
        assertEquals(3f, layout.xForTextIndex(2), 0f)
        assertEquals(5f, layout.xForTextIndex(4), 0f)
        assertEquals(6f, layout.xForTextIndex(5), 0f)
        assertEquals(7f, layout.xForTextIndex(6), 0f)
        assertEquals(8f, layout.xForTextIndex(7), 0f)
        assertEquals(4, layout.textIndexForX(5f))
        assertEquals(5, layout.textIndexForX(5.6f))
    }

    @Test
    fun `highlight runs keep byte boundaries over replaced characters and tabs`() {
        val text = "a\u0001b\tc"
        val display = "a\u2401b  c"
        val layout = builder().layout(line(text), maxWidthPx = 1_000f, tabWidth = 2)
        assertEquals(display, layout.displayText)

        val runs =
            SyntaxHighlightRuns.runsForRow(
                startByte = 0,
                text = text,
                displayText = layout.displayText,
                spans =
                    listOf(
                        HighlightSpanState(startByte = 1, endByte = 2, kind = HighlightKind.Keyword),
                        HighlightSpanState(startByte = 3, endByte = 4, kind = HighlightKind.String),
                    ),
                tabWidth = 2,
            )

        assertEquals(
            listOf(
                HighlightRun(0, 1, null),
                HighlightRun(1, 2, HighlightKind.Keyword),
                HighlightRun(2, 3, null),
                HighlightRun(3, 5, HighlightKind.String),
                HighlightRun(5, 6, null),
            ),
            runs,
        )
    }

    private fun builder() = LineLayoutBuilder(FakeMeasurer())

    private fun line(text: String): EditorLineSlice = EditorLineSlice(index = 0, startByte = 0, text = text)

    private fun assertArrayEqualsFloats(
        expected: FloatArray,
        actual: FloatArray,
    ) {
        assertEquals("size", expected.size, actual.size)
        expected.indices.forEach { index ->
            assertEquals("index $index", expected[index], actual[index], 0f)
        }
    }

    private class FakeMeasurer(
        private val widthOf: (Int) -> Float = DEFAULT_WIDTH,
    ) : LineMeasurer {
        override fun advances(
            text: CharSequence,
            start: Int,
            end: Int,
            out: FloatArray,
        ) {
            var index = start
            while (index < end) {
                val codePoint = Character.codePointAt(text, index)
                val units = Character.charCount(codePoint)
                out[index - start] = widthOf(codePoint)
                if (units == 2) out[index - start + 1] = 0f
                index += units
            }
        }
    }

    private companion object {
        val DEFAULT_WIDTH: (Int) -> Float = { codePoint ->
            when {
                codePoint in 0x2E80..0x9FFF || codePoint in 0xF900..0xFAFF -> 2f
                codePoint > 0x1F000 -> 2f
                else -> 1f
            }
        }
    }
}
