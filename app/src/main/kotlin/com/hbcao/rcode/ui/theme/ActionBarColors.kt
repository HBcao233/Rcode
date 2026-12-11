package com.hbcao.rcode.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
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
    val selected: Color,
    val disabled: Color,
    val dirtyDot: Color,
)

/** The action-bar palette of the active theme (T-0050). */
@Composable
fun actionBarColors(): ActionBarColors = LocalActionBarColors.current
