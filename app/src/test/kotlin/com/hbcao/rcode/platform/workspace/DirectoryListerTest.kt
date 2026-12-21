package com.hbcao.rcode.platform.workspace

import android.provider.DocumentsContract
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.Executors

/** Projection mapping, truncation, error mapping and dispatcher use of SAF listing. */
class DirectoryListerTest {
    private val tree = WorkspaceKey("content://test/tree/root")

    @Test
    fun `maps projection columns and marks directories`() {
        val cursor =
            FakeDirectoryCursor(
                projection =
                    listOf(
                        DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                        DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                        DocumentsContract.Document.COLUMN_MIME_TYPE,
                        DocumentsContract.Document.COLUMN_SIZE,
                        DocumentsContract.Document.COLUMN_LAST_MODIFIED,
                    ),
                rows =
                    listOf(
                        mapOf(
                            DocumentsContract.Document.COLUMN_DOCUMENT_ID to "doc:dir",
                            DocumentsContract.Document.COLUMN_DISPLAY_NAME to "src",
                            DocumentsContract.Document.COLUMN_MIME_TYPE to DocumentsContract.Document.MIME_TYPE_DIR,
                            DocumentsContract.Document.COLUMN_SIZE to 0L,
                            DocumentsContract.Document.COLUMN_LAST_MODIFIED to 1234L,
                        ),
                        mapOf(
                            DocumentsContract.Document.COLUMN_DOCUMENT_ID to "doc:file",
                            DocumentsContract.Document.COLUMN_DISPLAY_NAME to "main.rs",
                            DocumentsContract.Document.COLUMN_MIME_TYPE to "text/plain",
                            DocumentsContract.Document.COLUMN_SIZE to 42L,
                            DocumentsContract.Document.COLUMN_LAST_MODIFIED to 5678L,
                        ),
                    ),
            )
        val listing = readDirectoryListing(cursor)
        assertEquals(2, listing.entries.size)
        assertFalse(listing.truncated)
        val dir = listing.entries[0]
        assertEquals("src", dir.name)
        assertEquals("doc:dir", dir.documentId)
        assertEquals(TreeEntryKind.DIRECTORY, dir.kind)
        assertEquals(0L, dir.sizeBytes)
        assertEquals(1234L, dir.lastModifiedMillis)
        val file = listing.entries[1]
        assertEquals("main.rs", file.name)
        assertEquals(TreeEntryKind.FILE, file.kind)
        assertEquals(42L, file.sizeBytes)
    }

    @Test
    fun `missing projection columns are read as null and missing mime counts as file`() {
        val cursor =
            FakeDirectoryCursor(
                projection = listOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID),
                rows = listOf(mapOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID to "primary:Folder/Readme.md")),
            )
        val listing = readDirectoryListing(cursor)
        assertEquals(1, listing.entries.size)
        val entry = listing.entries[0]
        // Fallback display name is the last segment of the document id.
        assertEquals("Readme.md", entry.name)
        assertEquals(TreeEntryKind.FILE, entry.kind)
        assertNull(entry.sizeBytes)
        assertNull(entry.lastModifiedMillis)
    }

    @Test
    fun `rows without document id are skipped`() {
        val cursor =
            FakeDirectoryCursor(
                projection =
                    listOf(
                        DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                        DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    ),
                rows =
                    listOf(
                        mapOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME to "orphan"),
                        mapOf(
                            DocumentsContract.Document.COLUMN_DOCUMENT_ID to "doc:ok",
                            DocumentsContract.Document.COLUMN_DISPLAY_NAME to "ok",
                        ),
                    ),
            )
        val listing = readDirectoryListing(cursor)
        assertEquals(listOf("ok"), listing.entries.map { it.name })
    }

    @Test
    fun `truncates at the per-directory cap and reports whether more rows existed`() {
        val projection =
            listOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            )

        fun rows(count: Int): List<Map<String, Any?>> =
            (0 until count).map { index ->
                mapOf(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID to "doc:$index",
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME to "f$index",
                )
            }

        val exact =
            readDirectoryListing(
                FakeDirectoryCursor(projection, rows(MAX_DIRECTORY_ENTRIES)),
                MAX_DIRECTORY_ENTRIES,
            )
        assertEquals(MAX_DIRECTORY_ENTRIES, exact.entries.size)
        assertFalse(exact.truncated)

        val over =
            readDirectoryListing(
                FakeDirectoryCursor(projection, rows(MAX_DIRECTORY_ENTRIES + 1)),
                MAX_DIRECTORY_ENTRIES,
            )
        assertEquals(MAX_DIRECTORY_ENTRIES, over.entries.size)
        assertTrue(over.truncated)
    }

    @Test
    fun `maps provider exceptions to the four tree error kinds`() {
        val cases =
            listOf(
                FileNotFoundException() to TreeError.NotFound::class,
                SecurityException() to TreeError.PermissionDenied::class,
                IllegalArgumentException() to TreeError.UnsupportedProvider::class,
                UnsupportedOperationException() to TreeError.UnsupportedProvider::class,
                IOException() to TreeError.Io::class,
                RuntimeException() to TreeError.Io::class,
            )
        for ((cause, expected) in cases) {
            val lister =
                ContentResolverDirectoryLister(
                    ioDispatcher = Dispatchers.Unconfined,
                    openCursor = { _, _ -> throw cause },
                )
            val error = runCatching { runBlocking { lister.list(tree, "root") } }.exceptionOrNull()
            assertTrue("cause=$cause error=$error", expected.isInstance(error))
        }
    }

    @Test
    fun `null cursor maps to io and cursor is always closed`() {
        val nullLister =
            ContentResolverDirectoryLister(
                ioDispatcher = Dispatchers.Unconfined,
                openCursor = { _, _ -> null },
            )
        val missing =
            runCatching { runBlocking { nullLister.list(tree, "root") } }.exceptionOrNull()
        assertTrue(missing is TreeError.Io)

        val cursor = FakeDirectoryCursor(emptyList(), emptyList(), failMove = true)
        val failingLister =
            ContentResolverDirectoryLister(
                ioDispatcher = Dispatchers.Unconfined,
                openCursor = { _, _ -> cursor },
            )
        val failed =
            runCatching { runBlocking { failingLister.list(tree, "root") } }.exceptionOrNull()
        assertTrue(failed is TreeError.Io)
        assertTrue(cursor.closed)
    }

    @Test
    fun `all lister queries run on the injected io dispatcher`() {
        val executor = Executors.newSingleThreadExecutor { runnable -> Thread(runnable, "workspace-io-test") }
        val dispatcher = executor.asCoroutineDispatcher()
        try {
            var observedThread = ""
            val lister =
                ContentResolverDirectoryLister(
                    ioDispatcher = dispatcher,
                    openCursor = { _, _ ->
                        observedThread = Thread.currentThread().name
                        FakeDirectoryCursor(emptyList(), emptyList())
                    },
                )
            runBlocking { lister.list(tree, "root") }
            assertTrue(observedThread.startsWith("workspace-io-test"))
        } finally {
            dispatcher.close()
        }
    }

    @Test
    fun `document reader bounds size and runs on the injected io dispatcher`() {
        val executor = Executors.newSingleThreadExecutor { runnable -> Thread(runnable, "workspace-reader-io") }
        val dispatcher = executor.asCoroutineDispatcher()
        try {
            var observedThread = ""
            val opened = mutableListOf<String>()
            val reader =
                ContentResolverWorkspaceDocumentReader(
                    ioDispatcher = dispatcher,
                    openStream = { _, documentId ->
                        observedThread = Thread.currentThread().name
                        opened += documentId
                        when (documentId) {
                            "ok" -> ByteArrayInputStream(byteArrayOf(1, 2, 3))
                            "exact" -> ByteArrayInputStream(byteArrayOf(1, 2, 3, 4))
                            "big" -> ByteArrayInputStream(ByteArray(10))
                            else -> null
                        }
                    },
                )
            val ok = runBlocking { reader.read(tree, "ok", 4) }
            assertArrayEquals(byteArrayOf(1, 2, 3), ok)
            assertTrue(observedThread.startsWith("workspace-reader-io"))
            val exact = runBlocking { reader.read(tree, "exact", 4) }
            assertArrayEquals(byteArrayOf(1, 2, 3, 4), exact)
            assertNull(runBlocking { reader.read(tree, "big", 4) })
            assertNull(runBlocking { reader.read(tree, "missing", 4) })
            assertNull(runBlocking { reader.read(tree, "ok", -1) })
            assertTrue(opened.contains("big"))
        } finally {
            dispatcher.close()
        }
    }

    @Test
    fun `document reader treats stream failures as absent`() {
        val reader =
            ContentResolverWorkspaceDocumentReader(
                ioDispatcher = Dispatchers.Unconfined,
                openStream = { _, _ -> throw IOException("provider failed") },
            )
        assertNull(runBlocking { reader.read(tree, "doc", 100) })
    }

    @Test
    fun `fallback entry name strips volume and path prefixes`() {
        assertEquals("main.rs", fallbackEntryName("primary:Project/src/main.rs"))
        assertEquals("file", fallbackEntryName("doc:file"))
        assertEquals("plain", fallbackEntryName("doc:plain/"))
    }

    @Test
    fun `reader closes stream when it exceeds the limit`() {
        val stream = TrackingInputStream(ByteArray(100))
        val reader =
            ContentResolverWorkspaceDocumentReader(
                ioDispatcher = Dispatchers.Unconfined,
                openStream = { _, _ -> stream },
            )
        assertNull(runBlocking { reader.read(tree, "doc", 10) })
        assertTrue(stream.closed)
    }

    private class FakeDirectoryCursor(
        private val projection: List<String>,
        private val rows: List<Map<String, Any?>>,
        private val failMove: Boolean = false,
    ) : DirectoryCursor {
        private var index = -1
        var closed = false

        override fun moveToNext(): Boolean {
            if (failMove) throw IOException("cursor failed")
            index += 1
            return index < rows.size
        }

        override fun columnIndex(column: String): Int = projection.indexOf(column)

        override fun stringOrNull(index: Int): String? = rows[this.index][columnAt(index)] as? String

        override fun longOrNull(index: Int): Long? = rows[this.index][columnAt(index)] as? Long

        override fun close() {
            closed = true
        }

        private fun columnAt(index: Int): String = projection[index]
    }

    private class TrackingInputStream(
        private val data: ByteArray,
    ) : InputStream() {
        private var position = 0
        var closed = false

        override fun read(): Int {
            if (position >= data.size) return -1
            return data[position++].toInt() and 0xFF
        }

        override fun close() {
            closed = true
        }
    }
}
