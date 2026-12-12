package com.hbcao.rcode.platform.settings

import android.content.Context
import android.content.SharedPreferences
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hbcao.rcode.state.ThemeMode
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * T-0050: the synchronous theme hint that removes the light-to-dark cold-start flash.
 *
 * The hint is a hint, not a source of truth: a missing or corrupt value must degrade to
 * `SYSTEM` instead of crashing the launch.
 *
 * Since `70dae50` the hint is a `SharedPreferences` key instead of a file, so it needs a
 * `Context` and cannot be tested on the JVM; T-0086 moved these cases here from
 * `ThemeLaunchHintTest`. The test-package context keeps the prefs out of the app's own
 * `theme_prefs`, so a case cannot leak a mode into the instrumented UI tests.
 */
@RunWith(AndroidJUnit4::class)
class ThemeLaunchHintInstrumentedTest {
    private val context: Context get() = InstrumentationRegistry.getInstrumentation().context

    @Before
    fun clearHint() {
        prefs().edit().clear().commit()
    }

    @Test
    fun aMissingValueFallsBackToTheSystemMode() {
        val hint = ThemeLaunchHint(context)

        assertEquals(ThemeMode.DEFAULT, hint.read())
        assertEquals(ThemeMode.SYSTEM, hint.read())
    }

    @Test
    fun aWrittenModeIsReadBack() {
        val hint = ThemeLaunchHint(context)

        hint.write(ThemeMode.DARK)
        assertEquals(ThemeMode.DARK, hint.read())

        hint.write(ThemeMode.LIGHT)
        assertEquals(ThemeMode.LIGHT, hint.read())
    }

    @Test
    fun aCorruptOrUnknownValueFallsBackToTheSystemMode() {
        prefs().edit().putString(KEY_THEME_MODE, "sepia").commit()

        assertEquals(ThemeMode.SYSTEM, ThemeLaunchHint(context).read())
    }

    private fun prefs(): SharedPreferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private companion object {
        /** `ThemeLaunchHint` keeps both names private; the test only needs to clear them. */
        const val PREFS_NAME = "theme_prefs"
        const val KEY_THEME_MODE = "theme_mode"
    }
}
