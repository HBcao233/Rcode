package com.hbcao.rcode.editor

// Types the editor view internals pass between layout, drawing and hit testing.
// They are top-level declarations in the `editor` package so a collaborator
// can name them without depending on the view class.

/** Underline of the IME composing span, in content coordinates. */
internal class ComposingUnderline(
    val startX: Float,
    val endX: Float,
    val y: Float,
)

/**
 * One drawn row: a segment of a logical line.
 *
 * With soft wrap off a row is the whole logical line (`segment == 0`), so every
 * drawing and hit-testing path uses the same unit.
 *
 * @property row global visual row, used for `y` and for the number of the row.
 * @property lineIndex logical line this row belongs to.
 * @property segment zero-based wrapped segment inside that line.
 * @property startUtf16 segment start in the line text (UTF-16).
 * @property endUtf16 segment end in the line text (UTF-16).
 * @property startByte document byte offset of [startUtf16].
 * @property layout geometry of the segment text (display substitutions, caret offsets).
 * @property drawsLineBreak `true` when this row is the last visual row of a document
 *   line that has a following line, so the renderer may paint the `↵` marker there.
 */
internal class SegmentRow(
    val row: Int,
    val lineIndex: Int,
    val segment: Int,
    val startUtf16: Int,
    val endUtf16: Int,
    val startByte: Int,
    val layout: LaidOutLine,
    /** Colour runs of [layout.displayText], rebuilt when highlight spans arrive. */
    var runs: List<HighlightRun> = emptyList(),
    val drawsLineBreak: Boolean = false,
)
