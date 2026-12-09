package com.hbcao.rcode.editor

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * T-0064 parity with the Rust `wrap::tests::tab_width_parity_cases_with_cjk_and_emoji`
 * case: the same mixed CJK / tab / emoji text must produce the same segments for
 * every supported tab width. The measurer mirrors the Unicode rules used by
 * `IcuWrapMeasurer` on these characters, so no Android runtime is needed.
 */
class TabWidthParityTest {
    private val measurer = ParityMeasurer()

    private fun segments(
        text: String,
        tabWidth: Int,
    ): List<Triple<String, Int, Int>> =
        SoftWrap
            .wrap(text, columnsPerRow = 6, measurer = measurer, tabWidth = tabWidth)
            .map { Triple(text.substring(it.startUtf16, it.endUtf16), it.startColumn, it.startUtf16) }

    @Test
    fun mixedCjkTabEmojiSegmentsMatchRust() {
        val text = "中\t🙂x"
        val expected =
            mapOf(
                1 to listOf(Triple("中\t🙂x", 0, 0)),
                2 to listOf(Triple("中\t", 0, 0), Triple("🙂x", 4, 2)),
                3 to listOf(Triple("中\t", 0, 0), Triple("🙂x", 5, 2)),
                4 to listOf(Triple("中\t", 0, 0), Triple("🙂x", 6, 2)),
                5 to
                    listOf(
                        Triple("中", 0, 0),
                        Triple("\t", 2, 1),
                        Triple("🙂x", 7, 2),
                    ),
                6 to
                    listOf(
                        Triple("中", 0, 0),
                        Triple("\t", 2, 1),
                        Triple("🙂x", 8, 2),
                    ),
                7 to
                    listOf(
                        Triple("中", 0, 0),
                        Triple("\t", 2, 1),
                        Triple("🙂x", 9, 2),
                    ),
                8 to
                    listOf(
                        Triple("中", 0, 0),
                        Triple("\t", 2, 1),
                        Triple("🙂x", 10, 2),
                    ),
            )
        for ((width, expectedSegments) in expected) {
            assertEquals("width=$width", expectedSegments, segments(text, width))
        }
    }

    private class ParityMeasurer : WrapMeasurer {
        override fun clusters(
            text: String,
            tabWidth: Int,
        ): List<WrapCluster> {
            val result = ArrayList<WrapCluster>(text.length)
            var index = 0
            while (index < text.length) {
                val codePoint = text.codePointAt(index)
                val units = Character.charCount(codePoint)
                val end = index + units
                val columns =
                    when {
                        codePoint == '\t'.code -> tabWidth
                        codePoint in 0x4E00..0x9FFF || codePoint in 0x3000..0x303F -> 2
                        codePoint > 0x1F000 -> 2
                        else -> 1
                    }
                result +=
                    WrapCluster(
                        startUtf16 = index,
                        endUtf16 = end,
                        columns = columns,
                        breakAfter = codePoint == '\t'.code,
                    )
                index = end
            }
            return result
        }
    }
}
