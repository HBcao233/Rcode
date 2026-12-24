package com.hbcao.rcode.state.session

import com.hbcao.rcode.editor.DocumentFormat
import com.hbcao.rcode.editor.EditorSessionApi
import com.hbcao.rcode.platform.document.DocumentBaseline
import com.hbcao.rcode.platform.document.DocumentKey
import com.hbcao.rcode.platform.document.SavableDocument
import com.hbcao.rcode.platform.session.SessionSnapshot
import com.hbcao.rcode.state.DocumentUiState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Ordered set of open tabs and the active one.
 *
 * The host allocates [DocumentSession.tabId] and [DocumentSession.documentId], decides
 * which tab a new file goes into, and keeps the `tabs` flow the UI observes. It never
 * reads, decodes or copies text: opening happens in the tab's [EditorSessionApi], and
 * this class only swaps the session reference after **both** the read and the `open`
 * succeeded (rollback is just "do not call [replaceSession]").
 *
 * ## Identity
 *
 * - `tabId` is assigned once and never changes or gets reused; it is the draft primary
 *   key and is persisted with the session snapshot.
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
    /** First tab id; startup passes a watermark above every id on disk. */
    initialNextTabId: Long = 1L,
    private val logger: (String, Throwable?) -> Unit = { _, _ -> },
) {
    /** Copy-on-write: the highlight worker may check references while the UI mutates. */
    private val sessions = CopyOnWriteArrayList<DocumentSession>()
    private var nextTabId: Long = initialNextTabId
    private var nextDocumentId: Long = 0L

    private val _tabs = MutableStateFlow<List<TabUiState>>(emptyList())

    /** Immutable snapshots of the tabs, in display order. */
    val tabs: StateFlow<List<TabUiState>> = _tabs.asStateFlow()

    private val _activeTabId = MutableStateFlow(0L)

    /** Identity of the active tab; always refers to a session in [tabs]. */
    val activeTabId: StateFlow<Long> = _activeTabId.asStateFlow()

    /** URI reference counts, so `DocumentIo.release` runs only for the last tab. */
    private val documentReferences = mutableMapOf<String, Int>()

    init {
        appendBlankTab()
    }

    /** The tab the editor and the save/open flows operate on. */
    val activeSession: DocumentSession
        get() =
            sessions.firstOrNull { it.tabId == _activeTabId.value }
                ?: appendBlankTab()

    /** All tabs in order; callers must not mutate the returned list. */
    fun allSessions(): List<DocumentSession> = sessions.toList()

    /** Next id a new tab will get; the session snapshot records it. */
    val nextTabIdValue: Long get() = nextTabId

    /**
     * Raises the id watermark so new tabs cannot collide with a draft left by a killed
     * process. It never lowers the watermark.
     */
    fun ensureNextTabIdAtLeast(watermark: Long) {
        if (watermark > nextTabId) nextTabId = watermark
    }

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
     * Creates a new blank tab at the end and activates it: empty content and no URI.
     *
     * @param displayName name shown in the tab strip; the default is
     *   [DocumentSession.UNTITLED_DISPLAY_NAME], and a user-given name is the
     *   only difference — a name is not a URI, so [DocumentSession.documentKey] stays
     *   `null` until the tab is saved.
     */
    fun appendBlankTab(displayName: String = DocumentSession.UNTITLED_DISPLAY_NAME): DocumentSession {
        val session = sessionFactory.create()
        val tabId = nextTabId++
        return appendTab(
            session = session,
            tabId = tabId,
            documentKey = null,
            displayName = displayName,
            path = null,
            canWrite = false,
            document = null,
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
        path: String?,
        canWrite: Boolean,
        document: SavableDocument?,
        version: Long,
        format: DocumentFormat,
        treeRelativePath: String? = null,
        baseline: DocumentBaseline? = null,
    ): DocumentSession =
        appendTab(
            session = session,
            tabId = nextTabId++,
            documentKey = documentKey,
            displayName = displayName,
            path = path,
            canWrite = canWrite,
            document = document,
            version = version,
            format = format,
            treeRelativePath = treeRelativePath,
            baseline = baseline,
        )

    /**
     * Installs [session] (already opened successfully) into [tab], keeping its `tabId`.
     *
     * Used when the active tab is the pristine untitled one: the old
     * session is closed only now, after the new document loaded, so a failed open
     * leaves the tab untouched. A new `documentId` is assigned so the editor resets
     * its viewport and line layout cache.
     *
     * The caller owns the previous session: the highlight worker releases it and
     * closes it once its cancelled pass exits. This method does **not**
     * close it, because closing while a parse is still running would race the worker.
     */
    fun replaceSession(
        tab: DocumentSession,
        session: EditorSessionApi,
        documentKey: DocumentKey?,
        displayName: String,
        path: String?,
        canWrite: Boolean,
        document: SavableDocument?,
        version: Long,
        format: DocumentFormat,
        treeRelativePath: String? = null,
        baseline: DocumentBaseline? = null,
    ): DocumentSession {
        tab.session = session
        tab.documentId = allocateDocumentId()
        tab.documentKey = documentKey
        tab.displayName = displayName
        tab.path = path
        tab.canWrite = canWrite
        tab.document = document
        tab.lastSavedVersion = version
        tab.format = format
        tab.viewState = TabViewState()
        tab.unloaded = false
        tab.treeRelativePath = treeRelativePath
        tab.baseline = baseline
        tab.documentGeneration += 1
        publish()
        return tab
    }

    /**
     * Updates the document metadata of [tab] while keeping its `documentId` and
     * [DocumentSession.viewState].
     *
     * Used by an in-place reload/overwrite: the session object and the document
     * identity stay stable so the editor keeps its position, while name, handle,
     * format and baseline move to the externally observed file.
     */
    fun updateDocumentMetadata(
        tab: DocumentSession,
        documentKey: DocumentKey?,
        displayName: String,
        path: String?,
        canWrite: Boolean,
        document: SavableDocument?,
        version: Long,
        format: DocumentFormat,
        baseline: DocumentBaseline?,
    ) {
        tab.documentKey = documentKey
        tab.displayName = displayName
        tab.path = path
        tab.canWrite = canWrite
        tab.document = document
        tab.lastSavedVersion = version
        tab.format = format
        tab.baseline = baseline
        tab.unloaded = false
        tab.documentGeneration += 1
        publish()
    }

    /**
     * Replaces the startup tab with the tabs of [snapshot].
     *
     * Every restored tab gets a fresh empty `EditorSession` (`create()` is O(1)) and a
     * new `documentId`, but keeps its persisted `tabId`; content is not loaded here, so
     * [DocumentSession.unloaded] stays `true` until the tab is activated. The persisted
     * caret and scroll are copied into [DocumentSession.viewState].
     *
     * The startup tab's session is **not** closed here: it is still referenced by the
     * highlight controller, which releases and closes it after the first
     * `onDocumentOpened`.
     *
     * @param nextTabIdWatermark lower bound for the next tab id, usually chosen above
     *   every draft on disk so a new tab can never reuse an orphaned draft.
     */
    fun restoreTabs(
        snapshot: SessionSnapshot,
        nextTabIdWatermark: Long = 0L,
    ) {
        require(snapshot.tabs.isNotEmpty()) { "a session snapshot needs at least one tab" }
        sessions.clear()
        sessions.clear()
        documentReferences.clear()

        for (saved in snapshot.tabs) {
            val session = sessionFactory.create()
            val tab =
                appendTab(
                    session = session,
                    tabId = saved.tabId,
                    documentKey = saved.documentKey,
                    displayName = saved.displayName,
                    path = saved.path,
                    canWrite = false,
                    document = null,
                    version = if (saved.dirty) session.version() - 1 else session.version(),
                    format = session.format(),
                )
            tab.unloaded = true
            tab.viewState =
                TabViewState(
                    caretByte = saved.caretByte,
                    scrollX = saved.scrollX,
                    scrollY = saved.scrollY,
                )
        }

        nextTabId =
            maxOf(
                nextTabId,
                snapshot.nextTabId,
                nextTabIdWatermark,
                (snapshot.tabs.maxOfOrNull { it.tabId } ?: 0L) + 1,
            )
        _activeTabId.value =
            if (sessions.any { it.tabId == snapshot.activeTabId }) {
                snapshot.activeTabId
            } else {
                sessions.first().tabId
            }
        publish()
    }

    /**
     * Closes [tabId], removes it from the tab set and activates the right neighbour
     * (or the left one when it was last).
     *
     * The caller must cancel the tab's highlight through
     * [com.hbcao.rcode.state.SyntaxHighlightController.onDocumentClosed], which
     * releases the session and closes it on the worker. That call must come **after**
     * the editor view has been rebound to the new active tab, because the worker thread
     * may close the session immediately. This method never closes the session itself:
     * closing while a parse may still be running would race it.
     *
     * Closing the last tab creates a fresh empty untitled tab, so there is always an
     * editor surface. The caller is responsible for deleting the draft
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
            return appendBlankTab()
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
     *   `DocumentIo.release`; `false` while other tabs still use it.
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
     * [except] so they are not closed twice.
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
        path: String?,
        canWrite: Boolean,
        document: SavableDocument?,
        version: Long,
        format: DocumentFormat,
        treeRelativePath: String? = null,
        baseline: DocumentBaseline? = null,
    ): DocumentSession {
        val tab =
            DocumentSession(
                tabId = tabId,
                documentId = allocateDocumentId(),
                session = session,
                documentKey = documentKey,
                displayName = displayName,
                lastSavedVersion = version,
                format = format,
                path = path,
                canWrite = canWrite,
                document = document,
                treeRelativePath = treeRelativePath,
                baseline = baseline,
            )
        sessions += tab
        _activeTabId.value = tab.tabId
        logger("session: opened tab=$tabId document=${tab.documentId} name=$displayName", null)
        publish()
        return tab
    }

    private fun allocateDocumentId(): Long {
        val current = nextDocumentId
        nextDocumentId += 1
        return current
    }

    private fun publish() {
        val snapshots = sessions.map { it.uiState() }
        if (_tabs.value != snapshots) {
            _tabs.value = snapshots
        }
    }
}
