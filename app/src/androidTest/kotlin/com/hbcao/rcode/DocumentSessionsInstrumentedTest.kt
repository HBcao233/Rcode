package com.hbcao.rcode

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hbcao.rcode.bridge.UniffiEditorSession
import com.hbcao.rcode.editor.EditorView
import com.hbcao.rcode.ui.theme.EditorColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.TimeUnit

/**
 * Two real Rust sessions behind one `EditorView` (T-0037 V1/V5/V8).
 *
 * This test needs a device; it is compiled in every build but only runs on
 * `connectedDebugAndroidTest` (no device is available in this environment, Q32).
 */
@RunWith(AndroidJUnit4::class)
class DocumentSessionsInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    private fun colors() =
        EditorColors(
            background = Color.WHITE,
            text = Color.BLACK,
            caret = Color.BLACK,
            composingUnderline = Color.BLACK,
            selection = Color.argb(72, 0, 0, 0),
            lineNumber = Color.GRAY,
        )

    @Test
    fun rebindingKeepsTwoDocumentsIsolated() {
        val first = UniffiEditorSession()
        val second = UniffiEditorSession()
        try {
            instrumentation.runOnMainSync {
                first.open("alpha\nbeta\n".encodeToByteArray())
                second.open("one\ntwo\n".encodeToByteArray())
                val view = EditorView(instrumentation.targetContext, first, colors())
                view.layout(0, 0, VIEW_WIDTH, VIEW_HEIGHT)
                view.refreshViewport()
                assertEquals("alpha", view.visibleTextAt(0))

                // Edit and select in the first document only.
                first.moveCursor(0)
                first.insertText("!")
                first.setSelection(0, 5)
                second.moveCursor(4)
                val secondText = second.text()

                view.rebindSession(second, documentId = 2L)
                view.refreshViewport()
                assertEquals("one", view.visibleTextAt(0))
                assertEquals(second.selection(), view.selectionForTest())
                assertTrue("the layout cache of the old document must be dropped", view.cachedLayoutCount() == 0)

                // A switch back restores the first document's text and selection.
                view.rebindSession(first, documentId = 3L)
                view.refreshViewport()
                assertEquals("!alpha", view.visibleTextAt(0))
                assertEquals(first.selection(), view.selectionForTest())

                // Undo only affects the document it belongs to.
                first.undo()
                assertEquals(secondText, second.text())
            }
        } finally {
            first.close()
            second.close()
        }
    }

    @Test
    fun rebindingToAnotherDocumentIdInvalidatesTheLayoutCache() {
        val session = UniffiEditorSession()
        try {
            instrumentation.runOnMainSync {
                session.open("line 1\nline 2\n".encodeToByteArray())
                val view = EditorView(instrumentation.targetContext, session, colors())
                view.layout(0, 0, VIEW_WIDTH, VIEW_HEIGHT)
                view.refreshViewport()
                val canvas = Canvas(Bitmap.createBitmap(VIEW_WIDTH, VIEW_HEIGHT, Bitmap.Config.ARGB_8888))
                view.draw(canvas)
                assertTrue("drawing must populate the line layout cache", view.cachedLayoutCount() > 0)

                view.rebindSession(session, documentId = 7L)
                assertEquals("a new documentId clears every cached line", 0, view.cachedLayoutCount())
                view.refreshViewport()
                view.draw(canvas)
                assertTrue(view.cachedLayoutCount() > 0)
            }
        } finally {
            session.close()
        }
    }

    @Test
    fun cancellingALargeParseReturnsWithinTheBudget() {
        val session = UniffiEditorSession()
        try {
            val text = "fn main() { let x = 1; }\n".repeat(20_000)
            session.open(text.encodeToByteArray())
            session.setLanguageHint("big.rs")
            // Warm the process-wide engine so the measurement is the parse, not the
            // one-time grammar compilation.
            session.refreshHighlight()

            var result: com.hbcao.rcode.editor.HighlightRefreshResult? = null
            val worker =
                Thread {
                    result = session.refreshHighlight()
                }
            worker.start()
            TimeUnit.MILLISECONDS.sleep(100)
            val started = System.nanoTime()
            session.cancelHighlight()
            worker.join(CANCEL_TIMEOUT_MILLIS)
            val elapsedMillis = (System.nanoTime() - started) / NANOS_PER_MILLI

            Log.i(LOG_TAG, "cancel latency: ${elapsedMillis}ms")
            assertFalse("the worker must stop, not time out", worker.isAlive)
            assertFalse("a cancelled pass must not claim completeness", result?.complete == true)
            assertTrue(
                "cancellation took ${elapsedMillis}ms, budget ${CANCEL_BUDGET_MILLIS}ms",
                elapsedMillis < CANCEL_BUDGET_MILLIS,
            )

            // The cancelled tree is rebuilt by the next pass.
            val next = session.refreshHighlight()
            assertTrue("the next pass must complete", next.complete)
        } finally {
            session.close()
        }
    }

    private fun assertTrue(
        message: String,
        condition: Boolean,
    ) {
        org.junit.Assert.assertTrue(message, condition)
    }

    private fun assertTrue(condition: Boolean) {
        org.junit.Assert.assertTrue(condition)
    }

    private companion object {
        const val LOG_TAG = "rcode-editor-t37"
        const val VIEW_WIDTH = 1080
        const val VIEW_HEIGHT = 1920
        const val NANOS_PER_MILLI = 1_000_000L

        /** ADR-0005 §4 target; the test allows a generous bound for slow devices. */
        const val CANCEL_BUDGET_MILLIS = 1_000L
        const val CANCEL_TIMEOUT_MILLIS = 10_000L
    }
}
