package com.hbcao.rcode.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/**
 * Colors the bottom action bar, the tab strip and the toggle highlights need.
 *
 * Since the values come from the active theme palette instead of being fixed to
 * the light theme: `LightActionBarColors` / `DarkActionBarColors` in `ThemePalettes.kt`
 * carry the bar background, the selected tint, the disabled content alpha and the dirty
 * dot for each palette. The old "M2 should turn this into a scheme token" note is done.
 *
 * @property background bar background; the scheme's `surfaceContainerLowest`.
 * @property selected tint of the active Ctrl/Shift toggles and the momentary highlight.
 * @property disabled Material disabled content (38% of `onSurface`).
 * @property dirtyDot unsaved-change dot.
 */
@Immutable
data class ActionBarColors(
    val background: Color,
    val text: Color,
    val selected: Color,
    val disabled: Color,
    val dirtyDot: Color,
)

/** The action-bar palette of the active theme. */
@Composable
fun actionBarColors(): ActionBarColors = LocalActionBarColors.current

/** Colors of the bottom bar and the toggle highlights. */
val LocalActionBarColors = staticCompositionLocalOf { LightActionBarColors }

/**
 * Light bottom-bar palette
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
 * Dark bottom-bar palette
 */
val DarkActionBarColors: ActionBarColors =
    ActionBarColors(
        background = Color(0xFF23272A),
        text = Color(0xFFF5F5F5),
        selected = Color(0xFF4386F1),
        disabled = Color(0x61F5F5F5),
        dirtyDot = Color(0xFFFCD90D),
    )
