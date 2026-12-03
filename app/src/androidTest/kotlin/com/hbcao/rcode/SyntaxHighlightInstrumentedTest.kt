package com.hbcao.rcode

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hbcao.rcode.bridge.UniffiEditorSession
import com.hbcao.rcode.editor.EditorCursorState
import com.hbcao.rcode.editor.EditorSessionApi
import com.hbcao.rcode.editor.EditorView
import com.hbcao.rcode.editor.EditorViewportSnapshot
import com.hbcao.rcode.editor.HighlightKind
import com.hbcao.rcode.editor.HighlightRefreshResult
import com.hbcao.rcode.editor.SyntaxLanguage
import com.hbcao.rcode.ui.theme.EditorColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * T-0020 on a device: the highlight worker's cached spans must reach the painted rows
 * without any FFI while drawing, and scrolling inside the prefetched window must not
 * fetch spans again (V5/V6/V7).
 *
 * The background parse is invoked directly here (the production scheduler is covered
 * by `SyntaxHighlightControllerTest`); because the instrumented thread is not the UI
 * thread, this keeps the "never parse on the UI thread" contract.
 */
@RunWith(AndroidJUnit4::class)
class SyntaxHighlightInstrumentedTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

    @Test
    fun aKotlinFilePaintsRunsAndDoesNotCallTheSessionWhileDrawing() {
        val session = CountingSession(UniffiEditorSession())
        val text = "fun main() {\n    val answer = 42\n}\n"
        try {
            session.open(text.encodeToByteArray())
            assertEquals(SyntaxLanguage.Kotlin, session.setLanguageHint("Main.kt"))
            val refresh = session.refreshHighlight()
            assertTrue("parse should complete", refresh.complete)
            assertTrue("the fixture has spans", refresh.spanCount > 0)

            instrumentation.runOnMainSync {
                val view = EditorView(instrumentation.targetContext, session, colors())
                view.layout(0, 0, VIEW_WIDTH, VIEW_HEIGHT)
                view.refreshViewport()
                assertEquals(session.version(), view.highlightedVersionForTest())

                val runs = view.highlightRunsForTest(0)
                assertTrue("line 0 must have colour runs: $runs", runs.any { it.kind != null })
                assertTrue(
                    "the Kotlin keyword must be highlighted: $runs",
                    runs.any { it.kind == HighlightKind.Keyword },
                )

                val canvas = Canvas(Bitmap.createBitmap(VIEW_WIDTH, VIEW_HEIGHT, Bitmap.Config.ARGB_8888))
                val callsBefore = session.ffiCalls
                view.draw(canvas)
                assertEquals("onDraw must not call the session", callsBefore, session.ffiCalls)
                assertTrue("runs must be painted", view.drawnRunCountForTest() > 0)
            }
        } finally {
            session.close()
        }
    }

    @Test
    fun scrollingInsideThePrefetchWindowDoesNotFetchSpansAgain() {
        val session = CountingSession(UniffiEditorSession())
        val document = (0 until 200).joinToString("\n") { "val v$it = $it" }
        try {
            session.open(document.encodeToByteArray())
            session.setLanguageHint("Many.kt")
            assertTrue(session.refreshHighlight().complete)

            instrumentation.runOnMainSync {
                val view = EditorView(instrumentation.targetContext, session, colors())
                view.layout(0, 0, VIEW_WIDTH, VIEW_HEIGHT)
                view.refreshViewport()
                val firstLine = view.firstVisibleLine
                val viewportsBefore = session.viewportCalls

                // One row down stays inside the loaded window (one screen of prefetch).
                view.scrollContentForTest(0f, view.lineHeightPx())
                assertEquals(viewportsBefore, session.viewportCalls)
                assertTrue(view.highlightedVersionForTest() > 0)

                // Three screens down leaves the window: exactly one new fetch.
                view.scrollContentForTest(0f, view.lineHeightPx() * view.visibleRowsForTest() * 3)
                assertEquals(viewportsBefore + 1, session.viewportCalls)
                assertTrue(view.firstVisibleLine > firstLine)
            }
        } finally {
            session.close()
        }
    }

    @Test
    fun anUnknownExtensionPaintsPlainText() {
        val session = CountingSession(UniffiEditorSession())
        try {
            session.open("plain text\nsecond\n".encodeToByteArray())
            assertEquals(null, session.setLanguageHint("notes.txt"))
            assertEquals(0, session.refreshHighlight().spanCount)

            instrumentation.runOnMainSync {
                val view = EditorView(instrumentation.targetContext, session, colors())
                view.layout(0, 0, VIEW_WIDTH, VIEW_HEIGHT)
                view.refreshViewport()
                assertEquals(0L, view.highlightedVersionForTest())
                assertFalse(view.highlightRunsForTest(0).any { it.kind != null })
            }
        } finally {
            session.close()
        }
    }

    @Test
    fun runsArePaintedAtTheirMeasuredOffsets() {
        // Regression (T-0020 drawing fix): `Canvas.drawText(text, start, end, x, ...)`
        // takes x as the origin of the **range**; passing the line origin for every run
        // would paint all of them in the first column on top of each other.
        val session = UniffiEditorSession()
        try {
            session.open("val answer = 42\n".encodeToByteArray())
            session.setLanguageHint("Answer.kt")
            assertTrue(session.refreshHighlight().complete)

            instrumentation.runOnMainSync {
                val view = EditorView(instrumentation.targetContext, session, colors())
                view.layout(0, 0, VIEW_WIDTH, VIEW_HEIGHT)
                view.refreshViewport()

                val canvas = RecordingCanvas(Bitmap.createBitmap(VIEW_WIDTH, VIEW_HEIGHT, Bitmap.Config.ARGB_8888))
                view.draw(canvas)

                // Group by baseline: one row's runs must have strictly increasing x.
                val rows = canvas.textStarts.groupBy { it.second }
                val row = rows.values.firstOrNull { it.size > 1 }
                assertTrue("expected a row with several runs, got ${canvas.textStarts}", row != null)
                val starts = row.orEmpty().map { it.first }
                assertEquals("first run starts at the text origin", view.textOriginXPixels(), starts.first(), 0.5f)
                for (index in 1 until starts.size) {
                    assertTrue(
                        "run $index must not be painted in the first column: $starts",
                        starts[index] > starts[index - 1],
                    )
                }
            }
        } finally {
            session.close()
        }
    }

    private fun colors() =
        EditorColors(
            background = Color.WHITE,
            text = Color.BLACK,
            caret = Color.BLACK,
            composingUnderline = Color.BLACK,
            selection = Color.argb(72, 0, 0, 0),
            lineNumber = Color.GRAY,
        )

    /** Counts session calls so a test can prove `onDraw` performs none (V6). */
    private class CountingSession(
        private val delegate: EditorSessionApi,
    ) : EditorSessionApi by delegate {
        var ffiCalls = 0
            private set

        var viewportCalls = 0
            private set

        override fun viewport(
            firstLine: Int,
            maxLines: Int,
        ): EditorViewportSnapshot {
            viewportCalls += 1
            return counted { delegate.viewport(firstLine, maxLines) }
        }

        override fun cursor(): EditorCursorState = counted { delegate.cursor() }

        override fun version(): Long = counted { delegate.version() }

        override fun refreshHighlight(): HighlightRefreshResult = counted { delegate.refreshHighlight() }

        private inline fun <T> counted(block: () -> T): T {
            ffiCalls += 1
            return block()
        }
    }

    /** Records where each `drawText` range starts, to catch first-column overlap. */
    private class RecordingCanvas(
        bitmap: Bitmap,
    ) : Canvas(bitmap) {
        val textStarts = mutableListOf<Pair<Float, Float>>()

        override fun drawText(
            text: String,
            start: Int,
            end: Int,
            x: Float,
            y: Float,
            paint: Paint,
        ) {
            textStarts += x to y
            super.drawText(text, start, end, x, y, paint)
        }
    }

    private companion object {
        const val VIEW_WIDTH = 720
        const val VIEW_HEIGHT = 1280
    }
}
