package com.hbcao.rcode.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color

/**
 * Colors the bottom action bar and the editor title need (T-0028).
 *
 * [selected] tints the active Ctrl/Shift toggles and the momentary Search/More
 * highlight (B1). The M3 default primary (`#6750A4`) reads too dark on the bar, so
 * M1 uses a brighter blue ([SelectedAction]); M2's theme work should turn this into
 * a scheme token. [disabled] is the theme `onSurface` at 38%, the Material disabled
 * content alpha, so a disabled button still reads as a button. [dirtyDot] is the
 * fixed warm amber from Q-T28-5; it stays fixed until the dark theme lands in M2.
 */
@Immutable
data class ActionBarColors(
    val selected: Color,
    val disabled: Color,
    val dirtyDot: Color,
)

/** Resolves [ActionBarColors] from the current Material theme. */
@Composable
fun actionBarColors(): ActionBarColors {
    val scheme = MaterialTheme.colorScheme
    return ActionBarColors(
        selected = SelectedAction,
        disabled = scheme.onSurface.copy(alpha = DISABLED_CONTENT_ALPHA),
        dirtyDot = DirtyDot,
    )
}

/**
 * Brighter blue for the bar's selected state (user feedback, 2026-11-29):
 * Material Blue 600, `#1E88E5`. It is clearly brighter than the M3 primary while
 * still keeping ~3.7:1 contrast on the light surface.
 */
private val SelectedAction = Color(0xFF4386F1)

/** Q-T28-5: Amber 600, a warm golden yellow that reads on the light surface. */
private val DirtyDot = Color(0xFFFFB300)

/** Material 3 disabled content alpha. */
private const val DISABLED_CONTENT_ALPHA = 0.38f
