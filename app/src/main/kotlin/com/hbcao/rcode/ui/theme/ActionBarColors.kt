package com.hbcao.rcode.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/**
 * Colors the bottom action bar, the tab strip and the toggle highlights need (T-0028).
 *
 * Since T-0050 the values come from the active theme palette instead of being fixed to
 * the light theme: `LightActionBarColors` / `DarkActionBarColors` in `ThemePalettes.kt`
 * carry the bar background, the selected tint, the disabled content alpha and the dirty
 * dot for each palette. The old "M2 should turn this into a scheme token" note is done.
 *
 * @property background bar background; the scheme's `surfaceContainerLowest`.
 * @property selected tint of the active Ctrl/Shift toggles and the momentary highlight.
 * @property disabled Material disabled content (38% of `onSurface`).
 * @property dirtyDot unsaved-change dot (Q-T28-5 amber, retuned per palette).
 */
@Immutable
data class ActionBarColors(
    val background: Color,
    val text: Color,
    val selected: Color,
    val disabled: Color,
    val dirtyDot: Color,
)

/** The action-bar palette of the active theme (T-0050). */
@Composable
fun actionBarColors(): ActionBarColors = LocalActionBarColors.current

/** Colors of the bottom bar and the toggle highlights (T-0050). */
val LocalActionBarColors = staticCompositionLocalOf { LightActionBarColors }

/**
 * Light bottom-bar palette (T-0028): a brighter blue than the M3 primary so the
 * selected toggle reads on the white bar (3.55:1), and a darker amber for the dirty
 * dot so it reaches 3:1 as well.
 */
val LightActionBarColors: ActionBarColors =
    ActionBarColors(
        background = Color(0xFFFFFFFF),
        text = Color(0xFF0F172A),
        selected = Color(0xFF4285f4),
        disabled = Color(0x611D1B20),
        dirtyDot = Color(0xFFB26A00),
    )

/**
 * Dark bottom-bar palette: a light blue for the selected toggle and the warm amber of
 * Q-T28-5, both far above 3:1 on the near-black bar.
 */
val DarkActionBarColors: ActionBarColors =
    ActionBarColors(
        background = Color(0xFF23272A),
        text = Color(0xFFF5F5F5),
        selected = Color(0xFF4386F1),
        disabled = Color(0x61F5F5F5),
        dirtyDot = Color(0xFFFCD90D),
    )
