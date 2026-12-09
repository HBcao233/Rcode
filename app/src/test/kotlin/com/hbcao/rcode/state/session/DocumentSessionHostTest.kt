package com.hbcao.rcode.state.session

import com.hbcao.rcode.editor.DocumentFormat
import com.hbcao.rcode.editor.EditorSessionApi
import com.hbcao.rcode.editor.FakeEditorSession
import com.hbcao.rcode.platform.document.DocumentKey
import com.hbcao.rcode.platform.session.SessionSnapshot
import com.hbcao.rcode.platform.session.SessionTab
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tab identity, lifecycle and URI reference counting of [DocumentSessionHost]
 * (T-0037 V2/V3, ADR-0005 §1–§2).
 */
class DocumentSessionHostTest {
    private class Factory : EditorSessionFactory {
        val created = mutableListOf<FakeEditorSession>()

        override fun create(): EditorSessionApi = FakeEditorSession().also { created += it }
    }

    private fun openedSession(text: String = "alpha"): FakeEditorSession = FakeEditorSession(text)

    @Test
    fun `first tab is a blank untitled document`() {
        val host = DocumentSessionHost(Factory())
        val tab = host.activeSession

        assertEquals(1L, tab.tabId)
        assertEquals(0L, tab.documentId)
        assertEquals("untitled.txt", tab.displayName)
        assertNull(tab.documentKey)
        assertTrue(tab.isReusableBlank)
        assertEquals(listOf(tab.tabId), host.tabs.value.map { it.tabId })
    }

    @Test
    fun `a tab named by the user is not reusable even without a URI`() {
        val host = DocumentSessionHost(Factory())
        val named = host.appendBlankTab(displayName = "a.txt")

        assertEquals("a.txt", named.displayName)
        assertNull(named.documentKey)
        assertFalse("a user-given name is visible state and must survive an open", named.isReusableBlank)
        assertNull(host.activeSession.documentKey)
    }

    @Test
    fun `a new tab gets a stable tabId and a new documentId`() {
        val factory = Factory()
        val host = DocumentSessionHost(factory)
        val second =
            host.appendOpenedTab(
                session = openedSession(),
                documentKey = DocumentKey("content://a"),
                displayName = "a.txt",
                path = "content://a",
                canWrite = true,
                document = null,
                version = 2,
                format = DocumentFormat.NEW_FILE,
            )

        assertEquals(2L, second.tabId)
        assertEquals(1L, second.documentId)
        assertEquals(2, host.tabs.value.size)
        assertSame(second, host.activeSession)
        assertEquals(DocumentKey("content://a"), second.documentKey)
    }

    @Test
    fun `replaceSession keeps tabId but assigns a new documentId`() {
        val host = DocumentSessionHost(Factory())
        val tab = host.activeSession
        val previous = tab.session
        val replacement = openedSession("alpha")

        host.replaceSession(
            tab = tab,
            session = replacement,
            documentKey = DocumentKey("content://a"),
            displayName = "a.txt",
            path = "content://a",
            canWrite = true,
            document = null,
            version = 2,
            format = DocumentFormat.NEW_FILE,
        )

        assertEquals(1L, tab.tabId)
        assertEquals(1L, tab.documentId)
        assertEquals(DocumentKey("content://a"), tab.documentKey)
        assertSame(replacement, tab.session)

        assertEquals(1, host.tabs.value.size)
        assertEquals(
            "a.txt",
            host.tabs.value
                .single()
                .displayName,
        )
        assertEquals(
            1L,
            host.tabs.value
                .single()
                .documentId,
        )
        // The host does not close the previous session; the highlight worker does.
        assertEquals(0, (previous as FakeEditorSession).closeCalls)
    }

    @Test
    fun `save-as keeps the documentId because the session is not replaced`() {
        val host = DocumentSessionHost(Factory())
        val tab = host.activeSession
        host.replaceSession(
            tab = tab,
            session = openedSession("alpha"),
            documentKey = DocumentKey("content://a"),
            displayName = "a.txt",
            path = "content://a",
            canWrite = true,
            document = null,
            version = 2,
            format = DocumentFormat.NEW_FILE,
        )
        val identity = tab.documentId

        // A save-as changes the file handle, never the session or its documentId.
        tab.documentKey = DocumentKey("content://copy")
        tab.displayName = "copy.txt"
        host.refresh()

        assertEquals(identity, tab.documentId)
        assertEquals(identity, host.activeDocumentState().let { it.documentId })
    }

    @Test
    fun `findByUri finds the open tab and activate switches back`() {
        val host = DocumentSessionHost(Factory())
        val first = host.activeSession
        val second =
            host.appendOpenedTab(
                openedSession("beta"),
                DocumentKey("content://b"),
                "b.txt",
                "content://b",
                true,
                null,
                2,
                DocumentFormat.NEW_FILE,
            )

        assertSame(second, host.findByUri("content://b"))
        assertNull(host.findByUri("content://missing"))

        host.activate(first.tabId)
        assertSame(first, host.activeSession)
        assertEquals(first.tabId, host.activeTabId.value)
    }

    @Test
    fun `closing the active tab activates the right neighbour`() {
        val host = DocumentSessionHost(Factory())
        val first = host.activeSession
        val second =
            host.appendOpenedTab(
                openedSession(),
                DocumentKey("content://b"),
                "b.txt",
                "content://b",
                true,
                null,
                2,
                DocumentFormat.NEW_FILE,
            )
        val third =
            host.appendOpenedTab(
                openedSession(),
                DocumentKey("content://c"),
                "c.txt",
                "content://c",
                true,
                null,
                2,
                DocumentFormat.NEW_FILE,
            )
        host.activate(second.tabId)

        val next = host.close(second.tabId)

        assertSame(third, next)
        assertSame(third, host.activeSession)
        assertEquals(listOf(first.tabId, third.tabId), host.tabs.value.map { it.tabId })
    }

    @Test
    fun `closing the last tab falls back to its left neighbour`() {
        val host = DocumentSessionHost(Factory())
        val first = host.activeSession
        val second =
            host.appendOpenedTab(
                openedSession(),
                DocumentKey("content://b"),
                "b.txt",
                "content://b",
                true,
                null,
                2,
                DocumentFormat.NEW_FILE,
            )
        host.activate(second.tabId)

        val next = host.close(second.tabId)

        assertSame(first, next)
        assertSame(first, host.activeSession)
    }

    @Test
    fun `closing a background tab keeps the active tab`() {
        val host = DocumentSessionHost(Factory())
        val first = host.activeSession
        host.appendOpenedTab(
            openedSession(),
            DocumentKey("content://b"),
            "b.txt",
            "content://b",
            true,
            null,
            2,
            DocumentFormat.NEW_FILE,
        )
        val active = host.activeSession

        host.close(first.tabId)

        assertSame(active, host.activeSession)
        assertEquals(1, host.tabs.value.size)
    }

    @Test
    fun `closing the last tab creates a new untitled tab`() {
        val host = DocumentSessionHost(Factory())
        val first = host.activeSession

        val next = host.close(first.tabId)

        assertTrue(next != null && next !== first)
        assertEquals(1, host.tabs.value.size)
        assertNull(next?.documentKey)
        // The new tab is a fresh blank tab with a new documentId, so the editor
        // resets its viewport after the old tab's document is gone.
        assertEquals("untitled.txt", next?.displayName)
        assertEquals(1L, next?.documentId)
        assertEquals("tab ids are never reused", 2L, next?.tabId)
    }

    @Test
    fun `initialNextTabId is the first tab id and is never reused`() {
        val host = DocumentSessionHost(Factory(), initialNextTabId = 10L)

        assertEquals(10L, host.activeSession.tabId)
        assertEquals(11L, host.appendBlankTab().tabId)
        assertEquals(12L, host.appendBlankTab().tabId)
    }

    @Test
    fun `restoreTabs keeps the ids and order, reassigns documentIds and stays unloaded`() {
        val factory = Factory()
        val host = DocumentSessionHost(factory)
        val first = DocumentKey("content://test/a.txt")
        val snapshot =
            SessionSnapshot(
                activeTabId = 5L,
                nextTabId = 9L,
                tabs =
                    listOf(
                        SessionTab(
                            tabId = 5L,
                            documentKey = first,
                            displayName = "a.txt",
                            path = first.uri,
                            dirty = true,
                            caretByte = 12,
                            scrollX = 1.5f,
                            scrollY = 99f,
                        ),
                        SessionTab(
                            tabId = 7L,
                            documentKey = null,
                            displayName = "notes.txt",
                            path = null,
                            dirty = false,
                        ),
                    ),
            )

        host.restoreTabs(snapshot, nextTabIdWatermark = 12L)

        assertEquals(listOf(5L, 7L), host.tabs.value.map { it.tabId })
        assertEquals(5L, host.activeTabId.value)
        assertEquals(listOf("a.txt", "notes.txt"), host.allSessions().map { it.displayName })
        assertTrue("restored content is loaded on first activation", host.allSessions().all { it.unloaded })
        assertEquals(listOf(1L, 2L), host.allSessions().map { it.documentId })
        val restored = host.find(5L)!!
        assertEquals(first, restored.documentKey)
        assertEquals(TabViewState(caretByte = 12, scrollX = 1.5f, scrollY = 99f), restored.viewState)
        val blank = host.find(7L)!!
        assertNull(blank.documentKey)
        assertEquals("notes.txt", blank.displayName)

        // The watermark is above every draft id, so a new tab cannot hit an orphan.
        assertEquals(12L, host.appendBlankTab().tabId)
    }

    @Test
    fun `closing the last restored tab uses the injected watermark`() {
        val host = DocumentSessionHost(Factory(), initialNextTabId = 1L)
        host.restoreTabs(
            SessionSnapshot(
                activeTabId = 1L,
                nextTabId = 2L,
                tabs = listOf(SessionTab(1L, null, "untitled.txt", null, dirty = false)),
            ),
            nextTabIdWatermark = 8L,
        )

        val next = host.close(1L)

        assertEquals(8L, next?.tabId)
    }

    @Test
    fun `document references are released only at the last tab`() {
        val host = DocumentSessionHost(Factory())
        val key = DocumentKey("content://a")

        assertTrue("an unretained key is released immediately", host.releaseDocument(key))

        host.retainDocument(key)
        host.retainDocument(key)
        assertEquals(2, host.documentReferenceCount(key))

        assertFalse(host.releaseDocument(key))
        assertEquals(1, host.documentReferenceCount(key))
        assertTrue(host.releaseDocument(key))
        assertEquals(0, host.documentReferenceCount(key))
        assertTrue(host.releaseDocument(key))
    }

    @Test
    fun `closeAll closes every session and clears the tabs`() {
        val factory = Factory()
        val host = DocumentSessionHost(factory)
        host.appendOpenedTab(
            openedSession(),
            DocumentKey("content://b"),
            "b.txt",
            "content://b",
            true,
            null,
            2,
            DocumentFormat.NEW_FILE,
        )

        host.closeAll()

        assertTrue(host.tabs.value.isEmpty())
        assertTrue(factory.created.all { it.closeCalls == 1 })
    }
}
