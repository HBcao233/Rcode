package com.hbcao.rcode.editor

/**
 * Pre-generated line-number strings for the rows on screen (T-0021, U10).
 *
 * `EditorView.onDraw` must not allocate per frame, so the labels are built off the
 * draw path and only rebuilt when something they depend on changes: the first visible
 * line, the number of drawn rows, the document version or the text size. Scrolling
 * inside the same first line (a fling that has not crossed a row yet) reuses them.
 *
 * Line numbers are one-based; the row at document line `n` shows `n + 1`.
 */
internal class LineNumberLabels {
    private data class Key(
        val firstLine: Int,
        val count: Int,
        val version: Long,
        val textSizePx: Float,
    )

    private var key: Key? = null
    private var values: List<String> = emptyList()
    private var baseLine: Int = 0

    /** Number of cached labels; 0 until [refresh] generated a range. */
    val size: Int get() = values.size

    /** `true` when the last [refresh] call rebuilt the strings; read by the tests. */
    var regenerated: Boolean = false
        private set

    /**
     * Rebuilds labels for [firstLine] until `firstLine + count` when the key changed.
     *
     * @param totalLines document line count; labels past it are not generated.
     * @return `true` when the strings were rebuilt.
     */
    fun refresh(
        firstLine: Int,
        count: Int,
        version: Long,
        textSizePx: Float,
        totalLines: Int,
    ): Boolean {
        val requested = Key(firstLine = firstLine, count = count, version = version, textSizePx = textSizePx)
        if (requested == key) {
            regenerated = false
            return false
        }
        key = requested
        baseLine = firstLine
        val endExclusive = (firstLine + count).coerceAtMost(totalLines)
        val labels = ArrayList<String>((endExclusive - firstLine).coerceAtLeast(0))
        for (line in firstLine until endExclusive) {
            labels += (line + 1).toString()
        }
        values = labels
        regenerated = true
        return true
    }

    /**
     * Label of document line [lineIndex], or `null` when it is outside the generated
     * range (a prefetch row, or a refresh that has not happened yet).
     */
    fun labelAt(lineIndex: Int): String? = values.getOrNull(lineIndex - baseLine)

    /** Drops the cached range; called when another document is opened. */
    fun clear() {
        key = null
        values = emptyList()
        baseLine = 0
        regenerated = false
    }
}
