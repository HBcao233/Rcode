package com.hbcao.rcode.platform.draft

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hbcao.rcode.editor.DocumentFormat
import com.hbcao.rcode.editor.LineEnding
import com.hbcao.rcode.platform.document.DocumentKey
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Real-device check of [FileDraftStore] on the app's private files directory: the
 * `fd.sync` + `renameTo` path and the actual `filesDir` permissions (T-0022).
 */
@RunWith(AndroidJUnit4::class)
class FileDraftStoreInstrumentedTest {
    @Test
    fun writesReadsReplacesAndDeletesInThePrivateFilesDirectory() =
        runBlocking {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val directory = File(context.filesDir, "drafts-test-${System.nanoTime()}")
            try {
                val store = FileDraftStore(directory)
                val tabId = 1L
                val key = DocumentKey("content://test/a.txt")
                val format = DocumentFormat(bom = true, lineEnding = LineEnding.CRLF)
                val first =
                    DraftRecord(
                        tabId = tabId,
                        documentKey = key,
                        path = "content://test/a.txt",
                        displayName = "a.txt",
                        documentVersion = 1,
                        savedAtMillis = 1,
                        format = format,
                        payload = "first\r\n".toByteArray(),
                    )

                assertTrue(store.write(first) is DraftWriteResult.Written)
                assertEquals(1L, store.read(tabId)?.documentVersion)
                assertArrayEquals("first\r\n".toByteArray(), store.read(tabId)?.payload)

                // A second write must replace the draft through the rename path.
                val second = first.copyForTest(version = 2, payload = "second\r\n".toByteArray())
                assertTrue(store.write(second) is DraftWriteResult.Written)
                assertEquals(2L, store.read(tabId)?.documentVersion)
                assertArrayEquals("second\r\n".toByteArray(), store.read(tabId)?.payload)
                assertEquals(format, store.read(tabId)?.format)

                store.delete(tabId)
                assertNull(store.read(tabId))
            } finally {
                directory.deleteRecursively()
            }
        }

    private fun DraftRecord.copyForTest(
        version: Long,
        payload: ByteArray,
    ): DraftRecord =
        DraftRecord(
            tabId = tabId,
            documentKey = documentKey,
            path = path,
            displayName = displayName,
            documentVersion = version,
            savedAtMillis = savedAtMillis,
            format = format,
            payload = payload,
        )
}
