package com.hbcao.rcode.platform.workspace

import com.hbcao.rcode.platform.document.DocumentKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** Workspace file mutations, provider fallbacks and error mapping over a fake provider. */
class WorkspaceFileOperationsTest {
    private val tree = WorkspaceKey("content://test/tree/root")

    private class FakeWorkspace(
        val renameUnsupported: Boolean = false,
        val moveUnsupported: Boolean = false,
        val createNull: Boolean = false,
        val renameThrows: Throwable? = null,
        val deleteThrows: Throwable? = null,
    ) : WorkspaceFileProviderApi {
        data class Node(
            val name: String,
            val kind: TreeEntryKind,
            var bytes: ByteArray = ByteArray(0),
        )

        val nodes = mutableMapOf("root" to Node("root", TreeEntryKind.DIRECTORY))
        val parents = mutableMapOf<String, String>()
        val children = mutableMapOf<String, MutableList<String>>()
        val createdMimes = mutableListOf<String>()
        val deleted = mutableListOf<String>()
        private var nextId = 1

        fun addFile(
            parent: String,
            archiveName: String,
            content: String = "",
        ): String {
            val id = "doc${nextId++}"
            nodes[id] = Node(archiveName, TreeEntryKind.FILE, content.encodeToByteArray())
            parents[id] = parent
            children.getOrPut(parent) { mutableListOf() } += id
            return id
        }

        fun addDirectory(
            parent: String,
            name: String,
        ): String {
            val id = "doc${nextId++}"
            nodes[id] = Node(name, TreeEntryKind.DIRECTORY)
            parents[id] = parent
            children.getOrPut(parent) { mutableListOf() } += id
            return id
        }

        fun contentOf(id: String): String = nodes.getValue(id).bytes.toString(Charsets.UTF_8)

        fun nameOf(id: String): String = nodes.getValue(id).name

        fun parentOf(id: String): String = parents.getValue(id)

        override fun createDocument(
            treeUri: String,
            parentDocumentId: String,
            mimeType: String,
            displayName: String,
        ): String? {
            if (createNull) return null
            createdMimes += mimeType
            val id = "doc${nextId++}"
            val kind =
                if (mimeType == android.provider.DocumentsContract.Document.MIME_TYPE_DIR) {
                    TreeEntryKind.DIRECTORY
                } else {
                    TreeEntryKind.FILE
                }
            nodes[id] = Node(displayName, kind)
            parents[id] = parentDocumentId
            children.getOrPut(parentDocumentId) { mutableListOf() } += id
            return id
        }

        override fun renameDocument(
            treeUri: String,
            documentId: String,
            displayName: String,
        ): String? {
            renameThrows?.let { throw it }
            if (renameUnsupported) return null
            val node = nodes[documentId] ?: return null
            nodes[documentId] = node.copy(name = displayName)
            return documentId
        }

        override fun deleteDocument(
            treeUri: String,
            documentId: String,
        ): Boolean {
            deleteThrows?.let { throw it }
            val node = nodes[documentId] ?: return false
            val kids = children[documentId].orEmpty()
            if (node.kind == TreeEntryKind.DIRECTORY && kids.isNotEmpty()) return false
            parents.remove(documentId)?.let { parent ->
                children[parent]?.remove(documentId)
            }
            children.remove(documentId)
            nodes.remove(documentId)
            deleted += documentId
            return true
        }

        override fun moveDocument(
            treeUri: String,
            sourceDocumentId: String,
            sourceParentDocumentId: String,
            targetParentDocumentId: String,
        ): String? {
            if (moveUnsupported) return null
            if (!nodes.containsKey(sourceDocumentId)) return null
            parents[sourceDocumentId] = targetParentDocumentId
            children.getOrPut(sourceParentDocumentId) { mutableListOf() }.remove(sourceDocumentId)
            children.getOrPut(targetParentDocumentId) { mutableListOf() } += sourceDocumentId
            return sourceDocumentId
        }

        override fun openInput(
            treeUri: String,
            documentId: String,
        ): InputStream? = nodes[documentId]?.let { ByteArrayInputStream(it.bytes) }

        override fun openOutput(
            treeUri: String,
            documentId: String,
        ): OutputStream? =
            object : ByteArrayOutputStream() {
                override fun close() {
                    super.close()
                    nodes[documentId]?.bytes = toByteArray()
                }
            }
    }

    private class FakeLister(
        private val workspace: FakeWorkspace,
    ) : DirectoryLister {
        override suspend fun list(
            tree: WorkspaceKey,
            directoryDocumentId: String,
        ): DirectoryListing {
            val ids = workspace.children[directoryDocumentId].orEmpty()
            val entries =
                ids.map { id ->
                    val node = workspace.nodes[id] ?: error("missing $id")
                    TreeEntry(
                        name = node.name,
                        documentId = id,
                        kind = node.kind,
                    )
                }
            return DirectoryListing(entries, truncated = false)
        }
    }

    private fun operations(workspace: FakeWorkspace): ContentResolverWorkspaceFileOperations =
        ContentResolverWorkspaceFileOperations(
            api = workspace,
            lister = FakeLister(workspace),
            ioDispatcher = Dispatchers.Unconfined,
            documentKeyFor = { key, id -> DocumentKey("${key.treeUri}/document/$id") },
            logger = { _, _ -> },
        )

    @Test
    fun `create makes a file with text mime and a directory with directory mime`() =
        runTest {
            val workspace = FakeWorkspace()
            val ops = operations(workspace)

            val file = ops.create(tree, "root", "a.txt", TreeEntryKind.FILE)
            val dir = ops.create(tree, "root", "src", TreeEntryKind.DIRECTORY)

            assertEquals("a.txt", file.name)
            assertEquals(TreeEntryKind.FILE, file.kind)
            assertEquals(DocumentKey("${tree.treeUri}/document/${file.documentId}"), file.key)
            assertEquals("src", dir.name)
            assertEquals(TreeEntryKind.DIRECTORY, dir.kind)
            assertEquals(
                listOf(
                    android.provider.DocumentsContract.Document.MIME_TYPE_DIR,
                    "text/plain",
                ).sorted(),
                workspace.createdMimes.sorted(),
            )
            assertEquals(setOf("src", "a.txt"), ops.entryNames(tree, "root"))
        }

    @Test
    fun `rename uses the provider when supported and keeps the content`() =
        runTest {
            val workspace = FakeWorkspace()
            val id = workspace.addFile("root", "a.txt", "body")
            val ops = operations(workspace)

            val renamed = ops.rename(tree, "root", id, "a.txt", TreeEntryKind.FILE, "b.txt")

            assertEquals(id, renamed.documentId)
            assertEquals("b.txt", renamed.name)
            assertEquals("b.txt", workspace.nameOf(id))
            assertEquals("body", workspace.contentOf(id))
            assertTrue(workspace.deleted.isEmpty())
        }

    @Test
    fun `rename falls back to copy plus delete when the provider returns null`() =
        runTest {
            val workspace = FakeWorkspace(renameUnsupported = true)
            val id = workspace.addFile("root", "a.txt", "body")
            val ops = operations(workspace)

            val renamed = ops.rename(tree, "root", id, "a.txt", TreeEntryKind.FILE, "b.txt")

            assertTrue(renamed.documentId != id)
            assertEquals("b.txt", renamed.name)
            assertEquals("body", workspace.contentOf(renamed.documentId))
            assertTrue(workspace.deleted.contains(id))
            assertEquals(setOf("b.txt"), ops.entryNames(tree, "root"))
        }

    @Test
    fun `rename falls back on unsupported exception and recursively copies folders`() =
        runTest {
            val workspace = FakeWorkspace(renameThrows = UnsupportedOperationException())
            val dir = workspace.addDirectory("root", "src")
            val file = workspace.addFile(dir, "a.txt", "hello")
            val nested = workspace.addDirectory(dir, "sub")
            val nestedFile = workspace.addFile(nested, "b.txt", "world")
            val ops = operations(workspace)

            val renamed = ops.rename(tree, "root", dir, "src", TreeEntryKind.DIRECTORY, "lib")

            assertTrue(renamed.documentId != dir)
            assertEquals("lib", renamed.name)
            assertEquals(TreeEntryKind.DIRECTORY, renamed.kind)
            assertTrue(workspace.deleted.containsAll(listOf(file, nestedFile, nested, dir)))
            assertEquals(setOf("lib"), ops.entryNames(tree, "root"))
            val libChildren = workspace.children[renamed.documentId].orEmpty()
            assertEquals(setOf("a.txt", "sub"), libChildren.map { workspace.nameOf(it) }.toSet())
        }

    @Test
    fun `move uses moveDocument for the same name and falls back for a new name`() =
        runTest {
            val workspace = FakeWorkspace()
            val id = workspace.addFile("root", "a.txt", "body")
            val target = workspace.addDirectory("root", "dst")
            val ops = operations(workspace)

            val moved = ops.move(tree, "root", id, "a.txt", TreeEntryKind.FILE, target, "a.txt")
            assertEquals(id, moved.documentId)
            assertEquals(target, workspace.parentOf(id))

            val renamed = ops.move(tree, target, id, "a.txt", TreeEntryKind.FILE, "root", "b.txt")
            assertTrue(renamed.documentId != id)
            assertEquals("b.txt", workspace.nameOf(renamed.documentId))
            assertEquals("body", workspace.contentOf(renamed.documentId))
            assertTrue(workspace.deleted.contains(id))
        }

    @Test
    fun `move falls back to copy plus delete when moveDocument is unsupported`() =
        runTest {
            val workspace = FakeWorkspace(moveUnsupported = true)
            val id = workspace.addFile("root", "a.txt", "body")
            val target = workspace.addDirectory("root", "dst")
            val ops = operations(workspace)

            val moved = ops.move(tree, "root", id, "a.txt", TreeEntryKind.FILE, target, "a.txt")

            assertTrue(moved.documentId != id)
            assertEquals("body", workspace.contentOf(moved.documentId))
            assertEquals(target, workspace.parentOf(moved.documentId))
            assertTrue(workspace.deleted.contains(id))
        }

    @Test
    fun `copy copies file bytes and folder trees without touching the source`() =
        runTest {
            val workspace = FakeWorkspace()
            val dir = workspace.addDirectory("root", "src")
            workspace.addFile(dir, "a.txt", "alpha")
            val ops = operations(workspace)

            val copied = ops.copy(tree, dir, "src", TreeEntryKind.DIRECTORY, "root", "src (1)")

            assertEquals("src (1)", copied.name)
            assertEquals(setOf("src", "src (1)"), ops.entryNames(tree, "root"))
            val childId = workspace.children.getValue(copied.documentId).single()
            assertEquals("a.txt", workspace.nameOf(childId))
            assertEquals("alpha", workspace.contentOf(childId))
            assertTrue(workspace.deleted.isEmpty())
        }

    @Test
    fun `delete deletes files directly and recursively deletes refused folders`() =
        runTest {
            val workspace = FakeWorkspace()
            val file = workspace.addFile("root", "a.txt", "body")
            val dir = workspace.addDirectory("root", "src")
            val nested = workspace.addDirectory(dir, "sub")
            val nestedFile = workspace.addFile(nested, "b.txt", "body")
            val ops = operations(workspace)

            ops.delete(tree, file, TreeEntryKind.FILE)
            assertFalse(workspace.nodes.containsKey(file))

            ops.delete(tree, dir, TreeEntryKind.DIRECTORY)
            assertFalse(workspace.nodes.containsKey(dir))
            assertFalse(workspace.nodes.containsKey(nested))
            assertFalse(workspace.nodes.containsKey(nestedFile))
            assertTrue(workspace.children[dir].isNullOrEmpty())
        }

    @Test
    fun `delete treats unsupported folder delete as non-empty fallback`() =
        runTest {
            val workspace = FakeWorkspace()
            val dir = workspace.addDirectory("root", "src")
            val file = workspace.addFile(dir, "a.txt", "body")
            var threw = false
            val ops =
                ContentResolverWorkspaceFileOperations(
                    api =
                        object : WorkspaceFileProviderApi by workspace {
                            override fun deleteDocument(
                                treeUri: String,
                                documentId: String,
                            ): Boolean {
                                if (documentId == dir && !threw) {
                                    threw = true
                                    throw UnsupportedOperationException()
                                }
                                return workspace.deleteDocument(treeUri, documentId)
                            }
                        },
                    lister = FakeLister(workspace),
                    ioDispatcher = Dispatchers.Unconfined,
                    documentKeyFor = { key, id -> DocumentKey("${key.treeUri}/document/$id") },
                )

            runBlocking { ops.delete(tree, dir, TreeEntryKind.DIRECTORY) }

            assertFalse(workspace.nodes.containsKey(file))
            assertFalse(workspace.nodes.containsKey(dir))
        }

    @Test
    fun `provider failures map to typed operation errors`() =
        runTest {
            val nullCreate = FakeWorkspace(createNull = true)
            val opsNull = operations(nullCreate)
            val createError =
                runCatching { opsNull.create(tree, "root", "a.txt", TreeEntryKind.FILE) }.exceptionOrNull()
            assertTrue(createError is WorkspaceOperationError.UnsupportedProvider)

            val permission = FakeWorkspace(renameThrows = SecurityException())
            val opsPermission = operations(permission)
            val permissionError =
                runCatching {
                    opsPermission.rename(tree, "root", "missing", "a", TreeEntryKind.FILE, "b")
                }.exceptionOrNull()
            assertTrue(permissionError is WorkspaceOperationError.PermissionDenied)

            val notFound = FakeWorkspace(renameThrows = FileNotFoundException())
            val opsNotFound = operations(notFound)
            val notFoundError =
                runCatching {
                    opsNotFound.rename(tree, "root", "missing", "a", TreeEntryKind.FILE, "b")
                }.exceptionOrNull()
            assertTrue(notFoundError is WorkspaceOperationError.NotFound)

            val io = FakeWorkspace(deleteThrows = IOException("disk"))
            val opsIo = operations(io)
            val ioError =
                runCatching { opsIo.delete(tree, "missing", TreeEntryKind.FILE) }.exceptionOrNull()
            assertTrue(ioError is WorkspaceOperationError.Io)
        }

    @Test
    fun `cancelled copy cleans up the partially created target`() =
        runBlocking {
            val workspace = FakeWorkspace()
            val dir = workspace.addDirectory("root", "src")
            workspace.addFile(dir, "a.txt", "alpha")
            val cancellingLister =
                object : DirectoryLister {
                    override suspend fun list(
                        tree: WorkspaceKey,
                        directoryDocumentId: String,
                    ): DirectoryListing = throw CancellationException("cancelled")
                }
            val cancellingOps =
                ContentResolverWorkspaceFileOperations(
                    api = workspace,
                    lister = cancellingLister,
                    ioDispatcher = Dispatchers.Unconfined,
                    documentKeyFor = { key, id -> DocumentKey("${key.treeUri}/document/$id") },
                )
            val error =
                runCatching {
                    cancellingOps.copy(tree, dir, "src", TreeEntryKind.DIRECTORY, "root", "dst")
                }.exceptionOrNull()
            assertTrue(error is CancellationException)
            assertFalse(workspace.nodes.values.any { it.name == "dst" })
            assertFalse(workspace.children.getValue("root").any { workspace.nameOf(it) == "dst" })
        }
}
