package com.hbcao.rcode.platform.draft

import com.hbcao.rcode.editor.DocumentFormat
import com.hbcao.rcode.editor.LineEnding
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
 * JVM tests for [FileDraftStore] (T-0022): round trip, the A9 failure protocol,
 * corruption handling, version skipping, multiple keys, concurrency and expiry.
 */
class FileDraftStoreTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val key = DraftKey("content://test/a.txt")

    private fun newStore(directory: File = folder.newFolder()): FileDraftStore = FileDraftStore(directory = directory, clock = { 1_000L })

    private fun record(
        key: DraftKey = this.key,
        version: Long = 1,
        payload: ByteArray = "hello\n".toByteArray(),
        path: String? = "content://test/a.txt",
        displayName: String = "a.txt",
        format: DocumentFormat = DocumentFormat(bom = false, lineEnding = LineEnding.LF),
        savedAtMillis: Long = 123_456L,
    ) = DraftRecord(
        key = key,
        path = path,
        displayName = displayName,
        documentVersion = version,
        savedAtMillis = savedAtMillis,
        format = format,
        payload = payload,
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

            val read = store.read(key)
            assertEquals(key, read?.key)
            assertEquals("content://test/文件 ✨.txt", read?.path)
            assertEquals("文件 ✨.txt", read?.displayName)
            assertEquals(42L, read?.documentVersion)
            assertEquals(123_456L, read?.savedAtMillis)
            assertEquals(format, read?.format)
            assertArrayEquals(payload, read?.payload)
        }

    @Test
    fun `empty payload and untitled key round-trip`() =
        runBlocking {
            val store = newStore()
            val untitled =
                record(
                    key = DraftKey.untitled(1),
                    payload = ByteArray(0),
                    path = null,
                    displayName = DraftKey.UNTITLED_DISPLAY_NAME,
                )

            assertTrue(store.write(untitled) is DraftWriteResult.Written)

            val read = store.read(DraftKey.untitled(1))
            assertEquals(DraftKey.untitled(1), read?.key)
            assertNull(read?.path)
            assertEquals(DraftKey.UNTITLED_DISPLAY_NAME, read?.displayName)
            assertEquals(0, read?.payload?.size)
            assertNull(store.read(key))
        }

    @Test
    fun `a failure in the middle of the payload keeps the previous draft`() =
        runBlocking {
            val directory = folder.newFolder()
            val store = newStore(directory)
            assertTrue(store.write(record(version = 2, payload = "first draft\n".toByteArray())) is DraftWriteResult.Written)
            val before = store.read(key)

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
            val after = store.read(key)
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
            assertArrayEquals("first".toByteArray(), store.read(key)?.payload)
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
            assertNull(store.read(key))

            // Bad magic.
            assertTrue(store.write(record(version = 2)) is DraftWriteResult.Written)
            file.writeBytes(file.readBytes().also { it[0] = 0 })
            assertNull(store.read(key))

            // Unsupported format version.
            assertTrue(store.write(record(version = 3)) is DraftWriteResult.Written)
            RandomAccessFile(file, "rw").use { access ->
                access.seek(8)
                access.writeShort(2)
            }
            assertNull(store.read(key))

            // Checksum mismatch.
            assertTrue(store.write(record(version = 4)) is DraftWriteResult.Written)
            val bytes = file.readBytes()
            bytes[bytes.size - 1] = (bytes[bytes.size - 1].toInt() xor 0xFF).toByte()
            file.writeBytes(bytes)
            assertNull(store.read(key))
        }

    @Test
    fun `a field longer than its limit is treated as corrupt`() =
        runBlocking {
            val directory = folder.newFolder()
            val store = newStore(directory)
            assertTrue(store.write(record()) is DraftWriteResult.Written)
            val file = draftFiles(directory).single()

            RandomAccessFile(file, "rw").use { access ->
                access.seek(KEY_LENGTH_OFFSET)
                val keyLength = access.readInt()
                // keyLen(u32) + key + pathLen(u32) + path: the name length follows.
                access.seek(KEY_LENGTH_OFFSET + 4L + keyLength)
                val pathLength = access.readInt()
                access.seek(KEY_LENGTH_OFFSET + 4L + keyLength + 4L + pathLength)
                access.writeInt(FileDraftStore.MAX_NAME_BYTES + 1)
            }

            assertNull(store.read(key))
            assertTrue(store.list().isEmpty())
        }

    @Test
    fun `delete removes the draft and missing keys are ignored`() =
        runBlocking {
            val store = newStore()
            assertTrue(store.write(record()) is DraftWriteResult.Written)

            store.delete(key)
            assertNull(store.read(key))

            store.delete(key)
            store.delete(DraftKey("content://test/missing.txt"))
            assertNull(store.read(key))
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
            assertArrayEquals("five".toByteArray(), store.read(key)?.payload)
        }

    @Test
    fun `different keys and equal display names do not collide`() =
        runBlocking {
            val store = newStore()
            val secondKey = DraftKey("content://test/b.txt")
            assertTrue(store.write(record(version = 1, payload = "one".toByteArray())) is DraftWriteResult.Written)
            assertTrue(
                store.write(
                    record(key = secondKey, version = 1, payload = "two".toByteArray(), displayName = "a.txt"),
                ) is DraftWriteResult.Written,
            )

            assertEquals("a.txt", store.read(key)?.displayName)
            assertArrayEquals("one".toByteArray(), store.read(key)?.payload)
            assertArrayEquals("two".toByteArray(), store.read(secondKey)?.payload)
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

            val read = store.read(key)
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
            val freshKey = DraftKey("content://test/fresh.txt")
            val recentKey = DraftKey("content://test/recent.txt")
            val oldKey = DraftKey("content://test/old.txt")
            val names = mutableSetOf<String>()

            suspend fun writeAndFind(record: DraftRecord): File {
                store.write(record)
                val file = draftFiles(directory).single { it.name !in names }
                names += file.name
                return file
            }

            val fresh = writeAndFind(record(key = freshKey, payload = "fresh".toByteArray()))
            val recent = writeAndFind(record(key = recentKey, payload = "recent".toByteArray()))
            val old = writeAndFind(record(key = oldKey, payload = "old".toByteArray()))

            fresh.setLastModified(now - 6L * DAY_MS)
            recent.setLastModified(now - 6L * DAY_MS)
            old.setLastModified(now - 8L * DAY_MS)
            val leftover = File(directory, fresh.name + FileDraftStore.TEMP_SUFFIX)
            leftover.writeBytes(byteArrayOf(1, 2, 3))
            leftover.setLastModified(now - 2L * HOUR_MS)

            store.deleteExpired(now)

            assertTrue(store.read(freshKey) != null)
            assertTrue(store.read(recentKey) != null)
            assertNull("a draft older than seven days must be removed", store.read(oldKey))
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
            assertEquals(key, entries.single().key)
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
            val read = store.read(key)
            val readMillis = (System.nanoTime() - readStarted) / 1_000_000

            assertArrayEquals(payload, read?.payload)
            // V9 data point for T-0025; the real device measurement includes the Rust
            // encode and is recorded in the task hand-off.
            println("10 MB draft: write=${writeMillis}ms read=${readMillis}ms")
        }

    private companion object {
        const val FAIL_AFTER_BYTES = 12
        const val KEY_LENGTH_OFFSET = 28L
        const val DAY_MS = 24L * 60 * 60 * 1000
        const val HOUR_MS = 60L * 60 * 1000
    }
}
