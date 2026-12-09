package com.hbcao.rcode.platform.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.preferencesDataStoreFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import java.io.File

/** Receives a message and an optional cause; matches the other platform stores. */
typealias SettingsLogger = (String, Throwable?) -> Unit

/**
 * Process-wide provider for the settings [DataStore] (T-0048, Q-T48-1).
 *
 * # Single instance
 *
 * A DataStore file may only be opened once per process: creating a second instance for
 * the same file throws `IllegalStateException`. [get] therefore caches the instance in
 * this object (double-checked locking) so [com.hbcao.rcode.MainActivity] and the later
 * settings UI (T-0049) share it. The workspace store (T-0041) must use its own file and
 * must not reuse this instance.
 *
 * # Corruption
 *
 * A corrupt file would make every read throw `CorruptionException`. The provider
 * installs a [ReplaceFileCorruptionHandler] that logs once and replaces the file with
 * empty preferences, so readers see the defaults and the next write starts a fresh,
 * valid file.
 *
 * # Threading
 *
 * All reads and writes go through DataStore's own actor on its IO scope; callers use
 * `Flow`/`suspend`. [create] is exposed so JVM tests can point DataStore at a temporary
 * file and a test-controlled scope.
 */
object SettingsDataStore {
    @Volatile
    private var instance: DataStore<Preferences>? = null

    /**
     * Returns the process-wide settings store, creating it on first use.
     *
     * @param context any context; the application context is used to locate the file.
     * @param logger receives corruption events; only the logger of the first call is
     *   kept, later calls return the existing instance unchanged.
     */
    fun get(
        context: Context,
        logger: SettingsLogger = { _, _ -> },
    ): DataStore<Preferences> {
        instance?.let { return it }
        return synchronized(this) {
            instance ?: create(
                file = context.applicationContext.preferencesDataStoreFile(PreferenceKeys.FILE_NAME),
                logger = logger,
            ).also { instance = it }
        }
    }

    /**
     * Builds a store for [file] without caching it.
     *
     * Production code should call [get]; this overload exists for JVM persistence tests
     * (`PreferenceDataStoreFactory` works without an Android `Context`) and for tests
     * that need to simulate a process restart by cancelling [scope] and opening the same
     * file with a new scope.
     */
    fun create(
        file: File,
        scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
        logger: SettingsLogger = { _, _ -> },
    ): DataStore<Preferences> =
        PreferenceDataStoreFactory.create(
            corruptionHandler =
                ReplaceFileCorruptionHandler { cause ->
                    logger("settings: corrupt preference file, resetting to defaults", cause)
                    emptyPreferences()
                },
            scope = scope,
            produceFile = { file },
        )
}
