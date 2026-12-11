package com.hbcao.rcode.ui.theme

import androidx.compose.ui.graphics.Color
import com.hbcao.rcode.state.ThemeMode

/*
 * The two hand-written palettes of M2 (Q28, Q-T50-3): light and dark.
 *
 * There is no dynamic colour and no theme import in M2. Every editor and action-bar
 * colour has an explicit value so the theme layer is the only colour source and a
 * JVM test can prove completeness and WCAG contrast. The values are the Material 3
 * baseline surfaces plus syntax colours retuned for both backgrounds; the rules behind
 * them:
 *
 * - The editor background is the scheme's `surfaceContainer` and the body text is
 *   `onBackground`, so the canvas matches the surrounding Compose surfaces.
 * - Syntax colours reach 4.5:1 against the background; non-text parts (line numbers,
 *   caret/handles, scrollbar, dirty dot, selected action) reach 3:1.
 * - `EditorColors.selection` keeps the T-0031 Q-T31-3 alpha window (24%–32%), so its
 *   composited contrast stays below 3:1 by design: the fill must not hide the text it
 *   marks. It is the single documented exception in `ThemeContrastTest`.
 */

/** Selection alpha: 28% of the primary, inside the Q-T31-3 24%–32% window. */
private const val SELECTION_ALPHA_ARGB: Int = 0x47

/** 50% black/white scrollbar thumb: 3.19:1 on the light and 4.20:1 on the dark canvas. */
private const val SCROLLBAR_ALPHA_ARGB: Int = 0x80

/**
 * Light editor palette (Q-T50-3).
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
 * Dark editor palette (Q-T50-3).
 *
 * Every syntax colour is re-picked for `#211F26` instead of reusing the light values:
 * the light tints would fall under 4.5:1 on a dark canvas.
 */
val DarkEditorColors: EditorColors =
    EditorColors(
        background = 0xFF211F26.toInt(),
        text = 0xFFE6E1E5.toInt(),
        caret = 0xFFD0BCFF.toInt(),
        composingUnderline = 0xFFD0BCFF.toInt(),
        selection = withAlpha(0xFFD0BCFF.toInt(), SELECTION_ALPHA_ARGB),
        lineNumber = 0xFFCAC4D0.toInt(),
        scrollbar = withAlpha(0xFFE6E1E5.toInt(), SCROLLBAR_ALPHA_ARGB),
        syntax =
            SyntaxColors(
                fallback = 0xFFE6E1E5.toInt(),
                keyword = 0xFFCFA9FF.toInt(),
                string = 0xFFA5D6A7.toInt(),
                number = 0xFFFFCC80.toInt(),
                comment = 0xFFB0AEB8.toInt(),
                constant = 0xFFF48FB1.toInt(),
                function = 0xFF90CAF9.toInt(),
                type = 0xFF80CBC4.toInt(),
                variable = 0xFFD7CCC8.toInt(),
                property = 0xFFBCAAA4.toInt(),
                operator = 0xFF80DEEA.toInt(),
                punctuation = 0xFFB0BEC5.toInt(),
                tag = 0xFFEF9A9A.toInt(),
                attribute = 0xFFCE93D8.toInt(),
                markupHeading = 0xFF90CAF9.toInt(),
                markupLink = 0xFF81D4FA.toInt(),
                markupCode = 0xFFE0E0E0.toInt(),
                markupEmphasis = 0xFFC9BDB8.toInt(),
            ),
    )

/**
 * Light bottom-bar palette (T-0028): a brighter blue than the M3 primary so the
 * selected toggle reads on the white bar (3.55:1), and a darker amber for the dirty
 * dot so it reaches 3:1 as well.
 */
val LightActionBarColors: ActionBarColors =
    ActionBarColors(
        background = Color(0xFFFFFFFF),
        selected = Color(0xFF4386F1),
        disabled = Color(0x611D1B20),
        dirtyDot = Color(0xFFB26A00),
    )

/**
 * Dark bottom-bar palette: a light blue for the selected toggle and the warm amber of
 * Q-T28-5, both far above 3:1 on the near-black bar.
 */
val DarkActionBarColors: ActionBarColors =
    ActionBarColors(
        background = Color(0xFF0F0D13),
        selected = Color(0xFF82B1FF),
        disabled = Color(0x61E6E1E5),
        dirtyDot = Color(0xFFFFCA28),
    )

/**
 * Decides whether the dark palette is active (Q28, Q-T50-3).
 *
 * [ThemeMode.SYSTEM] follows [systemInDarkTheme] (the `uiMode` configuration);
 * [ThemeMode.LIGHT] and [ThemeMode.DARK] override it. The result is a pure function so
 * the JVM tests can cover every combination without an Android configuration.
 */
fun resolveDarkTheme(
    mode: ThemeMode,
    systemInDarkTheme: Boolean,
): Boolean =
    when (mode) {
        ThemeMode.SYSTEM -> systemInDarkTheme
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }

/** Replaces the alpha byte of an opaque ARGB colour. */
private fun withAlpha(
    argb: Int,
    alpha: Int,
): Int = (argb and 0x00FFFFFF) or (alpha shl 24)
