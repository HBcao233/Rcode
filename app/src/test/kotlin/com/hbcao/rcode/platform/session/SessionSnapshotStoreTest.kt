package com.hbcao.rcode.platform.session

import com.hbcao.rcode.platform.document.DocumentKey
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream

/** JVM tests for [FileSessionSnapshotStore] (T-0039): round trip, validation, atomicity. */
class SessionSnapshotStoreTest {
    @get:Rule
    val folder = TemporaryFolder()

    private fun newStore(directory: File = folder.newFolder()): FileSessionSnapshotStore = FileSessionSnapshotStore(directory)

    private fun snapshot(
        tabs: List<SessionTab> = listOf(tab(1L)),
        activeTabId: Long = tabs.first().tabId,
        nextTabId: Long = tabs.maxOf { it.tabId } + 1,
    ) = SessionSnapshot(activeTabId = activeTabId, nextTabId = nextTabId, tabs = tabs)

    private fun tab(
        tabId: Long,
        documentKey: DocumentKey? = DocumentKey("content://test/$tabId.txt"),
        displayName: String = "$tabId.txt",
        path: String? = documentKey?.uri,
        dirty: Boolean = false,
        caretByte: Int = 0,
        scrollX: Float = 0f,
        scrollY: Float = 0f,
    ) = SessionTab(
        tabId = tabId,
        documentKey = documentKey,
        displayName = displayName,
        path = path,
        dirty = dirty,
        caretByte = caretByte,
        scrollX = scrollX,
        scrollY = scrollY,
    )

    private fun snapshotFile(directory: File): File = File(directory, FileSessionSnapshotStore.FILE_NAME)

    private fun temporaryFiles(directory: File): List<File> =
        directory.listFiles { file -> file.name.endsWith(FileSessionSnapshotStore.TEMP_SUFFIX) }?.toList().orEmpty()

    /** Writes a raw record with [block] after the fixed header, for negative cases. */
    private fun writeRaw(
        directory: File,
        activeTabId: Long,
        nextTabId: Long,
        tabCount: Int,
        block: (DataOutputStream) -> Unit,
    ): File {
        val file = snapshotFile(directory)
        DataOutputStream(FileOutputStream(file)).use { output ->
            output.write(FileSessionSnapshotStore.MAGIC)
            output.writeShort(FileSessionSnapshotStore.FORMAT_VERSION)
            output.writeLong(activeTabId)
            output.writeLong(nextTabId)
            output.writeInt(tabCount)
            block(output)
        }
        return file
    }

    private fun DataOutputStream.writeTab(
        tab: SessionTab,
        tabIdOverride: Long = tab.tabId,
    ) {
        writeLong(tabIdOverride)
        writeString(tab.documentKey?.uri.orEmpty())
        writeString(tab.displayName)
        writeString(tab.path.orEmpty())
        writeByte(if (tab.dirty) 1 else 0)
        writeInt(tab.caretByte)
        writeFloat(tab.scrollX)
        writeFloat(tab.scrollY)
    }

    private fun DataOutputStream.writeString(value: String) {
        val bytes = value.toByteArray(Charsets.UTF_8)
        writeInt(bytes.size)
        write(bytes)
    }

    @Test
    fun `write and read round-trip every field`() =
        runBlocking {
            val store = newStore()
            val snapshot =
                snapshot(
                    tabs =
                        listOf(
                            tab(1L, dirty = true, caretByte = 42, scrollX = 1.5f, scrollY = 99f),
                            tab(7L, documentKey = null, displayName = "a.txt", path = null),
                        ),
                    activeTabId = 7L,
                    nextTabId = 8L,
                )

            assertTrue(store.write(snapshot))

            assertEquals(snapshot, store.read())
        }

    @Test
    fun `a missing snapshot reads as null`() =
        runBlocking {
            val directory = folder.newFolder()
            val store = newStore(directory)

            assertNull(store.read())
            assertFalse("a missing snapshot is not an error to clean up", snapshotFile(directory).exists())
        }

    @Test
    fun `a corrupt or truncated snapshot is dropped and reads as null`() =
        runBlocking {
            val directory = folder.newFolder()
            val store = newStore(directory)
            assertTrue(store.write(snapshot()))

            val bytes = snapshotFile(directory).readBytes()
            snapshotFile(directory).writeBytes(bytes.copyOf(bytes.size - 4))

            assertNull(store.read())
            assertFalse("the corrupt file must be removed so startup does not retry", snapshotFile(directory).exists())
        }

    @Test
    fun `bad magic and an unsupported version read as null`() =
        runBlocking {
            val directory = folder.newFolder()
            val store = newStore(directory)
            assertTrue(store.write(snapshot()))

            val file = snapshotFile(directory)
            file.writeBytes(file.readBytes().also { it[0] = 0 })
            assertNull(store.read())

            val fresh = folder.newFolder()
            val freshStore = newStore(fresh)
            assertTrue(freshStore.write(snapshot()))
            val versioned = snapshotFile(fresh)
            versioned.writeBytes(
                versioned.readBytes().also {
                    it[8] = 0
                    it[9] = 99.toByte()
                },
            )
            assertNull(freshStore.read())
        }

    @Test
    fun `an empty snapshot and one without a valid active tab are rejected`() =
        runBlocking {
            val directory = folder.newFolder()
            val store = newStore(directory)
            val valid = snapshot()
            assertTrue(store.write(valid))

            assertFalse("an empty tab set cannot be restored", store.write(SessionSnapshot(1L, 2L, emptyList())))
            assertFalse("the active tab must exist", store.write(valid.copy(activeTabId = 99L)))
            assertFalse("nextTabId must be above every tab", store.write(valid.copy(nextTabId = 1L)))
            assertEquals("a rejected write keeps the previous snapshot", valid, store.read())
        }

    @Test
    fun `duplicate tab ids and a tab count over the limit read as null`() =
        runBlocking {
            val duplicateDir = folder.newFolder()
            writeRaw(duplicateDir, activeTabId = 1L, nextTabId = 3L, tabCount = 2) { output ->
                output.writeTab(tab(1L))
                output.writeTab(tab(2L), tabIdOverride = 1L)
            }
            assertNull(newStore(duplicateDir).read())

            val manyDir = folder.newFolder()
            writeRaw(manyDir, activeTabId = 1L, nextTabId = 2L, tabCount = FileSessionSnapshotStore.MAX_TABS + 1) {}
            assertNull(newStore(manyDir).read())
        }

    @Test
    fun `a non-finite scroll offset reads as null`() =
        runBlocking {
            val directory = folder.newFolder()
            writeRaw(directory, activeTabId = 1L, nextTabId = 2L, tabCount = 1) { output ->
                output.writeTab(tab(1L, scrollX = Float.NaN))
            }

            assertNull(newStore(directory).read())
        }

    @Test
    fun `a field longer than its limit reads as null`() =
        runBlocking {
            val directory = folder.newFolder()
            val name = "x".repeat(FileSessionSnapshotStore.MAX_NAME_BYTES + 1)
            writeRaw(directory, activeTabId = 1L, nextTabId = 2L, tabCount = 1) { output ->
                output.writeTab(tab(1L, displayName = name))
            }

            assertNull(newStore(directory).read())
        }

    @Test
    fun `a failed rename keeps the previous snapshot and removes the temporary file`() =
        runBlocking {
            val directory = folder.newFolder()
            val store = newStore(directory)
            val previous = snapshot(tabs = listOf(tab(1L, dirty = true)))
            assertTrue(store.write(previous))

            val failing = FileSessionSnapshotStore(directory = directory, rename = { _, _ -> false })
            assertFalse(failing.write(snapshot(tabs = listOf(tab(1L), tab(2L)))))

            assertEquals(previous, store.read())
            assertTrue("a failed write must not leave a temporary file", temporaryFiles(directory).isEmpty())
        }

    @Test
    fun `a write failure in the middle keeps the previous snapshot`() =
        runBlocking {
            val directory = folder.newFolder()
            val store = newStore(directory)
            val previous = snapshot()
            assertTrue(store.write(previous))

            val failing =
                FileSessionSnapshotStore(
                    directory = directory,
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

            assertFalse(failing.write(snapshot(tabs = listOf(tab(1L), tab(2L)))))

            assertEquals(previous, store.read())
            assertTrue(temporaryFiles(directory).isEmpty())
        }

    private companion object {
        const val FAIL_AFTER_BYTES = 12
    }
}
