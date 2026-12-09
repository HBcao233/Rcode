package com.hbcao.rcode.editor

import android.icu.lang.UCharacter
import android.icu.lang.UCharacterCategory
import android.icu.lang.UProperty
import android.icu.text.BreakIterator
import com.hbcao.rcode.state.EditorViewSettings
import java.util.Locale

/**
 * One grapheme cluster of a line, as needed by [SoftWrap] (T-0034, ADR-0003 §1).
 *
 * A cluster is the atomic unit of line breaking: a break never splits a surrogate
 * pair, a ZWJ sequence or a base character plus its combining marks. Offsets are
 * UTF-16 indices into the line text, the unit Android text APIs use.
 *
 * @property startUtf16 inclusive index of the cluster in the line text.
 * @property endUtf16 exclusive index of the cluster.
 * @property columns display columns of the cluster (ADR-0003 §1, tab width
 *   ADR-0007: tab = `tabWidth`, East Asian Wide/Fullwidth scalar = 2,
 *   combining/format/control = 0, others = 1).
 * @property breakAfter `true` when a break may be placed right after this cluster,
 *   i.e. its last scalar is Unicode `White_Space` or general category `P*`.
 */
internal class WrapCluster(
    val startUtf16: Int,
    val endUtf16: Int,
    val columns: Int,
    val breakAfter: Boolean,
)

/**
 * Supplies the clusters of a line to [SoftWrap].
 *
 * Production uses [IcuWrapMeasurer] (`android.icu`, no new dependency); JVM tests
 * inject a fake so the wrapping rules can be checked without `android.graphics` or
 * the Android runtime. The measurer must return contiguous, ordered clusters that
 * cover the whole text.
 */
internal interface WrapMeasurer {
    fun clusters(
        text: String,
        tabWidth: Int = EditorViewSettings.DEFAULT_TAB_WIDTH,
    ): List<WrapCluster>
}

/**
 * One visual line: a wrapped segment of a logical line (ADR-0003 §7).
 *
 * @property startUtf16 inclusive UTF-16 offset of the segment in the line text.
 * @property endUtf16 exclusive UTF-16 offset; equal to [startUtf16] for an empty line.
 * @property startColumn display column of [startUtf16] counted from the line start,
 *   used to place the segment horizontally when the wrap is recomputed.
 */
internal data class VisualSegment(
    val startUtf16: Int,
    val endUtf16: Int,
    val startColumn: Int,
)

/**
 * Greedy display-column wrapping shared by rendering and hit testing (T-0034).
 *
 * Implements ADR-0003 §2 exactly; the Rust `rcode_buffer::wrap` module implements the
 * same rules so per-line `visual_rows` from the document index always matches the
 * segments drawn here. Keep the two in sync through `core/tests/fixtures/soft-wrap/`.
 *
 * Rules:
 * 1. Fill a segment cluster by cluster until adding the next cluster would exceed
 *    `columnsPerRow`.
 * 2. Before breaking, retreat over at most [FALLBACK_CODEPOINTS] code points to the
 *    most recent cluster whose last scalar is whitespace or punctuation and break
 *    after it; that cluster stays at the end of the previous segment.
 * 3. With no such cluster, break before the overflowing cluster (hard break).
 * 4. An empty line is one empty segment; a line exactly as wide as the row produces
 *    no empty trailing segment.
 * 5. A cluster wider than `columnsPerRow` gets its own segment and overflows.
 */
internal object SoftWrap {
    /** ADR-0003 §2.2: how many code points the fallback search may retreat. */
    const val FALLBACK_CODEPOINTS: Int = 8

    /**
     * Splits [text] into visual segments for [columnsPerRow] columns per row.
     *
     * [columnsPerRow] is clamped to at least 1. The result is never empty.
     */
    fun wrap(
        text: String,
        columnsPerRow: Int,
        measurer: WrapMeasurer,
        tabWidth: Int = EditorViewSettings.DEFAULT_TAB_WIDTH,
    ): List<VisualSegment> {
        val columns = columnsPerRow.coerceAtLeast(1)
        val clusters = measurer.clusters(text, EditorViewSettings.normalizeTabWidth(tabWidth))
        if (clusters.isEmpty()) return listOf(VisualSegment(0, 0, 0))

        val segments = ArrayList<VisualSegment>(clusters.size.coerceAtMost(16) + 1)
        var index = 0
        var startColumn = 0
        while (index < clusters.size) {
            val segmentStart = index
            var column = 0
            var lastBreakCluster = -1
            var lastBreakColumn = 0
            while (index < clusters.size) {
                val cluster = clusters[index]
                val nextColumn = column + cluster.columns
                if (nextColumn > columns && index > segmentStart) break
                column = nextColumn
                if (cluster.breakAfter) {
                    lastBreakCluster = index + 1
                    lastBreakColumn = column
                }
                index++
                // A single cluster wider than the row: take it and stop (§2.5).
                if (index == segmentStart + 1 && cluster.columns > columns) break
            }

            var breakAt = index
            var segmentColumns = column
            if (index < clusters.size && lastBreakCluster in (segmentStart + 1)..index) {
                val retreated =
                    text.codePointCount(
                        clusters[lastBreakCluster].startUtf16,
                        clusters[index - 1].endUtf16,
                    )
                if (retreated <= FALLBACK_CODEPOINTS) {
                    breakAt = lastBreakCluster
                    segmentColumns = lastBreakColumn
                }
            }
            val endUtf16 = if (breakAt >= clusters.size) text.length else clusters[breakAt].startUtf16
            segments += VisualSegment(clusters[segmentStart].startUtf16, endUtf16, startColumn)
            startColumn += segmentColumns
            index = breakAt
        }
        return segments
    }

    /**
     * Index of the segment that shows [utf16Offset].
     *
     * A caret exactly on a segment boundary belongs to the next segment (ADR-0003 §7:
     * "画在下一段的段首", except at the line end); an empty line maps to segment 0.
     */
    fun segmentIndexFor(
        segments: List<VisualSegment>,
        utf16Offset: Int,
    ): Int {
        if (segments.isEmpty()) return 0
        for (index in segments.indices) {
            val segment = segments[index]
            if (utf16Offset < segment.endUtf16) return index
            if (utf16Offset == segment.endUtf16) {
                // Boundary: the next segment owns the caret unless this is the last one.
                return if (index + 1 < segments.size) index + 1 else index
            }
        }
        return segments.lastIndex
    }
}

/**
 * Production [WrapMeasurer] built on `android.icu` (API 24+, ADR-0003 §1).
 *
 * Uses the platform's grapheme `BreakIterator`, East Asian Width and general category
 * data. Not thread-safe: `EditorView` calls it from the UI thread only, and the Rust
 * document index computes its own counts off the UI thread.
 *
 * Known limitation (ADR-0003 §1): a ZWJ emoji sequence counts every emoji scalar as
 * two columns, so it wraps earlier than its rendered width suggests.
 */
internal class IcuWrapMeasurer(
    private val locale: Locale = Locale.ROOT,
) : WrapMeasurer {
    private var iterator: BreakIterator? = null

    override fun clusters(
        text: String,
        tabWidth: Int,
    ): List<WrapCluster> {
        if (text.isEmpty()) return emptyList()
        val result = ArrayList<WrapCluster>(text.length)
        val breakIterator =
            iterator ?: BreakIterator.getCharacterInstance(locale).also { iterator = it }
        breakIterator.setText(text)
        var start = breakIterator.first()
        var end = breakIterator.next()
        while (end != BreakIterator.DONE) {
            result += clusterOf(text, start, end, tabWidth)
            start = end
            end = breakIterator.next()
        }
        if (start < text.length) result += clusterOf(text, start, text.length, tabWidth)
        return result
    }

    private fun clusterOf(
        text: String,
        start: Int,
        end: Int,
        tabWidth: Int,
    ): WrapCluster {
        var columns = 0
        var lastScalar = -1
        var index = start
        while (index < end) {
            val codePoint = text.codePointAt(index)
            columns += columnsOf(codePoint, tabWidth).toInt()
            lastScalar = codePoint
            index += Character.charCount(codePoint)
        }
        val breakAfter = lastScalar >= 0 && isBreakCharacter(lastScalar)
        return WrapCluster(startUtf16 = start, endUtf16 = end, columns = columns, breakAfter = breakAfter)
    }

    private companion object {
        const val TAB_CODE_POINT = '\t'.code

        /**
         * Display columns of one scalar (ADR-0003 §1, tab width ADR-0007).
         *
         * Wide (`W`) and fullwidth (`F`) count 2; marks (`Mn`, `Me`), format (`Cf`)
         * and control (`Cc`) count 0; everything else, ambiguity included, counts 1.
         * Only a tab uses [tabWidth]; a space is always one column.
         */
        fun columnsOf(
            codePoint: Int,
            tabWidth: Int,
        ): Int {
            if (codePoint == TAB_CODE_POINT) return EditorViewSettings.normalizeTabWidth(tabWidth)
            return when (UCharacter.getType(codePoint)) {
                UCharacterCategory.NON_SPACING_MARK.toInt(),
                UCharacterCategory.ENCLOSING_MARK.toInt(),
                UCharacterCategory.FORMAT.toInt(),
                UCharacterCategory.CONTROL.toInt(),
                -> 0

                else ->
                    when (UCharacter.getIntPropertyValue(codePoint, UProperty.EAST_ASIAN_WIDTH)) {
                        UCharacter.EastAsianWidth.WIDE,
                        UCharacter.EastAsianWidth.FULLWIDTH,
                        -> 2

                        else -> 1
                    }
            }
        }

        /** `White_Space` or general category `P*` (ADR-0003 §2.2). */
        fun isBreakCharacter(codePoint: Int): Boolean {
            if (UCharacter.isUWhiteSpace(codePoint)) return true
            return when (UCharacter.getType(codePoint)) {
                UCharacterCategory.CONNECTOR_PUNCTUATION.toInt(),
                UCharacterCategory.DASH_PUNCTUATION.toInt(),
                UCharacterCategory.START_PUNCTUATION.toInt(),
                UCharacterCategory.END_PUNCTUATION.toInt(),
                UCharacterCategory.INITIAL_PUNCTUATION.toInt(),
                UCharacterCategory.FINAL_PUNCTUATION.toInt(),
                UCharacterCategory.OTHER_PUNCTUATION.toInt(),
                -> true

                else -> false
            }
        }
    }
}
