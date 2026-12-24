package com.hbcao.rcode.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf

/**
 * Colors the custom editor canvas needs, resolved from the active theme palette.
 *
 * [selection] must already include its alpha (the theme `primary`
 * at 24%–32%); the view draws it with a plain FILL paint. The handles reuse
 * [caret], the theme `primary` in every palette. [lineNumber] is the de-emphasised
 * `onSurfaceVariant` used by the line-number gutter. [scrollbar] is
 * the body text at 50% alpha so the thumb reaches 3:1 on both canvases.
 *
 * @property background editor canvas colour; matches the scheme's `surfaceContainer`.
 * @property text normal document text; matches `onBackground`.
 * @property caret caret and selection-handle colour (theme `primary`).
 * @property composingUnderline IME composing underline (theme `primary`).
 * @property selection selection fill including its alpha (24%–32%).
 * @property lineNumber line-number gutter colour (de-emphasised `onSurfaceVariant`).
 * @property whitespace space, Tab and line-break marker colour including its alpha.
 * @property trailingSpace trailing-whitespace background including its alpha.
 * @property specialChar invisible-format and C1 control bullet colour.
 * @property scrollbar scrollbar thumb including its alpha.
 * @property syntax palette of the 18 syntax categories plus the fallback.
 */
@Immutable
data class EditorColors(
    val background: Int,
    val text: Int,
    val caret: Int,
    val composingUnderline: Int,
    val selection: Int,
    val lineNumber: Int,
    /** Markers use the body text at 25% alpha unless a palette overrides it. */
    val whitespace: Int = withAlpha(text, LIGHT_WHITESPACE_ALPHA_ARGB),
    /** Trailing-whitespace background; the default is the documented 22% red. */
    val trailingSpace: Int = withAlpha(TRAILING_SPACE_RGB, TRAILING_SPACE_ALPHA_ARGB),
    /** Invisible-format bullet; the default is the light red. */
    val specialChar: Int = 0xFFFF0000.toInt(),
    /** 50% body text; a default only used by tests that do not care about the thumb. */
    val scrollbar: Int = (text and 0x00FFFFFF) or (0x80 shl 24),
    /** Syntax highlighting palette; the default is the M1 light palette. */
    val syntax: SyntaxColors = SyntaxColors(),
)

/**
 * Colors of the editor canvas.
 *
 * The default is the light palette so a preview or a test that composes the editor
 * without [RcodeTheme] still gets the M1 look. Production always provides this through
 * [RcodeTheme]; `MainScreen` only reads it and hands it to `EditorView`.
 */
val LocalEditorColors = staticCompositionLocalOf { LightEditorColors }

/**
 * Light editor palette.
 *
 * Body text and the 18 syntax categories are re-derived so every one clears 4.5:1 on
 * `#F3EDF7`; the M1 values for `comment` (4.0:1) and `punctuation` (4.4:1) did not.
 */
val LightEditorColors: EditorColors =
    EditorColors(
        background = 0xFFF3EDF7.toInt(),
        text = 0xFF1D1B20.toInt(),
        caret = 0xFF6750A4.toInt(),
        composingUnderline = 0xFF6750A4.toInt(),
        selection = withAlpha(0xFF6750A4.toInt(), SELECTION_ALPHA_ARGB),
        lineNumber = 0xFF49454F.toInt(),
        whitespace = withAlpha(0xFF000000.toInt(), LIGHT_WHITESPACE_ALPHA_ARGB),
        trailingSpace = withAlpha(TRAILING_SPACE_RGB, TRAILING_SPACE_ALPHA_ARGB),
        specialChar = 0xFFFF0000.toInt(),
        scrollbar = withAlpha(0xFF1D1B20.toInt(), SCROLLBAR_ALPHA_ARGB),
        syntax =
            SyntaxColors(
                fallback = 0xFF1D1B20.toInt(),
                keyword = 0xFF6A1B9A.toInt(),
                string = 0xFF1B5E20.toInt(),
                number = 0xFFA05200.toInt(),
                comment = 0xFF5F6368.toInt(),
                constant = 0xFFAD1457.toInt(),
                function = 0xFF0D47A1.toInt(),
                type = 0xFF004D40.toInt(),
                variable = 0xFF263238.toInt(),
                property = 0xFF4E342E.toInt(),
                operator = 0xFF006064.toInt(),
                punctuation = 0xFF455A64.toInt(),
                tag = 0xFFB71C1C.toInt(),
                attribute = 0xFF4A148C.toInt(),
                markupHeading = 0xFF0D47A1.toInt(),
                markupLink = 0xFF01579B.toInt(),
                markupCode = 0xFF263238.toInt(),
                markupEmphasis = 0xFF5D4037.toInt(),
            ),
    )

/**
 * Dark editor palette, One-Dark.
 */
val DarkEditorColors: EditorColors =
    EditorColors(
        background = 0xFF282C34.toInt(),
        text = 0xFFABB2BF.toInt(),
        caret = 0xFF528BFF.toInt(),
        composingUnderline = 0xFFD0BCFF.toInt(),
        selection = withAlpha(0xFF528BFF.toInt(), SELECTION_ALPHA_ARGB),
        lineNumber = 0xFF7B8493.toInt(),
        whitespace = withAlpha(0xFFFFFFFF.toInt(), DARK_WHITESPACE_ALPHA_ARGB),
        trailingSpace = withAlpha(TRAILING_SPACE_RGB, TRAILING_SPACE_ALPHA_ARGB),
        specialChar = 0xFFFF7788.toInt(),
        scrollbar = withAlpha(0xFFE6E1E5.toInt(), SCROLLBAR_ALPHA_ARGB),
        syntax =
            SyntaxColors(
                fallback = 0xFFABB2BF.toInt(),
                keyword = 0xFFC678DD.toInt(),
                string = 0xFF98C379.toInt(),
                number = 0xFFD19A66.toInt(),
                comment = 0xFF5C6370.toInt(),
                constant = 0xFFD19A66.toInt(),
                function = 0xFF61AFEF.toInt(),
                type = 0xFFE5C07B.toInt(),
                variable = 0xFFE06C75.toInt(),
                property = 0xFFE06C75.toInt(),
                operator = 0xFF56B6C2.toInt(),
                punctuation = 0xFFABB1BF.toInt(),
                tag = 0xFFE06C75.toInt(),
                attribute = 0xFFD19A66.toInt(),
                markupHeading = 0xFF90CAF9.toInt(),
                markupLink = 0xFF81D4FA.toInt(),
                markupCode = 0xFFE0E0E0.toInt(),
                markupEmphasis = 0xFFC9BDB8.toInt(),
            ),
    )

/** Selection alpha: 28% of the primary. */
private const val SELECTION_ALPHA_ARGB: Int = 0x47

/** Light whitespace markers: black at 25%. */
private const val LIGHT_WHITESPACE_ALPHA_ARGB: Int = 0x40

/** Dark whitespace markers: white at 22%. */
private const val DARK_WHITESPACE_ALPHA_ARGB: Int = 0x38

/** Red RGB used by the trailing-whitespace background. */
private const val TRAILING_SPACE_RGB: Int = 0xFF4D4D

/** Trailing-whitespace background: 22% alpha. */
private const val TRAILING_SPACE_ALPHA_ARGB: Int = 0x38

/** 50% black/white scrollbar thumb. */
private const val SCROLLBAR_ALPHA_ARGB: Int = 0x80

/** Replaces the alpha byte of an opaque ARGB colour. */
private fun withAlpha(
    argb: Int,
    alpha: Int,
): Int = (argb and 0x00FFFFFF) or (alpha shl 24)
