package com.hbcao.rcode.ui.theme

import androidx.compose.runtime.Immutable

/**
 * Colors the custom editor canvas needs, resolved from the active theme palette
 * (T-0050).
 *
 * [selection] must already include its alpha (T-0031 Q-T31-3: the theme `primary`
 * at 24%–32%); the view draws it with a plain FILL paint. The handles reuse
 * [caret], the theme `primary` in every palette. [lineNumber] is the de-emphasised
 * `onSurfaceVariant` used by the line-number gutter (T-0021 Q-T21-3). [scrollbar] is
 * the body text at 50% alpha so the thumb reaches 3:1 on both canvases.
 *
 * @property background editor canvas colour; matches the scheme's `surfaceContainer`.
 * @property text normal document text; matches `onBackground`.
 * @property caret caret and selection-handle colour (theme `primary`).
 * @property composingUnderline IME composing underline (theme `primary`).
 * @property selection selection fill including its alpha (24%–32%).
 * @property lineNumber line-number gutter colour (de-emphasised `onSurfaceVariant`).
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
    /** 50% body text; a default only used by tests that do not care about the thumb. */
    val scrollbar: Int = (text and 0x00FFFFFF) or (0x80 shl 24),
    /** Syntax highlighting palette (T-0020); the default is the M1 light palette. */
    val syntax: SyntaxColors = SyntaxColors(),
)
