package com.hbcao.rcode.platform.workspace

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Ignore file discovery: `.gitignore`, `.ignore` and root `.git/info/exclude`. */
class WorkspaceIgnoreLoaderTest {
    private val tree = WorkspaceKey("content://test/tree/root")

    private class FakeLister(
        private val listings: Map<String, DirectoryListing> = emptyMap(),
        private val failures: Map<String, TreeError> = emptyMap(),
        private val cancelOn: String? = null,
    ) : DirectoryLister {
        val calls = mutableListOf<String>()

        override suspend fun list(
            tree: WorkspaceKey,
            directoryDocumentId: String,
        ): DirectoryListing {
            calls += directoryDocumentId
            if (directoryDocumentId == cancelOn) throw CancellationException("cancelled")
            failures[directoryDocumentId]?.let { throw it }
            return listings[directoryDocumentId] ?: DirectoryListing(emptyList(), truncated = false)
        }
    }

    private class FakeReader(
        private val contents: Map<String, ByteArray> = emptyMap(),
        private val cancelOn: String? = null,
    ) : WorkspaceDocumentReader {
        val calls = mutableListOf<String>()

        override suspend fun read(
            tree: WorkspaceKey,
            documentDocumentId: String,
            maxBytes: Int,
        ): ByteArray? {
            calls += documentDocumentId
            if (documentDocumentId == cancelOn) throw CancellationException("cancelled")
            return contents[documentDocumentId]
        }
    }

    @Test
    fun `loads gitignore ignore and root exclude as raw bytes`() {
        val lister =
            FakeLister(
                mapOf(
                    "git" to
                        DirectoryListing(
                            listOf(TreeEntry("info", "info", TreeEntryKind.DIRECTORY)),
                            truncated = false,
                        ),
                    "info" to
                        DirectoryListing(
                            listOf(TreeEntry("exclude", "exclude", TreeEntryKind.FILE)),
                            truncated = false,
                        ),
                ),
            )
        val reader =
            FakeReader(
                mapOf(
                    "gitignore" to byteArrayOf(1, 2),
                    "ignore" to byteArrayOf(3),
                    "exclude" to byteArrayOf(4, 5),
                ),
            )
        val loader = WorkspaceIgnoreLoader(lister, reader)
        val entries =
            listOf(
                TreeEntry(".gitignore", "gitignore", TreeEntryKind.FILE),
                TreeEntry(".ignore", "ignore", TreeEntryKind.FILE),
                TreeEntry(".git", "git", TreeEntryKind.DIRECTORY),
            )

        val sources = runBlocking { loader.load(tree, "", entries) }

        assertEquals(listOf(".gitignore", ".ignore", ".git/info/exclude"), sources.map { it.name })
        assertArrayEquals(byteArrayOf(1, 2), sources[0].contents)
        assertArrayEquals(byteArrayOf(3), sources[1].contents)
        assertArrayEquals(byteArrayOf(4, 5), sources[2].contents)
        assertEquals(listOf("git", "info"), lister.calls)
    }

    @Test
    fun `nested directory never reads the root exclude file`() {
        val lister = FakeLister()
        val reader = FakeReader(mapOf("gitignore" to byteArrayOf(1)))
        val loader = WorkspaceIgnoreLoader(lister, reader)
        val entries =
            listOf(
                TreeEntry(".gitignore", "gitignore", TreeEntryKind.FILE),
                TreeEntry(".git", "git", TreeEntryKind.DIRECTORY),
            )

        val sources = runBlocking { loader.load(tree, "src", entries) }

        assertEquals(listOf(".gitignore"), sources.map { it.name })
        assertTrue(lister.calls.isEmpty())
    }

    @Test
    fun `missing and unreadable ignore files are skipped without failing the directory`() {
        val lister = FakeLister(failures = mapOf("git" to TreeError.PermissionDenied()))
        val reader = FakeReader(emptyMap())
        val loader = WorkspaceIgnoreLoader(lister, reader)
        val entries =
            listOf(
                TreeEntry(".gitignore", "missing-ignore", TreeEntryKind.FILE),
                TreeEntry(".ignore", "missing-ignore", TreeEntryKind.FILE),
                TreeEntry(".git", "git", TreeEntryKind.DIRECTORY),
            )

        val sources = runBlocking { loader.load(tree, "", entries) }

        assertTrue(sources.isEmpty())
    }

    @Test(expected = CancellationException::class)
    fun `cancellation from a reader propagates`() {
        val lister = FakeLister()
        val reader = FakeReader(cancelOn = "gitignore")
        val loader = WorkspaceIgnoreLoader(lister, reader)
        val entries = listOf(TreeEntry(".gitignore", "gitignore", TreeEntryKind.FILE))
        runBlocking { loader.load(tree, "", entries) }
        Unit
    }

    @Test(expected = CancellationException::class)
    fun `cancellation while locating the exclude file propagates`() {
        val lister = FakeLister(cancelOn = "git")
        val reader = FakeReader()
        val loader = WorkspaceIgnoreLoader(lister, reader)
        val entries = listOf(TreeEntry(".git", "git", TreeEntryKind.DIRECTORY))
        runBlocking { loader.load(tree, "", entries) }
        Unit
    }
}
