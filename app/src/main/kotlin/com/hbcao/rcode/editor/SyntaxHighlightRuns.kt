package com.hbcao.rcode.editor

import com.hbcao.rcode.state.EditorViewSettings

/**
 * One painted range of a visual row (T-0020).
 *
 * Indices address `LaidOutLine.displayText` (UTF-16, tabs already expanded to the
 * configured width; ADR-0007). `kind == null` means "default text colour": runs cover
 * the whole row, so the renderer never needs to measure or search for gaps.
 */
internal data class HighlightRun(
    val startDisplay: Int,
    val endDisplay: Int,
    val kind: HighlightKind?,
)

/**
 * Turns the window's document spans into per-row colour runs (T-0020 Q-T20-7).
 *
 * Pure Kotlin so it is unit-testable on the JVM: it only maps
 * document UTF-8 bytes (Rust spans) to display indices of one [LaidOutLine].
 * [EditorView] calls it while laying rows out, never from `onDraw`.
 *
 * Rules:
 * - a span is intersected with the row's byte range and clipped to it, so a span
 *   straddling a line break (or a soft-wrap segment) is split at the boundary;
 * - boundaries are snapped to grapheme clusters: a span that starts or ends inside
 *   a combining sequence (base + accents) is widened so no cluster is split;
 * - tab expansion uses the row's tab width (ADR-0007), so a span over a tab paints
 *   the whole expanded tab;
 * - a truncated long line only receives runs for the measured prefix;
 * - adjacent runs of the same kind are merged, and the result always covers
 *   `0 until displayText.length` exactly once.
 */
internal object SyntaxHighlightRuns {
    /**
     * Runs of one row, covering `displayText` completely.
     *
     * @param startByte document byte offset of `text[0]`.
     * @param text the row's logical text, without tabs expanded.
     * @param displayText what is drawn: [text] with tabs expanded, possibly truncated.
     * @param spans window spans sorted by `startByte` (as returned by `viewport`).
     * @param tabWidth columns each `\t` was expanded to, clamped to 1..8.
     */
    fun runsForRow(
        startByte: Int,
        text: String,
        displayText: String,
        spans: List<HighlightSpanState>,
        tabWidth: Int = EditorViewSettings.DEFAULT_TAB_WIDTH,
    ): List<HighlightRun> {
        if (displayText.isEmpty()) return emptyList()
        val tabWidth = EditorViewSettings.normalizeTabWidth(tabWidth)
        val rowBytes = Utf8Offsets.utf8Length(text)
        val rowEnd = startByte + rowBytes
        val limit = displayText.length
        val runs = ArrayList<HighlightRun>(4)
        var cursor = 0
        for (span in spans) {
            if (span.endByte <= startByte) continue
            // Spans are sorted: once one starts past the row, the rest are too.
            if (span.startByte >= rowEnd) break
            val localStart = (span.startByte - startByte).coerceIn(0, rowBytes)
            val localEnd = (span.endByte - startByte).coerceIn(0, rowBytes)
            if (localStart >= localEnd) continue
            val startText = snapClusterStart(text, Utf8Offsets.byteToUtf16Index(text, localStart))
            val endText = snapClusterEnd(text, Utf8Offsets.byteToUtf16Index(text, localEnd))
            val startDisplay = displayIndexFor(text, startText, tabWidth).coerceIn(cursor, limit)
            val endDisplay = displayIndexFor(text, endText, tabWidth).coerceIn(startDisplay, limit)
            if (startDisplay > cursor) runs.add(HighlightRun(cursor, startDisplay, null))
            if (endDisplay > startDisplay) runs.add(HighlightRun(startDisplay, endDisplay, span.kind))
            cursor = maxOf(cursor, endDisplay)
            if (cursor >= limit) break
        }
        if (cursor < limit) runs.add(HighlightRun(cursor, limit, null))
        return merge(runs)
    }

    /** Display index (tabs expanded) of a UTF-16 index in [text]. */
    private fun displayIndexFor(
        text: String,
        textIndex: Int,
        tabWidth: Int,
    ): Int {
        var display = 0
        var index = 0
        val limit = textIndex.coerceIn(0, text.length)
        while (index < limit) {
            val codePoint = text.codePointAt(index)
            display += if (codePoint == TAB_CODE_POINT) tabWidth else Character.charCount(codePoint)
            index += Character.charCount(codePoint)
        }
        return display
    }

    /**
     * Moves a start boundary back over combining marks, so the base character stays
     * in the coloured run instead of being split from its accents.
     */
    private fun snapClusterStart(
        text: String,
        index: Int,
    ): Int {
        var result = index.coerceIn(0, text.length)
        while (result in 1 until text.length && isCombining(text.codePointAt(result))) {
            result = text.offsetByCodePoints(result, -1)
        }
        return result
    }

    /** Moves an end boundary forward over combining marks that follow it. */
    private fun snapClusterEnd(
        text: String,
        index: Int,
    ): Int {
        var result = index.coerceIn(0, text.length)
        while (result < text.length && isCombining(text.codePointAt(result))) {
            result += Character.charCount(text.codePointAt(result))
        }
        return result
    }

    private fun isCombining(codePoint: Int): Boolean =
        when (Character.getType(codePoint)) {
            Character.NON_SPACING_MARK.toInt(),
            Character.ENCLOSING_MARK.toInt(),
            Character.COMBINING_SPACING_MARK.toInt(),
            -> true
            else -> false
        }

    /** Merges adjacent runs of the same colour; never mutates its input. */
    private fun merge(runs: List<HighlightRun>): List<HighlightRun> {
        if (runs.size < 2) return runs
        val merged = ArrayList<HighlightRun>(runs.size)
        for (run in runs) {
            val last = merged.lastOrNull()
            if (last != null && last.kind == run.kind && last.endDisplay == run.startDisplay) {
                merged[merged.lastIndex] = last.copy(endDisplay = run.endDisplay)
            } else {
                merged.add(run)
            }
        }
        return merged
    }

    private const val TAB_CODE_POINT = '\t'.code
}
