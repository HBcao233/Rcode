package com.hbcao.rcode.ui.theme

import androidx.compose.runtime.Immutable

/**
 * Colors the custom editor canvas needs, resolved from the Compose theme.
 *
 * [selection] must already include its alpha (T-0031 Q-T31-3: the theme `primary`
 * at 24%–32%); the view draws it with a plain FILL paint. The handles reuse
 * [caret], which is the theme `primary` in every scheme.
 */
@Immutable
data class EditorColors(
    val background: Int,
    val text: Int,
    val caret: Int,
    val composingUnderline: Int,
    val selection: Int,
)
