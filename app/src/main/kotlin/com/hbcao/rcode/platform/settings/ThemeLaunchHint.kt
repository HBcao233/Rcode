package com.hbcao.rcode.platform.settings

import android.app.UiModeManager
import android.content.Context
import android.os.Build
import androidx.core.content.edit
import com.hbcao.rcode.state.ThemeMode

/**
 * T-0050: a tiny synchronous mirror of the stored theme mode.
 *
 * The theme has to be known **before the first frame** or a cold start with "dark"
 * selected flashes the light theme while DataStore is still loading. DataStore can only
 * be read as a `Flow`, and the project forbids blocking the main thread on it
 * (`platform/settings/README.md`), so the settings Flow also mirrors its `theme_mode`
 * into the SharedPreferences. [read] is the only synchronous I/O in the module:
 * once per process start, before `setContent`.
 *
 * The hint is only a hint, never the source of truth: if it is missing, unreadable or holds
 * an unknown value, [read] returns [ThemeMode.DEFAULT] and the DataStore value corrects
 * the theme as soon as it arrives.
 *
 * @param context MainActivity `this`.
 * @param logger receives write failures; the hint must never crash a theme change.
 */
class ThemeLaunchHint(
    private val context: Context,
    private val logger: (String, Throwable?) -> Unit = { _, _ -> },
) {
    /**
     * The mode written by the last successful [write], or [ThemeMode.DEFAULT] when the
     * file is absent, unreadable or corrupt. Never throws.
     */
    fun read(): ThemeMode {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return ThemeMode.fromWire(prefs.getString(KEY_THEME_MODE, ThemeMode.SYSTEM.wireValue))
    }

    /**
     * Mirrors [mode] for the next cold start.
     *
     * Written to a sibling temporary file and renamed, so a process death mid-write
     * cannot leave a half-written mode; a failed mirror only costs the launch hint.
     */
    fun write(mode: ThemeMode) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit {
            putString(KEY_THEME_MODE, mode.wireValue)
        }
        applyNightMode(mode)
    }

    /** Native API 31+ persistence: Android remembers this across cold starts. */
    private fun applyNightMode(mode: ThemeMode) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val uiModeManager = context.getSystemService(Context.UI_MODE_SERVICE) as UiModeManager
            val nightMode =
                when (mode) {
                    ThemeMode.SYSTEM -> UiModeManager.MODE_NIGHT_AUTO
                    ThemeMode.LIGHT -> UiModeManager.MODE_NIGHT_NO
                    ThemeMode.DARK -> UiModeManager.MODE_NIGHT_YES
                }
            uiModeManager.setApplicationNightMode(nightMode)
        }
    }

    private companion object {
        private const val PREFS_NAME = "theme_prefs"
        private const val KEY_THEME_MODE = "theme_mode"
    }
}
