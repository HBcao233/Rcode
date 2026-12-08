package com.hbcao.rcode.state.session

import com.hbcao.rcode.editor.DocumentFormat
import com.hbcao.rcode.editor.EditorSessionApi
import com.hbcao.rcode.editor.FakeEditorSession
import com.hbcao.rcode.platform.document.DocumentKey
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Global undo budget (T-0037 V6, ADR-0005 §5). The fake sessions expose their
 * history size, so the controller can be exercised without a 128 MiB document.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class HistoryBudgetControllerTest {
    private class Factory : EditorSessionFactory {
        override fun create(): EditorSessionApi = FakeEditorSession()
    }

    private fun TestScope.controller(
        host: DocumentSessionHost,
        budget: Long,
        trimmed: MutableList<Set<Long>> = mutableListOf(),
    ): HistoryBudgetController =
        HistoryBudgetController(
            scope = this,
            workDispatcher = StandardTestDispatcher(testScheduler),
            sessions = { host.allSessions() },
            activeTabId = { host.activeTabId.value },
            globalBudgetBytes = budget,
            onTrimmed = { ids -> trimmed += ids },
        )

    private fun DocumentSessionHost.addTab(
        key: String,
        historyBytes: Long,
        newestGroupBytes: Long = 0,
        editedAt: Long = 0,
    ): DocumentSession {
        val session = FakeEditorSession()
        session.historyBytesValue = historyBytes
        session.newestHistoryGroupBytes = newestGroupBytes
        val tab =
            appendOpenedTab(
                session = session,
                documentKey = DocumentKey(key),
                displayName = key,
                path = key,
                canWrite = true,
                document = null,
                version = session.version(),
                format = DocumentFormat.NEW_FILE,
            )
        tab.markEdited(editedAt)
        return tab
    }

    @Test
    fun `under budget nothing is trimmed`() =
        runTest {
            val host = DocumentSessionHost(Factory())
            val active = host.activeSession
            active.session.let { (it as FakeEditorSession).historyBytesValue = 50 }
            val trimmed = mutableListOf<Set<Long>>()

            val result = controller(host, budget = 100, trimmed = trimmed).checkNow()

            assertEquals(50, result.totalBytes)
            assertTrue(result.trimmedTabIds.isEmpty())
            assertTrue(trimmed.isEmpty())
        }

    @Test
    fun `the oldest background tab is trimmed first`() =
        runTest {
            val host = DocumentSessionHost(Factory())
            val active = host.activeSession
            (active.session as FakeEditorSession).historyBytesValue = 10
            val oldest = host.addTab("content://old", historyBytes = 50, editedAt = 10)
            val newer = host.addTab("content://new", historyBytes = 50, editedAt = 20)
            host.activate(active.tabId)
            val trimmed = mutableListOf<Set<Long>>()

            val result = controller(host, budget = 100, trimmed = trimmed).checkNow()

            assertEquals(60, result.totalBytes)
            assertEquals(setOf(oldest.tabId), result.trimmedTabIds)
            assertEquals(setOf(oldest.tabId), trimmed.single())
            assertEquals(0, (oldest.session as FakeEditorSession).historyBytesValue)
            assertEquals(50, (newer.session as FakeEditorSession).historyBytesValue)
        }

    @Test
    fun `composing and saving background tabs are never trimmed`() =
        runTest {
            val host = DocumentSessionHost(Factory())
            val active = host.activeSession
            (active.session as FakeEditorSession).historyBytesValue = 10
            val composing = host.addTab("content://composing", historyBytes = 80, editedAt = 1)
            composing.isComposing = true
            val saving = host.addTab("content://saving", historyBytes = 80, editedAt = 2)
            saving.isSaving = true
            host.activate(active.tabId)

            val result = controller(host, budget = 100).checkNow()

            // Background tabs that are composing or saving are skipped; the active tab
            // is not busy, so it is trimmed as the last resort.
            assertEquals(160, result.totalBytes)
            assertEquals(setOf(active.tabId), result.trimmedTabIds)
            assertEquals(80, (composing.session as FakeEditorSession).historyBytesValue)
            assertEquals(80, (saving.session as FakeEditorSession).historyBytesValue)
            assertEquals(0, (active.session as FakeEditorSession).historyBytesValue)
        }

    @Test
    fun `the active tab is trimmed only after the background ones`() =
        runTest {
            val host = DocumentSessionHost(Factory())
            val active = host.activeSession
            (active.session as FakeEditorSession).apply {
                historyBytesValue = 100
                newestHistoryGroupBytes = 20
            }
            val background = host.addTab("content://bg", historyBytes = 50, newestGroupBytes = 20, editedAt = 5)
            host.activate(active.tabId)
            val refreshed = mutableSetOf<Long>()

            val result =
                HistoryBudgetController(
                    scope = this,
                    workDispatcher = StandardTestDispatcher(testScheduler),
                    sessions = { host.allSessions() },
                    activeTabId = { host.activeTabId.value },
                    globalBudgetBytes = 40,
                    onTrimmed = { ids -> refreshed += ids },
                ).checkNow()

            assertEquals(40, result.totalBytes)
            assertEquals(setOf(background.tabId, active.tabId), result.trimmedTabIds)
            assertEquals(20, (background.session as FakeEditorSession).historyBytesValue)
            assertEquals(20, (active.session as FakeEditorSession).historyBytesValue)
            assertEquals(setOf(background.tabId, active.tabId), refreshed)
        }

    @Test
    fun `a busy active tab is left alone`() =
        runTest {
            val host = DocumentSessionHost(Factory())
            val active = host.activeSession
            (active.session as FakeEditorSession).historyBytesValue = 200
            host.addTab("content://bg", historyBytes = 50, editedAt = 1)
            host.activate(active.tabId)
            active.isComposing = true

            val result = controller(host, budget = 100).checkNow()

            assertEquals(200, (active.session as FakeEditorSession).historyBytesValue)
            assertEquals(setOf(host.allSessions().first { it.tabId != active.tabId }.tabId), result.trimmedTabIds)
            assertEquals(200, result.totalBytes)
        }
}
