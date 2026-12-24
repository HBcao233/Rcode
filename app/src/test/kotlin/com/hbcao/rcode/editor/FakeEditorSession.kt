package com.hbcao.rcode.editor

import com.hbcao.rcode.state.EditorViewSettings

/**
 * In-memory [EditorSessionApi] used by JVM unit tests.
 *
 * It mirrors the Rust session's byte-offset contract closely enough to exercise the
 * IME state machine: the caret is stored as a UTF-16 index internally, while every
 * public offset is a UTF-8 byte offset. The real Rust session is covered by
 * instrumented tests.
 */
class FakeEditorSession(
    initialText: String = "",
) : EditorSessionApi {
    private var document: String = initialText
    private var caret: Int = initialText.length

    /** Selection anchor as a UTF-16 index; the caret is the focus end. */
    private var selectionAnchor: Int = initialText.length
    private var documentVersion: Long = 1
    private var documentFormat: DocumentFormat = DocumentFormat.NEW_FILE

    private data class Snapshot(
        val text: String,
        val caret: Int,
        val anchor: Int = caret,
    )

    private val undoStack = ArrayDeque<Snapshot>()
    private val redoStack = ArrayDeque<Snapshot>()

    private var composing: Boolean = false
    private var compositionStart: Snapshot? = null

    // Test hook: lets open-error mapping be exercised without a Rust session.
    var openFailure: Exception? = null

    // Test hooks: highlighting scheduling without the Rust parser.

    /** Number of `refreshHighlight` calls; the controller tests assert coalescing. */
    var highlightRefreshCalls: Int = 0

    /** Overrides what `refreshHighlight` reports; `null` means "an empty complete pass". */
    var highlightResult: HighlightRefreshResult? = null

    // Test hooks: history budget and highlight lifecycle without Rust.

    /** Text bytes reported by [historyBytes]. */
    var historyBytesValue: Long = 0L

    /** Bytes of the newest group that [trimHistoryTo] always keeps (like Rust). */
    var newestHistoryGroupBytes: Long = 0L

    /** Calls to [cancelHighlight]; a tab switch must cancel the old session. */
    var cancelHighlightCalls: Int = 0

    /** Arguments of every [releaseHighlight] call, in order. */
    val releaseHighlightCalls: MutableList<Boolean> = mutableListOf()

    /** Calls to [close]; a closed session must never be called again. */
    var closeCalls: Int = 0

    /** Test hook: runs inside [close], so tests can record the order of a hand-over. */
    var onClose: (() -> Unit)? = null

    /** Language selected by the last [setLanguageHint]. */
    var languageHint: SyntaxLanguage? = null

    /** Spans returned by [viewport] when [highlightedVersion] matches. */
    var viewportSpans: List<HighlightSpanState> = emptyList()
    var viewportHighlightedVersion: Long = 0

    /** `(firstLine, maxLines)` of every [viewport] call, in order. */
    val viewportCalls: MutableList<Pair<Int, Int>> = mutableListOf()

    override fun text(): String = document

    // Test fake: the real decoding (BOM, newline detection, encoding errors) lives in
    // Rust. This mirrors the state changes of `open` only, so JVM tests can drive the
    // open -> edit -> undo flow; invalid input and format detection are covered by the
    // instrumented tests against the real FFI.
    override fun open(bytes: ByteArray): OpenedDocumentState {
        openFailure?.let { failure ->
            openFailure = null
            throw failure
        }
        document = bytes.toString(Charsets.UTF_8)
        caret = 0
        selectionAnchor = 0
        documentVersion += 1
        clearHistory()
        return OpenedDocumentState(
            version = documentVersion,
            lineCount = lineStarts().size,
            format = documentFormat,
            cursor = cursor(),
        )
    }

    override fun replaceDocument(bytes: ByteArray): OpenedDocumentState {
        val (text, format) = decodeDocumentBytes(bytes)
        documentFormat = format
        val newVersion = replaceRange(0, byteLength(), text)
        return OpenedDocumentState(
            version = newVersion,
            lineCount = lineCount(),
            format = documentFormat,
            cursor = cursor(),
        )
    }

    override fun format(): DocumentFormat = documentFormat

    // Test fake: mirrors the Rust codec closely enough for the IME tests. Production
    // encoding always goes through EditorSessionApi -> Rust.
    override fun encode(format: DocumentFormat): EncodedDocument {
        val newline =
            when (format.lineEnding) {
                LineEnding.LF -> "\n"
                LineEnding.CRLF -> "\r\n"
            }
        val body = document.replace("\n", newline).toByteArray()
        val bytes = if (format.bom) UTF8_BOM + body else body
        return EncodedDocument(version = documentVersion, bytes = bytes)
    }

    override fun version(): Long = documentVersion

    override fun lineCount(): Int = lineStarts().size

    override fun cursor(): EditorCursorState {
        val lineStart = lineStartIndex(caret)
        return EditorCursorState(
            byteOffset = Utf8Offsets.utf8Length(document.substring(0, caret)),
            line = lineOf(caret),
            columnBytes = Utf8Offsets.utf8Length(document.substring(lineStart, caret)),
        )
    }

    override fun cursorUtf16Offset(): Int = caret

    override fun selection(): EditorSelectionState = selectionState()

    override fun setSelection(
        anchorByte: Int,
        focusByte: Int,
    ): EditorSelectionState {
        // Mirrors Rust: clamp to the document and floor to a character boundary.
        selectionAnchor = Utf8Offsets.byteToUtf16Index(document, anchorByte)
        caret = Utf8Offsets.byteToUtf16Index(document, focusByte)
        return selectionState()
    }

    override fun selectWordAt(byteOffset: Int): EditorSelectionState {
        val at = Utf8Offsets.byteToUtf16Index(document, byteOffset)
        val range = wordRangeAt(at)
        if (range == null) {
            caret = at
            selectionAnchor = at
        } else {
            selectionAnchor = range.first
            caret = range.second
        }
        return selectionState()
    }

    override fun selectedText(maxBytes: Int): String {
        val state = selectionState()
        if (state.isEmpty || maxBytes <= 0) return ""
        val start = Utf8Offsets.byteToUtf16Index(document, state.startByte)
        val end = Utf8Offsets.byteToUtf16Index(document, state.endByte)
        // Walk forward until the encoded prefix would exceed `maxBytes`, never
        // splitting a surrogate pair (same contract as the Rust copy).
        var bytes = 0
        var index = start
        while (index < end) {
            val width = Utf8Offsets.utf8Length(document.codePointAt(index))
            if (bytes + width > maxBytes) break
            bytes += width
            index += Character.charCount(document.codePointAt(index))
        }
        return document.substring(start, index)
    }

    /** Mirrors the Rust word classes: word, space, other; `null` means whitespace. */
    private fun wordRangeAt(at: Int): Pair<Int, Int>? {
        if (document.isEmpty()) return null
        val anchor =
            if (at < document.length) {
                at
            } else {
                document.offsetByCodePoints(at, -1)
            }
        val characterClass = charClass(document.codePointAt(anchor))
        if (characterClass == CHAR_SPACE) return null
        var start = anchor
        while (start > 0) {
            val previous = document.offsetByCodePoints(start, -1)
            if (charClass(document.codePointAt(previous)) != characterClass) break
            start = previous
        }
        var end = anchor + Character.charCount(document.codePointAt(anchor))
        while (end < document.length) {
            val codePoint = document.codePointAt(end)
            if (charClass(codePoint) != characterClass) break
            end += Character.charCount(codePoint)
        }
        return start to end
    }

    private fun charClass(codePoint: Int): Int =
        when {
            Character.isWhitespace(codePoint) || Character.isSpaceChar(codePoint) -> CHAR_SPACE
            Character.isLetterOrDigit(codePoint) || codePoint == '_'.code || codePoint == '$'.code -> CHAR_WORD
            else -> CHAR_OTHER
        }

    private fun selectionState(): EditorSelectionState {
        val start = minOf(selectionAnchor, caret)
        val end = maxOf(selectionAnchor, caret)
        return EditorSelectionState(
            startByte = Utf8Offsets.utf8Length(document.substring(0, start)),
            endByte = Utf8Offsets.utf8Length(document.substring(0, end)),
        )
    }

    override fun insertText(text: String): Long {
        if (text.isEmpty()) return documentVersion
        val before = Snapshot(document, caret, selectionAnchor)
        recordEditStart()
        val start = minOf(selectionAnchor, caret)
        val end = maxOf(selectionAnchor, caret)
        document = document.substring(0, start) + text + document.substring(end)
        caret = start + text.length
        selectionAnchor = caret
        documentVersion += 1
        recordEditEnd(before)
        return documentVersion
    }

    override fun replaceRange(
        startByte: Int,
        endByte: Int,
        text: String,
    ): Long {
        val startIndex = Utf8Offsets.byteToUtf16Index(document, startByte)
        val endIndex = Utf8Offsets.byteToUtf16Index(document, endByte)
        if (startIndex == endIndex && text.isEmpty()) return documentVersion
        val before = Snapshot(document, caret, selectionAnchor)
        recordEditStart()
        val next = document.substring(0, startIndex) + text + document.substring(endIndex)
        val changed = next != document
        document = next
        caret = startIndex + text.length
        selectionAnchor = caret
        documentVersion += 1
        recordEditEnd(before, changed)
        return documentVersion
    }

    override fun deleteRange(
        startByte: Int,
        endByte: Int,
    ): Long = replaceRange(startByte, endByte, "")

    override fun deleteBackward(): Long {
        if (selectionAnchor != caret) {
            return deleteRange(selection().startByte, selection().endByte)
        }
        if (caret == 0) return documentVersion
        val before = Snapshot(document, caret, selectionAnchor)
        recordEditStart()
        val previous = document.offsetByCodePoints(caret, -1)
        document = document.substring(0, previous) + document.substring(caret)
        caret = previous
        selectionAnchor = previous
        documentVersion += 1
        recordEditEnd(before)
        return documentVersion
    }

    override fun deleteForward(): Long {
        if (selectionAnchor != caret) {
            return deleteRange(selection().startByte, selection().endByte)
        }
        if (caret >= document.length) return documentVersion
        val before = Snapshot(document, caret, selectionAnchor)
        recordEditStart()
        val next = document.offsetByCodePoints(caret, 1)
        document = document.substring(0, caret) + document.substring(next)
        selectionAnchor = caret
        documentVersion += 1
        recordEditEnd(before)
        return documentVersion
    }

    override fun undo(): Long? {
        endComposition()
        if (undoStack.isEmpty()) return null
        redoStack.addLast(Snapshot(document, caret, selectionAnchor))
        val snapshot = undoStack.removeLast()
        document = snapshot.text
        caret = snapshot.caret
        selectionAnchor = snapshot.anchor
        documentVersion += 1
        return documentVersion
    }

    override fun redo(): Long? {
        if (redoStack.isEmpty()) return null
        undoStack.addLast(Snapshot(document, caret, selectionAnchor))
        val snapshot = redoStack.removeLast()
        document = snapshot.text
        caret = snapshot.caret
        selectionAnchor = snapshot.anchor
        documentVersion += 1
        return documentVersion
    }

    override fun canUndo(): Boolean =
        undoStack.isNotEmpty() ||
            (composing && compositionStart?.let { it.text != document } == true)

    override fun canRedo(): Boolean = redoStack.isNotEmpty()

    override fun clearHistory() {
        undoStack.clear()
        redoStack.clear()
        composing = false
        compositionStart = null
    }

    override fun beginComposition() {
        if (composing) return
        composing = true
        compositionStart = Snapshot(document, caret)
    }

    override fun endComposition() {
        if (!composing) return
        composing = false
        val start = compositionStart
        compositionStart = null
        // A cancelled composition (or an identical commit) leaves no step.
        if (start != null && start.text != document) {
            undoStack.addLast(start)
        }
    }

    private fun recordEditStart() {
        redoStack.clear()
    }

    private fun recordEditEnd(
        before: Snapshot,
        changed: Boolean = true,
    ) {
        if (!changed) return
        if (composing) {
            // The group starts at the first edit, before composition began.
            if (compositionStart == null) compositionStart = before
        } else {
            undoStack.addLast(before)
        }
    }

    override fun moveCursor(byteOffset: Int): Int {
        caret = Utf8Offsets.byteToUtf16Index(document, byteOffset.coerceAtLeast(0))
        selectionAnchor = caret
        return cursor().byteOffset
    }

    override fun moveCursorHorizontal(deltaChars: Int): Int {
        var index = caret
        repeat(kotlin.math.abs(deltaChars)) {
            if (deltaChars > 0) {
                if (index < document.length) index = document.offsetByCodePoints(index, 1)
            } else if (index > 0) {
                index = document.offsetByCodePoints(index, -1)
            }
        }
        caret = index
        selectionAnchor = index
        return cursor().byteOffset
    }

    override fun moveCursorVertical(deltaLines: Int): Int {
        val starts = lineStarts()
        val line = lineOf(caret)
        val column = caret - starts[line]
        val target = (line + deltaLines).coerceIn(0, starts.lastIndex)
        val lineEnd = if (target + 1 < starts.size) starts[target + 1] - 1 else document.length
        caret = starts[target] + column.coerceAtMost(lineEnd - starts[target])
        selectionAnchor = caret
        return cursor().byteOffset
    }

    override fun lineEdgeOffset(
        byteOffset: Int,
        edge: LineEdge,
    ): Int {
        val index = Utf8Offsets.byteToUtf16Index(document, byteOffset)
        val start = lineStartIndex(index)
        val target =
            if (edge == LineEdge.Start) {
                start
            } else {
                val newline = document.indexOf('\n', start)
                if (newline < 0) document.length else newline
            }
        return Utf8Offsets.utf8Length(document.substring(0, target))
    }

    override fun byteLength(): Int = Utf8Offsets.utf8Length(document)

    override fun viewport(
        firstLine: Int,
        maxLines: Int,
    ): EditorViewportSnapshot {
        viewportCalls += firstLine to maxLines
        val starts = lineStarts()
        val first = firstLine.coerceIn(0, starts.lastIndex)
        val count = maxLines.coerceAtLeast(1).coerceAtMost(starts.size - first)
        val lines =
            (first until first + count).map { index ->
                val start = starts[index]
                val end = if (index + 1 < starts.size) starts[index + 1] - 1 else document.length
                EditorLineSlice(
                    index = index,
                    startByte = Utf8Offsets.utf8Length(document.substring(0, start)),
                    text = document.substring(start, end),
                    displayColumns = if (wrapColumns > 0) fakeDisplayColumns(document.substring(start, end), tabWidth) else 0,
                    visualRows =
                        if (wrapColumns <= 0) {
                            1
                        } else {
                            SoftWrap
                                .wrap(document.substring(start, end), wrapColumns, fakeMeasurer, tabWidth)
                                .size
                        },
                )
            }
        return EditorViewportSnapshot(
            version = documentVersion,
            lineCount = starts.size,
            firstLine = first,
            lines = lines,
            cursor = cursor(),
            selection = selectionState(),
            visualRowCount = visualRowCount(),
            firstVisualRow = visualRowOfLine(first),
            spans = if (viewportHighlightedVersion == documentVersion) viewportSpans else emptyList(),
            highlightedVersion = viewportHighlightedVersion,
        )
    }

    override fun contextBeforeCursor(maxUtf16Units: Int): String = utf16Suffix(document.substring(0, caret), maxUtf16Units)

    override fun contextAfterCursor(maxUtf16Units: Int): String = utf16Prefix(document.substring(caret), maxUtf16Units)

    private fun lineStarts(): List<Int> {
        val starts = mutableListOf(0)
        document.forEachIndexed { index, character ->
            if (character == '\n') starts.add(index + 1)
        }
        return starts
    }

    private fun lineOf(index: Int): Int = document.substring(0, index).count { it == '\n' }

    private fun lineStartIndex(index: Int): Int = document.lastIndexOf('\n', index - 1) + 1

    private fun utf16Suffix(
        text: String,
        maxUnits: Int,
    ): String {
        var units = 0
        var index = text.length
        while (index > 0) {
            val codePoint = text.codePointBefore(index)
            val width = Character.charCount(codePoint)
            if (units + width > maxUnits) break
            units += width
            index -= width
        }
        return text.substring(index)
    }

    private fun utf16Prefix(
        text: String,
        maxUnits: Int,
    ): String {
        var units = 0
        var index = 0
        while (index < text.length) {
            val codePoint = text.codePointAt(index)
            val width = Character.charCount(codePoint)
            if (units + width > maxUnits) break
            units += width
            index += width
        }
        return text.substring(0, index)
    }

    // region soft wrap

    /** Wrap width the fake index is built with; `0` means off, like the Rust session. */
    private var wrapColumns: Int = 0

    /** Tab width the fake index is built with; default matches Rust. */
    var tabWidth: Int = EditorViewSettings.DEFAULT_TAB_WIDTH
        private set

    /** Every width passed to [setTabWidth], in order. */
    val setTabWidthCalls: MutableList<Int> = mutableListOf()

    /**
     * When `true`, the next [setTabWidth] reports `complete = false` and installs
     * nothing, like a Rust rebuild that lost to typing.
     */
    var failNextTabWidth: Boolean = false

    override fun setWrapColumns(columnsPerRow: Int): WrapUpdateResult {
        wrapColumns = columnsPerRow.coerceAtLeast(0)
        return WrapUpdateResult(
            installedColumnsPerRow = wrapColumns,
            version = documentVersion,
            complete = true,
        )
    }

    override fun setTabWidth(tabWidth: Int): TabUpdateResult {
        val normalized = EditorViewSettings.normalizeTabWidth(tabWidth)
        setTabWidthCalls += normalized
        if (failNextTabWidth) {
            failNextTabWidth = false
            return TabUpdateResult(
                installedTabWidth = this.tabWidth,
                version = documentVersion,
                complete = false,
            )
        }
        this.tabWidth = normalized
        return TabUpdateResult(
            installedTabWidth = normalized,
            version = documentVersion,
            complete = true,
        )
    }

    /** Columns of [text] on the fake's grid: a tab is [tabWidth] columns, else one. */
    private fun fakeDisplayColumns(
        text: String,
        tabWidth: Int,
    ): Int {
        var columns = 0
        var index = 0
        while (index < text.length) {
            val codePoint = text.codePointAt(index)
            columns += if (codePoint == '\t'.code) tabWidth else 1
            index += Character.charCount(codePoint)
        }
        return columns
    }

    override fun visualRowCount(): Int = rowsPerLine().sum()

    // region syntax

    override fun setLanguageHint(fileName: String?): SyntaxLanguage? {
        languageHint = languageForTest(fileName)
        return languageHint
    }

    override fun refreshHighlight(): HighlightRefreshResult {
        highlightRefreshCalls += 1
        return highlightResult ?: HighlightRefreshResult(
            version = documentVersion,
            spanCount = 0,
            complete = true,
            fallbackFull = false,
            elapsedMillis = 0,
        )
    }

    override fun historyBytes(): Long = historyBytesValue

    override fun trimHistoryTo(maxBytes: Long): HistoryTrimResult {
        val before = historyBytesValue
        val remaining = minOf(before, maxBytes).coerceAtLeast(minOf(before, newestHistoryGroupBytes))
        historyBytesValue = remaining
        val groupsRemoved = if (remaining < before) 1 else 0
        return HistoryTrimResult(remainingBytes = remaining, groupsRemoved = groupsRemoved)
    }

    override fun cancelHighlight() {
        cancelHighlightCalls += 1
    }

    override fun releaseHighlight(keepSpanCache: Boolean) {
        releaseHighlightCalls += keepSpanCache
    }

    override fun close() {
        closeCalls += 1
        onClose?.invoke()
    }

    /** Extension mapping mirroring `Language::from_path` for the JVM tests only. */
    private fun languageForTest(fileName: String?): SyntaxLanguage? {
        if (fileName == null) return null
        val name = fileName.substringAfterLast('/')
        val dot = name.lastIndexOf('.')
        // No extension, a bare dot, or a dot-file (`.py`) has no language, like Rust.
        if (dot <= 0 || dot == name.lastIndex) return null
        return when (name.substring(dot + 1).lowercase()) {
            "kt", "kts" -> SyntaxLanguage.Kotlin
            "py", "pyi", "pyw" -> SyntaxLanguage.Python
            "rs" -> SyntaxLanguage.Rust
            "json" -> SyntaxLanguage.Json
            "md", "markdown" -> SyntaxLanguage.Markdown
            else -> null
        }
    }

    // endregion

    override fun visualRowOfLine(line: Int): Int {
        val rows = rowsPerLine()
        val clamped = line.coerceIn(0, rows.lastIndex)
        return rows.subList(0, clamped).sum()
    }

    override fun lineAtVisualRow(row: Int): VisualRowLocation {
        val rows = rowsPerLine()
        var remaining = row.coerceIn(0, (rows.sum() - 1).coerceAtLeast(0))
        for ((line, count) in rows.withIndex()) {
            if (remaining < count) return VisualRowLocation(documentVersion, line, remaining)
            remaining -= count
        }
        return VisualRowLocation(documentVersion, rows.lastIndex.coerceAtLeast(0), 0)
    }

    /** Visual rows of every line, measured with the fake's one-column-per-scalar model. */
    private fun rowsPerLine(): List<Int> {
        val starts = lineStarts()
        return starts.indices.map { index ->
            val text = lineText(index, starts)
            if (wrapColumns <= 0) 1 else SoftWrap.wrap(text, wrapColumns, fakeMeasurer, tabWidth).size
        }
    }

    private fun lineText(
        index: Int,
        starts: List<Int>,
    ): String {
        val start = starts[index]
        val end = if (index + 1 < starts.size) starts[index + 1] - 1 else document.length
        return document.substring(start, end)
    }

    private companion object {
        /** Simple column model for JVM tests: one column per scalar, space/punct break. */
        val fakeMeasurer =
            object : WrapMeasurer {
                override fun clusters(
                    text: String,
                    tabWidth: Int,
                ): List<WrapCluster> {
                    val result = ArrayList<WrapCluster>(text.length)
                    var index = 0
                    while (index < text.length) {
                        val units = Character.charCount(text.codePointAt(index))
                        val end = index + units
                        val codePoint = text.codePointAt(index)
                        result +=
                            WrapCluster(
                                index,
                                end,
                                if (codePoint == '\t'.code) tabWidth else 1,
                                codePoint == ' '.code || codePoint == ','.code,
                            )
                        index = end
                    }
                    return result
                }
            }

        val UTF8_BOM = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())

        const val CHAR_WORD = 0
        const val CHAR_SPACE = 1
        const val CHAR_OTHER = 2
    }
}
