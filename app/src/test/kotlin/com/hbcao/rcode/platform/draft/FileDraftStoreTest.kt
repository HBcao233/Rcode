package com.hbcao.rcode.platform.draft

import com.hbcao.rcode.editor.DocumentFormat
import com.hbcao.rcode.editor.LineEnding
import com.hbcao.rcode.platform.document.DocumentKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.io.RandomAccessFile

/**
 * JVM tests for [FileDraftStore]: round trip, the A9 failure protocol,
 * corruption handling, version skipping, multiple tabs, concurrency and expiry.
 */
class FileDraftStoreTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val documentKey = DocumentKey("content://test/a.txt")

    private fun newStore(directory: File = folder.newFolder()): FileDraftStore = FileDraftStore(directory = directory, clock = { 1_000L })

    private fun record(
        tabId: Long = TAB_ID,
        documentKey: DocumentKey? = this.documentKey,
        version: Long = 1,
        payload: ByteArray = "hello\n".toByteArray(),
        path: String? = "content://test/a.txt",
        displayName: String = "a.txt",
        format: DocumentFormat = DocumentFormat(bom = false, lineEnding = LineEnding.LF),
        savedAtMillis: Long = 123_456L,
        externalSize: Long? = null,
        externalMtimeMillis: Long? = null,
        externalHash: String? = null,
    ) = DraftRecord(
        tabId = tabId,
        documentKey = documentKey,
        path = path,
        displayName = displayName,
        documentVersion = version,
        savedAtMillis = savedAtMillis,
        format = format,
        payload = payload,
        externalSize = externalSize,
        externalMtimeMillis = externalMtimeMillis,
        externalHash = externalHash,
    )

    private fun draftFiles(directory: File): List<File> =
        directory.listFiles { file -> file.isFile && file.name.endsWith(FileDraftStore.EXTENSION) }?.toList().orEmpty()

    private fun temporaryFiles(directory: File): List<File> =
        directory.listFiles { file -> file.isFile && file.name.endsWith(FileDraftStore.TEMP_SUFFIX) }?.toList().orEmpty()

    @Test
    fun `write and read round-trip every field`() =
        runBlocking {
            val store = newStore()
            val payload = "第一行\r\n第二行 😀\r\n".toByteArray()
            val format = DocumentFormat(bom = true, lineEnding = LineEnding.CRLF)
            val record =
                record(
                    path = "content://test/文件 ✨.txt",
                    displayName = "文件 ✨.txt",
                    format = format,
                    payload = payload,
                    version = 42,
                )

            assertTrue(store.write(record) is DraftWriteResult.Written)

            val read = store.read(TAB_ID)
            assertEquals(TAB_ID, read?.tabId)
            assertEquals(documentKey, read?.documentKey)
            assertEquals("content://test/文件 ✨.txt", read?.path)
            assertEquals("文件 ✨.txt", read?.displayName)
            assertEquals(42L, read?.documentVersion)
            assertEquals(123_456L, read?.savedAtMillis)
            assertEquals(format, read?.format)
            assertArrayEquals(payload, read?.payload)
        }

    @Test
    fun `version 4 round-trips the external baseline`() =
        runBlocking {
            val store = newStore()
            val hash = "a".repeat(64)
            val baselineRecord =
                record(
                    externalSize = 1234L,
                    externalMtimeMillis = 987_654L,
                    externalHash = hash,
                )

            assertTrue(store.write(baselineRecord) is DraftWriteResult.Written)
            val read = store.read(TAB_ID)
            assertEquals(1234L, read?.externalSize)
            assertEquals(987_654L, read?.externalMtimeMillis)
            assertEquals(hash, read?.externalHash)
            val metadata = store.list().single()
            assertEquals(1234L, metadata.externalSize)
            assertEquals(987_654L, metadata.externalMtimeMillis)
            assertEquals(hash, metadata.externalHash)
        }

    @Test
    fun `same version and baseline still rewrites changed metadata`() =
        runBlocking {
            val store = newStore()
            val baselineRecord =
                record(
                    version = 7,
                    externalSize = 12L,
                    externalMtimeMillis = 345L,
                    externalHash = "b".repeat(64),
                )
            assertTrue(store.write(baselineRecord) is DraftWriteResult.Written)

            val renamed =
                record(
                    documentKey = DocumentKey("content://test/b.txt"),
                    path = "content://test/b.txt",
                    displayName = "b.txt",
                    version = 7,
                    externalSize = 12L,
                    externalMtimeMillis = 345L,
                    externalHash = "b".repeat(64),
                )
            assertTrue(store.write(renamed) is DraftWriteResult.Written)

            val read = store.read(TAB_ID)
            assertEquals(DocumentKey("content://test/b.txt"), read?.documentKey)
            assertEquals("content://test/b.txt", read?.path)
            assertEquals("b.txt", read?.displayName)
        }

    @Test
    fun `a version 2 draft is still readable without a baseline`() =
        runBlocking {
            val directory = folder.newFolder()
            val store = newStore(directory)
            val payload = "old draft".toByteArray()
            val file = File(directory, "$TAB_ID${FileDraftStore.EXTENSION}")
            java.io.DataOutputStream(FileOutputStream(file)).use { output ->
                output.write(FileDraftStore.MAGIC)
                output.writeShort(2)
                output.writeByte(0)
                output.writeByte(0)
                output.writeLong(7L)
                output.writeLong(55L)
                output.writeLong(TAB_ID)
                writeField(output, documentKey.uri)
                writeField(output, "content://test/a.txt")
                writeField(output, "a.txt")
                output.writeInt(payload.size)
                output.write(payload)
                val crc = java.util.zip.CRC32()
                crc.update(payload)
                output.writeInt(crc.value.toInt())
            }

            val read = store.read(TAB_ID)
            assertEquals("old draft", read?.payload?.toString(Charsets.UTF_8))
            assertEquals(7L, read?.documentVersion)
            assertNull(read?.externalSize)
            assertNull(read?.externalMtimeMillis)
            assertNull(read?.externalHash)
            assertEquals(TAB_ID, store.list().single().tabId)
            assertNull(store.list().single().externalSize)
        }

    @Test
    fun `a version 3 draft drops its legacy baseline but keeps the payload`() =
        runBlocking {
            val directory = folder.newFolder()
            val store = newStore(directory)
            val payload = "legacy draft".toByteArray()
            val file = File(directory, "$TAB_ID${FileDraftStore.EXTENSION}")
            java.io.DataOutputStream(FileOutputStream(file)).use { output ->
                output.write(FileDraftStore.MAGIC)
                output.writeShort(3)
                output.writeByte(0)
                output.writeByte(0)
                output.writeLong(9L)
                output.writeLong(55L)
                output.writeLong(TAB_ID)
                writeField(output, documentKey.uri)
                writeField(output, "content://test/a.txt")
                writeField(output, "a.txt")
                output.writeLong(5L)
                output.writeLong(77L)
                writeField(output, "c".repeat(64))
                output.writeInt(payload.size)
                output.write(payload)
                val crc = java.util.zip.CRC32()
                crc.update(payload)
                output.writeInt(crc.value.toInt())
            }

            val read = store.read(TAB_ID)
            assertEquals("legacy draft", read?.payload?.toString(Charsets.UTF_8))
            assertEquals(9L, read?.documentVersion)
            assertNull(read?.externalSize)
            assertNull(read?.externalMtimeMillis)
            assertNull(read?.externalHash)
        }

    @Test
    fun `a corrupted baseline hash is treated as corrupt`() =
        runBlocking {
            val directory = folder.newFolder()
            val store = newStore(directory)
            assertTrue(store.write(record(externalSize = 1, externalHash = "b".repeat(64))) is DraftWriteResult.Written)
            val file = draftFiles(directory).single()
            val bytes = file.readBytes()
            // Flip one hex character inside the stored hash.
            val hashText = "b".repeat(64)
            val hashOffset = String(bytes, Charsets.ISO_8859_1).indexOf(hashText)
            assertTrue(hashOffset >= 0)
            bytes[hashOffset] = 'z'.code.toByte()
            file.writeBytes(bytes)

            assertNull(store.read(TAB_ID))
            assertTrue(store.list().isEmpty())
        }

    @Test
    fun `rewriting the same version with a new baseline is allowed`() =
        runBlocking {
            val directory = folder.newFolder()
            val store = newStore(directory)
            assertTrue(store.write(record(version = 3, externalSize = 1)) is DraftWriteResult.Written)
            assertTrue(store.write(record(version = 3, externalSize = 2)) is DraftWriteResult.Written)
            assertEquals(2L, store.read(TAB_ID)?.externalSize)
            assertEquals(
                DraftWriteResult.Skipped(3),
                store.write(record(version = 3, externalSize = 2)),
            )
        }

    private fun writeField(
        output: java.io.DataOutputStream,
        value: String,
    ) {
        val bytes = value.toByteArray(Charsets.UTF_8)
        output.writeInt(bytes.size)
        output.write(bytes)
    }

    @Test
    fun `empty payload and a draft without a URI round-trip`() =
        runBlocking {
            val store = newStore()
            val blankTab = 7L
            val blank =
                record(
                    tabId = blankTab,
                    documentKey = null,
                    payload = ByteArray(0),
                    path = null,
                    displayName = "untitled.txt",
                )

            assertTrue(store.write(blank) is DraftWriteResult.Written)

            val read = store.read(blankTab)
            assertEquals(blankTab, read?.tabId)
            assertNull("a tab without a document has no URI, not an empty one", read?.documentKey)
            assertNull(read?.path)
            assertEquals("untitled.txt", read?.displayName)
            assertEquals(0, read?.payload?.size)
            assertNull(store.read(TAB_ID))
        }

    @Test
    fun `the file name is the tab id and a mismatched header is corrupt`() =
        runBlocking {
            val directory = folder.newFolder()
            val store = newStore(directory)
            assertTrue(store.write(record(tabId = TAB_ID)) is DraftWriteResult.Written)
            assertEquals(listOf("$TAB_ID${FileDraftStore.EXTENSION}"), draftFiles(directory).map { it.name })

            // A malformed or copied file whose header names another tab is ignored.
            File(directory, "$TAB_ID${FileDraftStore.EXTENSION}")
                .copyTo(File(directory, "${TAB_ID + 1}${FileDraftStore.EXTENSION}"))
            assertNull(store.read(TAB_ID + 1))
            assertTrue("the header mismatch must not be listed as a draft", store.list().none { it.tabId == TAB_ID + 1 })
            assertTrue(store.read(TAB_ID) != null)
        }

    @Test
    fun `a version 1 draft is skipped instead of being misread`() =
        runBlocking {
            val directory = folder.newFolder()
            val store = newStore(directory)
            assertTrue(store.write(record()) is DraftWriteResult.Written)
            val file = draftFiles(directory).single()

            RandomAccessFile(file, "rw").use { access ->
                access.seek(8)
                access.writeShort(1)
            }

            assertNull(store.read(TAB_ID))
            assertTrue(store.list().isEmpty())
        }

    @Test
    fun `a failure in the middle of the payload keeps the previous draft`() =
        runBlocking {
            val directory = folder.newFolder()
            val store = newStore(directory)
            assertTrue(store.write(record(version = 2, payload = "first draft\n".toByteArray())) is DraftWriteResult.Written)
            val before = store.read(TAB_ID)

            // A9: the second store fails after 12 bytes, so the payload never lands.
            val failing =
                FileDraftStore(
                    directory = directory,
                    clock = { 2_000L },
                    openOutput = { file ->
                        val delegate = FileOutputStream(file)
                        object : OutputStream() {
                            private var written = 0

                            override fun write(b: Int) {
                                if (written + 1 > FAIL_AFTER_BYTES) throw IOException("injected")
                                written += 1
                                delegate.write(b)
                            }

                            override fun write(
                                b: ByteArray,
                                off: Int,
                                len: Int,
                            ) {
                                if (written + len > FAIL_AFTER_BYTES) throw IOException("injected")
                                written += len
                                delegate.write(b, off, len)
                            }

                            override fun flush() = delegate.flush()

                            override fun close() = delegate.close()
                        }
                    },
                )

            val result = failing.write(record(version = 3, payload = "second draft\n".toByteArray()))

            assertTrue("unexpected result: $result", result is DraftWriteResult.Failure)
            val after = store.read(TAB_ID)
            assertEquals(before?.documentVersion, after?.documentVersion)
            assertArrayEquals(before?.payload, after?.payload)
            assertTrue("a failed write must not leave a temporary file", temporaryFiles(directory).isEmpty())
        }

    @Test
    fun `a failed rename keeps the previous draft and removes the temporary file`() =
        runBlocking {
            val directory = folder.newFolder()
            val store = newStore(directory)
            assertTrue(store.write(record(version = 2, payload = "first".toByteArray())) is DraftWriteResult.Written)

            val failing = FileDraftStore(directory = directory, rename = { _, _ -> false })
            val result = failing.write(record(version = 3, payload = "second".toByteArray()))

            assertTrue(result is DraftWriteResult.Failure)
            assertArrayEquals("first".toByteArray(), store.read(TAB_ID)?.payload)
            assertTrue(temporaryFiles(directory).isEmpty())
        }

    @Test
    fun `corrupt records read as null instead of throwing`() =
        runBlocking {
            val directory = folder.newFolder()
            val store = newStore(directory)
            assertTrue(store.write(record()) is DraftWriteResult.Written)
            val file = draftFiles(directory).single()

            // Truncated payload and checksum.
            val truncated = file.readBytes()
            file.writeBytes(truncated.copyOf(truncated.size - 4))
            assertNull(store.read(TAB_ID))

            // Bad magic.
            assertTrue(store.write(record(version = 2)) is DraftWriteResult.Written)
            file.writeBytes(file.readBytes().also { it[0] = 0 })
            assertNull(store.read(TAB_ID))

            // Unsupported format version.
            assertTrue(store.write(record(version = 3)) is DraftWriteResult.Written)
            RandomAccessFile(file, "rw").use { access ->
                access.seek(8)
                access.writeShort(99)
            }
            assertNull(store.read(TAB_ID))

            // Checksum mismatch.
            assertTrue(store.write(record(version = 4)) is DraftWriteResult.Written)
            val bytes = file.readBytes()
            bytes[bytes.size - 1] = (bytes[bytes.size - 1].toInt() xor 0xFF).toByte()
            file.writeBytes(bytes)
            assertNull(store.read(TAB_ID))
        }

    @Test
    fun `a field longer than its limit is treated as corrupt`() =
        runBlocking {
            val directory = folder.newFolder()
            val store = newStore(directory)
            assertTrue(store.write(record()) is DraftWriteResult.Written)
            val file = draftFiles(directory).single()

            RandomAccessFile(file, "rw").use { access ->
                access.seek(DOCUMENT_KEY_LENGTH_OFFSET)
                val keyLength = access.readInt()
                // keyLen(u32) + key + pathLen(u32) + path: the name length follows.
                access.seek(DOCUMENT_KEY_LENGTH_OFFSET + 4L + keyLength)
                val pathLength = access.readInt()
                access.seek(DOCUMENT_KEY_LENGTH_OFFSET + 4L + keyLength + 4L + pathLength)
                access.writeInt(FileDraftStore.MAX_NAME_BYTES + 1)
            }

            assertNull(store.read(TAB_ID))
            assertTrue(store.list().isEmpty())
        }

    @Test
    fun `delete removes the draft and missing tabs are ignored`() =
        runBlocking {
            val store = newStore()
            assertTrue(store.write(record()) is DraftWriteResult.Written)

            store.delete(TAB_ID)
            assertNull(store.read(TAB_ID))

            store.delete(TAB_ID)
            store.delete(TAB_ID + 100)
            assertNull(store.read(TAB_ID))
            assertTrue(store.list().isEmpty())
        }

    @Test
    fun `an older version is skipped without rewriting the file`() =
        runBlocking {
            val directory = folder.newFolder()
            val store = newStore(directory)
            assertTrue(store.write(record(version = 5, payload = "five".toByteArray())) is DraftWriteResult.Written)
            val file = draftFiles(directory).single()
            val modified = file.lastModified()

            val result = store.write(record(version = 4, payload = "four".toByteArray()))

            assertEquals(DraftWriteResult.Skipped(4), result)
            assertEquals(modified, file.lastModified())
            assertArrayEquals("five".toByteArray(), store.read(TAB_ID)?.payload)
        }

    @Test
    fun `different tabs and equal display names do not collide`() =
        runBlocking {
            val store = newStore()
            assertTrue(store.write(record(version = 1, payload = "one".toByteArray())) is DraftWriteResult.Written)
            assertTrue(
                store.write(
                    record(tabId = TAB_ID + 1, version = 1, payload = "two".toByteArray(), displayName = "a.txt"),
                ) is DraftWriteResult.Written,
            )

            assertEquals("a.txt", store.read(TAB_ID)?.displayName)
            assertArrayEquals("one".toByteArray(), store.read(TAB_ID)?.payload)
            assertArrayEquals("two".toByteArray(), store.read(TAB_ID + 1)?.payload)
            assertEquals(2, store.list().size)
        }

    @Test
    fun `concurrent writes are serialized into one complete record`() =
        runBlocking {
            val store = newStore()
            val first = ByteArray(200_000) { 1 }
            val second = ByteArray(200_000) { 2 }

            listOf(
                async(Dispatchers.Default) { store.write(record(version = 100, payload = first)) },
                async(Dispatchers.Default) { store.write(record(version = 200, payload = second)) },
            ).awaitAll()

            val read = store.read(TAB_ID)
            val payload = read?.payload
            assertTrue(
                "payload must be one of the two writes, not an interleaving",
                payload != null && (payload.contentEquals(first) || payload.contentEquals(second)),
            )
            assertEquals(200L, read?.documentVersion)
        }

    @Test
    fun `deleteExpired removes old drafts and old temporary files only`() =
        runBlocking {
            val now = 1_700_000_000_000L
            val directory = folder.newFolder()
            val store = FileDraftStore(directory = directory, clock = { now })
            val names = mutableSetOf<String>()

            suspend fun writeAndFind(tabId: Long): File {
                store.write(record(tabId = tabId))
                val file = draftFiles(directory).single { it.name !in names }
                names += file.name
                return file
            }

            val fresh = writeAndFind(TAB_ID)
            val recent = writeAndFind(TAB_ID + 1)
            val old = writeAndFind(TAB_ID + 2)

            fresh.setLastModified(now - 6L * DAY_MS)
            recent.setLastModified(now - 6L * DAY_MS)
            old.setLastModified(now - 8L * DAY_MS)
            val leftover = File(directory, fresh.name + FileDraftStore.TEMP_SUFFIX)
            leftover.writeBytes(byteArrayOf(1, 2, 3))
            leftover.setLastModified(now - 2L * HOUR_MS)

            store.deleteExpired(now)

            assertTrue(store.read(TAB_ID) != null)
            assertTrue(store.read(TAB_ID + 1) != null)
            assertNull("a draft older than seven days must be removed", store.read(TAB_ID + 2))
            assertFalse(leftover.exists())
            assertEquals(2, draftFiles(directory).size)
        }

    @Test
    fun `list returns metadata without payload and skips corrupt files`() =
        runBlocking {
            val directory = folder.newFolder()
            val store = newStore(directory)
            assertTrue(store.write(record(version = 7, displayName = "name.txt")) is DraftWriteResult.Written)
            File(directory, "broken.rcdraft").writeBytes(byteArrayOf(1, 2, 3))

            val entries = store.list()

            assertEquals(1, entries.size)
            assertEquals(TAB_ID, entries.single().tabId)
            assertEquals(documentKey, entries.single().documentKey)
            assertEquals("name.txt", entries.single().displayName)
            assertEquals(7L, entries.single().documentVersion)
        }

    @Test
    fun `a ten megabyte payload round-trips`() =
        runBlocking {
            val store = newStore()
            val payload = ByteArray(10 * 1024 * 1024) { (it % 251).toByte() }

            val writeStarted = System.nanoTime()
            assertTrue(store.write(record(payload = payload)) is DraftWriteResult.Written)
            val writeMillis = (System.nanoTime() - writeStarted) / 1_000_000

            val readStarted = System.nanoTime()
            val read = store.read(TAB_ID)
            val readMillis = (System.nanoTime() - readStarted) / 1_000_000

            assertArrayEquals(payload, read?.payload)
            // the real device measurement includes the Rust
            // encode and is recorded in the task hand-off.
            println("10 MB draft: write=${writeMillis}ms read=${readMillis}ms")
        }

    private companion object {
        const val TAB_ID = 1L

        const val FAIL_AFTER_BYTES = 12

        /** magic(8) + version(2) + bom(1) + lineEnding(1) + version(8) + savedAt(8) + tabId(8). */
        const val DOCUMENT_KEY_LENGTH_OFFSET = 36L

        const val DAY_MS = 24L * 60 * 60 * 1000
        const val HOUR_MS = 60L * 60 * 1000
    }
}
