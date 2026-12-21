package com.hbcao.rcode.platform.workspace

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.io.File

/** Receives a message and an optional cause; matches the other platform stores. */
internal typealias WorkspaceLogger = (String, Throwable?) -> Unit

/**
 * Preference keys of the workspace store.
 *
 * The names and structure are persisted on disk: never rename a key without bumping
 * `workspace_version` and adding a migration. Workspace state lives in its own file so
 * the settings store and the session snapshot never carry workspace data.
 */
internal object WorkspacePreferenceKeys {
    /** File name passed to DataStore; the actual file is `datastore/rcode_workspace.preferences_pb`. */
    const val FILE_NAME = "rcode_workspace"

    /** Log tag used by the workspace provider and store. */
    const val LOG_TAG = "rcode-workspace"

    /** Stored workspace format version; only version 1 is readable. */
    const val VERSION: Int = 1

    val TREE_URI: Preferences.Key<String> = stringPreferencesKey("workspace_tree_uri")

    val DISPLAY_NAME: Preferences.Key<String> = stringPreferencesKey("workspace_display_name")

    val CAN_WRITE: Preferences.Key<Boolean> = booleanPreferencesKey("workspace_can_write")

    val ADDED_AT_MILLIS: Preferences.Key<Long> = longPreferencesKey("workspace_added_at_millis")

    val WORKSPACE_VERSION: Preferences.Key<Int> = intPreferencesKey("workspace_version")

    /**
     * Stored expanded directory paths of the current workspace; empty when absent,
     * wrong-typed or corrupt. Belongs to the tree URI stored in [TREE_URI].
     */
    val EXPANDED_PATHS: Preferences.Key<Set<String>> = stringSetPreferencesKey("workspace_expanded_paths")
}

/**
 * Process-wide provider for the workspace [DataStore].
 *
 * A DataStore file may only be opened once per process, so [get] caches the instance
 * (double-checked locking). This store uses a separate file from the settings store
 * and must never share that instance or its keys.
 */
internal object WorkspaceDataStore {
    @Volatile
    private var instance: DataStore<Preferences>? = null

    /** Returns the process-wide workspace store, creating it on first use. */
    fun get(
        context: Context,
        logger: WorkspaceLogger = { _, _ -> },
    ): DataStore<Preferences> {
        instance?.let { return it }
        return synchronized(this) {
            instance
                ?: create(
                    file = context.applicationContext.preferencesDataStoreFile(WorkspacePreferenceKeys.FILE_NAME),
                    logger = logger,
                ).also { instance = it }
        }
    }

    /**
     * Builds a store for [file] without caching it.
     *
     * Used by JVM persistence tests and by callers that need to simulate a process
     * restart by reopening the same file with a new scope.
     */
    fun create(
        file: File,
        scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
        logger: WorkspaceLogger = { _, _ -> },
    ): DataStore<Preferences> =
        PreferenceDataStoreFactory.create(
            corruptionHandler =
                ReplaceFileCorruptionHandler { cause ->
                    logger("workspace: corrupt preference file, resetting to no workspace", cause)
                    emptyPreferences()
                },
            scope = scope,
            produceFile = { file },
        )
}

/** Persistence boundary of the single current workspace. */
interface WorkspaceStore {
    /** Emits the persisted workspace, or `null` when none (or an invalid file) is stored. */
    val state: Flow<WorkspaceState?>

    /** Atomically replaces the stored workspace. */
    suspend fun save(state: WorkspaceState)

    /** Removes the stored workspace. */
    suspend fun clear()

    /**
     * Returns the persisted expanded directory paths of the current workspace.
     *
     * Implementations that do not persist expansion return an empty set.
     */
    suspend fun readExpandedPaths(): Set<String> = emptySet()

    /** Replaces the persisted expanded directory paths of the current workspace. */
    suspend fun saveExpandedPaths(paths: Set<String>) = Unit
}

/**
 * [WorkspaceStore] backed by the workspace [DataStore].
 *
 * Reads map every key independently and require the complete version-1 record: a
 * missing key, a wrong value type, an unknown version or an invalid field falls back to
 * "no workspace" instead of throwing. The flow catches read failures, logs once and
 * emits `null` so a broken file never terminates a collector.
 */
internal class DataStoreWorkspaceStore(
    private val dataStore: DataStore<Preferences>,
    private val logger: WorkspaceLogger = { _, _ -> },
    private val ioDispatcher: kotlinx.coroutines.CoroutineDispatcher = Dispatchers.IO,
) : WorkspaceStore {
    override val state: Flow<WorkspaceState?> =
        dataStore.data
            .map { preferences -> preferences.toWorkspaceState() }
            .catch { cause ->
                logger("workspace: reading preferences failed, treating as no workspace", cause)
                emit(null)
            }

    override suspend fun save(state: WorkspaceState) {
        dataStore.edit { preferences ->
            val previousTree = preferences[WorkspacePreferenceKeys.TREE_URI]
            if (previousTree != state.key.treeUri) {
                preferences.remove(WorkspacePreferenceKeys.EXPANDED_PATHS)
            }
            preferences[WorkspacePreferenceKeys.TREE_URI] = state.key.treeUri
            preferences[WorkspacePreferenceKeys.DISPLAY_NAME] = state.displayName
            preferences[WorkspacePreferenceKeys.CAN_WRITE] = state.canWrite
            preferences[WorkspacePreferenceKeys.ADDED_AT_MILLIS] = state.addedAtMillis
            preferences[WorkspacePreferenceKeys.WORKSPACE_VERSION] = WorkspacePreferenceKeys.VERSION
        }
    }

    override suspend fun clear() {
        dataStore.edit { preferences ->
            preferences.remove(WorkspacePreferenceKeys.TREE_URI)
            preferences.remove(WorkspacePreferenceKeys.DISPLAY_NAME)
            preferences.remove(WorkspacePreferenceKeys.CAN_WRITE)
            preferences.remove(WorkspacePreferenceKeys.ADDED_AT_MILLIS)
            preferences.remove(WorkspacePreferenceKeys.WORKSPACE_VERSION)
            preferences.remove(WorkspacePreferenceKeys.EXPANDED_PATHS)
        }
    }

    override suspend fun readExpandedPaths(): Set<String> =
        withContext(ioDispatcher) {
            try {
                dataStore.data
                    .catch { cause ->
                        logger("workspace: reading expanded paths failed", cause)
                        emit(emptyPreferences())
                    }.first()
                    .toExpandedPaths()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                logger("workspace: reading expanded paths failed", error)
                emptySet()
            }
        }

    override suspend fun saveExpandedPaths(paths: Set<String>) {
        dataStore.edit { preferences ->
            if (preferences[WorkspacePreferenceKeys.TREE_URI] == null) return@edit
            if (paths.isEmpty()) {
                preferences.remove(WorkspacePreferenceKeys.EXPANDED_PATHS)
            } else {
                preferences[WorkspacePreferenceKeys.EXPANDED_PATHS] = paths
            }
        }
    }
}

/**
 * Maps a workspace preferences snapshot to [WorkspaceState], or `null` when the record is
 * incomplete, of another version or has a wrong value type.
 *
 * `asMap()` is used so a wrong-typed value does not throw `ClassCastException`; it
 * simply fails the type check and yields "no workspace".
 */
internal fun Preferences.toWorkspaceState(): WorkspaceState? {
    val values = asMap()
    val version = values[WorkspacePreferenceKeys.WORKSPACE_VERSION] as? Int ?: return null
    if (version != WorkspacePreferenceKeys.VERSION) return null
    val treeUri = values[WorkspacePreferenceKeys.TREE_URI] as? String ?: return null
    if (treeUri.isBlank()) return null
    val displayName = values[WorkspacePreferenceKeys.DISPLAY_NAME] as? String ?: return null
    if (displayName.isBlank()) return null
    val canWrite = values[WorkspacePreferenceKeys.CAN_WRITE] as? Boolean ?: return null
    val addedAtMillis = values[WorkspacePreferenceKeys.ADDED_AT_MILLIS] as? Long ?: return null
    if (addedAtMillis < 0L) return null
    return WorkspaceState(
        key = WorkspaceKey(treeUri),
        displayName = displayName,
        canWrite = canWrite,
        addedAtMillis = addedAtMillis,
    )
}

/**
 * Maps a workspace preferences snapshot to its expanded directory paths.
 *
 * Missing keys, a missing/incomplete workspace record, a wrong-typed set or any
 * non-string member fall back to an empty set without affecting the workspace record.
 */
internal fun Preferences.toExpandedPaths(): Set<String> {
    if (toWorkspaceState() == null) return emptySet()
    val raw = asMap()[WorkspacePreferenceKeys.EXPANDED_PATHS] ?: return emptySet()
    if (raw !is Set<*>) return emptySet()
    val strings = raw.map { it as? String ?: return emptySet() }
    return strings.toSet()
}
