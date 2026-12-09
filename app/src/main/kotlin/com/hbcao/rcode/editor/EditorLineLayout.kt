package com.hbcao.rcode.editor

import android.graphics.Paint
import com.hbcao.rcode.state.EditorViewSettings
import kotlin.math.abs

/**
 * Font metrics that make two line layouts incompatible (T-0014, `editor-rendering` skill).
 *
 * The layout cache key includes this value, so changing the typeface, size or line height
 * can never reuse geometry measured with the old font. It stays a plain data class on
 * purpose: the layout layer and its JVM tests must not depend on `android.graphics`.
 *
 * @property typefaceId identity of the typeface in use; M1 never changes it.
 * @property textSizePx text size in pixels (not sp).
 * @property lineHeightPx baseline-to-baseline distance in pixels.
 */
internal data class FontConfig(
    val typefaceId: Int,
    val textSizePx: Float,
    val lineHeightPx: Float,
)

/**
 * Advance widths of one text range, injected so [LineLayoutBuilder] is testable on the JVM.
 *
 * Implementations must fill `out[0 until end - start]` with the advance of every UTF-16
 * unit; a surrogate pair may put its whole advance on the first unit and `0` on the
 * second. Shaping (kerning, ligatures) is out of scope for M1: advances are measured per
 * code point, like `Paint.getTextWidths` does.
 */
internal interface LineMeasurer {
    fun advances(
        text: CharSequence,
        start: Int,
        end: Int,
        out: FloatArray,
    )
}

/** Production [LineMeasurer] backed by the editor's [Paint]. */
internal class PaintLineMeasurer(
    private val paint: Paint,
) : LineMeasurer {
    override fun advances(
        text: CharSequence,
        start: Int,
        end: Int,
        out: FloatArray,
    ) {
        if (end <= start) return
        paint.getTextWidths(text, start, end, out)
    }
}

/**
 * Geometry of one line for one document version, independent of `Canvas` (T-0014).
 *
 * @property index zero-based line number in the document.
 * @property startByte UTF-8 byte offset of the line start in the buffer.
 * @property text the line as returned by `viewport`, without terminator and tabs expanded.
 * @property displayText what is drawn: [text] with each `\t` replaced by [tabWidth]
 *   spaces; a new string only when the line has tabs or was truncated to the
 *   visible window.
 * @property xOffsets x (px, from the line start) of every UTF-16 boundary of
 *   [displayText]; size is `displayText.length + 1`. Valid code point boundaries are the
 *   ones a caret or selection can use.
 * @property width measured width of [displayText] in px; at least the requested window
 *   width when [truncated].
 * @property truncated `true` when layout stopped at the visible window, so [displayText]
 *   is only the measured prefix of [text].
 * @property hasTabs `true` when [text] contains tabs, so text indices and display
 *   indices differ.
 * @property tabWidth display width the `\t` replacements use (ADR-0007).
 */
internal class LaidOutLine(
    val index: Int,
    val startByte: Int,
    val text: String,
    val displayText: String,
    val xOffsets: FloatArray,
    val width: Float,
    val truncated: Boolean,
    val hasTabs: Boolean,
    val tabWidth: Int = EditorViewSettings.DEFAULT_TAB_WIDTH,
) {
    /**
     * x offset in px for the [textIndex]-th UTF-16 unit of [text] (clamped).
     *
     * The caller maps a UTF-8 byte offset to a UTF-16 index first
     * ([Utf8Offsets.byteToUtf16Index]); this method only expands tabs and looks the value
     * up. A caret past the measured window (truncated line) clamps to [width].
     */
    fun xForTextIndex(textIndex: Int): Float {
        if (textIndex <= 0) return 0f
        val displayIndex = if (hasTabs) displayIndexFor(textIndex) else textIndex
        return xOffsets[displayIndex.coerceIn(0, xOffsets.lastIndex)]
    }

    /**
     * UTF-16 index in [text] nearest to [x] (px from the line start; T-0015).
     *
     * Only caret boundaries are candidates: never an index inside a surrogate pair and
     * never a position inside an expanded tab. Ties prefer the earlier index, matching
     * the midpoint rule used by tap-to-caret. For a [truncated] line only the measured
     * prefix is considered, so callers that need the rest must lay the line out with a
     * wider window first (Q-T15-4).
     */
    fun textIndexForX(x: Float): Int {
        val measuredUnits = xOffsets.size - 1
        if (measuredUnits <= 0 || text.isEmpty()) return 0
        var displayIndex = 0
        var textIndex = 0
        var bestIndex = 0
        var bestDistance = Float.MAX_VALUE
        while (true) {
            val boundaryX = xOffsets[displayIndex.coerceIn(0, xOffsets.lastIndex)]
            val distance = abs(boundaryX - x)
            if (distance < bestDistance) {
                bestDistance = distance
                bestIndex = textIndex
            }
            if (textIndex >= text.length) break
            val codePoint = text.codePointAt(textIndex)
            val units = Character.charCount(codePoint)
            val displayStep = if (codePoint == TAB_CODE_POINT) tabWidth else units
            if (displayIndex + displayStep > measuredUnits) break
            displayIndex += displayStep
            textIndex += units
        }
        return bestIndex
    }

    private fun displayIndexFor(textIndex: Int): Int {
        var display = 0
        var index = 0
        val limit = minOf(textIndex, text.length)
        while (index < limit) {
            display += if (text[index] == '\t') tabWidth else 1
            index++
        }
        // Indices past the end (only possible for stale callers) stay at the end.
        return display + maxOf(0, textIndex - text.length)
    }

    companion object {
        /** `\t` as a code point, compared per code point during hit testing. */
        private const val TAB_CODE_POINT = '\t'.code

        /** Layout of an empty line; shared because it is immutable. */
        val EMPTY =
            LaidOutLine(
                index = 0,
                startByte = 0,
                text = "",
                displayText = "",
                xOffsets = FloatArray(1),
                width = 0f,
                truncated = false,
                hasTabs = false,
            )

        /** Empty line with the real index/offset of [line]. */
        fun empty(
            line: EditorLineSlice,
            tabWidth: Int = EditorViewSettings.DEFAULT_TAB_WIDTH,
        ): LaidOutLine =
            if (line.text.isEmpty()) {
                LaidOutLine(
                    index = line.index,
                    startByte = line.startByte,
                    text = "",
                    displayText = "",
                    xOffsets = FloatArray(1),
                    width = 0f,
                    truncated = false,
                    hasTabs = false,
                    tabWidth = EditorViewSettings.normalizeTabWidth(tabWidth),
                )
            } else {
                throw IllegalArgumentException("line ${line.index} is not empty")
            }
    }
}

/**
 * Turns one [EditorLineSlice] into a [LaidOutLine] (T-0014).
 *
 * Layout stops once the measured width passes [layout]'s `maxWidthPx` window, so the cost
 * of a very long line depends on the visible width instead of the line length (V6,
 * Q-T14-5). Tabs are expanded to [tabWidth] spaces (ADR-0007); every UTF-16 boundary
 * gets an x offset so the caret and selection never re-measure the line from the start.
 *
 * The measurer is injected: production uses [PaintLineMeasurer] (one
 * `Paint.getTextWidths` call per [MEASURE_CHUNK] units), JVM tests use a fixed-width fake.
 */
internal class LineLayoutBuilder(
    private val measurer: LineMeasurer,
) {
    private var tabAdvances: FloatArray? = null
    private var tabAdvancesWidth: Int = -1

    /**
     * Lays [line] out, measuring at most the text that fits in `maxWidthPx`.
     *
     * @param maxWidthPx visible width plus a small margin; `<= 0` still measures one
     *   code point so the line is not empty.
     * @param tabWidth display columns per `\t`, clamped to 1..8 (ADR-0007).
     */
    fun layout(
        line: EditorLineSlice,
        maxWidthPx: Float,
        tabWidth: Int = EditorViewSettings.DEFAULT_TAB_WIDTH,
    ): LaidOutLine {
        val tabWidth = EditorViewSettings.normalizeTabWidth(tabWidth)
        val text = line.text
        if (text.isEmpty()) return LaidOutLine.empty(line, tabWidth)

        val limit = maxWidthPx.coerceAtLeast(0f)
        val offsets = FloatList(text.length + 1)
        offsets.add(0f)
        val advances = FloatArray(MEASURE_CHUNK)
        var display: StringBuilder? = null
        var chunkStart = 0
        var chunkEnd = 0
        var x = 0f
        var truncated = false
        var truncatedAt = text.length
        var hasTabs = false
        var index = 0

        while (index < text.length) {
            val codePoint = Character.codePointAt(text, index)
            val units = Character.charCount(codePoint)
            if (index < chunkStart || index + units > chunkEnd) {
                chunkStart = index
                chunkEnd = minOf(text.length, index + MEASURE_CHUNK)
                measurer.advances(text, chunkStart, chunkEnd, advances)
            }
            if (codePoint == TAB_CODE_POINT) {
                hasTabs = true
                display = appendPrefix(display, text, index, tabWidth).append(tabSpaces(tabWidth))
                val tab = tabAdvances(tabWidth)
                for (space in 0 until tabWidth) {
                    x += tab[space]
                    offsets.add(x)
                }
            } else {
                if (display != null) display.append(text, index, index + units)
                val first = advances[index - chunkStart]
                x += first
                offsets.add(x)
                if (units == 2) {
                    // Surrogate pair: record the (unusable) boundary between the units
                    // so xOffsets stays aligned with displayText indices.
                    x += advances[index - chunkStart + 1]
                    offsets.add(x)
                }
            }
            index += units
            if (x > limit && index < text.length) {
                truncated = true
                truncatedAt = index
                break
            }
        }

        val displayText =
            when {
                display != null -> display.toString()
                truncated -> text.substring(0, truncatedAt)
                else -> text
            }
        return LaidOutLine(
            index = line.index,
            startByte = line.startByte,
            text = text,
            displayText = displayText,
            xOffsets = offsets.toArray(),
            width = x,
            truncated = truncated,
            hasTabs = hasTabs,
            tabWidth = tabWidth,
        )
    }

    /** Spaces a tab expands to for [tabWidth]; one shared string per supported width. */
    private fun tabSpaces(tabWidth: Int): String = TAB_STRINGS_BY_WIDTH[tabWidth - MIN_TAB_WIDTH]

    /** Advances of the [tabWidth] spaces a tab expands to; measured once per width. */
    private fun tabAdvances(tabWidth: Int): FloatArray {
        tabAdvances?.let { cached ->
            if (tabAdvancesWidth == tabWidth) return cached
        }
        return FloatArray(tabWidth).also { tabs ->
            measurer.advances(tabSpaces(tabWidth), 0, tabWidth, tabs)
            tabAdvances = tabs
            tabAdvancesWidth = tabWidth
        }
    }

    private fun appendPrefix(
        display: StringBuilder?,
        text: String,
        end: Int,
        tabWidth: Int,
    ): StringBuilder = display ?: StringBuilder(end + tabWidth).append(text, 0, end)

    private class FloatList(
        initialCapacity: Int,
    ) {
        private var values = FloatArray(initialCapacity.coerceAtLeast(2))
        private var size = 0

        fun add(value: Float) {
            if (size == values.size) values = values.copyOf(size * 2)
            values[size++] = value
        }

        fun toArray(): FloatArray = values.copyOf(size)
    }

    internal companion object {
        /** Units measured per `getTextWidths` call: large enough to keep JNI overhead low. */
        internal const val MEASURE_CHUNK = 256

        private const val TAB_CODE_POINT = '\t'.code

        private const val MIN_TAB_WIDTH = EditorViewSettings.MIN_TAB_WIDTH
        private const val MAX_TAB_WIDTH = EditorViewSettings.MAX_TAB_WIDTH

        /** One immutable spaces string per supported tab width (index = width - 1). */
        private val TAB_STRINGS_BY_WIDTH =
            Array(MAX_TAB_WIDTH - MIN_TAB_WIDTH + 1) { index -> " ".repeat(MIN_TAB_WIDTH + index) }
    }
}

/**
 * Per-document, per-version line layout cache (T-0014, `editor-rendering` skill).
 *
 * Key: `(documentId, version, lineIndex, fontConfig)`. Entries are never reused across
 * document versions — a miss lays the line out again — and the map evicts the least
 * recently used entry past [capacity] (`editor-rendering` Q-T14-1).
 *
 * `maxWidthPx` is **not** part of the key: the editor width is fixed between size
 * changes, and the horizontal layout window only grows in 512 px buckets while the user
 * scrolls right (T-0015). `EditorView` drops the whole cache when that window bucket or
 * the view width changes, so an entry can never be reused with a narrower window.
 *
 * @property capacity maximum number of cached lines; `max(3 × visible rows, [MIN_ENTRIES])`
 *   in production, so one screen plus both prefetch screens survive a scroll. It only
 *   ever grows ([ensureCapacity]): a height change (IME opening) keeps the entries.
 */
internal class EditorLineLayoutCache(
    private val builder: LineLayoutBuilder,
    capacity: Int = MIN_ENTRIES,
) {
    private data class Key(
        val documentId: Long,
        val version: Long,
        val fontConfig: FontConfig,
        val lineIndex: Int,
        val tabWidth: Int,
    )

    var capacity: Int = capacity.coerceAtLeast(1)
        private set

    private val entries =
        object : LinkedHashMap<Key, LaidOutLine>(this.capacity, LOAD_FACTOR, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Key, LaidOutLine>): Boolean = size > capacity
        }

    /** Number of cached lines; the JVM tests assert hits and eviction with it. */
    val size: Int get() = entries.size

    /**
     * Raises the entry limit to [entries] without dropping anything; a smaller value is
     * ignored, so a view that got shorter (keyboard opened) keeps its layouts.
     */
    fun ensureCapacity(entries: Int) {
        if (entries > capacity) capacity = entries
    }

    /**
     * Returns the layout of [line] for the given document state, laying it out on a miss.
     */
    fun layoutFor(
        documentId: Long,
        version: Long,
        fontConfig: FontConfig,
        line: EditorLineSlice,
        maxWidthPx: Float,
        tabWidth: Int = EditorViewSettings.DEFAULT_TAB_WIDTH,
    ): LaidOutLine {
        val width = EditorViewSettings.normalizeTabWidth(tabWidth)
        val key = Key(documentId, version, fontConfig, line.index, width)
        entries[key]?.let { return it }
        val layout = builder.layout(line, maxWidthPx, width)
        entries[key] = layout
        return layout
    }

    /** Drops every entry; called when the document, the font or the view width changes. */
    fun invalidateAll() {
        entries.clear()
    }

    companion object {
        /** Lower bound for the cache size (`editor-rendering` recommendation). */
        const val MIN_ENTRIES = 256

        private const val LOAD_FACTOR = 0.75f

        /** Entries kept for a view showing [visibleRows] rows: the viewport plus both prefetch screens. */
        fun capacityFor(visibleRows: Int): Int = maxOf(visibleRows * 3, MIN_ENTRIES)
    }
}
