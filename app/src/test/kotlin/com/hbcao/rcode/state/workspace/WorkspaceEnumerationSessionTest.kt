package com.hbcao.rcode.state.workspace

import com.hbcao.rcode.platform.workspace.ClassifiedTreeEntry
import com.hbcao.rcode.platform.workspace.DirectoryListResult
import com.hbcao.rcode.platform.workspace.DirectoryLister
import com.hbcao.rcode.platform.workspace.DirectoryListing
import com.hbcao.rcode.platform.workspace.IgnoreSource
import com.hbcao.rcode.platform.workspace.MAX_DIRECTORY_ENTRIES
import com.hbcao.rcode.platform.workspace.MAX_TOTAL_TREE_ENTRIES
import com.hbcao.rcode.platform.workspace.MAX_TREE_DEPTH
import com.hbcao.rcode.platform.workspace.MAX_TREE_NAME_BYTES
import com.hbcao.rcode.platform.workspace.TreeEntry
import com.hbcao.rcode.platform.workspace.TreeEntryKind
import com.hbcao.rcode.platform.workspace.TreeError
import com.hbcao.rcode.platform.workspace.WorkspaceClassifierApi
import com.hbcao.rcode.platform.workspace.WorkspaceDocumentReader
import com.hbcao.rcode.platform.workspace.WorkspaceKey
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Executors

/** Lazy listing, scope push/pop replay, limits, cancellation and dispatcher use. */
@OptIn(ExperimentalCoroutinesApi::class)
class WorkspaceEnumerationSessionTest {
    private val tree = WorkspaceKey("content://test/tree/root")

    private class FakeLister : DirectoryLister {
        val listings = mutableMapOf<String, DirectoryListing>()
        val failures = mutableMapOf<String, TreeError>()
        val calls = mutableListOf<String>()
        var gate: CompletableDeferred<Unit>? = null
        var onCall: (() -> Unit)? = null

        override suspend fun list(
            tree: WorkspaceKey,
            directoryDocumentId: String,
        ): DirectoryListing {
            calls += directoryDocumentId
            onCall?.invoke()
            gate?.await()
            failures[directoryDocumentId]?.let { throw it }
            return listings[directoryDocumentId] ?: DirectoryListing(emptyList(), truncated = false)
        }
    }

    private class FakeReader(
        val contents: MutableMap<String, ByteArray> = mutableMapOf(),
    ) : WorkspaceDocumentReader {
        override suspend fun read(
            tree: WorkspaceKey,
            documentDocumentId: String,
            maxBytes: Int,
        ): ByteArray? = contents[documentDocumentId]
    }

    private class FakeClassifier : WorkspaceClassifierApi {
        val stack = mutableListOf<String>()
        val scopes = mutableListOf<List<IgnoreSource>>()
        val events = mutableListOf<String>()
        val pushedSources = mutableListOf<List<IgnoreSource>>()
        var lastClassifySources: List<IgnoreSource> = emptyList()
        var closed = false
        var failClassify = false

        override fun pushScope(
            relativeDir: String,
            ignoreFiles: List<IgnoreSource>,
        ) {
            stack += relativeDir
            scopes += ignoreFiles
            pushedSources += ignoreFiles
            events += "push:$relativeDir"
        }

        override fun popScope() {
            val scope = stack.removeAt(stack.size - 1)
            scopes.removeAt(scopes.size - 1)
            events += "pop:$scope"
        }

        override fun classify(entries: List<TreeEntry>): List<ClassifiedTreeEntry> {
            if (failClassify) throw IllegalStateException("classifier failure")
            val directory = stack.lastOrNull() ?: ""
            lastClassifySources = scopes.flatten()
            events += "classify:$directory"
            val classified =
                entries.map { entry ->
                    val relativePath = if (directory.isEmpty()) entry.name else "$directory/${entry.name}"
                    ClassifiedTreeEntry(
                        entry = entry,
                        ignored = isIgnored(entry.name),
                        relativePath = relativePath,
                    )
                }
            return classified.sortedWith(
                compareBy<ClassifiedTreeEntry> {
                    if (it.entry.kind == TreeEntryKind.DIRECTORY) 0 else 1
                }.thenBy { it.entry.name.lowercase() }.thenBy { it.entry.name },
            )
        }

        override fun close() {
            closed = true
        }

        private fun isIgnored(name: String): Boolean {
            var ignored = false
            for (scope in scopes) {
                for (source in scope) {
                    for (line in source.contents.toString(Charsets.UTF_8).lines()) {
                        if (line == name || (line == "*.log" && name.endsWith(".log"))) {
                            ignored = true
                        }
                        if (line == "!$name" || (line == "!*.log" && name.endsWith(".log"))) {
                            ignored = false
                        }
                    }
                }
            }
            return ignored
        }
    }

    private fun session(
        lister: FakeLister = FakeLister(),
        reader: FakeReader = FakeReader(),
        classifier: FakeClassifier = FakeClassifier(),
        dispatcher: CoroutineDispatcher = Dispatchers.Unconfined,
        maxEntriesPerDirectory: Int = MAX_DIRECTORY_ENTRIES,
        maxTotalEntries: Int = MAX_TOTAL_TREE_ENTRIES,
        maxDepth: Int = MAX_TREE_DEPTH,
    ): WorkspaceEnumerationSession =
        WorkspaceEnumerationSession(
            tree = tree,
            rootDocumentId = ROOT_DOC,
            lister = lister,
            reader = reader,
            classifierFactory = { classifier },
            ioDispatcher = dispatcher,
            maxEntriesPerDirectory = maxEntriesPerDirectory,
            maxTotalEntries = maxTotalEntries,
            maxDepth = maxDepth,
        )

    @Test
    fun `lists root, reads ignore files and balances scopes`() {
        val lister =
            FakeLister().apply {
                listings[ROOT_DOC] =
                    DirectoryListing(
                        entries =
                            listOf(
                                entry(".gitignore", "root-ignore", TreeEntryKind.FILE),
                                entry("src", "src-doc", TreeEntryKind.DIRECTORY),
                                entry("a.log", "a-log", TreeEntryKind.FILE),
                                entry("b.txt", "b-txt", TreeEntryKind.FILE),
                            ),
                        truncated = false,
                    )
            }
        val reader = FakeReader().apply { contents["root-ignore"] = "a.log\n".toByteArray() }
        val classifier = FakeClassifier()
        val session = session(lister = lister, reader = reader, classifier = classifier)

        val result = runBlocking { session.listRoot() }

        val directory = (result as DirectoryListResult.Success).directory
        assertEquals("", directory.relativePath)
        assertEquals(ROOT_DOC, directory.documentId)
        assertEquals(listOf("src", ".gitignore", "a.log", "b.txt"), directory.entries.map { it.entry.name })
        assertFalse(directory.truncated)
        assertFalse(directory.depthLimited)
        val ignored = directory.entries.associate { it.entry.name to it.ignored }
        assertTrue(ignored.getValue("a.log"))
        assertFalse(ignored.getValue("b.txt"))
        assertEquals(listOf("push:", "classify:", "pop:"), classifier.events)
        assertTrue(classifier.stack.isEmpty())
        assertEquals(listOf(".gitignore"), classifier.pushedSources.single().map { it.name })
    }

    @Test
    fun `child listing replays root and parent scopes for ignore overrides`() {
        val rootIgnore = ".gitignore"
        val childIgnore = ".gitignore"
        val lister =
            FakeLister().apply {
                listings[ROOT_DOC] =
                    DirectoryListing(
                        listOf(
                            entry(".gitignore", "root-ignore", TreeEntryKind.FILE),
                            entry("src", "src-doc", TreeEntryKind.DIRECTORY),
                        ),
                        truncated = false,
                    )
                listings["src-doc"] =
                    DirectoryListing(
                        listOf(
                            entry(childIgnore, "src-ignore", TreeEntryKind.FILE),
                            entry("b.log", "b-log", TreeEntryKind.FILE),
                            entry("c.txt", "c-txt", TreeEntryKind.FILE),
                        ),
                        truncated = false,
                    )
            }
        val reader =
            FakeReader().apply {
                contents["root-ignore"] = "*.log\nc.txt\n".toByteArray()
                contents["src-ignore"] = "!b.log\n".toByteArray()
            }
        val classifier = FakeClassifier()
        val session = session(lister = lister, reader = reader, classifier = classifier)
        val root = runBlocking { session.listRoot() } as DirectoryListResult.Success
        val src = root.directory.entries.first { it.entry.name == "src" }

        val result = runBlocking { session.listChild(root.directory, src) }

        val child = (result as DirectoryListResult.Success).directory
        assertEquals("src", child.relativePath)
        assertEquals(listOf(".gitignore", "b.log", "c.txt"), child.entries.map { it.entry.name })
        assertEquals(
            listOf("src/.gitignore", "src/b.log", "src/c.txt"),
            child.entries.map { it.relativePath },
        )
        assertFalse(child.entries[1].ignored)
        assertTrue(child.entries[2].ignored)
        assertEquals(
            listOf("push:", "classify:", "pop:", "push:", "push:src", "classify:src", "pop:src", "pop:"),
            classifier.events,
        )
        assertEquals(2, classifier.lastClassifySources.size)
        assertEquals(rootIgnore, classifier.lastClassifySources[0].name)
        assertTrue(String(classifier.lastClassifySources[0].contents).contains("*.log"))
        assertEquals(childIgnore, classifier.lastClassifySources[1].name)
        assertTrue(classifier.stack.isEmpty())
    }

    @Test
    fun `git directory is returned by classification but never traversed`() {
        val lister =
            FakeLister().apply {
                listings[ROOT_DOC] =
                    DirectoryListing(
                        listOf(entry(".git", "git-doc", TreeEntryKind.DIRECTORY)),
                        truncated = false,
                    )
            }
        val classifier = FakeClassifier()
        val session = session(lister = lister, classifier = classifier)
        val root = runBlocking { session.listRoot() } as DirectoryListResult.Success
        val git = root.directory.entries.single()
        val eventsBefore = classifier.events.toList()
        val callsBefore = lister.calls.toList()

        val result = runBlocking { session.listChild(root.directory, git) }

        val directory = (result as DirectoryListResult.Success).directory
        assertEquals(".git", directory.relativePath)
        assertTrue(directory.entries.isEmpty())
        assertEquals(callsBefore, lister.calls)
        assertEquals(eventsBefore, classifier.events)
    }

    @Test
    fun `refuses to list a non-directory child`() {
        val lister =
            FakeLister().apply {
                listings[ROOT_DOC] =
                    DirectoryListing(listOf(entry("file.txt", "file-doc", TreeEntryKind.FILE)), false)
            }
        val session = session(lister = lister)
        val root = runBlocking { session.listRoot() } as DirectoryListResult.Success
        val file = root.directory.entries.single()

        val result = runBlocking { session.listChild(root.directory, file) }

        val failure = result as DirectoryListResult.Failure
        assertTrue(failure.error is TreeError.Io)
        assertEquals(listOf(ROOT_DOC), lister.calls)
    }

    @Test
    fun `provider tree errors and unexpected failures are returned per subtree`() {
        val permissionLister =
            FakeLister().apply {
                failures[ROOT_DOC] = TreeError.PermissionDenied()
            }
        val permissionSession = session(lister = permissionLister)
        val denied = runBlocking { permissionSession.listRoot() }
        assertTrue((denied as DirectoryListResult.Failure).error is TreeError.PermissionDenied)

        val runtimeLister =
            FakeLister().apply {
                failures[ROOT_DOC] = TreeError.Io()
            }
        val runtimeSession = session(lister = runtimeLister)
        val ioFailure = runBlocking { runtimeSession.listRoot() }
        assertTrue((ioFailure as DirectoryListResult.Failure).error is TreeError.Io)
    }

    @Test
    fun `classifier failure becomes an io failure and still pops scopes`() {
        val lister =
            FakeLister().apply {
                listings[ROOT_DOC] =
                    DirectoryListing(listOf(entry("a.txt", "a", TreeEntryKind.FILE)), false)
            }
        val classifier = FakeClassifier().apply { failClassify = true }
        val session = session(lister = lister, classifier = classifier)

        val result = runBlocking { session.listRoot() }

        assertTrue((result as DirectoryListResult.Failure).error is TreeError.Io)
        assertTrue(classifier.stack.isEmpty())
    }

    @Test
    fun `session enforces per-directory truncation even if the lister did not`() {
        val lister =
            FakeLister().apply {
                listings[ROOT_DOC] =
                    DirectoryListing(
                        listOf(
                            entry("a", "a", TreeEntryKind.FILE),
                            entry("b", "b", TreeEntryKind.FILE),
                            entry("c", "c", TreeEntryKind.FILE),
                        ),
                        truncated = false,
                    )
            }
        val session = session(lister = lister, maxEntriesPerDirectory = 2)

        val directory = (runBlocking { session.listRoot() } as DirectoryListResult.Success).directory

        assertEquals(listOf("a", "b"), directory.entries.map { it.entry.name })
        assertTrue(directory.truncated)
    }

    @Test
    fun `total entry budget truncates the current directory and stops further listings`() {
        val lister =
            FakeLister().apply {
                listings[ROOT_DOC] =
                    DirectoryListing(
                        listOf(
                            entry("src", "src-doc", TreeEntryKind.DIRECTORY),
                            entry("src2", "src2-doc", TreeEntryKind.DIRECTORY),
                        ),
                        truncated = false,
                    )
                listings["src-doc"] =
                    DirectoryListing(
                        listOf(
                            entry("x1", "x1", TreeEntryKind.FILE),
                            entry("x2", "x2", TreeEntryKind.FILE),
                            entry("x3", "x3", TreeEntryKind.FILE),
                        ),
                        truncated = false,
                    )
            }
        val session = session(lister = lister, maxTotalEntries = 3)
        val root = runBlocking { session.listRoot() } as DirectoryListResult.Success
        val src = root.directory.entries.first { it.entry.name == "src" }
        val src2 = root.directory.entries.first { it.entry.name == "src2" }

        val child = runBlocking { session.listChild(root.directory, src) } as DirectoryListResult.Success
        assertEquals(1, child.directory.entries.size)
        assertTrue(child.directory.truncated)

        val afterBudget = runBlocking { session.listChild(root.directory, src2) } as DirectoryListResult.Success
        assertTrue(afterBudget.directory.entries.isEmpty())
        assertTrue(afterBudget.directory.truncated)
        assertEquals(listOf(ROOT_DOC, "src-doc"), lister.calls)
    }

    @Test
    fun `depth guard stops listing below the configured depth`() {
        val lister =
            FakeLister().apply {
                listings[ROOT_DOC] =
                    DirectoryListing(listOf(entry("src", "src-doc", TreeEntryKind.DIRECTORY)), false)
                listings["src-doc"] =
                    DirectoryListing(listOf(entry("lib", "lib-doc", TreeEntryKind.DIRECTORY)), false)
            }
        val session = session(lister = lister, maxDepth = 1)
        val root = runBlocking { session.listRoot() } as DirectoryListResult.Success
        val src = root.directory.entries.single()
        val srcDir = (runBlocking { session.listChild(root.directory, src) } as DirectoryListResult.Success).directory
        val lib = srcDir.entries.single()

        val result = runBlocking { session.listChild(srcDir, lib) }

        val limited = (result as DirectoryListResult.Success).directory
        assertEquals("src/lib", limited.relativePath)
        assertTrue(limited.entries.isEmpty())
        assertTrue(limited.depthLimited)
        assertEquals(listOf(ROOT_DOC, "src-doc"), lister.calls)
    }

    @Test
    fun `missing parent and invalid paths fail without querying the provider`() {
        val lister = FakeLister()
        val session = session(lister = lister)

        val missing = runBlocking { session.listDirectory("src", "src-doc") }
        assertTrue((missing as DirectoryListResult.Failure).error is TreeError.NotFound)

        val invalid = runBlocking { session.listDirectory("a/../b", "bad-doc") }
        assertTrue((invalid as DirectoryListResult.Failure).error is TreeError.Io)

        val git = runBlocking { session.listDirectory(".git", "git-doc") }
        assertTrue((git as DirectoryListResult.Success).directory.entries.isEmpty())
        assertTrue(lister.calls.isEmpty())
    }

    @Test
    fun `relisting a directory replaces its total budget contribution`() {
        val lister =
            FakeLister().apply {
                listings[ROOT_DOC] =
                    DirectoryListing(
                        listOf(
                            entry("a.txt", "a", TreeEntryKind.FILE),
                            entry("b.txt", "b", TreeEntryKind.FILE),
                        ),
                        false,
                    )
            }
        val session = session(lister = lister, maxTotalEntries = 2)

        val first = (runBlocking { session.listRoot() } as DirectoryListResult.Success).directory
        val second = (runBlocking { session.listRoot() } as DirectoryListResult.Success).directory

        assertEquals(listOf("a.txt", "b.txt"), first.entries.map { it.entry.name })
        assertEquals(listOf("a.txt", "b.txt"), second.entries.map { it.entry.name })
        assertFalse(first.truncated)
        assertFalse(second.truncated)
    }

    @Test
    fun `relative directory name limit is measured in utf8 bytes`() {
        val atLimit = "\u6c49".repeat(MAX_TREE_NAME_BYTES / 3)
        val overLimit = "\u6c49".repeat(MAX_TREE_NAME_BYTES / 3 + 1)

        assertTrue(isValidRelativeDirectory(atLimit))
        assertFalse(isValidRelativeDirectory(overLimit))
    }

    @Test
    fun `session does not cache directory listings`() {
        val lister =
            FakeLister().apply {
                listings[ROOT_DOC] =
                    DirectoryListing(listOf(entry("a.txt", "a", TreeEntryKind.FILE)), false)
            }
        val session = session(lister = lister)

        runBlocking {
            session.listRoot()
            session.listRoot()
        }

        assertEquals(listOf(ROOT_DOC, ROOT_DOC), lister.calls)
    }

    @Test
    fun `cancellation propagates, releases scopes and leaves the session usable`() =
        runTest {
            val gate = CompletableDeferred<Unit>()
            val lister =
                FakeLister().apply {
                    this.gate = gate
                    listings[ROOT_DOC] =
                        DirectoryListing(listOf(entry("a.txt", "a", TreeEntryKind.FILE)), false)
                }
            val classifier = FakeClassifier()
            val session =
                session(
                    lister = lister,
                    classifier = classifier,
                    dispatcher = StandardTestDispatcher(testScheduler),
                )
            var result: DirectoryListResult? = null
            val job =
                launch {
                    result = session.listRoot()
                }
            runCurrent()
            assertEquals(listOf(ROOT_DOC), lister.calls)
            job.cancelAndJoin()
            assertNull(result)
            assertTrue(classifier.stack.isEmpty())

            lister.gate = null
            val retried = session.listRoot()
            assertTrue(retried is DirectoryListResult.Success)
            assertTrue(classifier.stack.isEmpty())
        }

    @Test
    fun `provider and classifier calls run on the injected io dispatcher`() {
        val executor = Executors.newSingleThreadExecutor { runnable -> Thread(runnable, "workspace-session-io") }
        val dispatcher = executor.asCoroutineDispatcher()
        try {
            val lister =
                FakeLister().apply {
                    onCall = { observedThread = Thread.currentThread().name }
                }
            val session = session(lister = lister, dispatcher = dispatcher)
            runBlocking { session.listRoot() }
            assertTrue(observedThread.startsWith("workspace-session-io"))
        } finally {
            dispatcher.close()
        }
    }

    @Test
    fun `closed session refuses listing and closes the classifier`() {
        val lister = FakeLister()
        val classifier = FakeClassifier()
        val session = session(lister = lister, classifier = classifier)

        session.close()

        assertTrue(classifier.closed)
        val result = runBlocking { session.listRoot() }
        assertTrue((result as DirectoryListResult.Failure).error is TreeError.Io)
        assertTrue(lister.calls.isEmpty())
    }

    private var observedThread: String = ""

    private companion object {
        const val ROOT_DOC = "root-doc"

        fun entry(
            name: String,
            documentId: String,
            kind: TreeEntryKind,
        ): TreeEntry =
            TreeEntry(
                name = name,
                documentId = documentId,
                kind = kind,
            )
    }
}
