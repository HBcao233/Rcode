package com.hbcao.rcode.state.session

import com.hbcao.rcode.editor.DocumentFormat
import com.hbcao.rcode.editor.EditorSessionApi
import com.hbcao.rcode.editor.FakeEditorSession
import com.hbcao.rcode.platform.document.DocumentKey
import com.hbcao.rcode.platform.draft.DraftKey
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
    fun `first tab is an untitled document with the M1 sentinel draft key`() {
        val host = DocumentSessionHost(Factory())
        val tab = host.activeSession

        assertEquals(1L, tab.tabId)
        assertEquals(0L, tab.documentId)
        assertEquals(DraftKey("untitled:1"), tab.draftKey)
        assertEquals(DraftKey.UNTITLED_DISPLAY_NAME, tab.displayName)
        assertNull(tab.documentKey)
        assertTrue(tab.isPristineUntitled)
        assertEquals(listOf(tab.tabId), host.tabs.value.map { it.tabId })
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
        assertEquals(DraftKey("content://a"), second.draftKey)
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
            draftKey = DraftKey("content://a"),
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
        assertEquals(DraftKey("content://a"), tab.draftKey)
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
            draftKey = DraftKey("content://a"),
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
        tab.draftKey = DraftKey("content://copy")
        host.refresh()

        assertEquals(identity, tab.documentId)
        assertEquals(identity, host.activeDocumentState().let { (it as com.hbcao.rcode.state.DocumentUiState.Opened).documentId })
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
        // The new tab keeps the M1 sentinel key and gets a fresh documentId, so the
        // editor resets its viewport after the old tab's document is gone.
        assertEquals(DraftKey("untitled:${next!!.tabId}"), next?.draftKey)
        assertEquals(1L, next?.documentId)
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
