package com.hbcao.rcode.editor

/**
 * Caret position in document coordinates. All offsets are UTF-8 bytes unless a name
 * says otherwise; [line] is zero-based.
 */
data class EditorCursorState(
    val byteOffset: Int,
    val line: Int,
    val columnBytes: Int,
)

/** One logical line without its trailing newline, plus its start offset in bytes. */
data class EditorLineSlice(
    val index: Int,
    val startByte: Int,
    val text: String,
    /**
     * Display columns of the whole line; `0` when
     * soft wrap is off.
     *
     * Counted on a display grid, not in characters: a configured tab width for `\t`
     * (1..8), East Asian Wide/Fullwidth scalar = 2, combining marks and format
     * characters = 0. A space is always one column, whatever the tab width is.
     */
    val displayColumns: Int = 0,
    /** Visual rows of the line after soft wrap; at least 1, and 1 with wrap off. */
    val visualRows: Int = 1,
    /** Resume points for a very long line; empty for normal lines. */
    val wrapCheckpoints: List<WrapCheckpoint> = emptyList(),
)

/** Where wrapping of a very long line may resume. */
data class WrapCheckpoint(
    /** Segment index the checkpoint starts at (a multiple of 64). */
    val segment: Int,
    /** UTF-16 offset of that segment's start inside the line. */
    val utf16Offset: Int,
)

/** Logical line and segment of one visual row. */
data class VisualRowLocation(
    /** Version of the text the answer was computed from. */
    val version: Long,
    /** Zero-based logical line. */
    val line: Int,
    /** Zero-based wrapped segment inside [line]. */
    val segment: Int,
)

/** Result of [EditorSessionApi.setWrapColumns]. */
data class WrapUpdateResult(
    /** `columnsPerRow` the document index is built with; `0` means off. */
    val installedColumnsPerRow: Int,
    /** Version of the text the index was built from. */
    val version: Long,
    /**
     * `false` when the text changed during every rebuild attempt: the old index is
     * still active and the caller should retry with the same value when idle.
     */
    val complete: Boolean,
)

/** Result of [EditorSessionApi.setTabWidth]. */
data class TabUpdateResult(
    /** Tab width the document index is built with; always 1..8. */
    val installedTabWidth: Int,
    /** Version of the text the index was built from. */
    val version: Long,
    /**
     * `false` when the text changed during every rebuild attempt: the old index is
     * still active and the caller should retry with the same value when idle.
     */
    val complete: Boolean,
)

/** Which end of a logical line [EditorSessionApi.lineEdgeOffset] returns. */
enum class LineEdge {
    /** Byte offset of the first character of the line (its start byte). */
    Start,

    /** Byte offset just past the last character, excluding the `\n` terminator. */
    End,
}

/**
 * Highlighting language selected from the document's file name.
 *
 * One-to-one with the Rust `SyntaxLanguage`. [EditorSessionApi.setLanguageHint] maps
 * the extension; a file with no known extension is plain text (`null`), not an
 * error.
 */
enum class SyntaxLanguage {
    Json,
    Markdown,
    Kotlin,
    Python,
    Rust,
}

/**
 * What a [HighlightSpanState] should be painted as.
 *
 * One-to-one with the frozen 18-value Rust `Category`.
 * `ui/theme/SyntaxColors` maps every variant to a colour with an exhaustive `when`,
 * so adding a variant here fails compilation until a colour exists.
 */
enum class HighlightKind {
    Keyword,
    String,
    Number,
    Comment,
    Constant,
    Function,
    Type,
    Variable,
    Property,
    Operator,
    Punctuation,
    Tag,
    Attribute,
    MarkupHeading,
    MarkupLink,
    MarkupCode,
    MarkupEmphasis,
    Other,
}

/**
 * One highlighted half-open range, in UTF-8 bytes from the document start.
 *
 * [EditorViewportSnapshot.spans] only contains spans of the returned lines, clipped
 * to their byte range and sorted by [startByte]; [startByte] is always lower than
 * [endByte].
 */
data class HighlightSpanState(
    val startByte: Int,
    val endByte: Int,
    val kind: HighlightKind,
)

/**
 * Result of [EditorSessionApi.refreshHighlight].
 *
 * Highlighting problems are degraded, not thrown: [complete] `false` means the text
 * (or the language) changed during the parse, so the result was discarded and the
 * caller should retry after the next edit. The document stays editable throughout.
 */
data class HighlightRefreshResult(
    /** Document version this pass started from. */
    val version: Long,
    /** Number of cached spans for the whole document, not just the window. */
    val spanCount: Int,
    /** `false` when the result was discarded because a newer version exists. */
    val complete: Boolean,
    /** `true` when a full re-highlight was needed after an error tree. */
    val fallbackFull: Boolean,
    /** Parse + query time in milliseconds (logs and benchmarks only). */
    val elapsedMillis: Int,
)

/**
 * Normalized selection in document coordinates, in UTF-8 bytes.
 *
 * [startByte] is never greater than [endByte]; equal endpoints ([isEmpty]) mean
 * there is no selection. The caret ([EditorViewportSnapshot.cursor]) is always the
 * focus end of the selection. Rust owns both the clamping and the character-boundary
 * snapping: Kotlin must use the value returned by the session instead of fixing
 * offsets itself.
 */
data class EditorSelectionState(
    val startByte: Int,
    val endByte: Int,
) {
    /** `true` when nothing is selected. */
    val isEmpty: Boolean get() = startByte == endByte

    /** Length of the selected range in UTF-8 bytes. */
    val byteCount: Int get() = endByte - startByte

    companion object {
        /** No selection at [byteOffset]. */
        fun collapsed(byteOffset: Int): EditorSelectionState = EditorSelectionState(byteOffset, byteOffset)

        /**
         * Upper bound for [EditorSessionApi.selectedText] and `getSelectedText`.
         *
         * A 10 MB selection must not be copied into the Java heap or the clipboard:
         * callers pass this value, detect truncation with [EditorSelectionState.byteCount],
         * and tell the user only the prefix was copied.
         */
        const val MAX_SELECTED_TEXT_BYTES: Int = 1 shl 20
    }
}

/** Visible lines, caret and selection for one document version, returned by a single FFI call. */
data class EditorViewportSnapshot(
    val version: Long,
    val lineCount: Int,
    val firstLine: Int,
    val lines: List<EditorLineSlice>,
    val cursor: EditorCursorState,
    val selection: EditorSelectionState,
    /**
     * Total visual rows after soft wrap; at least 1, and equal to
     * [lineCount] while soft wrap is off.
     */
    val visualRowCount: Int = lineCount,
    /** Global visual row of the first segment of [firstLine]. */
    val firstVisualRow: Int = firstLine,
    /**
     * Highlight spans of the returned lines only.
     *
     * UTF-8 bytes from the document start, clipped to the window covered by [lines],
     * sorted by [HighlightSpanState.startByte] and non-overlapping. Empty while no
     * highlight is cached for [version].
     */
    val spans: List<HighlightSpanState> = emptyList(),
    /**
     * Version the cached spans were computed (and then shifted) from.
     *
     * After an edit the spans of unaffected tokens are shifted by the edit and still
     * returned, so this value can be older than [version] until the background pass
     * catches up; the renderer keeps its colours meanwhile instead of flashing to
     * plain text. `0` means there are no spans for the current
     * document (plain text, or the document just opened).
     */
    val highlightedVersion: Long = 0,
    /** `true` when the window had more spans than the transfer limit. */
    val highlightTruncated: Boolean = false,
)

/** Result of [EditorSessionApi.trimHistoryTo]. */
data class HistoryTrimResult(
    /** Text bytes still held by the history after the trim. */
    val remainingBytes: Long,
    /** Number of closed undo/redo groups that were dropped (oldest first). */
    val groupsRemoved: Int,
)

/**
 * Thin, testable facade over the Rust editing session (`EditorSession` via UniFFI).
 *
 * Kotlin must never keep a full text copy as authoritative state: the UI only stores
 * the viewport snapshot for the current version. All offsets are UTF-8 bytes. The
 * Rust side stores the text in a rope (`rcode-buffer`).
 */
interface EditorSessionApi : AutoCloseable {
    /**
     * Replaces the current document with [bytes] decoded as UTF-8 text.
     *
     * Decoding happens in Rust (`rcode-fs::codec`): the BOM is stripped, `\r\n` is
     * normalized to `\n`, and the detected format is stored for [format]. This is
     * the only way to load a file; do not insert the text as an edit.
     *
     * Opening is not an undoable step: the undo/redo history is cleared, the caret
     * moves to offset 0, and the version increments exactly once (even when the
     * new text equals the old one). Callers must finish or cancel any IME
     * composition first (`EditorInputHandler`); the composition range becomes
     * invalid. On failure the document, format, caret, version and history are
     * unchanged.
     *
     * **Never call this on the main thread**: decoding 10 MB takes tens of
     * milliseconds (`architecture.md` §3.4). Use `Dispatchers.IO`/`Default`.
     *
     * @throws DocumentOpenException when the bytes are not UTF-8 text.
     */
    fun open(bytes: ByteArray): OpenedDocumentState

    /**
     * Replaces the whole document with [bytes] as **one undoable operation**, keeping
     * the existing undo/redo history and session identity.
     *
     * Unlike [open], this never clears history: the resulting
     * [OpenedDocumentState.version] names the edit that undo reverts back to the
     * previous text. Use this for an external-change reload or overwrite so the user
     * can undo it. The format is detected by the same codec rules as [open].
     *
     * On failure the document, format, caret, version and history are unchanged.
     * Must run off the main thread.
     *
     * @throws DocumentOpenException when the bytes are not UTF-8 text.
     */
    fun replaceDocument(bytes: ByteArray): OpenedDocumentState {
        val (text, format) = decodeDocumentBytes(bytes)
        val version = replaceRange(0, byteLength(), text)
        return OpenedDocumentState(
            version = version,
            lineCount = lineCount(),
            format = format,
            cursor = cursor(),
        )
    }

    /**
     * Format detected when the current document was opened (BOM + line ending).
     *
     * Pass this to [encode] when saving. A document that was never opened reports
     * [DocumentFormat.NEW_FILE].
     */
    fun format(): DocumentFormat

    /** Full document text. For tests and diagnostics only. */
    fun text(): String

    /**
     * Encodes the current text for saving with [format].
     *
     * The encoding happens in Rust (`rcode-fs::codec`), which owns BOM and newline
     * restoration (`architecture.md` §3.2). Kotlin must not call [text] and encode the
     * bytes itself: that would cache the full text as authoritative state (§3.1) and
     * duplicate the codec. Run this off the UI thread (§3.4); the returned
     * [EncodedDocument.version] identifies the text that was encoded.
     */
    fun encode(format: DocumentFormat): EncodedDocument

    /** Monotonic document version; changes on every text edit and on every [open]. */
    fun version(): Long

    /** Number of logical lines (always at least 1). */
    fun lineCount(): Int

    /** Current caret position. */
    fun cursor(): EditorCursorState

    /** Caret position in UTF-16 code units, the unit Android IME APIs use. */
    fun cursorUtf16Offset(): Int

    /**
     * Current selection, normalized to `startByte <= endByte` (UTF-8 bytes).
     *
     * Changing the selection does not change [version], so the line layout cache
     * stays valid while a handle drags: callers must redraw themselves
     * instead of waiting for an edit.
     */
    fun selection(): EditorSelectionState

    /**
     * Sets the selection from an anchor and a focus (both UTF-8 bytes) and returns
     * the value that took effect.
     *
     * The focus becomes the caret, so dragging past the anchor keeps the
     * direction. Offsets are clamped to the document and snapped to a character
     * boundary by Rust; the returned value is authoritative. Does not change the
     * version or the undo history.
     */
    fun setSelection(
        anchorByte: Int,
        focusByte: Int,
    ): EditorSelectionState

    /**
     * Selects the word containing [byteOffset] (UTF-8 bytes) and returns the result.
     *
     * On whitespace (including a line end) the selection is empty and only the
     * caret moves, so the caller can place the caret without opening a menu.
     * Does not change the version or the undo history.
     */
    fun selectWordAt(byteOffset: Int): EditorSelectionState

    /**
     * Up to [maxBytes] UTF-8 bytes of the selected text.
     *
     * The copy is truncated on a character boundary and may be shorter than the
     * selection; pass [EditorSelectionState.MAX_SELECTED_TEXT_BYTES] to bound the
     * heap cost and compare the length with the selection to detect truncation.
     * Returns an empty string when nothing is selected.
     */
    fun selectedText(maxBytes: Int): String

    /**
     * Inserts [text] at the caret. Returns the new version.
     *
     * An empty [text] is a no-op and returns the current version unchanged.
     */
    fun insertText(text: String): Long

    /**
     * Replaces the byte range `startByte until endByte` with [text]. Returns the new version.
     *
     * Replacing an empty range with an empty string is a no-op and returns the current
     * version unchanged.
     */
    fun replaceRange(
        startByte: Int,
        endByte: Int,
        text: String,
    ): Long

    /** Deletes the byte range `startByte until endByte`. Returns the new version. */
    fun deleteRange(
        startByte: Int,
        endByte: Int,
    ): Long

    /** Deletes the character before the caret. Returns the new version. */
    fun deleteBackward(): Long

    /** Deletes the character after the caret. Returns the new version. */
    fun deleteForward(): Long

    /**
     * Undoes one undo group. Returns the new version, or `null` when there is
     * nothing to undo (the version and caret do not change).
     *
     * After a successful undo the caret is at the position recorded before the
     * group's first edit.
     */
    fun undo(): Long?

    /**
     * Redoes one undo group. Returns the new version, or `null` when there is
     * nothing to redo. The caret ends up just past the redone text.
     */
    fun redo(): Long?

    /** `true` when [undo] would change the document. */
    fun canUndo(): Boolean

    /** `true` when [redo] would change the document. */
    fun canRedo(): Boolean

    /**
     * Clears the undo/redo history without changing the text.
     *
     * [open] already does this, so loading a file cannot become an undoable step.
     * Use this only when text is replaced by some other means.
     */
    fun clearHistory()

    /**
     * Starts an IME composition group. Edits until [endComposition] merge into one
     * undo step regardless of how slowly the user types.
     */
    fun beginComposition()

    /**
     * Ends the IME composition group. A composition that left the text unchanged
     * (cancelled input, or a commit that rewrote identical text) leaves no step.
     */
    fun endComposition()

    /** Moves the caret to [byteOffset] (clamped) and returns the resulting offset. */
    fun moveCursor(byteOffset: Int): Int

    /** Moves the caret by [deltaChars] Unicode scalar values and returns the offset. */
    fun moveCursorHorizontal(deltaChars: Int): Int

    /** Moves the caret by [deltaLines] and returns the offset. */
    fun moveCursorVertical(deltaLines: Int): Int

    /**
     * Byte offset of [LineEdge.Start] or [LineEdge.End] of the line containing
     * [byteOffset] (UTF-8 bytes).
     *
     * Rust clamps [byteOffset] to the document and floors it to a character
     * boundary; [LineEdge.End] excludes the `\n` terminator. Does not move the
     * caret and does not change the selection, version or undo history.
     */
    fun lineEdgeOffset(
        byteOffset: Int,
        edge: LineEdge,
    ): Int

    /**
     * Length of the document in UTF-8 bytes (BOM stripped, `\r\n` normalized to
     * `\n`).
     *
     * Hardware-keyboard `Ctrl+End` / `Ctrl+A` use it as the document edge without
     * copying the text to Kotlin.
     */
    fun byteLength(): Int

    /**
     * Returns up to [maxLines] lines starting at [firstLine], plus the caret, in one
     * call.
     *
     * This is the only bulk read API; do not call it once per line or per character
     * (`uniffi-bridge` skill). [firstLine] is clamped to the document, [maxLines] is
     * clamped to `1..=10000`, and each line's [EditorLineSlice.startByte] is a UTF-8
     * byte offset into the buffer. Line text excludes the terminator. [version],
     * [EditorViewportSnapshot.lines], the caret and
     * [EditorViewportSnapshot.selection] come from the same snapshot, so a renderer
     * can reuse its layout cache while the version is unchanged and paint the
     * selection without a second call.
     */
    fun viewport(
        firstLine: Int,
        maxLines: Int,
    ): EditorViewportSnapshot

    /** Up to [maxUtf16Units] UTF-16 code units of text before the caret. */
    fun contextBeforeCursor(maxUtf16Units: Int): String

    /** Up to [maxUtf16Units] UTF-16 code units of text after the caret. */
    fun contextAfterCursor(maxUtf16Units: Int): String

    /**
     * Sets the soft-wrap width of the document index and returns what was installed.
     *
     * `0` turns soft wrap off (one visual row per line, no text scanning); any other
     * value is the display-column width of one row and is clamped to at least 1.
     *
     * This is view state: the text, [version], the caret, the selection, the undo
     * history and `dirty` never change. It is idempotent. Rebuilding is
     * `O(document)` and must run **off the UI thread**; if the text or another visual
     * setting changed during all rebuild attempts, [WrapUpdateResult.complete] is
     * `false` and the caller retries later with the same value.
     */
    fun setWrapColumns(columnsPerRow: Int): WrapUpdateResult

    /**
     * Sets the tab display width of the document index and returns what was installed.
     *
     * [tabWidth] is clamped to 1..=8. It only changes how many columns an existing
     * `\t` occupies (a space always counts one column) and never rewrites text.
     *
     * This is view state: the text, [version], the caret, the selection, the undo
     * history and `dirty` never change. It is idempotent. With soft wrap off the index
     * holds no column data, so this is `O(1)`; with soft wrap on it rebuilds
     * `O(document)` and must run **off the UI thread**. If the text changed during all
     * rebuild attempts, [TabUpdateResult.complete] is `false` and the caller retries
     * later with the same value.
     */
    fun setTabWidth(tabWidth: Int): TabUpdateResult

    /** Visual row of the first segment of [line]; clamped to the document. */
    fun visualRowOfLine(line: Int): Int

    /** Logical line and segment displayed at [row]; [row] is clamped to the document. */
    fun lineAtVisualRow(row: Int): VisualRowLocation

    /** Total visual rows in the document; at least 1. */
    fun visualRowCount(): Int

    /**
     * Text bytes currently held by the undo/redo history.
     *
     * Same count as the Rust `History::byte_len`: removed plus inserted text of
     * every undo group, redo group and the open group. Read-only; it never changes
     * the text, version, caret, selection or format. The global undo budget sums
     * this value over all open tabs off the UI thread. The default returns `0` so a
     * fake session needs no history support.
     */
    fun historyBytes(): Long = 0L

    /**
     * Drops the oldest closed undo/redo groups until at most [maxBytes] text bytes
     * remain.
     *
     * The newest group and an open IME composition group are always kept, so the
     * result may still exceed [maxBytes]. Only the history changes: text, version,
     * caret, selection, `dirty` and format stay untouched. Call off the UI thread
     * and never concurrently with `open`/`encode`/save of the same session.
     */
    fun trimHistoryTo(maxBytes: Long): HistoryTrimResult = HistoryTrimResult(historyBytes(), 0)

    /**
     * Asks an in-flight [refreshHighlight] to stop without blocking.
     *
     * Only the pass that had already started is affected; the next call refreshes
     * normally. Safe to call from any thread. The default is a no-op.
     */
    fun cancelHighlight() = Unit

    /**
     * Drops the incremental syntax tree and optionally the span cache.
     *
     * With [keepSpanCache] `true` the cached spans survive and keep their
     * generation (small documents keep their colours across a tab switch); with
     * `false` the cache is invalidated and the next frame is plain text. Text,
     * version, caret, selection, history and format are untouched. Call from the
     * highlight worker after the cancelled pass returned, never while a refresh is
     * still running. The default is a no-op.
     */
    fun releaseHighlight(keepSpanCache: Boolean) = Unit

    /**
     * Selects the highlighting language from a file name.
     *
     * Only the extension is inspected; `null`, a name without an extension or an
     * unknown extension selects plain text (returned as `null`), which is not an
     * error. Stored on the Rust session; the text, version, caret, selection and undo
     * history are untouched. The default implementation reports plain text, so a fake
     * session does not have to support highlighting.
     *
     * @return the language that was selected.
     */
    fun setLanguageHint(fileName: String?): SyntaxLanguage? = null

    /**
     * Parses and highlights the document; **background threads only**.
     *
     * A call may take seconds on a large file. The default implementation reports a
     * completed pass with zero spans, so fake sessions stay usable.
     * `complete == false` means a newer version exists and the caller should retry;
     * highlight failures never throw.
     */
    fun refreshHighlight(): HighlightRefreshResult =
        HighlightRefreshResult(
            version = version(),
            spanCount = 0,
            complete = true,
            fallbackFull = false,
            elapsedMillis = 0,
        )

    override fun close() = Unit
}
