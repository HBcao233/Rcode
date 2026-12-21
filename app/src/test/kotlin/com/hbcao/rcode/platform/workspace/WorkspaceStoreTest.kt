package com.hbcao.rcode.platform.workspace

import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.hbcao.rcode.platform.settings.DataStoreSettingsRepository
import com.hbcao.rcode.platform.settings.SettingsDataStore
import com.hbcao.rcode.state.PersistedSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Persisted workspace state on a real temporary DataStore file. */
class WorkspaceStoreTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val logs = mutableListOf<String>()
    private val logger: WorkspaceLogger = { message, _ -> logs += message }

    private val state =
        WorkspaceState(
            key = WorkspaceKey("content://p/tree/primary%3AProject"),
            displayName = "Project",
            canWrite = true,
            addedAtMillis = 1234L,
        )

    private fun workspaceFile(): File = File(temporaryFolder.root, "rcode_workspace.preferences_pb")

    private fun newScope(): CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private suspend fun close(scope: CoroutineScope) {
        scope.coroutineContext[Job]!!.cancelAndJoin()
    }

    private suspend fun WorkspaceStore.awaitState(): WorkspaceState? =
        withTimeout(5_000) {
            state.first()
        }

    private suspend fun WorkspaceStore.awaitState(predicate: (WorkspaceState?) -> Boolean): WorkspaceState? =
        withTimeout(5_000) {
            state.first(predicate)
        }

    private fun store(scope: CoroutineScope): DataStoreWorkspaceStore =
        DataStoreWorkspaceStore(WorkspaceDataStore.create(workspaceFile(), scope, logger), logger)

    @Test
    fun missingFileYieldsNoWorkspace() =
        runBlocking {
            val scope = newScope()
            try {
                assertNull(store(scope).awaitState())
            } finally {
                close(scope)
            }
        }

    @Test
    fun writtenWorkspaceSurvivesReopeningTheSameFile() =
        runBlocking {
            val firstScope = newScope()
            try {
                store(firstScope).save(state)
            } finally {
                close(firstScope)
            }

            val secondScope = newScope()
            try {
                assertEquals(state, store(secondScope).awaitState())
            } finally {
                close(secondScope)
            }
        }

    @Test
    fun clearRemovesTheStoredWorkspace() =
        runBlocking {
            val scope = newScope()
            try {
                val store = store(scope)
                store.save(state)
                assertEquals(state, store.awaitState { it != null })

                store.clear()

                assertNull(store.awaitState { it == null })
            } finally {
                close(scope)
            }
        }

    @Test
    fun corruptFileLogsOnceAndFallsBackToNoWorkspace() =
        runBlocking {
            val file = workspaceFile()
            file.parentFile?.mkdirs()
            file.writeBytes(byteArrayOf(0x52, 0x43, 0x4F, 0x44, 0x45, 0x00, 0x01))
            val scope = newScope()
            try {
                val store = store(scope)

                assertNull(store.awaitState())
                assertEquals(1, logs.count { it.contains("corrupt") })

                store.save(state)
                assertEquals(state, store.awaitState { it != null })
                assertEquals(1, logs.count { it.contains("corrupt") })
            } finally {
                close(scope)
            }
        }

    @Test
    fun missingKeyOrWrongTypeFallsBackToNoWorkspace() =
        runBlocking {
            val scope = newScope()
            try {
                val dataStore = WorkspaceDataStore.create(workspaceFile(), scope, logger)
                val store = DataStoreWorkspaceStore(dataStore, logger)
                dataStore.edit { preferences ->
                    preferences[WorkspacePreferenceKeys.TREE_URI] = state.key.treeUri
                    preferences[WorkspacePreferenceKeys.DISPLAY_NAME] = state.displayName
                    preferences[WorkspacePreferenceKeys.CAN_WRITE] = state.canWrite
                    preferences[WorkspacePreferenceKeys.ADDED_AT_MILLIS] = state.addedAtMillis
                    preferences[WorkspacePreferenceKeys.WORKSPACE_VERSION] = 1
                }
                assertEquals(state, store.awaitState())
                store.clear()

                dataStore.edit { preferences ->
                    preferences[WorkspacePreferenceKeys.TREE_URI] = state.key.treeUri
                }
                assertNull(store.awaitState { it == null })

                store.clear()
                dataStore.edit { preferences ->
                    preferences[WorkspacePreferenceKeys.TREE_URI] = state.key.treeUri
                    preferences[WorkspacePreferenceKeys.DISPLAY_NAME] = state.displayName
                    preferences[stringPreferencesKey("workspace_can_write")] = "yes"
                    preferences[WorkspacePreferenceKeys.ADDED_AT_MILLIS] = state.addedAtMillis
                    preferences[WorkspacePreferenceKeys.WORKSPACE_VERSION] = 1
                }
                assertNull(store.awaitState { it == null })
            } finally {
                close(scope)
            }
        }

    @Test
    fun unknownVersionIsTreatedAsNoWorkspace() =
        runBlocking {
            val scope = newScope()
            try {
                val dataStore = WorkspaceDataStore.create(workspaceFile(), scope, logger)
                val store = DataStoreWorkspaceStore(dataStore, logger)
                dataStore.edit { preferences ->
                    preferences[WorkspacePreferenceKeys.TREE_URI] = state.key.treeUri
                    preferences[WorkspacePreferenceKeys.DISPLAY_NAME] = state.displayName
                    preferences[WorkspacePreferenceKeys.CAN_WRITE] = state.canWrite
                    preferences[WorkspacePreferenceKeys.ADDED_AT_MILLIS] = state.addedAtMillis
                    preferences[WorkspacePreferenceKeys.WORKSPACE_VERSION] = 2
                }

                assertNull(store.awaitState())
            } finally {
                close(scope)
            }
        }

    @Test
    fun expandedPathsSurviveReopeningAndAreClearedWhenTreeChanges() =
        runBlocking {
            val firstScope = newScope()
            try {
                val store = store(firstScope)
                store.save(state)
                store.saveExpandedPaths(setOf("src", "src/main"))
                assertEquals(setOf("src", "src/main"), store.readExpandedPaths())
            } finally {
                close(firstScope)
            }

            val secondScope = newScope()
            try {
                val store = store(secondScope)
                assertEquals(setOf("src", "src/main"), store.readExpandedPaths())
                val other =
                    state.copy(
                        key = WorkspaceKey("content://p/tree/primary%3AOther"),
                        displayName = "Other",
                    )
                store.save(other)
                assertEquals(emptySet<String>(), store.readExpandedPaths())
                store.saveExpandedPaths(setOf("lib"))
                assertEquals(setOf("lib"), store.readExpandedPaths())

                store.clear()
                assertNull(store.awaitState { it == null })
                assertEquals(emptySet<String>(), store.readExpandedPaths())
            } finally {
                close(secondScope)
            }
        }

    @Test
    fun missingOrWrongTypedExpandedPathsFallBackToEmptyWithoutBreakingWorkspace() =
        runBlocking {
            val scope = newScope()
            try {
                val dataStore = WorkspaceDataStore.create(workspaceFile(), scope, logger)
                val store = DataStoreWorkspaceStore(dataStore, logger)
                store.save(state)
                assertEquals(emptySet<String>(), store.readExpandedPaths())

                dataStore.edit { preferences ->
                    preferences[stringPreferencesKey("workspace_expanded_paths")] = "not-a-set"
                }

                assertEquals(state, store.awaitState())
                assertEquals(emptySet<String>(), store.readExpandedPaths())
                assertEquals("Project", store.awaitState()?.displayName)

                store.saveExpandedPaths(setOf("docs"))
                assertEquals(setOf("docs"), store.readExpandedPaths())
                assertEquals(state, store.awaitState())
            } finally {
                close(scope)
            }
        }

    @Test
    fun workspaceKeysAreIsolatedFromTheSettingsStore() =
        runBlocking {
            val settingsFile = File(temporaryFolder.root, "rcode_settings.preferences_pb")
            val settingsScope = newScope()
            val workspaceScope = newScope()
            try {
                val settingsDataStore = SettingsDataStore.create(settingsFile, settingsScope, logger)
                val workspaceDataStore =
                    WorkspaceDataStore.create(workspaceFile(), workspaceScope, logger)
                val workspaceStore = DataStoreWorkspaceStore(workspaceDataStore, logger)

                workspaceStore.save(state)

                val settings =
                    withTimeout(5_000) {
                        DataStoreSettingsRepository(settingsDataStore, logger).settings.first()
                    }
                assertEquals(PersistedSettings(), settings)
                val settingsKeys =
                    settingsDataStore.data
                        .first()
                        .asMap()
                        .keys
                        .map { it.name }
                assertTrue(settingsKeys.none { it.startsWith("workspace_") })
                val workspaceKeys =
                    workspaceDataStore.data
                        .first()
                        .asMap()
                        .keys
                        .map { it.name }
                assertTrue(workspaceKeys.all { it.startsWith("workspace_") })
            } finally {
                close(settingsScope)
                close(workspaceScope)
            }
        }
}
