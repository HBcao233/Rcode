package com.hbcao.rcode.platform.settings

import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.hbcao.rcode.state.PersistedSettings
import com.hbcao.rcode.state.ThemeMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * JVM tests for [DataStoreSettingsRepository] against a real `PreferenceDataStoreFactory`
 * store on a temporary file.
 *
 * Two separate DataStore instances are opened on purpose: cancelling the first instance's
 * scope and reopening the same file with a new scope is the closest JVM equivalent of a
 * process restart. If a future dependency upgrade stops DataStore from running without an
 * Android `Context`, these assertions move to `SettingsPersistenceInstrumentedTest`
 * instead.
 */
class SettingsRepositoryTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val logs = mutableListOf<String>()
    private val logger: SettingsLogger = { message, _ -> logs += message }

    private fun file(): File = File(temporaryFolder.root, "rcode_settings.preferences_pb")

    private fun newScope(): CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private fun repository(scope: CoroutineScope): DataStoreSettingsRepository =
        DataStoreSettingsRepository(SettingsDataStore.create(file(), scope, logger), logger)

    private suspend fun close(scope: CoroutineScope) {
        scope.coroutineContext[Job]!!.cancelAndJoin()
    }

    /** Reads the settings flow, waiting for a matching emission (real I/O, real time). */
    private suspend fun DataStoreSettingsRepository.awaitSettings(
        predicate: (PersistedSettings) -> Boolean = { true },
    ): PersistedSettings =
        withTimeout(5_000) {
            settings.first(predicate)
        }

    @Test
    fun missingFileYieldsDefaults() =
        runBlocking {
            val scope = newScope()
            try {
                val settings = repository(scope).awaitSettings()

                assertEquals(PersistedSettings(), settings)
            } finally {
                close(scope)
            }
        }

    @Test
    fun writtenValuesSurviveReopeningTheSameFile() =
        runBlocking {
            val firstScope = newScope()
            try {
                val first = repository(firstScope)
                first.setTextSizeSp(22)
                first.setLineNumbers(false)
                first.setSoftWrap(true)
                first.setFontFamily("monospace")
                first.setTabWidth(2)
                first.setSoftTabs(false)
                first.setShowWhitespace(false)
                first.setThemeMode(ThemeMode.DARK)
                first.awaitSettings { it.textSizeSp == 22 }
            } finally {
                close(firstScope)
            }

            val secondScope = newScope()
            try {
                val reopened = repository(secondScope).awaitSettings()

                assertEquals(
                    PersistedSettings(
                        textSizeSp = 22,
                        lineNumbers = false,
                        softWrap = true,
                        fontFamily = "monospace",
                        tabWidth = 2,
                        softTabs = false,
                        showWhitespace = false,
                        themeMode = ThemeMode.DARK,
                    ),
                    reopened,
                )
            } finally {
                close(secondScope)
            }
        }

    @Test
    fun missingKeysFallBackToDefaultsWhileStoredKeysAreKept() =
        runBlocking {
            val scope = newScope()
            try {
                val repository = repository(scope)
                repository.setTextSizeSp(20)

                val settings = repository.awaitSettings { it.textSizeSp == 20 }

                assertEquals(PersistedSettings(textSizeSp = 20), settings)
            } finally {
                close(scope)
            }
        }

    @Test
    fun corruptFileLogsOnceAndFallsBackToDefaults() =
        runBlocking {
            val file = file()
            file.parentFile?.mkdirs()
            file.writeBytes(byteArrayOf(0x52, 0x43, 0x4F, 0x44, 0x45, 0x00, 0x01, 0x02))
            val scope = newScope()
            try {
                val repository = repository(scope)

                assertEquals(PersistedSettings(), repository.awaitSettings())
                assertEquals(1, logs.count { it.contains("corrupt") })

                // A write after the handler replaced the file must work and be readable.
                repository.setTextSizeSp(18)
                assertEquals(18, repository.awaitSettings { it.textSizeSp == 18 }.textSizeSp)
                assertEquals(1, logs.count { it.contains("corrupt") })
            } finally {
                close(scope)
            }
        }

    @Test
    fun rapidWritesToTheSameKeyKeepTheLastValue() =
        runBlocking {
            val scope = newScope()
            try {
                val repository = repository(scope)
                listOf(10, 12, 14, 16).forEach { repository.setTextSizeSp(it) }

                assertEquals(16, repository.awaitSettings { it.textSizeSp == 16 }.textSizeSp)
            } finally {
                close(scope)
            }
        }

    @Test
    fun writingOneKeyDoesNotChangeTheOthers() =
        runBlocking {
            val scope = newScope()
            try {
                val repository = repository(scope)
                repository.setTextSizeSp(20)
                repository.setLineNumbers(false)
                repository.setSoftWrap(true)
                repository.setShowWhitespace(false)

                repository.setTabWidth(3)

                val settings = repository.awaitSettings { it.tabWidth == 3 }
                assertEquals(
                    PersistedSettings(
                        textSizeSp = 20,
                        lineNumbers = false,
                        softWrap = true,
                        showWhitespace = false,
                        tabWidth = 3,
                    ),
                    settings,
                )
            } finally {
                close(scope)
            }
        }

    @Test
    fun outOfRangeWritesAreClampedBeforeTheyReachDisk() =
        runBlocking {
            val scope = newScope()
            try {
                val repository = repository(scope)

                repository.setTextSizeSp(100)
                assertEquals(32, repository.awaitSettings { it.textSizeSp == 32 }.textSizeSp)

                repository.setTextSizeSp(0)
                assertEquals(8, repository.awaitSettings { it.textSizeSp == 8 }.textSizeSp)

                repository.setTabWidth(0)
                assertEquals(1, repository.awaitSettings { it.tabWidth == 1 }.tabWidth)

                repository.setTabWidth(99)
                assertEquals(8, repository.awaitSettings { it.tabWidth == 8 }.tabWidth)
            } finally {
                close(scope)
            }
        }

    @Test
    fun wrongValueTypesFallBackToDefaults() =
        runBlocking {
            val scope = newScope()
            try {
                val dataStore = SettingsDataStore.create(file(), scope, logger)
                dataStore.edit { preferences ->
                    preferences[stringPreferencesKey("text_size_sp")] = "huge"
                    preferences[stringPreferencesKey("tab_width")] = "wide"
                    preferences[stringPreferencesKey("line_numbers")] = "yes"
                    preferences[stringPreferencesKey("soft_wrap")] = "yes"
                    preferences[stringPreferencesKey("show_whitespace")] = "yes"
                    preferences[stringPreferencesKey("font_family")] = "serif"
                    preferences[stringPreferencesKey("soft_tabs")] = "yes"
                    preferences[PreferenceKeys.THEME_MODE] = "solarized"
                }

                val settings = DataStoreSettingsRepository(dataStore, logger).awaitSettings()

                assertEquals(PersistedSettings(), settings)
                assertTrue(logs.none { it.contains("read") })
            } finally {
                close(scope)
            }
        }

    @Test
    fun settingsFlowEmitsAfterEachWrite() =
        runBlocking {
            val scope = newScope()
            try {
                val repository = repository(scope)

                repository.setSoftTabs(false)
                val value = repository.awaitSettings { !it.softTabs }

                assertEquals(false, value.softTabs)

                repository.setShowWhitespace(false)
                val whitespace = repository.awaitSettings { !it.showWhitespace }

                assertEquals(false, whitespace.showWhitespace)
            } finally {
                close(scope)
            }
        }
}
