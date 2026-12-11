package com.hbcao.rcode.ui.theme

import androidx.compose.runtime.Immutable
import com.hbcao.rcode.editor.HighlightKind

/**
 * Colours of the 18 syntax categories plus the default text colour (T-0020).
 *
 * M1 used one light palette with no font styles; T-0050 adds the dark palette and
 * `ThemePalettes.kt` owns both (bold/italic Markdown styles are T-0072, not this
 * task). Every field is a plain ARGB `Int` so the custom editor view can hand it to a
 * `Paint` without allocation. [colorFor] is exhaustive over [HighlightKind], so adding
 * a category fails compilation until a colour exists.
 *
 * [fallback] is the document's normal text colour; [other] defaults to it so
 * "highlighted, but with no better category" looks like plain text. The default value
 * of [fallback] is the light palette's text colour; the dark palette passes its own.
 */
@Immutable
data class SyntaxColors(
    /** Colour of text no span covers; matches [EditorColors.text]. */
    val fallback: Int = DEFAULT_FALLBACK,
    val keyword: Int = 0xFF7B1FA2.toInt(),
    val string: Int = 0xFF2E7D32.toInt(),
    val number: Int = 0xFFEF6C00.toInt(),
    val comment: Int = 0xFF757575.toInt(),
    val constant: Int = 0xFFAD1457.toInt(),
    val function: Int = 0xFF1565C0.toInt(),
    val type: Int = 0xFF00695C.toInt(),
    val variable: Int = 0xFF37474F.toInt(),
    val property: Int = 0xFF5D4037.toInt(),
    val operator: Int = 0xFF00838F.toInt(),
    val punctuation: Int = 0xFF546E7A.toInt(),
    val tag: Int = 0xFFC62828.toInt(),
    val attribute: Int = 0xFF6A1B9A.toInt(),
    val markupHeading: Int = 0xFF1565C0.toInt(),
    val markupLink: Int = 0xFF0277BD.toInt(),
    val markupCode: Int = 0xFF37474F.toInt(),
    val markupEmphasis: Int = 0xFF6D4C41.toInt(),
    val other: Int = fallback,
) {
    /** ARGB colour of [kind]; total over the frozen category set. */
    fun colorFor(kind: HighlightKind): Int =
        when (kind) {
            HighlightKind.Keyword -> keyword
            HighlightKind.String -> string
            HighlightKind.Number -> number
            HighlightKind.Comment -> comment
            HighlightKind.Constant -> constant
            HighlightKind.Function -> function
            HighlightKind.Type -> type
            HighlightKind.Variable -> variable
            HighlightKind.Property -> property
            HighlightKind.Operator -> operator
            HighlightKind.Punctuation -> punctuation
            HighlightKind.Tag -> tag
            HighlightKind.Attribute -> attribute
            HighlightKind.MarkupHeading -> markupHeading
            HighlightKind.MarkupLink -> markupLink
            HighlightKind.MarkupCode -> markupCode
            HighlightKind.MarkupEmphasis -> markupEmphasis
            HighlightKind.Other -> other
        }

    private companion object {
        /** Light-theme `onBackground` (`#1D1B20`); [EditorColors] passes the live one. */
        const val DEFAULT_FALLBACK = 0xFF1D1B20.toInt()
    }
}
