package com.hbcao.rcode.bridge

import com.hbcao.rcode.editor.DocumentFormat
import com.hbcao.rcode.editor.DocumentOpenException
import com.hbcao.rcode.editor.EditorCursorState
import com.hbcao.rcode.editor.EditorLineSlice
import com.hbcao.rcode.editor.EditorSelectionState
import com.hbcao.rcode.editor.EditorSessionApi
import com.hbcao.rcode.editor.EditorViewportSnapshot
import com.hbcao.rcode.editor.EncodedDocument
import com.hbcao.rcode.editor.HighlightKind
import com.hbcao.rcode.editor.HighlightRefreshResult
import com.hbcao.rcode.editor.HighlightSpanState
import com.hbcao.rcode.editor.HistoryTrimResult
import com.hbcao.rcode.editor.LineEdge
import com.hbcao.rcode.editor.LineEnding
import com.hbcao.rcode.editor.OpenedDocumentState
import com.hbcao.rcode.editor.SyntaxLanguage
import com.hbcao.rcode.editor.TabUpdateResult
import com.hbcao.rcode.editor.UnsupportedEncodingKind
import com.hbcao.rcode.editor.VisualRowLocation
import com.hbcao.rcode.editor.WrapCheckpoint
import com.hbcao.rcode.editor.WrapUpdateResult
import com.hbcao.rcode.state.EditorViewSettings
import uniffi.rcode_ffi.EditorCursor
import uniffi.rcode_ffi.EditorException
import uniffi.rcode_ffi.EditorLine
import uniffi.rcode_ffi.EditorSelection
import uniffi.rcode_ffi.EditorSession
import uniffi.rcode_ffi.EditorViewport
import uniffi.rcode_ffi.OpenedDocument
import uniffi.rcode_ffi.DocumentFormat as NativeDocumentFormat
import uniffi.rcode_ffi.HighlightKind as NativeHighlightKind
import uniffi.rcode_ffi.HighlightRefresh as NativeHighlightRefresh
import uniffi.rcode_ffi.LineEdge as NativeLineEdge
import uniffi.rcode_ffi.LineEnding as NativeLineEnding
import uniffi.rcode_ffi.SyntaxLanguage as NativeSyntaxLanguage
import uniffi.rcode_ffi.TabUpdateResult as NativeTabUpdateResult
import uniffi.rcode_ffi.UnsupportedEncodingKind as NativeUnsupportedEncodingKind
import uniffi.rcode_ffi.VisualRowLocation as NativeVisualRowLocation
import uniffi.rcode_ffi.WrapCheckpoint as NativeWrapCheckpoint
import uniffi.rcode_ffi.WrapUpdateResult as NativeWrapUpdateResult

/**
 * Production [EditorSessionApi] backed by the UniFFI-generated Rust session.
 *
 * The mapping layer only converts unsigned FFI values to Kotlin `Int`/`Long` and
 * flattens generated records, so the rest of the app never depends on UniFFI types.
 * Offsets are documented as non-negative; callers always obtain them from the session.
 */
class UniffiEditorSession(
    private val native: EditorSession = EditorSession(),
) : EditorSessionApi {
    /** Format returned by [replaceDocument], since the native session format stays old. */
    private var formatOverride: DocumentFormat? = null

    override fun open(bytes: ByteArray): OpenedDocumentState =
        try {
            val opened = native.open(bytes).toState()
            formatOverride = null
            opened
        } catch (error: EditorException.NotUtf8) {
            throw DocumentOpenException.NotUtf8(offset = error.offset.toInt())
        } catch (error: EditorException.UnsupportedEncoding) {
            throw DocumentOpenException.UnsupportedEncoding(kind = error.kind.toState())
        }

    override fun replaceDocument(bytes: ByteArray): OpenedDocumentState {
        val scratch = EditorSession()
        val text: String
        val format: DocumentFormat
        try {
            val opened =
                try {
                    scratch.open(bytes)
                } catch (error: EditorException.NotUtf8) {
                    throw DocumentOpenException.NotUtf8(offset = error.offset.toInt())
                } catch (error: EditorException.UnsupportedEncoding) {
                    throw DocumentOpenException.UnsupportedEncoding(kind = error.kind.toState())
                }
            text = scratch.text()
            format = opened.format.toState()
        } finally {
            scratch.close()
        }
        val version = native.replaceRange(0u, native.byteLength(), text)
        formatOverride = format
        return OpenedDocumentState(
            version = version.toLong(),
            lineCount = native.lineCount().toInt(),
            format = format,
            cursor = native.cursor().toState(),
        )
    }

    override fun format(): DocumentFormat = formatOverride ?: native.format().toState()

    override fun text(): String = native.text()

    override fun encode(format: DocumentFormat): EncodedDocument {
        val encoded = native.encode(format.toNative())
        return EncodedDocument(version = encoded.version.toLong(), bytes = encoded.bytes)
    }

    override fun version(): Long = native.version().toLong()

    override fun lineCount(): Int = native.lineCount().toInt()

    override fun cursor(): EditorCursorState = native.cursor().toState()

    override fun cursorUtf16Offset(): Int = native.cursorUtf16Offset().toInt()

    override fun selection(): EditorSelectionState = native.selection().toState()

    override fun setSelection(
        anchorByte: Int,
        focusByte: Int,
    ): EditorSelectionState = native.setSelection(anchorByte.offset(), focusByte.offset()).toState()

    override fun selectWordAt(byteOffset: Int): EditorSelectionState = native.selectWordAt(byteOffset.offset()).toState()

    override fun selectedText(maxBytes: Int): String = native.selectedText(maxBytes.selectedBytes())

    override fun insertText(text: String): Long = native.insertText(text).toLong()

    override fun replaceRange(
        startByte: Int,
        endByte: Int,
        text: String,
    ): Long = native.replaceRange(startByte.offset(), endByte.offset(), text).toLong()

    override fun deleteRange(
        startByte: Int,
        endByte: Int,
    ): Long = native.deleteRange(startByte.offset(), endByte.offset()).toLong()

    override fun deleteBackward(): Long = native.deleteBackward().toLong()

    override fun deleteForward(): Long = native.deleteForward().toLong()

    override fun undo(): Long? = native.undo()?.toLong()

    override fun redo(): Long? = native.redo()?.toLong()

    override fun canUndo(): Boolean = native.canUndo()

    override fun canRedo(): Boolean = native.canRedo()

    override fun clearHistory() {
        native.clearHistory()
    }

    override fun beginComposition() {
        native.beginComposition()
    }

    override fun endComposition() {
        native.endComposition()
    }

    override fun moveCursor(byteOffset: Int): Int = native.moveCursor(byteOffset.offset()).toInt()

    override fun moveCursorHorizontal(deltaChars: Int): Int = native.moveCursorHorizontal(deltaChars).toInt()

    override fun moveCursorVertical(deltaLines: Int): Int = native.moveCursorVertical(deltaLines).toInt()

    override fun lineEdgeOffset(
        byteOffset: Int,
        edge: LineEdge,
    ): Int = native.lineEdgeOffset(byteOffset.offset(), edge.toNative()).toInt()

    override fun byteLength(): Int = native.byteLength().toInt()

    override fun viewport(
        firstLine: Int,
        maxLines: Int,
    ): EditorViewportSnapshot {
        val viewport =
            native.viewport(
                firstLine.coerceAtLeast(0).toUInt(),
                maxLines.coerceIn(1, MAX_VIEWPORT_LINES).toUInt(),
            )
        return viewport.toSnapshot()
    }

    override fun contextBeforeCursor(maxUtf16Units: Int): String = native.contextBeforeCursor(maxUtf16Units.contextUnits())

    override fun contextAfterCursor(maxUtf16Units: Int): String = native.contextAfterCursor(maxUtf16Units.contextUnits())

    override fun setWrapColumns(columnsPerRow: Int): WrapUpdateResult =
        native.setWrapColumns(columnsPerRow.coerceAtLeast(0).toUInt()).toState()

    override fun setTabWidth(tabWidth: Int): TabUpdateResult =
        native.setTabWidth(EditorViewSettings.normalizeTabWidth(tabWidth).toUInt()).toState()

    override fun visualRowOfLine(line: Int): Int = native.visualRowOfLine(line.coerceAtLeast(0).toUInt()).toInt()

    override fun lineAtVisualRow(row: Int): VisualRowLocation = native.lineAtVisualRow(row.coerceAtLeast(0).toUInt()).toState()

    override fun visualRowCount(): Int = native.visualRowCount().toInt()

    override fun setLanguageHint(fileName: String?): SyntaxLanguage? = native.setLanguageHint(fileName)?.toState()

    override fun refreshHighlight(): HighlightRefreshResult = native.refreshHighlight().toState()

    override fun historyBytes(): Long = native.historyBytes().toLong()

    override fun trimHistoryTo(maxBytes: Long): HistoryTrimResult {
        val trim = native.trimHistoryTo(maxBytes.coerceAtLeast(0L).toULong())
        return HistoryTrimResult(
            remainingBytes = trim.remainingBytes.toLong(),
            groupsRemoved = trim.groupsRemoved.toInt(),
        )
    }

    override fun cancelHighlight() {
        native.cancelHighlight()
    }

    override fun releaseHighlight(keepSpanCache: Boolean) {
        native.releaseHighlight(keepSpanCache)
    }

    override fun close() {
        native.close()
    }

    private fun LineEdge.toNative() =
        when (this) {
            LineEdge.Start -> NativeLineEdge.START
            LineEdge.End -> NativeLineEdge.END
        }

    private fun DocumentFormat.toNative() =
        NativeDocumentFormat(
            bom = bom,
            lineEnding =
                when (lineEnding) {
                    LineEnding.LF -> NativeLineEnding.LF
                    LineEnding.CRLF -> NativeLineEnding.CR_LF
                },
        )

    private fun NativeDocumentFormat.toState() =
        DocumentFormat(
            bom = bom,
            lineEnding =
                when (lineEnding) {
                    NativeLineEnding.LF -> LineEnding.LF
                    NativeLineEnding.CR_LF -> LineEnding.CRLF
                },
        )

    private fun NativeUnsupportedEncodingKind.toState() =
        when (this) {
            NativeUnsupportedEncodingKind.Utf16Le -> UnsupportedEncodingKind.Utf16Le
            NativeUnsupportedEncodingKind.Utf16Be -> UnsupportedEncodingKind.Utf16Be
            NativeUnsupportedEncodingKind.Utf32Le -> UnsupportedEncodingKind.Utf32Le
            NativeUnsupportedEncodingKind.Utf32Be -> UnsupportedEncodingKind.Utf32Be
            is NativeUnsupportedEncodingKind.Binary -> UnsupportedEncodingKind.Binary(nulOffset = nulOffset.toInt())
        }

    private fun OpenedDocument.toState() =
        OpenedDocumentState(
            version = version.toLong(),
            lineCount = lineCount.toInt(),
            format = format.toState(),
            cursor = cursor.toState(),
        )

    private fun EditorCursor.toState() =
        EditorCursorState(
            byteOffset = byteOffset.toInt(),
            line = line.toInt(),
            columnBytes = columnBytes.toInt(),
        )

    private fun EditorLine.toSlice() =
        EditorLineSlice(
            index = index.toInt(),
            startByte = startByte.toInt(),
            text = text,
            displayColumns = displayColumns.toInt(),
            visualRows = visualRows.toInt(),
            wrapCheckpoints = wrapCheckpoints.map { it.toState() },
        )

    private fun NativeWrapCheckpoint.toState() =
        WrapCheckpoint(
            segment = segment.toInt(),
            utf16Offset = utf16Offset.toInt(),
        )

    private fun NativeVisualRowLocation.toState() =
        VisualRowLocation(
            version = version.toLong(),
            line = line.toInt(),
            segment = segment.toInt(),
        )

    private fun NativeWrapUpdateResult.toState() =
        WrapUpdateResult(
            installedColumnsPerRow = installedColumnsPerRow.toInt(),
            version = version.toLong(),
            complete = complete,
        )

    private fun NativeTabUpdateResult.toState() =
        TabUpdateResult(
            installedTabWidth = installedTabWidth.toInt(),
            version = version.toLong(),
            complete = complete,
        )

    private fun NativeHighlightRefresh.toState() =
        HighlightRefreshResult(
            version = version.toLong(),
            spanCount = spanCount.toInt(),
            complete = complete,
            fallbackFull = fallbackFull,
            elapsedMillis = elapsedMillis.toInt(),
        )

    private fun NativeSyntaxLanguage.toState() =
        when (this) {
            NativeSyntaxLanguage.JSON -> SyntaxLanguage.Json
            NativeSyntaxLanguage.MARKDOWN -> SyntaxLanguage.Markdown
            NativeSyntaxLanguage.KOTLIN -> SyntaxLanguage.Kotlin
            NativeSyntaxLanguage.PYTHON -> SyntaxLanguage.Python
            NativeSyntaxLanguage.RUST -> SyntaxLanguage.Rust
        }

    private fun NativeHighlightKind.toState() =
        when (this) {
            NativeHighlightKind.KEYWORD -> HighlightKind.Keyword
            NativeHighlightKind.STRING -> HighlightKind.String
            NativeHighlightKind.NUMBER -> HighlightKind.Number
            NativeHighlightKind.COMMENT -> HighlightKind.Comment
            NativeHighlightKind.CONSTANT -> HighlightKind.Constant
            NativeHighlightKind.FUNCTION -> HighlightKind.Function
            NativeHighlightKind.TYPE -> HighlightKind.Type
            NativeHighlightKind.VARIABLE -> HighlightKind.Variable
            NativeHighlightKind.PROPERTY -> HighlightKind.Property
            NativeHighlightKind.OPERATOR -> HighlightKind.Operator
            NativeHighlightKind.PUNCTUATION -> HighlightKind.Punctuation
            NativeHighlightKind.TAG -> HighlightKind.Tag
            NativeHighlightKind.ATTRIBUTE -> HighlightKind.Attribute
            NativeHighlightKind.MARKUP_HEADING -> HighlightKind.MarkupHeading
            NativeHighlightKind.MARKUP_LINK -> HighlightKind.MarkupLink
            NativeHighlightKind.MARKUP_CODE -> HighlightKind.MarkupCode
            NativeHighlightKind.MARKUP_EMPHASIS -> HighlightKind.MarkupEmphasis
            NativeHighlightKind.OTHER -> HighlightKind.Other
        }

    private fun EditorSelection.toState() =
        EditorSelectionState(
            startByte = startByte.toInt(),
            endByte = endByte.toInt(),
        )

    private fun EditorViewport.toSnapshot() =
        EditorViewportSnapshot(
            version = version.toLong(),
            lineCount = lineCount.toInt(),
            firstLine = firstLine.toInt(),
            lines = lines.map { it.toSlice() },
            cursor = cursor.toState(),
            selection = selection.toState(),
            visualRowCount = visualRowCount.toInt(),
            firstVisualRow = firstVisualRow.toInt(),
            spans = spans.map { HighlightSpanState(it.startByte.toInt(), it.endByte.toInt(), it.kind.toState()) },
            highlightedVersion = highlightedVersion.toLong(),
            highlightTruncated = highlightTruncated,
        )

    private fun Int.offset(): UInt = coerceAtLeast(0).toUInt()

    // Bound the heap cost of a copy even if a caller passes a huge value.
    private fun Int.selectedBytes(): UInt = coerceIn(0, EditorSelectionState.MAX_SELECTED_TEXT_BYTES).toUInt()

    private fun Int.contextUnits(): UInt = coerceIn(0, MAX_CONTEXT_UNITS).toUInt()

    private companion object {
        // Matches the cap in the Rust session; a bad caller must not allocate without bound.
        const val MAX_VIEWPORT_LINES = 10_000

        // IMEs ask for small contexts; cap defensive requests.
        const val MAX_CONTEXT_UNITS = 65_536
    }
}
