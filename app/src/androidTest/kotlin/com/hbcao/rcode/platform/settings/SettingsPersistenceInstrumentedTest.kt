package com.hbcao.rcode.platform.settings

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hbcao.rcode.state.PersistedSettings
import com.hbcao.rcode.state.ThemeMode
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Real-device check of the settings DataStore: the provider returns one instance per
 * process and values survive creating a second repository on the same store.
 *
 * Only compiled when no device is attached (Q32); the JVM tests cover cross-instance
 * persistence, so the device run is an extra end-to-end check, not the only evidence.
 */
@RunWith(AndroidJUnit4::class)
class SettingsPersistenceInstrumentedTest {
    private val logger: SettingsLogger = { _, _ -> }

    @Test
    fun settingsSurviveRepositoryRecreationAndProviderIsASingleton() =
        runBlocking {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val store = SettingsDataStore.get(context, logger)
            val repository = DataStoreSettingsRepository(store, logger)
            try {
                repository.setTextSizeSp(23)
                repository.setShowWhitespace(false)
                repository.setThemeMode(ThemeMode.DARK)

                val reloaded =
                    withTimeout(5_000) {
                        DataStoreSettingsRepository(
                            SettingsDataStore.get(context, logger),
                            logger,
                        ).settings.first { it.textSizeSp == 23 }
                    }

                assertEquals(23, reloaded.textSizeSp)
                assertEquals(false, reloaded.showWhitespace)
                assertEquals(ThemeMode.DARK, reloaded.themeMode)
                assertSame(store, SettingsDataStore.get(context, logger))
            } finally {
                repository.setTextSizeSp(PersistedSettings.DEFAULT_TEXT_SIZE_SP)
                repository.setShowWhitespace(PersistedSettings.DEFAULT_SHOW_WHITESPACE)
                repository.setThemeMode(ThemeMode.SYSTEM)
            }
        }
}
