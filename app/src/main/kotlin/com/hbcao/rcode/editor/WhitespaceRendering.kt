package com.hbcao.rcode.editor

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Character classes the editor distinguishes for display-only substitutions.
 */
internal enum class WhitespaceClass {
    NORMAL,
    SPACE,
    TAB,
    C0_CONTROL,
    DEL,
    C1_CONTROL,
    INVISIBLE_FORMAT,
    REPLACEMENT,
    LONE_SURROGATE,
    NONCHARACTER,
}

/** Draw layers of one frame, bottom to top. */
internal enum class WhitespaceDrawLayer {
    TRAILING_SPACE_BACKGROUND,
    TEXT,
    WHITESPACE_MARKS,
    SPECIAL_CHARACTERS,
    LINE_BREAK_MARK,
}

/**
 * Per-line display markers computed once while a line is laid out.
 *
 * Indices address [LaidOutLine.displayText] (UTF-16 units). [trailingStart] and
 * [trailingEnd] are the display range of the line's trailing U+0020/U+0009 run, or
 * `-1` / `-1` when the line has none inside the measured prefix.
 */
internal class WhitespaceMarks(
    val spaces: IntArray,
    val tabs: IntArray,
    val specials: IntArray,
    val trailingStart: Int,
    val trailingEnd: Int,
) {
    companion object {
        val EMPTY = WhitespaceMarks(IntArray(0), IntArray(0), IntArray(0), -1, -1)
    }
}

/**
 * Pure character classification, width and marker-model helpers of whitespace rendering.
 *
 * Display substitutions never change `text`, its UTF-8 byte offsets, selection, copy or
 * highlight span boundaries; they only produce [LaidOutLine.displayText] and the
 * geometry in [WhitespaceMarks].
 */
internal object WhitespaceRendering {
    const val SPACE_MARKER = "\u00B7"
    const val TAB_MARKER = "\u2192"
    const val LINE_BREAK_MARKER = "\u21B5"
    const val SPECIAL_MARKER = "\u2022"

    /** Replacement glyph for an unpaired surrogate. */
    const val REPLACEMENT_CHAR = '\uFFFD'

    /** U+00A0 NO-BREAK SPACE is marked like U+0020. */
    private const val NO_BREAK_SPACE = 0x00A0

    /** Upper bound of the control-picture block (U+2400 + C0 code). */
    private const val CONTROL_PICTURE_BASE = 0x2400

    /** U+2421 SYMBOL FOR DELETE. */
    private const val DELETE_PICTURE = 0x2421

    /** Minimum width of an invalid character in cells. */
    private const val MIN_INVALID_WIDTH_CELLS = 0.25f

    /** A measured width this close to an integer number of cells rounds to it. */
    private const val INTEGER_GRID_TOLERANCE = 0.25f

    /** Drawing order from the bottom layer to the top layer. */
    val DRAW_ORDER: List<WhitespaceDrawLayer> =
        listOf(
            WhitespaceDrawLayer.TRAILING_SPACE_BACKGROUND,
            WhitespaceDrawLayer.TEXT,
            WhitespaceDrawLayer.WHITESPACE_MARKS,
            WhitespaceDrawLayer.SPECIAL_CHARACTERS,
            WhitespaceDrawLayer.LINE_BREAK_MARK,
        )

    /** Classifies one code point; a surrogate value passed alone is a lone surrogate. */
    fun classifyCodePoint(codePoint: Int): WhitespaceClass =
        when {
            codePoint == '\t'.code -> WhitespaceClass.TAB
            codePoint == ' '.code || codePoint == NO_BREAK_SPACE -> WhitespaceClass.SPACE
            codePoint in 0x00..0x1F -> WhitespaceClass.C0_CONTROL
            codePoint == 0x7F -> WhitespaceClass.DEL
            codePoint in 0x80..0x9F -> WhitespaceClass.C1_CONTROL
            isInvisibleFormat(codePoint) -> WhitespaceClass.INVISIBLE_FORMAT
            codePoint == 0xFFFD -> WhitespaceClass.REPLACEMENT
            codePoint in 0xD800..0xDFFF -> WhitespaceClass.LONE_SURROGATE
            isNoncharacter(codePoint) -> WhitespaceClass.NONCHARACTER
            else -> WhitespaceClass.NORMAL
        }

    /** Invisible format code points always drawn as the red bullet. */
    fun isInvisibleFormat(codePoint: Int): Boolean =
        when {
            codePoint in 0x80..0x9F -> true
            codePoint == 0x00AD -> true
            codePoint == 0x061C -> true
            codePoint == 0x200B -> true
            codePoint == 0x200E || codePoint == 0x200F -> true
            codePoint == 0x2028 || codePoint == 0x2029 -> true
            codePoint == 0x202D || codePoint == 0x202E -> true
            codePoint == 0x2066 || codePoint == 0x2067 || codePoint == 0x2069 -> true
            codePoint == 0xFEFF -> true
            codePoint in 0xFFF9..0xFFFC -> true
            else -> false
        }

    /** Unicode noncharacters (FDD0..FDEF and xxFFFE/xxFFFF in every plane). */
    fun isNoncharacter(codePoint: Int): Boolean {
        if (codePoint < 0 || codePoint > 0x10FFFF) return false
        if (codePoint in 0xFDD0..0xFDEF) return true
        return (codePoint and 0xFFFF) == 0xFFFE || (codePoint and 0xFFFF) == 0xFFFF
    }

    /**
     * Replacement character appended to `displayText`, or `null` when the original
     * characters stay in the display text.
     */
    fun replacementFor(
        category: WhitespaceClass,
        codePoint: Int,
    ): Char? =
        when (category) {
            WhitespaceClass.C0_CONTROL -> (CONTROL_PICTURE_BASE + codePoint).toChar()
            WhitespaceClass.DEL -> DELETE_PICTURE.toChar()
            WhitespaceClass.C1_CONTROL,
            WhitespaceClass.INVISIBLE_FORMAT,
            -> SPECIAL_MARKER[0]

            WhitespaceClass.LONE_SURROGATE -> REPLACEMENT_CHAR
            else -> null
        }

    /** `true` when this character is always drawn as a red bullet. */
    fun isSpecialMarker(category: WhitespaceClass): Boolean =
        category == WhitespaceClass.C1_CONTROL || category == WhitespaceClass.INVISIBLE_FORMAT

    /**
     * Width of U+FFFD or a noncharacter: round to the nearest cell count when the
     * measured width is within a quarter cell of it, otherwise keep the measured width
     * with a minimum of a quarter cell.
     */
    fun fallbackWidth(
        measured: Float,
        cellWidth: Float,
    ): Float {
        if (cellWidth <= 0f) return measured.coerceAtLeast(0f)
        val cells = measured / cellWidth
        val rounded = cells.roundToInt()
        return if (rounded >= 1 && abs(cells - rounded) <= INTEGER_GRID_TOLERANCE) {
            rounded * cellWidth
        } else {
            maxOf(measured, MIN_INVALID_WIDTH_CELLS * cellWidth)
        }
    }

    /** UTF-16 start of the trailing U+0020/U+0009 run, or `-1`. */
    fun trailingWhitespaceStart(text: String): Int {
        var index = text.length
        while (index > 0) {
            val char = text[index - 1]
            if (char != ' ' && char != '\t') break
            index--
        }
        return if (index < text.length) index else -1
    }

    /**
     * Local trailing start inside a wrapped segment, or `-1` when the segment does not
     * overlap the logical line's trailing run.
     */
    fun trailingWhitespaceLocalStart(
        lineLengthUtf16: Int,
        trailingStartUtf16: Int,
        segmentStartUtf16: Int,
        segmentEndUtf16: Int,
    ): Int {
        if (trailingStartUtf16 < 0 || segmentEndUtf16 <= trailingStartUtf16) return -1
        if (segmentStartUtf16 >= lineLengthUtf16 || segmentEndUtf16 <= segmentStartUtf16) return -1
        val local = maxOf(trailingStartUtf16, segmentStartUtf16) - segmentStartUtf16
        return if (local in 0 until (segmentEndUtf16 - segmentStartUtf16)) local else -1
    }

    /** `true` when this row is the last visual row of a non-final document line. */
    fun drawsLineBreak(
        lineIndex: Int,
        lineCount: Int,
        isLastVisualRow: Boolean,
    ): Boolean = isLastVisualRow && lineIndex >= 0 && lineIndex < lineCount - 1
}
