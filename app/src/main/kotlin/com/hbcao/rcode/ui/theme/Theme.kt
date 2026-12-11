package com.hbcao.rcode.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import com.hbcao.rcode.state.ThemeMode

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

fun colorScheme(darkTheme: Boolean): ColorScheme = if (darkTheme) RcodeDarkColorScheme else RcodeLightColorScheme

/**
 * T-0050: the app theme.
 *
 * [darkTheme] selects one of the two hand-written palettes (Q28: no dynamic colour, no
 * theme import). The Material scheme and the two editor palettes are always switched
 * together, so a page can never end up with light surfaces and a dark canvas. The
 * palette values live in `ThemePalettes.kt`; this file only wires them into Compose.
 */
@Composable
fun RcodeTheme(
    darkTheme: Boolean,
    content: @Composable () -> Unit,
) {
    val editorColors = if (darkTheme) DarkEditorColors else LightEditorColors
    val actionBarColors = if (darkTheme) DarkActionBarColors else LightActionBarColors
    CompositionLocalProvider(
        LocalEditorColors provides editorColors,
        LocalActionBarColors provides actionBarColors,
    ) {
        MaterialTheme(
            colorScheme = colorScheme(darkTheme),
            content = content,
        )
    }
}

/**
 * Light Material scheme (M3 baseline light values, written out on purpose).
 *
 * The editor-specific tokens are shared with `ThemePalettes.kt`: `surfaceContainer`
 * is the canvas background, `onBackground` the body text and `onSurfaceVariant` the
 * line numbers. Keeping them in one place is what `ThemeContrastTest` checks.
 */
private val RcodeLightColorScheme =
    lightColorScheme(
        primary = Color(0xFF6750A4),
        onPrimary = Color(0xFFFFFFFF),
        primaryContainer = Color(0xFFEADDFF),
        onPrimaryContainer = Color(0xFF21005D),
        secondary = Color(0xFF625B71),
        onSecondary = Color(0xFFFFFFFF),
        secondaryContainer = Color(0xFFE8DEF8),
        onSecondaryContainer = Color(0xFF1D192B),
        background = Color(0xFFFEF7FF),
        onBackground = Color(0xFF1D1B20),
        surface = Color(0xFFFEF7FF),
        onSurface = Color(0xFF1D1B20),
        surfaceVariant = Color(0xFFE7E0EC),
        onSurfaceVariant = Color(0xFF49454F),
        surfaceContainerLowest = Color(0xFFFFFFFF),
        surfaceContainerLow = Color(0xFFF7F2FA),
        surfaceContainer = Color(0xFFF3EDF7),
        surfaceContainerHigh = Color(0xFFECE6F0),
        surfaceContainerHighest = Color(0xFFE6E0E9),
        outline = Color(0xFF79747E),
        error = Color(0xFFB3261E),
        onError = Color(0xFFFFFFFF),
        errorContainer = Color(0xFFF9DEDC),
        onErrorContainer = Color(0xFF410E0B),
    )

/**
 * Dark Material scheme (M3 baseline dark values, written out on purpose).
 *
 * The editor canvas is `surfaceContainer` (`#211F26`); `ThemePalettes.kt` picks every
 * syntax colour against that exact value.
 */
private val RcodeDarkColorScheme =
    darkColorScheme(
        primary = Color(0xFF3973D4),
        onPrimary = Color(0xFF381E72),
        primaryContainer = Color(0xFF4F378B),
        onPrimaryContainer = Color(0xFFEADDFF),
        secondary = Color(0xFFCCC2DC),
        onSecondary = Color(0xFF332D41),
        secondaryContainer = Color(0xFF1B1F22),
        onSecondaryContainer = Color(0xFFF5F5F5),
        background = Color(0xFF23272A),
        onBackground = Color(0xFFF5F5F5),
        surface = Color(0xFF282C35),
        onSurface = Color(0xFFF5F5F5),
        surfaceVariant = Color(0xFF49454F),
        onSurfaceVariant = Color(0xFFCAC4D0),
        surfaceContainerLowest = Color(0xFF0F0D13),
        surfaceContainerLow = Color(0xFF1D1B20),
        surfaceContainer = Color(0xFF211F26),
        surfaceContainerHigh = Color(0xFF2B2930),
        surfaceContainerHighest = Color(0xFF36343B),
        outline = Color(0xFF938F99),
        error = Color(0xFFF2B8B5),
        onError = Color(0xFF601410),
        errorContainer = Color(0xFF8C1D18),
        onErrorContainer = Color(0xFFF9DEDC),
    )
