package com.hbcao.rcode.state.session

import com.hbcao.rcode.editor.DocumentFormat
import com.hbcao.rcode.editor.EditorSessionApi
import com.hbcao.rcode.platform.document.DocumentKey
import com.hbcao.rcode.platform.document.SavableDocument
import com.hbcao.rcode.platform.draft.DraftKey
import com.hbcao.rcode.state.DocumentUiState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Ordered set of open tabs and the active one (ADR-0005 §1–§2).
 *
 * The host allocates [DocumentSession.tabId] and [DocumentSession.documentId], decides
 * which tab a new file goes into, and keeps the `tabs` flow the UI observes. It never
 * reads, decodes or copies text: opening happens in the tab's [EditorSessionApi], and
 * this class only swaps the session reference after **both** the read and the `open`
 * succeeded (rollback is just "do not call [replaceSession]").
 *
 * ## Identity
 *
 * - `tabId` is assigned once and never changes; closing a tab frees it.
 * - `documentId` is assigned when an [EditorSessionApi] is installed. It changes only
 *   via [replaceSession] (blank tab reused for a file); saving, save-as and reloading
 *   the same file keep it so the editor does not reset its viewport.
 *
 * ## Threading
 *
 * Every method runs on the main thread: the fields are plain mutable state. Long
 * operations that build or load a session happen before the corresponding call, on a
 * background dispatcher.
 */
class DocumentSessionHost(
    private val sessionFactory: EditorSessionFactory,
    private val logger: (String, Throwable?) -> Unit = { _, _ -> },
) {
    /** Copy-on-write: the highlight worker may check references while the UI mutates. */
    private val sessions = CopyOnWriteArrayList<DocumentSession>()
    private var nextTabId: Long = 1L
    private var nextDocumentId: Long = 0L

    /** The very first tab keeps `documentId = 0` (M1's untitled viewport identity). */
    private var createdAnyTab: Boolean = false

    private val _tabs = MutableStateFlow<List<TabUiState>>(emptyList())

    /** Immutable snapshots of the tabs, in display order. */
    val tabs: StateFlow<List<TabUiState>> = _tabs.asStateFlow()

    private val _activeTabId = MutableStateFlow(0L)

    /** Identity of the active tab; always refers to a session in [tabs]. */
    val activeTabId: StateFlow<Long> = _activeTabId.asStateFlow()

    /** URI reference counts, so `DocumentIo.release` runs only for the last tab. */
    private val documentReferences = mutableMapOf<String, Int>()

    init {
        createInitialTab()
    }

    /** The tab the editor and the save/open flows operate on. */
    val activeSession: DocumentSession
        get() =
            sessions.firstOrNull { it.tabId == _activeTabId.value }
                ?: createInitialTab()

    /** All tabs in order; callers must not mutate the returned list. */
    fun allSessions(): List<DocumentSession> = sessions.toList()

    /** The tab backed by [uri], or `null`; the open flow activates it instead of reading. */
    fun findByUri(uri: String): DocumentSession? = sessions.firstOrNull { it.documentKey?.uri == uri }

    /** The tab with [tabId], or `null` when it was closed. */
    fun find(tabId: Long): DocumentSession? = sessions.firstOrNull { it.tabId == tabId }

    /** Activates [tabId] and returns the tab, or `null` when it does not exist. */
    fun activate(tabId: Long): DocumentSession? {
        val tab = find(tabId) ?: return null
        if (_activeTabId.value != tabId) {
            _activeTabId.value = tabId
        }
        publish()
        return tab
    }

    /**
     * Creates a new untitled tab at the end and activates it.
     *
     * @param displayName name shown in the tab strip; `untitled.txt` by default.
     * @param draftKey draft identity; `untitled:<tabId>` when omitted.
     * @param documentKey file backing the "new file with a name" case (ADR-0005 §8);
     *   `null` for a plain untitled tab.
     */
    fun appendUntitledTab(
        displayName: String = DraftKey.UNTITLED_DISPLAY_NAME,
        draftKey: ((Long) -> DraftKey)? = null,
        documentKey: DocumentKey? = null,
        path: String = "",
        canWrite: Boolean = false,
        document: SavableDocument? = null,
    ): DocumentSession {
        val session = sessionFactory.create()
        val tabId = nextTabId++
        return appendTab(
            session = session,
            tabId = tabId,
            documentKey = documentKey,
            displayName = displayName,
            draftKey = draftKey?.invoke(tabId) ?: DraftKey("untitled:$tabId"),
            path = path,
            canWrite = canWrite,
            document = document,
            version = session.version(),
            format = session.format(),
        )
    }

    /**
     * Appends a tab for a session whose document was already opened, and activates it.
     *
     * @param version version returned by `open`, used as the saved-version marker.
     * @param format format returned by `open`, used for the next save/draft encode.
     */
    fun appendOpenedTab(
        session: EditorSessionApi,
        documentKey: DocumentKey,
        displayName: String,
        path: String,
        canWrite: Boolean,
        document: SavableDocument?,
        version: Long,
        format: DocumentFormat,
    ): DocumentSession =
        appendTab(
            session = session,
            tabId = nextTabId++,
            documentKey = documentKey,
            displayName = displayName,
            draftKey = DraftKey(documentKey.uri),
            path = path,
            canWrite = canWrite,
            document = document,
            version = version,
            format = format,
        )

    /**
     * Installs [session] (already opened successfully) into [tab], keeping its `tabId`.
     *
     * Used when the active tab is the pristine untitled one (ADR-0005 §2): the old
     * session is closed only now, after the new document loaded, so a failed open
     * leaves the tab untouched. A new `documentId` is assigned so the editor resets
     * its viewport and line layout cache.
     *
     * The caller owns the previous session: the highlight worker releases it and
     * closes it once its cancelled pass exits (ADR-0005 §4). This method does **not**
     * close it, because closing while a parse is still running would race the worker.
     */
    fun replaceSession(
        tab: DocumentSession,
        session: EditorSessionApi,
        documentKey: DocumentKey,
        displayName: String,
        path: String,
        canWrite: Boolean,
        document: SavableDocument?,
        version: Long,
        format: DocumentFormat,
    ): DocumentSession {
        tab.session = session
        tab.documentId = allocateDocumentId()
        tab.documentKey = documentKey
        tab.displayName = displayName
        tab.path = path
        tab.canWrite = canWrite
        tab.document = document
        tab.draftKey = DraftKey(documentKey.uri)
        tab.lastSavedVersion = version
        tab.format = format
        tab.viewState = TabViewState()
        publish()
        return tab
    }

    /**
     * Closes [tabId], removes it from the tab set and activates the right neighbour
     * (or the left one when it was last).
     *
     * The caller must first cancel the tab's highlight through
     * [com.hbcao.rcode.state.SyntaxHighlightController.onDocumentClosed], which
     * releases the session and closes it on the worker. This method never closes the
     * session itself: closing while a parse may still be running would race it.
     *
     * Closing the last tab creates a fresh empty untitled tab, so there is always an
     * editor surface (ADR-0005 §2). The caller is responsible for deleting the draft
     * and releasing the URI grant.
     *
     * @return the tab that is active afterwards, or `null` when [tabId] is unknown.
     */
    fun close(tabId: Long): DocumentSession? {
        val index = sessions.indexOfFirst { it.tabId == tabId }
        if (index < 0) return null
        val wasActive = _activeTabId.value == tabId
        val removed = sessions.removeAt(index)
        removed.draftAutosave = null

        if (sessions.isEmpty()) {
            return createInitialTab()
        }
        val next = sessions[index.coerceAtMost(sessions.lastIndex)]
        if (wasActive) {
            _activeTabId.value = next.tabId
        }
        publish()
        return next
    }

    /** Marks [tabId] as edited now; drives "oldest background tab first" trimming. */
    fun markEdited(
        tabId: Long,
        nowMillis: Long,
    ) {
        find(tabId)?.markEdited(nowMillis)
    }

    /** Recomputes the published tab snapshots (dirty markers) after edits or saves. */
    fun refresh() {
        publish()
    }

    /** Projection for the editor header of the active tab. */
    fun activeDocumentState(): DocumentUiState = activeSession.documentState

    // region document grants

    /** Records one more tab referencing [key]; call when a tab starts using the URI. */
    fun retainDocument(key: DocumentKey) {
        documentReferences.merge(key.uri, 1, Int::plus)
    }

    /**
     * Drops one reference to [key].
     *
     * @return `true` when this was the last reference, so the caller must call
     *   `DocumentIo.release` (ADR-0005 §2); `false` while other tabs still use it.
     */
    fun releaseDocument(key: DocumentKey): Boolean {
        val count = documentReferences[key.uri] ?: return true
        return if (count <= 1) {
            documentReferences.remove(key.uri)
            true
        } else {
            documentReferences[key.uri] = count - 1
            false
        }
    }

    /** Current reference count of [key]; `0` when no tab holds it. */
    fun documentReferenceCount(key: DocumentKey): Int = documentReferences[key.uri] ?: 0

    // endregion

    /**
     * Closes every session except the ones in [except]; called when the ViewModel is
     * cleared.
     *
     * Tabs whose close is already queued on the highlight worker are passed in
     * [except] so they are not closed twice (ADR-0005 §4).
     */
    fun closeAll(except: Set<EditorSessionApi> = emptySet()) {
        sessions.filter { it.session !in except }.forEach { it.session.close() }
        sessions.clear()
        documentReferences.clear()
        _tabs.value = emptyList()
    }

    private fun appendTab(
        session: EditorSessionApi,
        tabId: Long,
        documentKey: DocumentKey?,
        displayName: String,
        draftKey: DraftKey,
        path: String,
        canWrite: Boolean,
        document: SavableDocument?,
        version: Long,
        format: DocumentFormat,
    ): DocumentSession {
        val tab =
            DocumentSession(
                tabId = tabId,
                documentId = allocateDocumentId(),
                session = session,
                documentKey = documentKey,
                displayName = displayName,
                draftKey = draftKey,
                lastSavedVersion = version,
                format = format,
                path = path,
                canWrite = canWrite,
                document = document,
            )
        sessions += tab
        _activeTabId.value = tab.tabId
        logger("session: opened tab=$tabId document=${tab.documentId} name=$displayName", null)
        publish()
        return tab
    }

    private fun createInitialTab(): DocumentSession {
        val session = sessionFactory.create()
        val documentId = if (createdAnyTab) allocateDocumentId() else 0L
        createdAnyTab = true
        val tab =
            DocumentSession(
                tabId = nextTabId++,
                documentId = documentId,
                session = session,
                documentKey = null,
                displayName = DraftKey.UNTITLED_DISPLAY_NAME,
                // M1 compatibility: the first untitled tab keeps the sentinel key
                // (T-0039 migrates it); later untitled tabs use `untitled:<tabId>`.
                draftKey = DraftKey.UNTITLED,
                lastSavedVersion = session.version(),
                format = session.format(),
            )
        sessions += tab
        _activeTabId.value = tab.tabId
        publish()
        return tab
    }

    private fun allocateDocumentId(): Long {
        nextDocumentId += 1
        return nextDocumentId
    }

    private fun publish() {
        val snapshots = sessions.map { it.uiState() }
        if (_tabs.value != snapshots) {
            _tabs.value = snapshots
        }
    }
}
