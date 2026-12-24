package com.hbcao.rcode.state

import com.hbcao.rcode.bridge.CoreBridge
import com.hbcao.rcode.editor.EditorSessionApi
import com.hbcao.rcode.editor.FakeEditorSession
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
 * The global `tab_width` / `soft_tabs` baseline and the per-tab install.
 *
 * The repository is a fake flow: it stands in for DataStore and counts every setter,
 * so the tests can prove the editor only **reads** the global layer.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MainViewModelTabSettingsTest {
    private class FakeBridge : CoreBridge {
        override fun ping(): String = "rcode-core 0.1.0"
    }

    private class FakeSettingsRepository(
        initial: PersistedSettings = PersistedSettings(),
    ) : SettingsRepository {
        val state = MutableStateFlow(initial)
        override val settings: Flow<PersistedSettings> get() = state

        /** Every setter increments this; must leave it at zero. */
        var writeCalls: Int = 0
            private set

        fun emit(settings: PersistedSettings) {
            state.value = settings
        }

        override suspend fun setTextSizeSp(textSizeSp: Int) {
            writeCalls++
        }

        override suspend fun setLineNumbers(enabled: Boolean) {
            writeCalls++
        }

        override suspend fun setSoftWrap(enabled: Boolean) {
            writeCalls++
        }

        override suspend fun setFontFamily(fontFamily: String) {
            writeCalls++
        }

        override suspend fun setTabWidth(tabWidth: Int) {
            writeCalls++
        }

        override suspend fun setSoftTabs(enabled: Boolean) {
            writeCalls++
        }

        override suspend fun setShowWhitespace(enabled: Boolean) {
            writeCalls++
        }

        override suspend fun setThemeMode(mode: ThemeMode) {
            writeCalls++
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
    ): MainViewModel {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        return MainViewModel(
            bridge = FakeBridge(),
            sessionFactory = factory,
            documentIo = FakeDocumentIo(),
            documentSaver = FakeDocumentSaver(),
            workDispatcher = dispatcher,
            ioDispatcher = dispatcher,
            settingsRepository = repository,
        )
    }

    @Test
    fun `global tab values become effective and are installed on the active session`() =
        runTest {
            val repository = FakeSettingsRepository()
            val factory = Factory(FakeEditorSession())
            val viewModel = newViewModel(repository, factory)
            advanceUntilIdle()

            assertEquals(4, viewModel.editorViewSettings.value.tabWidth)
            assertTrue(viewModel.editorViewSettings.value.softTabs)

            repository.emit(PersistedSettings(tabWidth = 6, softTabs = false))
            advanceUntilIdle()

            val settings = viewModel.editorViewSettings.value
            assertEquals(6, settings.tabWidth)
            assertEquals(6, settings.installedTabWidth)
            assertFalse(settings.softTabs)
            assertEquals(6, factory.created.first().tabWidth)
            assertEquals(listOf(6), factory.created.first().setTabWidthCalls)
            assertEquals(0, repository.writeCalls)
        }

    @Test
    fun `only the width change asks Rust while a soft-tab change is input policy only`() =
        runTest {
            val repository = FakeSettingsRepository()
            val factory = Factory(FakeEditorSession())
            val viewModel = newViewModel(repository, factory)
            advanceUntilIdle()

            repository.emit(PersistedSettings(tabWidth = 4, softTabs = false))
            advanceUntilIdle()

            assertFalse(viewModel.editorViewSettings.value.softTabs)
            assertTrue(
                factory.created
                    .first()
                    .setTabWidthCalls
                    .isEmpty(),
            )
            assertEquals(0, repository.writeCalls)
        }

    @Test
    fun `activating a background tab installs the current width before presenting it`() =
        runTest {
            val repository = FakeSettingsRepository()
            val factory = Factory(FakeEditorSession())
            val viewModel = newViewModel(repository, factory)
            advanceUntilIdle()

            // Tab 1 installed the width it was created with.
            repository.emit(PersistedSettings(tabWidth = 6))
            advanceUntilIdle()
            viewModel.newTab()
            advanceUntilIdle()
            // Tab 2 (active) moves to 8; tab 1 becomes a stale background tab.
            repository.emit(PersistedSettings(tabWidth = 8))
            advanceUntilIdle()
            val first = factory.created[0]
            val second = factory.created[1]
            assertEquals(8, second.tabWidth)
            assertEquals(6, first.tabWidth)

            viewModel.requestActivateTab(
                viewModel.tabs.value
                    .first()
                    .tabId,
            )
            advanceUntilIdle()

            assertEquals(8, first.tabWidth)
            assertEquals(8, viewModel.editorViewSettings.value.installedTabWidth)
            assertEquals(8, viewModel.editorViewSettings.value.tabWidth)
            assertEquals(0, repository.writeCalls)
        }

    @Test
    fun `a new tab starts from the Rust default and is rebuilt to the global width`() =
        runTest {
            val repository = FakeSettingsRepository(PersistedSettings(tabWidth = 7))
            val factory = Factory(FakeEditorSession())
            val viewModel = newViewModel(repository, factory)
            advanceUntilIdle()
            assertEquals(7, factory.created.first().tabWidth)

            viewModel.newTab()
            advanceUntilIdle()

            assertEquals(2, factory.created.size)
            assertEquals(7, factory.created[1].tabWidth)
            assertEquals(listOf(7), factory.created[1].setTabWidthCalls)
            assertEquals(7, viewModel.editorViewSettings.value.installedTabWidth)
        }

    @Test
    fun `switching tab settings never edits existing tab and space bytes`() =
        runTest {
            val repository = FakeSettingsRepository()
            val factory = Factory(FakeEditorSession("a\tb    c"))
            val viewModel = newViewModel(repository, factory)
            advanceUntilIdle()
            val session = factory.created.first()
            val text = session.text()
            val version = session.version()
            val undo = session.canUndo()

            for (width in 1..8) {
                repository.emit(PersistedSettings(tabWidth = width, softTabs = false))
                advanceUntilIdle()
                repository.emit(PersistedSettings(tabWidth = width, softTabs = true))
                advanceUntilIdle()
            }

            assertEquals(text, session.text())
            assertEquals(version, session.version())
            assertEquals(undo, session.canUndo())
            assertEquals(0, repository.writeCalls)
        }

    @Test
    fun `an incomplete tab install keeps the old width and retries when idle`() =
        runTest {
            val repository = FakeSettingsRepository()
            val factory = Factory(FakeEditorSession())
            val viewModel = newViewModel(repository, factory)
            advanceUntilIdle()
            val session = factory.created.first()
            // The first Rust rebuild reports `complete = false` (text moved on).
            session.failNextTabWidth = true

            repository.emit(PersistedSettings(tabWidth = 6))
            advanceUntilIdle()

            // The failed attempt installed nothing; the idle retry then succeeded.
            assertEquals(listOf(6, 6), session.setTabWidthCalls)
            assertEquals(6, session.tabWidth)
            assertEquals(6, viewModel.editorViewSettings.value.installedTabWidth)
            assertEquals(6, viewModel.editorViewSettings.value.tabWidth)
            assertEquals(0, repository.writeCalls)
        }

    @Test
    fun `without a repository the defaults stay and no session is touched`() =
        runTest {
            val factory = Factory(FakeEditorSession())
            val viewModel = newViewModel(repository = null, factory = factory)
            advanceUntilIdle()

            assertEquals(4, viewModel.editorViewSettings.value.tabWidth)
            assertEquals(4, viewModel.editorViewSettings.value.installedTabWidth)
            assertTrue(viewModel.editorViewSettings.value.softTabs)
            assertTrue(
                factory.created
                    .first()
                    .setTabWidthCalls
                    .isEmpty(),
            )
        }
}
