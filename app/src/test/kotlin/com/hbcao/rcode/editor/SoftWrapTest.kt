package com.hbcao.rcode.editor

import com.hbcao.rcode.state.EditorViewSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for [SoftWrap] (T-0034, ADR-0003 §1–§2, §10).
 *
 * `android.icu` is not available on the JVM, so the tests inject [FakeMeasurer], a
 * deliberately simple classifier: ASCII = 1 column, CJK = 2, combining marks = 0,
 * tab = 4, and a small punctuation set. The rules under test (greedy fill, 8 code
 * point fallback, hard break, oversized cluster) do not depend on the real Unicode
 * tables, and the shared fixtures in `core/tests/fixtures/soft-wrap/` pin the two
 * implementations together on a device.
 */
class SoftWrapTest {
    private val measurer = FakeMeasurer()

    private fun wrap(
        text: String,
        columnsPerRow: Int,
        tabWidth: Int = EditorViewSettings.DEFAULT_TAB_WIDTH,
    ): List<VisualSegment> = SoftWrap.wrap(text, columnsPerRow, measurer, tabWidth)

    private fun texts(
        text: String,
        columnsPerRow: Int,
        tabWidth: Int = EditorViewSettings.DEFAULT_TAB_WIDTH,
    ): List<String> = wrap(text, columnsPerRow, tabWidth).map { text.substring(it.startUtf16, it.endUtf16) }

    @Test
    fun emptyLineIsOneEmptySegment() {
        val segments = wrap("", 10)
        assertEquals(1, segments.size)
        assertEquals(VisualSegment(0, 0, 0), segments.single())
    }

    @Test
    fun shortLineIsOneSegment() {
        val segments = wrap("hello", 10)
        assertEquals(listOf(VisualSegment(0, 5, 0)), segments)
    }

    @Test
    fun lineExactlyAsWideAsTheRowHasNoEmptyTail() {
        val segments = wrap("abcd", 4)
        assertEquals(1, segments.size)
        assertEquals(VisualSegment(0, 4, 0), segments.single())
    }

    @Test
    fun longLineIsSplitAtTheColumnLimit() {
        assertEquals(listOf("abcd", "efgh", "ij"), texts("abcdefghij", 4))
    }

    @Test
    fun segmentStartColumnsAreCumulative() {
        val segments = wrap("abcdefghij", 4)
        assertEquals(listOf(0, 4, 8), segments.map { it.startColumn })
    }

    @Test
    fun wideCharactersCountTwoColumns() {
        // 中 = 2 columns, 文 = 2: two rows of one character each at 3 columns/row.
        assertEquals(listOf("中", "文"), texts("中文", 3))
        assertEquals(listOf("中文"), texts("中文", 4))
    }

    @Test
    fun surrogatePairEmojiIsNeverSplit() {
        // 🙂 = one scalar, two columns, four UTF-16 units for the surrogate pair? No:
        // U+1F642 is two UTF-16 units and two columns.
        val text = "🙂🙂"
        val segments = wrap(text, 2)
        assertEquals(listOf("🙂", "🙂"), segments.map { text.substring(it.startUtf16, it.endUtf16) })
        assertEquals(2, segments[0].endUtf16 - segments[0].startUtf16)
    }

    @Test
    fun combiningMarksStayWithTheirBaseCharacter() {
        val text = "e\u0301e\u0301"
        // Each cluster is one column; two clusters per row.
        assertEquals(1, wrap(text, 2).size)
        assertEquals(listOf("e\u0301", "e\u0301"), texts(text, 1))
    }

    @Test
    fun tabTakesTheConfiguredWidth() {
        val text = "\tab"
        // Tab is a break opportunity: the tab fills its own row at each width.
        for (width in 1..8) {
            assertEquals(listOf("\t", "ab"), texts(text, width + 1, width))
            val segments = wrap(text, width, width)
            assertEquals(0, segments.first().startUtf16)
            assertEquals(1, segments.first().endUtf16)
        }
        assertEquals(listOf("\tab"), texts(text, 8, 4))
        assertEquals(listOf("\t", "ab"), texts(text, 8, 8))
    }

    @Test
    fun spacesStayOneColumnAtEveryTabWidth() {
        for (width in 1..8) {
            // Four spaces are four columns; a five-column row fits them plus one letter.
            assertEquals(listOf("    ", "ab"), texts("    ab", 5, width))
        }
    }

    @Test
    fun tabWidthClampsLikeTheSetting() {
        assertEquals(texts("\tab", 1, 1), texts("\tab", 1, 0))
        assertEquals(texts("\tab", 8, 8), texts("\tab", 8, 99))
    }

    @Test
    fun breakRetreatsToTheLastWhitespaceWithinEightCodePoints() {
        // Overflow happens at 'j'; the space is 8 code points back, so the space stays
        // on the first row.
        assertEquals(listOf("a ", "bcdefghij"), texts("a bcdefghij", 10))
    }

    @Test
    fun fallbackDoesNotRetreatFartherThanEightCodePoints() {
        // The space is 10 code points before the overflow: hard break instead.
        assertEquals(listOf("a bcdefghijk", "lm"), texts("a bcdefghijklm", 12))
    }

    @Test
    fun punctuationIsABreakOpportunity() {
        assertEquals(listOf("ab,", "cde"), texts("ab,cde", 3))
    }

    @Test
    fun consecutiveWhitespaceIsKept() {
        assertEquals(listOf("ab  ", "  cd"), texts("ab    cd", 4))
    }

    @Test
    fun longTokenWithoutBreakIsHardBroken() {
        assertEquals(listOf("abcd", "efgh", "i"), texts("abcdefghi", 4))
    }

    @Test
    fun clusterWiderThanTheRowGetsItsOwnSegment() {
        // One CJK character is two columns; a one-column row still cannot split it.
        assertEquals(listOf("中", "文"), texts("中文", 1))
        assertTrue(wrap("中文", 1).all { it.endUtf16 > it.startUtf16 })
    }

    @Test
    fun columnsPerRowBelowOneIsClamped() {
        assertEquals(listOf("a", "b"), texts("ab", 0))
        assertEquals(listOf("a", "b"), texts("ab", -3))
    }

    @Test
    fun visualRowCountMatchesSegmentCount() {
        assertEquals(3, wrap("abcdefghij", 4).size)
        assertEquals(1, wrap("", 4).size)
    }

    @Test
    fun segmentIndexPutsABoundaryCaretOnTheNextSegment() {
        val segments = wrap("abcd", 2)
        assertEquals(0, SoftWrap.segmentIndexFor(segments, 0))
        assertEquals(0, SoftWrap.segmentIndexFor(segments, 1))
        assertEquals(1, SoftWrap.segmentIndexFor(segments, 2))
        assertEquals(1, SoftWrap.segmentIndexFor(segments, 3))
        // Line end stays on the last segment.
        assertEquals(1, SoftWrap.segmentIndexFor(segments, 4))
        assertEquals(1, SoftWrap.segmentIndexFor(segments, 99))
    }

    @Test
    fun segmentIndexForEmptyLineIsZero() {
        assertEquals(0, SoftWrap.segmentIndexFor(wrap("", 4), 0))
        assertEquals(0, SoftWrap.segmentIndexFor(emptyList(), 3))
    }

    @Test
    fun segmentsCoverTheLineWithoutGaps() {
        val text = "the quick brown fox jumps over the lazy dog"
        for (columns in 1..20) {
            val segments = wrap(text, columns)
            assertEquals(0, segments.first().startUtf16)
            assertEquals(text.length, segments.last().endUtf16)
            for (index in 1 until segments.size) {
                assertEquals(segments[index - 1].endUtf16, segments[index].startUtf16)
            }
            assertTrue(segments.all { it.endUtf16 >= it.startUtf16 })
            assertTrue(segments.all { it.endUtf16 > it.startUtf16 || text.isEmpty() })
        }
    }

    /** Deterministic stand-in for [IcuWrapMeasurer]; see the class comment. */
    private class FakeMeasurer : WrapMeasurer {
        override fun clusters(
            text: String,
            tabWidth: Int,
        ): List<WrapCluster> {
            if (text.isEmpty()) return emptyList()
            val result = ArrayList<WrapCluster>(text.length)
            var start = 0
            while (start < text.length) {
                var end = start + Character.charCount(text.codePointAt(start))
                // Attach combining marks to their base character.
                while (end < text.length && isCombining(text.codePointAt(end))) {
                    end += Character.charCount(text.codePointAt(end))
                }
                var columns = 0
                var index = start
                while (index < end) {
                    val codePoint = text.codePointAt(index)
                    columns += widthOf(codePoint, tabWidth)
                    index += Character.charCount(codePoint)
                }
                val last = text.codePointBefore(end)
                result +=
                    WrapCluster(
                        startUtf16 = start,
                        endUtf16 = end,
                        columns = columns,
                        breakAfter = isWhitespace(last) || isPunctuation(last),
                    )
                start = end
            }
            return result
        }

        private fun isCombining(codePoint: Int): Boolean = codePoint in 0x0300..0x036F

        private fun isWhitespace(codePoint: Int): Boolean = codePoint == ' '.code || codePoint == '\t'.code

        private fun isPunctuation(codePoint: Int): Boolean =
            codePoint in listOf('.', ',', ';', ':', '!', '?', '，', '。', '、', '；', '：', '！', '？').map { it.code }

        private fun widthOf(
            codePoint: Int,
            tabWidth: Int,
        ): Int =
            when {
                codePoint == '\t'.code -> EditorViewSettings.normalizeTabWidth(tabWidth)
                isCombining(codePoint) -> 0
                codePoint in 0x4E00..0x9FFF -> 2
                codePoint in 0x3000..0x303F -> 2
                codePoint in 0xFF01..0xFF60 -> 2
                codePoint in 0x1F300..0x1FAFF -> 2

                else -> 1
            }
    }
}
