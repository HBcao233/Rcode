package com.hbcao.rcode.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for the span → display-run mapping (T-0020 V7).
 *
 * All offsets in [HighlightSpanState] are document UTF-8 bytes; run indices address
 * the tab-expanded `displayText` of one row.
 */
class SyntaxHighlightRunsTest {
    private fun span(
        start: Int,
        end: Int,
        kind: HighlightKind = HighlightKind.Keyword,
    ) = HighlightSpanState(start, end, kind)

    private fun runs(
        text: String,
        spans: List<HighlightSpanState>,
        startByte: Int = 0,
        displayText: String = text,
        tabWidth: Int = 4,
    ): List<HighlightRun> = SyntaxHighlightRuns.runsForRow(startByte, text, displayText, spans, tabWidth)

    @Test
    fun emptyLineHasNoRuns() {
        assertTrue(runs("", emptyList()).isEmpty())
        assertTrue(runs("", listOf(span(0, 1))).isEmpty())
    }

    @Test
    fun noSpansIsOneDefaultRun() {
        assertEquals(listOf(HighlightRun(0, 5, null)), runs("abcde", emptyList()))
    }

    @Test
    fun aSpanInTheMiddleSplitsTheRow() {
        assertEquals(
            listOf(
                HighlightRun(0, 2, null),
                HighlightRun(2, 5, HighlightKind.Keyword),
                HighlightRun(5, 9, null),
            ),
            runs("test_test", listOf(span(2, 5))),
        )
    }

    @Test
    fun adjacentSpansOfTheSameKindAreMerged() {
        assertEquals(
            listOf(HighlightRun(0, 4, HighlightKind.String)),
            runs(
                "abcd",
                listOf(span(0, 2, HighlightKind.String), span(2, 4, HighlightKind.String)),
            ),
        )
        // Different kinds stay separate.
        assertEquals(
            listOf(
                HighlightRun(0, 2, HighlightKind.String),
                HighlightRun(2, 4, HighlightKind.Number),
            ),
            runs(
                "abcd",
                listOf(span(0, 2, HighlightKind.String), span(2, 4, HighlightKind.Number)),
            ),
        )
    }

    @Test
    fun spansAreClippedToTheRowAndToTheWindow() {
        // The row starts at byte 100; a span starting before it is clipped to 0.
        assertEquals(
            listOf(HighlightRun(0, 2, HighlightKind.Keyword)),
            runs("ab", listOf(span(90, 102)), startByte = 100),
        )
        // A span past the row end is clipped to the row.
        assertEquals(
            listOf(
                HighlightRun(0, 3, null),
                HighlightRun(3, 5, HighlightKind.Keyword),
            ),
            runs("abcde", listOf(span(103, 200)), startByte = 100),
        )
        // Spans entirely outside the row are ignored.
        assertEquals(
            listOf(HighlightRun(0, 5, null)),
            runs("abcde", listOf(span(0, 3), span(10, 20)), startByte = 5),
        )
    }

    @Test
    fun aSpanCrossingASoftWrapBoundaryIsSplitByTheSegment() {
        // Two soft-wrap segments of "abcdef": the row holds "abc" starting at 0 and
        // "def" starting at 3. A single document span 1..5 becomes 1..3 on the first
        // row and 0..2 on the second.
        assertEquals(
            listOf(
                HighlightRun(0, 1, null),
                HighlightRun(1, 3, HighlightKind.Comment),
            ),
            runs("abc", listOf(span(1, 5, HighlightKind.Comment)), startByte = 0),
        )
        assertEquals(
            listOf(
                HighlightRun(0, 2, HighlightKind.Comment),
                HighlightRun(2, 3, null),
            ),
            runs("def", listOf(span(1, 5, HighlightKind.Comment)), startByte = 3),
        )
    }

    @Test
    fun tabsAreExpandedInDisplayIndices() {
        val text = "a\tb"
        val display = "a" + "    " + "b"
        assertEquals(
            listOf(
                HighlightRun(0, 1, null),
                HighlightRun(1, 5, HighlightKind.Keyword),
                HighlightRun(5, 6, null),
            ),
            // The tab is one byte in `text`, four display columns.
            runs(text, listOf(span(1, 2)), displayText = display),
        )
    }

    @Test
    fun tabRunsFollowEveryConfiguredWidth() {
        val text = "a\tb"
        for (width in 1..8) {
            val display = "a" + " ".repeat(width) + "b"
            assertEquals(
                "width=$width",
                listOf(
                    HighlightRun(0, 1, null),
                    HighlightRun(1, 1 + width, HighlightKind.Keyword),
                    HighlightRun(1 + width, 2 + width, null),
                ),
                runs(text, listOf(span(1, 2)), displayText = display, tabWidth = width),
            )
        }
    }

    @Test
    fun cjkAndTabsKeepRunsAlignedAtNonDefaultWidths() {
        val text = "中\t🙂x"
        for (width in 1..8) {
            val display = "中" + " ".repeat(width) + "🙂x"
            assertEquals(
                "width=$width",
                listOf(
                    HighlightRun(0, 1 + width, HighlightKind.String),
                    HighlightRun(1 + width, 4 + width, null),
                ),
                runs(text, listOf(span(0, 4, HighlightKind.String)), displayText = display, tabWidth = width),
            )
        }
    }

    @Test
    fun surrogatePairsAreNotSplit() {
        // "a👍b": a = 1 byte, 👍 = 4 bytes / 2 UTF-16 units, b = 1 byte.
        assertEquals(
            listOf(
                HighlightRun(0, 1, null),
                HighlightRun(1, 3, HighlightKind.String),
                HighlightRun(3, 4, null),
            ),
            runs("a👍b", listOf(span(1, 5, HighlightKind.String))),
        )
    }

    @Test
    fun combiningMarksStayWithTheirBaseCharacter() {
        // "e" + U+0301 (combining acute) + "x": the span covers only the mark, but the
        // run is widened to the whole cluster so the accent is painted with its base.
        val text = "e\u0301x"
        val runs = runs(text, listOf(span(1, 3)))
        assertEquals(HighlightRun(0, 2, HighlightKind.Keyword), runs.first())
        assertEquals(HighlightRun(2, 3, null), runs.last())
    }

    @Test
    fun aTruncatedLongLineOnlyPaintsTheMeasuredPrefix() {
        // displayText is the measured prefix "abcd" of a much longer line.
        assertEquals(
            listOf(
                HighlightRun(0, 2, null),
                HighlightRun(2, 4, HighlightKind.Number),
            ),
            runs("abcdefgh", listOf(span(2, 8, HighlightKind.Number)), displayText = "abcd"),
        )
        // A span that starts past the measured prefix produces no coloured run.
        assertEquals(
            listOf(HighlightRun(0, 4, null)),
            runs("abcdefgh", listOf(span(5, 8)), displayText = "abcd"),
        )
    }

    @Test
    fun runsAlwaysCoverTheWholeDisplayTextExactlyOnce() {
        val display =
            SyntaxHighlightRuns.runsForRow(
                0,
                "one two three",
                "one two three",
                listOf(span(0, 3, HighlightKind.Function), span(4, 7, HighlightKind.String), span(18, 99)),
            )
        var cursor = 0
        for (run in display) {
            assertEquals(cursor, run.startDisplay)
            assertTrue(run.endDisplay > run.startDisplay)
            cursor = run.endDisplay
        }
        assertEquals("one two three".length, cursor)
    }
}
