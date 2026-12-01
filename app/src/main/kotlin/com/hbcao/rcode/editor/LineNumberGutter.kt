package com.hbcao.rcode.editor

/**
 * Pure geometry of the line-number gutter (T-0021, Q-T21-2/Q-T21-3).
 *
 * The gutter is a fixed strip on the left of the editor: it does not follow `scrollX`,
 * it never takes part in text hit testing, and the text area starts at
 * [textOriginX]. Width depends only on how many decimal digits the highest line number
 * needs, so it changes once at 9→10, 99→100 and so on.
 *
 * No `Paint` is used here: the caller measures one digit with the gutter font once and
 * passes the advance in, which keeps this arithmetic unit-testable on the JVM.
 */
internal object LineNumberGutter {
    /** Left padding inside the gutter, in dp. */
    const val PADDING_START_DP = 8f

    /** Gap between the right-aligned numbers and the first character of text, in dp. */
    const val PADDING_END_DP = 12f

    /**
     * Decimal digits needed for line numbers 1..[lineCount]; at least one.
     *
     * `lineCount` is the number of lines, so an empty document (0) and a negative value
     * still reserve one digit.
     */
    fun digitCount(lineCount: Int): Int = lineCount.coerceAtLeast(1).toString().length

    /**
     * Width in px of the gutter, or `0` when it is hidden.
     *
     * @param digitWidthPx advance of one digit in the gutter font (px).
     * @param paddingStartPx left padding (px).
     * @param paddingEndPx gap between the numbers and the text (px).
     */
    fun widthPx(
        lineCount: Int,
        digitWidthPx: Float,
        paddingStartPx: Float,
        paddingEndPx: Float,
        visible: Boolean = true,
    ): Float {
        if (!visible) return 0f
        val digits = digitCount(lineCount)
        return digits * digitWidthPx.coerceAtLeast(0f) + paddingStartPx.coerceAtLeast(0f) + paddingEndPx.coerceAtLeast(0f)
    }

    /**
     * Content x where the first character of every line is drawn: the view's own left
     * padding plus the gutter. With the gutter hidden this is exactly `paddingLeft`, so
     * the pre-T-0021 layout is unchanged.
     */
    fun textOriginX(
        viewPaddingLeftPx: Float,
        gutterWidthPx: Float,
    ): Float = viewPaddingLeftPx + gutterWidthPx
}
