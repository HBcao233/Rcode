package com.hbcao.rcode.state

import com.hbcao.rcode.bridge.CoreBridge
import com.hbcao.rcode.editor.EditorSessionApi
import com.hbcao.rcode.editor.FakeEditorSession
import com.hbcao.rcode.platform.draft.DraftMetadata
import com.hbcao.rcode.platform.draft.DraftRecord
import com.hbcao.rcode.platform.draft.DraftStore
import com.hbcao.rcode.platform.draft.DraftWriteResult
import com.hbcao.rcode.platform.session.SessionSnapshot
import com.hbcao.rcode.platform.session.SessionSnapshotStore
import com.hbcao.rcode.state.session.EditorSessionFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The settings page's global layer and the active tab's session merge.
 *
 * The fake repository counts every setter per key, so the tests can prove that the
 * page writes exactly one global key per action, and that the `Edit`-menu path never
 * writes storage or the draft store.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MainViewModelSettingsTest {
    private class FakeBridge : CoreBridge {
        override fun ping(): String = "rcode-core 0.1.0"
    }

    private class FakeSettingsRepository(
        initial: PersistedSettings = PersistedSettings(),
    ) : SettingsRepository {
        val state = MutableStateFlow(initial)
        override val settings: Flow<PersistedSettings> get() = state

        /** Setter call counts by key name; must write one key per action. */
        val writes: MutableMap<String, Int> = mutableMapOf()

        /** Values of the font-size writes, in order (step-collapsing regressions). */
        val writtenTextSizes: MutableList<Int> = mutableListOf()

        /** Values of the tab-width writes, in order. */
        val writtenTabWidths: MutableList<Int> = mutableListOf()

        /** Values of the theme writes, in order. */
        val writtenThemeModes: MutableList<ThemeMode> = mutableListOf()

        /** Makes every setter throw, to pin the pending-step reset on failure. */
        var failWrites: Boolean = false

        val totalWrites: Int get() = writes.values.sum()

        fun emit(settings: PersistedSettings) {
            state.value = settings
        }

        private fun record(key: String) {
            if (failWrites) throw IllegalStateException("settings write failed: $key")
            writes[key] = (writes[key] ?: 0) + 1
        }

        override suspend fun setTextSizeSp(textSizeSp: Int) {
            record("textSizeSp")
            writtenTextSizes += textSizeSp
        }

        override suspend fun setLineNumbers(enabled: Boolean) = record("lineNumbers")

        override suspend fun setSoftWrap(enabled: Boolean) = record("softWrap")

        override suspend fun setFontFamily(fontFamily: String) = record("fontFamily")

        override suspend fun setTabWidth(tabWidth: Int) {
            record("tabWidth")
            writtenTabWidths += tabWidth
        }

        override suspend fun setSoftTabs(enabled: Boolean) = record("softTabs")

        override suspend fun setShowWhitespace(enabled: Boolean) = record("showWhitespace")

        override suspend fun setThemeMode(mode: ThemeMode) {
            record("themeMode")
            writtenThemeModes += mode
        }
    }

    /** Counts every call, so a session-only change cannot touch the draft store. */
    private class CountingDraftStore : DraftStore {
        var writes: Int = 0
            private set
        var reads: Int = 0
            private set
        var deletes: Int = 0
            private set

        override suspend fun write(record: DraftRecord): DraftWriteResult {
            writes++
            return DraftWriteResult.Skipped(record.documentVersion)
        }

        override suspend fun read(tabId: Long): DraftRecord? {
            reads++
            return null
        }

        override suspend fun list(): List<DraftMetadata> = emptyList()

        override suspend fun delete(tabId: Long) {
            deletes++
        }

        override suspend fun deleteExpired(nowMillis: Long) = Unit
    }

    /** Counts snapshot calls, so a session-only change cannot touch the tab snapshot. */
    private class CountingSnapshotStore : SessionSnapshotStore {
        var reads: Int = 0
            private set
        var writes: Int = 0
            private set

        override suspend fun read(): SessionSnapshot? {
            reads++
            return null
        }

        override suspend fun write(snapshot: SessionSnapshot): Boolean {
            writes++
            return true
        }
    }

    private class Factory(
        private val initial: FakeEditorSession,
    ) : EditorSessionFactory {
        val created = mutableListOf<FakeEditorSession>()
        private var handedOutInitial = false

        override fun create(): EditorSessionApi {
            val session =
                if (!handedOutInitial) {
                    handedOutInitial = true
                    initial
                } else {
                    FakeEditorSession()
                }
            created += session
            return session
        }
    }

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun TestScope.newViewModel(
        repository: FakeSettingsRepository?,
        factory: Factory = Factory(FakeEditorSession()),
        draftStore: DraftStore? = null,
        snapshotStore: SessionSnapshotStore? = null,
        initialThemeMode: ThemeMode = ThemeMode.DEFAULT,
    ): MainViewModel {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        return MainViewModel(
            bridge = FakeBridge(),
            sessionFactory = factory,
            documentIo = FakeDocumentIo(),
            documentSaver = FakeDocumentSaver(),
            workDispatcher = dispatcher,
            ioDispatcher = dispatcher,
            draftStore = draftStore,
            snapshotStore = snapshotStore,
            settingsRepository = repository,
            initialThemeMode = initialThemeMode,
        )
    }

    @Test
    fun `the Edit menu font step rebases on the stored global value`() =
        runTest {
            val repository = FakeSettingsRepository(PersistedSettings(textSizeSp = 20))
            val viewModel = newViewModel(repository)
            advanceUntilIdle()

            viewModel.decreaseTextSize()
            advanceUntilIdle()

            // The base is the stored global value (20), not the code default (14).
            assertEquals(19, viewModel.editorViewSettings.value.textSizeSp)
            assertEquals(0, repository.totalWrites)
        }

    @Test
    fun `two fast font size steps add up instead of collapsing`() =
        runTest {
            val repository = FakeSettingsRepository(PersistedSettings(textSizeSp = 14))
            val viewModel = newViewModel(repository)
            advanceUntilIdle()

            // The fake does not echo, like a DataStore write that has not round-tripped
            // yet; both taps must reach the store as separate values.
            viewModel.stepGlobalTextSizeSp(+1)
            viewModel.stepGlobalTextSizeSp(+1)
            advanceUntilIdle()

            assertEquals(listOf(15, 16), repository.writtenTextSizes)

            // Once the stored value is visible again, the stepper rebases on it.
            repository.emit(PersistedSettings(textSizeSp = 16))
            advanceUntilIdle()
            viewModel.stepGlobalTextSizeSp(+1)
            advanceUntilIdle()

            assertEquals(17, repository.writtenTextSizes.last())
        }

    @Test
    fun `two fast tab width steps add up instead of collapsing`() =
        runTest {
            val repository = FakeSettingsRepository(PersistedSettings(tabWidth = 4))
            val viewModel = newViewModel(repository)
            advanceUntilIdle()

            viewModel.stepGlobalTabWidth(+1)
            viewModel.stepGlobalTabWidth(+1)
            advanceUntilIdle()

            assertEquals(listOf(5, 6), repository.writtenTabWidths)
        }

    @Test
    fun `a failed global write drops the pending step so the next one rebases`() =
        runTest {
            val repository = FakeSettingsRepository(PersistedSettings(textSizeSp = 14))
            val viewModel = newViewModel(repository)
            advanceUntilIdle()

            repository.failWrites = true
            viewModel.stepGlobalTextSizeSp(+1) // 15, rejected by the store
            advanceUntilIdle()

            repository.failWrites = false
            viewModel.stepGlobalTextSizeSp(+1)
            advanceUntilIdle()

            // The stored value is still 14, so the next step is 15 again (not 16).
            assertEquals(listOf(15), repository.writtenTextSizes)
        }

    @Test
    fun `the settings page never creates a session override`() =
        runTest {
            val repository = FakeSettingsRepository()
            val viewModel = newViewModel(repository)
            advanceUntilIdle()

            viewModel.stepGlobalTextSizeSp(+1)
            viewModel.stepGlobalTabWidth(+1)
            viewModel.setGlobalLineNumbers(false)
            viewModel.setGlobalSoftWrap(true)
            viewModel.setGlobalSoftTabs(false)
            viewModel.setGlobalShowWhitespace(false)
            advanceUntilIdle()

            assertEquals(6, repository.totalWrites)
            assertEquals(1, repository.writes["showWhitespace"])
        }

    @Test
    fun `the settings page sees the global value while the tab keeps its override`() =
        runTest {
            val repository = FakeSettingsRepository(PersistedSettings(textSizeSp = 20, lineNumbers = false))
            val viewModel = newViewModel(repository)
            advanceUntilIdle()

            // The Edit menu changes the active tab's session value only.
            viewModel.setTextSizeSp(12f)
            viewModel.setLineNumbersVisible(true)
            advanceUntilIdle()

            assertEquals(12, viewModel.editorViewSettings.value.textSizeSp)
            assertTrue(viewModel.editorViewSettings.value.lineNumbers)
            assertEquals(20, viewModel.persistedSettings.value.textSizeSp)
            assertFalse(viewModel.persistedSettings.value.lineNumbers)
            assertEquals(0, repository.totalWrites)
        }

    @Test
    fun `each settings page action writes exactly one global key`() =
        runTest {
            val repository = FakeSettingsRepository()
            val viewModel = newViewModel(repository)
            advanceUntilIdle()

            viewModel.setGlobalTextSizeSp(20)
            viewModel.setGlobalLineNumbers(false)
            viewModel.setGlobalSoftWrap(true)
            viewModel.setGlobalTabWidth(6)
            viewModel.setGlobalSoftTabs(false)
            viewModel.setGlobalShowWhitespace(false)
            advanceUntilIdle()

            assertEquals(1, repository.writes["textSizeSp"])
            assertEquals(1, repository.writes["lineNumbers"])
            assertEquals(1, repository.writes["softWrap"])
            assertEquals(1, repository.writes["tabWidth"])
            assertEquals(1, repository.writes["softTabs"])
            assertEquals(1, repository.writes["showWhitespace"])
            assertEquals(6, repository.totalWrites)
            assertEquals(null, repository.writes["fontFamily"])
            assertEquals(null, repository.writes["themeMode"])
        }

    @Test
    fun `the theme page writes only the global theme key`() =
        runTest {
            val repository = FakeSettingsRepository()
            val viewModel = newViewModel(repository)
            advanceUntilIdle()

            viewModel.setGlobalThemeMode(ThemeMode.DARK)
            viewModel.setGlobalThemeMode(ThemeMode.LIGHT)
            advanceUntilIdle()

            // One key only, never a session override (the theme has none).
            assertEquals(listOf(ThemeMode.DARK, ThemeMode.LIGHT), repository.writtenThemeModes)
            assertEquals(2, repository.totalWrites)
        }

    @Test
    fun `the stored theme reaches persistedSettings without touching the editor projection`() =
        runTest {
            val repository = FakeSettingsRepository()
            val viewModel = newViewModel(repository)
            advanceUntilIdle()
            val editorSettingsBefore = viewModel.editorViewSettings.value

            repository.emit(PersistedSettings(themeMode = ThemeMode.DARK))
            advanceUntilIdle()

            // The theme is applied by the Compose theme layer, not by EditorViewSettings.
            assertEquals(ThemeMode.DARK, viewModel.persistedSettings.value.themeMode)
            assertEquals(editorSettingsBefore, viewModel.editorViewSettings.value)
            assertEquals(0, repository.totalWrites)
        }

    @Test
    fun `the theme hint seeds the first frame before the store answers`() =
        runTest {
            // No repository yet: the first composition must already use the stored mode
            // instead of the SYSTEM default (cold start with a forced dark theme).
            val viewModel = newViewModel(repository = null, initialThemeMode = ThemeMode.DARK)
            advanceUntilIdle()

            assertEquals(ThemeMode.DARK, viewModel.persistedSettings.value.themeMode)
        }

    @Test
    fun `a global write waits for the flow instead of changing the value optimistically`() =
        runTest {
            val repository = FakeSettingsRepository(PersistedSettings(textSizeSp = 14))
            val viewModel = newViewModel(repository)
            advanceUntilIdle()

            viewModel.setGlobalTextSizeSp(28)
            advanceUntilIdle()
            // The fake does not emit after a write, so the displayed value is still the
            // stored one; the page must not show an unconfirmed value.
            assertEquals(14, viewModel.persistedSettings.value.textSizeSp)
            assertEquals(14, viewModel.editorViewSettings.value.textSizeSp)

            repository.emit(PersistedSettings(textSizeSp = 28))
            advanceUntilIdle()
            assertEquals(28, viewModel.persistedSettings.value.textSizeSp)
            assertEquals(28, viewModel.editorViewSettings.value.textSizeSp)
        }

    @Test
    fun `keys without an override follow the global flow while overridden keys do not`() =
        runTest {
            val repository = FakeSettingsRepository(PersistedSettings(textSizeSp = 14, lineNumbers = true, softWrap = false))
            val viewModel = newViewModel(repository)
            advanceUntilIdle()

            viewModel.setTextSizeSp(22f)
            advanceUntilIdle()

            repository.emit(PersistedSettings(textSizeSp = 18, lineNumbers = false, softWrap = true))
            advanceUntilIdle()

            val effective = viewModel.editorViewSettings.value
            assertEquals(22, effective.textSizeSp)
            assertFalse(effective.lineNumbers)
            assertTrue(effective.softWrap)
            // The page still reads the global layer, not the override.
            assertEquals(18, viewModel.persistedSettings.value.textSizeSp)
        }

    @Test
    fun `tab width changes install once and are idempotent`() =
        runTest {
            val repository = FakeSettingsRepository()
            val factory = Factory(FakeEditorSession())
            val viewModel = newViewModel(repository, factory)
            advanceUntilIdle()
            val session = factory.created.first()
            assertEquals(emptyList<Int>(), session.setTabWidthCalls)

            repository.emit(PersistedSettings(tabWidth = 6))
            advanceUntilIdle()
            assertEquals(listOf(6), session.setTabWidthCalls)
            assertEquals(6, viewModel.editorViewSettings.value.tabWidth)
            assertEquals(6, viewModel.editorViewSettings.value.installedTabWidth)

            // A duplicate emission must not start another install.
            repository.emit(PersistedSettings(tabWidth = 6))
            advanceUntilIdle()
            assertEquals(listOf(6), session.setTabWidthCalls)
        }

    @Test
    fun `turning soft wrap off goes through the wrap column path`() =
        runTest {
            val repository = FakeSettingsRepository(PersistedSettings(softWrap = true))
            val viewModel = newViewModel(repository)
            advanceUntilIdle()

            viewModel.requestWrapColumns(40)
            advanceUntilIdle()
            assertEquals(40, viewModel.editorViewSettings.value.wrapColumns)
            assertTrue(viewModel.editorViewSettings.value.softWrap)

            repository.emit(PersistedSettings(softWrap = false))
            advanceUntilIdle()

            assertFalse(viewModel.editorViewSettings.value.softWrap)
            assertEquals(0, viewModel.editorViewSettings.value.wrapColumns)
        }

    @Test
    fun `the Edit menu path never writes the repository the draft store or the snapshot`() =
        runTest {
            val repository = FakeSettingsRepository(PersistedSettings(textSizeSp = 18, lineNumbers = true))
            val drafts = CountingDraftStore()
            val snapshots = CountingSnapshotStore()
            val viewModel = newViewModel(repository, draftStore = drafts, snapshotStore = snapshots)
            advanceUntilIdle()
            // Startup recovery may read the stores and schedule one snapshot; only
            // changes after it matter.
            val readsAfterStartup = drafts.reads
            val writesAfterStartup = drafts.writes
            val snapshotReadsAfterStartup = snapshots.reads
            val snapshotWritesAfterStartup = snapshots.writes

            viewModel.decreaseTextSize()
            viewModel.increaseTextSize()
            viewModel.setLineNumbersVisible(false)
            viewModel.setSoftWrap(true)
            advanceUntilIdle()

            assertEquals(0, repository.totalWrites)
            assertEquals(writesAfterStartup, drafts.writes)
            assertEquals(readsAfterStartup, drafts.reads)
            assertEquals(0, drafts.deletes)
            assertEquals(snapshotReadsAfterStartup, snapshots.reads)
            assertEquals(snapshotWritesAfterStartup, snapshots.writes)
        }

    @Test
    fun `show whitespace is global and never touches the session or document state`() =
        runTest {
            val factory = Factory(FakeEditorSession("alpha\nbeta"))
            val repository = FakeSettingsRepository()
            val drafts = CountingDraftStore()
            val snapshots = CountingSnapshotStore()
            val viewModel = newViewModel(repository, factory, drafts, snapshots)
            advanceUntilIdle()
            val session = factory.created.first()
            val textBefore = session.text()
            val versionBefore = session.version()
            val cursorBefore = session.cursor()
            val selectionBefore = session.selection()
            val undoBefore = session.canUndo()
            val redoBefore = session.canRedo()
            val dirtyBefore = viewModel.dirty.value
            val documentBefore = viewModel.documentState.value
            val draftWrites = drafts.writes
            val snapshotWrites = snapshots.writes

            viewModel.setGlobalShowWhitespace(false)
            advanceUntilIdle()
            repository.emit(PersistedSettings(showWhitespace = false))
            advanceUntilIdle()

            assertEquals(1, repository.writes["showWhitespace"])
            assertFalse(viewModel.persistedSettings.value.showWhitespace)
            assertFalse(viewModel.editorViewSettings.value.showWhitespace)
            assertEquals(textBefore, session.text())
            assertEquals(versionBefore, session.version())
            assertEquals(cursorBefore, session.cursor())
            assertEquals(selectionBefore, session.selection())
            assertEquals(undoBefore, session.canUndo())
            assertEquals(redoBefore, session.canRedo())
            assertEquals(dirtyBefore, viewModel.dirty.value)
            assertEquals(documentBefore, viewModel.documentState.value)
            assertEquals(draftWrites, drafts.writes)
            assertEquals(snapshotWrites, snapshots.writes)
        }

    @Test
    fun `show whitespace follows the global layer across tab switches`() =
        runTest {
            val repository = FakeSettingsRepository(PersistedSettings(showWhitespace = false))
            val viewModel = newViewModel(repository)
            advanceUntilIdle()
            assertFalse(viewModel.editorViewSettings.value.showWhitespace)

            viewModel.newTab()
            advanceUntilIdle()

            assertFalse(viewModel.editorViewSettings.value.showWhitespace)
            assertEquals(0, repository.totalWrites)
        }

    @Test
    fun `closing a tab releases its session overrides`() =
        runTest {
            val repository = FakeSettingsRepository(PersistedSettings(textSizeSp = 16))
            val viewModel = newViewModel(repository)
            advanceUntilIdle()
            val firstTab = viewModel.activeTabId.value

            viewModel.newTab()
            advanceUntilIdle()
            val secondTab = viewModel.activeTabId.value
            viewModel.decreaseTextSize()
            advanceUntilIdle()
            assertEquals(15, viewModel.editorViewSettings.value.textSizeSp)

            viewModel.requestCloseTab(secondTab)
            advanceUntilIdle()

            assertEquals(firstTab, viewModel.activeTabId.value)
            assertEquals(16, viewModel.editorViewSettings.value.textSizeSp)
            assertEquals(0, repository.totalWrites)
        }
}
