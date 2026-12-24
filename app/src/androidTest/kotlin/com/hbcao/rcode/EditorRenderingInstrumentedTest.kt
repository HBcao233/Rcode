package com.hbcao.rcode

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hbcao.rcode.bridge.UniffiEditorSession
import com.hbcao.rcode.editor.DocumentFormat
import com.hbcao.rcode.editor.EditorCursorState
import com.hbcao.rcode.editor.EditorSessionApi
import com.hbcao.rcode.editor.EditorView
import com.hbcao.rcode.editor.EditorViewportSnapshot
import com.hbcao.rcode.editor.EncodedDocument
import com.hbcao.rcode.editor.OpenedDocumentState
import com.hbcao.rcode.state.EditorViewSettings
import com.hbcao.rcode.ui.theme.EditorColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * First-frame measurement (A1 first data point) and drawing through
 * 200 adjacent viewports, with a session that counts every FFI call on the UI thread.
 *
 * The measured values are written to logcat (`rcode-editor-t14`) and to the task file's
 * handoff record; the device and its Android version are part of the report.
 */
@RunWith(AndroidJUnit4::class)
class EditorRenderingInstrumentedTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

    @Test
    fun tenMegabyteFirstFrameIsMeasured() {
        val bytes = syntheticDocument(TEN_MIB)
        var openNanos = 0L
        var layoutNanos = 0L
        var drawNanos = 0L
        var visibleText: String? = null
        val session = UniffiEditorSession()
        try {
            instrumentation.runOnMainSync {
                openNanos = measureNanos { session.open(bytes) }
                val view = EditorView(instrumentation.targetContext, session, colors())
                view.layout(0, 0, VIEW_WIDTH, VIEW_HEIGHT)

                layoutNanos = measureNanos { view.refreshViewport() }
                val canvas = Canvas(Bitmap.createBitmap(VIEW_WIDTH, VIEW_HEIGHT, Bitmap.Config.ARGB_8888))
                drawNanos = measureNanos { view.draw(canvas) }

                visibleText = view.visibleTextAt(0)
            }
        } finally {
            session.close()
        }

        Log.i(
            LOG_TAG,
            "A1 first frame: open=${openNanos / NANOS_PER_MILLI}ms" +
                " layout=${layoutNanos / NANOS_PER_MILLI}ms" +
                " draw=${drawNanos / NANOS_PER_MILLI}ms" +
                " bytes=${bytes.size}",
        )
        assertNotNull("the first line must be drawn", visibleText)
        assertTrue("open should take measurable time", openNanos > 0L)
        assertTrue("layout should take measurable time", layoutNanos > 0L)
        assertTrue(
            "first frame took too long: ${(openNanos + layoutNanos + drawNanos) / NANOS_PER_MILLI}ms",
            openNanos + layoutNanos + drawNanos < FIRST_FRAME_BUDGET_NANOS,
        )
    }

    @Test
    fun twoHundredAdjacentViewportsDrawTheCursorLine() {
        val document = (0 until 1_000).joinToString("\n") { "line $it\twith tab" }
        val session = CountingSession(UniffiEditorSession())
        try {
            instrumentation.runOnMainSync {
                session.open(document.encodeToByteArray())
                val view = EditorView(instrumentation.targetContext, session, colors())
                view.layout(0, 0, VIEW_WIDTH, VIEW_HEIGHT)
                view.refreshViewport()

                val canvas = Canvas(Bitmap.createBitmap(VIEW_WIDTH, VIEW_HEIGHT, Bitmap.Config.ARGB_8888))
                for (targetLine in 0 until 200) {
                    val startByte =
                        session
                            .viewport(targetLine, 1)
                            .lines
                            .first()
                            .startByte
                    session.moveCursor(startByte)
                    val viewportsBefore = session.viewportCalls
                    view.refreshViewport()
                    // V3: one `viewport` call per refresh, prefetch included.
                    assertEquals(1, session.viewportCalls - viewportsBefore)

                    // onDraw must not call into Rust (V3): count around the draw.
                    val callsBeforeDraw = session.ffiCalls
                    view.draw(canvas)
                    assertEquals("onDraw called the session", callsBeforeDraw, session.ffiCalls)

                    assertEquals(
                        "line $targetLine\twith tab".replace("\t", "    "),
                        view.visibleTextAt(targetLine),
                    )
                    // Only visible rows are drawn; a prefetch line above is null.
                    if (view.firstVisibleLine > 0) {
                        assertNull(view.visibleTextAt(view.firstVisibleLine - 1))
                    }
                }
            }
        } finally {
            session.close()
        }
    }

    @Test
    fun whitespaceMarksArePaintOnlyAndControlSubstitutionsStayWhenOff() {
        val session = UniffiEditorSession()
        try {
            instrumentation.runOnMainSync {
                session.open("a b\nc\td  \n\u0001\u0085".encodeToByteArray())
                val view = EditorView(instrumentation.targetContext, session, colors())
                val height = VIEW_HEIGHT / 4
                view.layout(0, 0, VIEW_WIDTH, height)
                val base = whitespaceSettings(false)
                view.applySettings(base)
                view.refreshViewport()

                assertEquals("a b", view.visibleTextAt(0))
                assertEquals("c    d  ", view.visibleTextAt(1))
                assertEquals("\u2401\u2022", view.visibleTextAt(2))
                val versionBefore = session.version()
                val cachedBefore = view.cachedLayoutCount()
                val width = VIEW_WIDTH
                val off = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                view.draw(Canvas(off))

                view.applySettings(base.withShowWhitespace(true))
                val on = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                view.draw(Canvas(on))
                assertTrue("whitespace marks must change pixels", !off.sameAs(on))
                assertEquals(versionBefore, session.version())
                assertEquals(cachedBefore, view.cachedLayoutCount())

                view.applySettings(base.withShowWhitespace(false))
                val offAgain = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                view.draw(Canvas(offAgain))
                assertTrue("toggling back restores the same drawing", off.sameAs(offAgain))
                assertEquals(versionBefore, session.version())
            }
        } finally {
            session.close()
        }
    }

    @Test
    fun spaceAndTabMarkersPaintOnlyWhenEnabled() {
        val session = UniffiEditorSession()
        try {
            instrumentation.runOnMainSync {
                session.open("a\tb c".encodeToByteArray())
                val view =
                    EditorView(
                        instrumentation.targetContext,
                        session,
                        markerColors(Color.BLUE, Color.GREEN, Color.RED),
                    )
                view.layout(0, 0, VIEW_WIDTH, VIEW_HEIGHT / 4)
                view.applySettings(whitespaceSettings(false))
                view.refreshViewport()

                assertEquals("a    b c", view.visibleTextAt(0))
                val off = render(view)
                assertFalse(off.hasColorInRow(view, 0) { r, g, b -> isBlueish(r, g, b) })

                view.applySettings(whitespaceSettings(true))
                val on = render(view)
                assertTrue(on.hasColorInRow(view, 0) { r, g, b -> isBlueish(r, g, b) })
            }
        } finally {
            session.close()
        }
    }

    @Test
    fun lineBreakAndTrailingWhitespaceMarksPaintOnlyWhenEnabled() {
        val session = UniffiEditorSession()
        try {
            instrumentation.runOnMainSync {
                session.open("abc\ntrail  \nlast".encodeToByteArray())
                val view =
                    EditorView(
                        instrumentation.targetContext,
                        session,
                        markerColors(Color.BLUE, Color.GREEN, Color.RED),
                    )
                view.layout(0, 0, VIEW_WIDTH, VIEW_HEIGHT / 2)
                view.applySettings(whitespaceSettings(false))
                view.refreshViewport()

                val off = render(view)
                assertFalse(off.hasColorInRow(view, 0) { r, g, b -> isBlueish(r, g, b) })
                assertFalse(off.hasColorInRow(view, 1) { r, g, b -> isGreenish(r, g, b) })
                assertFalse(off.hasColorInRow(view, 1) { r, g, b -> isBlueish(r, g, b) })

                view.applySettings(whitespaceSettings(true))
                val on = render(view)
                // Line 0 has no spaces or tabs: blue can only be the line-break marker.
                assertTrue(on.hasColorInRow(view, 0) { r, g, b -> isBlueish(r, g, b) })
                assertTrue(on.hasColorInRow(view, 1) { r, g, b -> isGreenish(r, g, b) })
                assertTrue(on.hasColorInRow(view, 1) { r, g, b -> isBlueish(r, g, b) })
                // The last document line never draws a line-break marker.
                assertFalse(on.hasColorInRow(view, 2) { r, g, b -> isBlueish(r, g, b) })
                assertFalse(on.hasColorInRow(view, 2) { r, g, b -> isGreenish(r, g, b) })
            }
        } finally {
            session.close()
        }
    }

    @Test
    fun controlAndInvisibleSubstitutionsStayPaintedWhenWhitespaceIsOff() {
        val session = UniffiEditorSession()
        try {
            instrumentation.runOnMainSync {
                session.open("\u0001\u0085".encodeToByteArray())
                val view =
                    EditorView(
                        instrumentation.targetContext,
                        session,
                        markerColors(Color.BLUE, Color.GREEN, Color.RED),
                    )
                view.layout(0, 0, VIEW_WIDTH, VIEW_HEIGHT / 4)
                view.applySettings(whitespaceSettings(false))
                view.refreshViewport()

                assertEquals("\u2401\u2022", view.visibleTextAt(0))
                val off = render(view)
                assertTrue(off.hasColorInRow(view, 0) { r, g, b -> isDarkInk(r, g, b) })
                assertTrue(off.hasColorInRow(view, 0) { r, g, b -> isReddish(r, g, b) })
                assertFalse(off.hasColorInRow(view, 0) { r, g, b -> isBlueish(r, g, b) })

                view.applySettings(whitespaceSettings(true))
                val on = render(view)
                assertTrue(on.hasColorInRow(view, 0) { r, g, b -> isDarkInk(r, g, b) })
                assertTrue(on.hasColorInRow(view, 0) { r, g, b -> isReddish(r, g, b) })
                // The only line is also the last line, so no line-break marker appears.
                assertFalse(on.hasColorInRow(view, 0) { r, g, b -> isBlueish(r, g, b) })
            }
        } finally {
            session.close()
        }
    }

    @Test
    fun themeSwitchRecolorsWhitespaceTrailingAndSpecialCharacters() {
        val session = UniffiEditorSession()
        try {
            instrumentation.runOnMainSync {
                session.open("a b\ntrail  \n\u0085".encodeToByteArray())
                val lightMode = markerColors(Color.BLUE, Color.GREEN, Color.RED)
                val darkMode = markerColors(Color.MAGENTA, Color.YELLOW, Color.CYAN)
                val view = EditorView(instrumentation.targetContext, session, lightMode)
                view.layout(0, 0, VIEW_WIDTH, VIEW_HEIGHT / 2)
                view.applySettings(whitespaceSettings(true))
                view.refreshViewport()
                val cachedBefore = view.cachedLayoutCount()
                val versionBefore = session.version()

                val before = render(view)
                assertTrue(before.hasColorInRow(view, 0) { r, g, b -> isBlueish(r, g, b) })
                assertTrue(before.hasColorInRow(view, 1) { r, g, b -> isGreenish(r, g, b) })
                assertTrue(before.hasColorInRow(view, 2) { r, g, b -> isReddish(r, g, b) })

                view.setColors(darkMode)
                val after = render(view)
                assertTrue(after.hasColorInRow(view, 0) { r, g, b -> isMagenta(r, g, b) })
                assertFalse(after.hasColorInRow(view, 0) { r, g, b -> isBlueish(r, g, b) })
                assertTrue(after.hasColorInRow(view, 1) { r, g, b -> isYellow(r, g, b) })
                assertFalse(after.hasColorInRow(view, 1) { r, g, b -> isGreenish(r, g, b) })
                assertTrue(after.hasColorInRow(view, 2) { r, g, b -> isCyan(r, g, b) })
                assertFalse(after.hasColorInRow(view, 2) { r, g, b -> isReddish(r, g, b) })
                assertEquals(cachedBefore, view.cachedLayoutCount())
                assertEquals(versionBefore, session.version())
            }
        } finally {
            session.close()
        }
    }

    @Test
    fun viewportBoundariesAreClamped() {
        val session = UniffiEditorSession()
        try {
            instrumentation.runOnMainSync {
                val view = EditorView(instrumentation.targetContext, session, colors())
                view.layout(0, 0, VIEW_WIDTH, VIEW_HEIGHT)

                // A document shorter than one screen never scrolls.
                session.open("only one line".encodeToByteArray())
                view.refreshViewport()
                assertEquals(0, view.firstVisibleLine)
                assertEquals("only one line", view.visibleTextAt(0))
                assertNull(view.visibleTextAt(1))

                // An empty document still has one (empty) line.
                session.open(ByteArray(0))
                view.showDocument(1)
                assertEquals(0, view.firstVisibleLine)
                assertEquals("", view.visibleTextAt(0))

                // Last screen: the cursor line is visible and nothing past it is drawn.
                session.open((0 until 500).joinToString("\n") { "l$it" }.encodeToByteArray())
                view.showDocument(2)
                val lastStart =
                    session
                        .viewport(499, 1)
                        .lines
                        .first()
                        .startByte
                session.moveCursor(lastStart)
                view.refreshViewport()
                assertTrue("expected a scrolled viewport", view.firstVisibleLine > 0)
                assertEquals("l499", view.visibleTextAt(499))
                assertNull(view.visibleTextAt(500))
            }
        } finally {
            session.close()
        }
    }

    @Test
    fun imeSizedHeightChangeKeepsTheLayoutCache() {
        val session = UniffiEditorSession()
        try {
            instrumentation.runOnMainSync {
                session.open((0 until 1_000).joinToString("\n") { "line $it" }.encodeToByteArray())
                val view = EditorView(instrumentation.targetContext, session, colors())
                view.layout(0, 0, VIEW_WIDTH, VIEW_HEIGHT)
                view.refreshViewport()
                val cachedBefore = view.cachedLayoutCount()
                assertTrue("expected prefetched layouts", cachedBefore > 0)

                // The IME opens: adjustResize shrinks the height, the width stays, so
                // the x window did not change and every layout is still valid.
                view.layout(0, 0, VIEW_WIDTH, VIEW_HEIGHT / 2)
                view.refreshViewport()
                assertEquals(cachedBefore, view.cachedLayoutCount())

                // A width change (rotation / split screen) does change the x window.
                view.layout(0, 0, VIEW_WIDTH / 2, VIEW_HEIGHT / 2)
                view.refreshViewport()
                assertTrue(
                    "a width change should drop the old geometry",
                    view.cachedLayoutCount() < cachedBefore,
                )
            }
        } finally {
            session.close()
        }
    }

    @Test
    fun openingAnotherDocumentDropsTheCachedLayout() {
        val session = UniffiEditorSession()
        try {
            instrumentation.runOnMainSync {
                session.open("first\nsecond\n".encodeToByteArray())
                val view = EditorView(instrumentation.targetContext, session, colors())
                view.layout(0, 0, VIEW_WIDTH, VIEW_HEIGHT)
                view.refreshViewport()
                assertEquals("first", view.visibleTextAt(0))

                // Same line index and (by chance) version numbers must not leak text
                // across documents: the new document id clears the cache.
                session.open("alpha\nbeta\n".encodeToByteArray())
                view.showDocument(1)

                assertEquals("alpha", view.visibleTextAt(0))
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

    private fun markerColors(
        whitespace: Int,
        trailingSpace: Int,
        specialChar: Int,
    ) = EditorColors(
        background = Color.WHITE,
        text = Color.BLACK,
        caret = Color.TRANSPARENT,
        composingUnderline = Color.TRANSPARENT,
        selection = Color.TRANSPARENT,
        lineNumber = Color.GRAY,
        whitespace = whitespace,
        trailingSpace = trailingSpace,
        specialChar = specialChar,
    )

    private fun whitespaceSettings(showWhitespace: Boolean) =
        EditorViewSettings(
            textSizeSp = 14,
            lineNumbers = false,
            softWrap = false,
            wrapColumns = 0,
            tabWidth = 4,
            installedTabWidth = 4,
            showWhitespace = showWhitespace,
        )

    private fun render(view: EditorView): Bitmap {
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap))
        return bitmap
    }

    private fun Bitmap.hasColorInRow(
        view: EditorView,
        line: Int,
        predicate: (Int, Int, Int) -> Boolean,
    ): Boolean {
        val topFloat = view.rowTopForTest(line) ?: return false
        val top = (topFloat.toInt() + 1).coerceAtLeast(0)
        val bottom = ((topFloat + view.lineHeightPx()).toInt() - 1).coerceAtMost(height)
        val left = view.textOriginXPixels().toInt().coerceIn(0, width)
        for (y in top until bottom) {
            for (x in left until width) {
                val pixel = getPixel(x, y)
                val red = (pixel shr 16) and 0xFF
                val green = (pixel shr 8) and 0xFF
                val blue = pixel and 0xFF
                if (predicate(red, green, blue)) return true
            }
        }
        return false
    }

    private fun isBlueish(
        r: Int,
        g: Int,
        b: Int,
    ): Boolean = b > r + 40 && b > g + 40

    private fun isGreenish(
        r: Int,
        g: Int,
        b: Int,
    ): Boolean = g > r + 40 && g > b + 40

    private fun isReddish(
        r: Int,
        g: Int,
        b: Int,
    ): Boolean = r > g + 40 && r > b + 40

    private fun isMagenta(
        r: Int,
        g: Int,
        b: Int,
    ): Boolean = r > g + 40 && b > g + 40

    private fun isYellow(
        r: Int,
        g: Int,
        b: Int,
    ): Boolean = r > b + 40 && g > b + 40

    private fun isCyan(
        r: Int,
        g: Int,
        b: Int,
    ): Boolean = g > r + 40 && b > r + 40

    private fun isDarkInk(
        r: Int,
        g: Int,
        b: Int,
    ): Boolean {
        val max = maxOf(r, g, b)
        return max < 200 && max - minOf(r, g, b) < 20
    }

    private inline fun measureNanos(block: () -> Unit): Long {
        val start = System.nanoTime()
        block()
        return System.nanoTime() - start
    }

    /**
     * Wraps the real session and counts every call the editor could make per frame, so a
     * test can prove that `onDraw` is pure cache reads (V3).
     */
    private class CountingSession(
        private val delegate: EditorSessionApi,
    ) : EditorSessionApi by delegate {
        var ffiCalls = 0
            private set

        var viewportCalls = 0
            private set

        override fun open(bytes: ByteArray): OpenedDocumentState = counted { delegate.open(bytes) }

        override fun viewport(
            firstLine: Int,
            maxLines: Int,
        ): EditorViewportSnapshot {
            viewportCalls += 1
            return counted { delegate.viewport(firstLine, maxLines) }
        }

        override fun cursor(): EditorCursorState = counted { delegate.cursor() }

        override fun version(): Long = counted { delegate.version() }

        override fun lineCount(): Int = counted { delegate.lineCount() }

        override fun format(): DocumentFormat = counted { delegate.format() }

        override fun encode(format: DocumentFormat): EncodedDocument = counted { delegate.encode(format) }

        private inline fun <T> counted(block: () -> T): T {
            ffiCalls += 1
            return block()
        }
    }

    private companion object {
        const val LOG_TAG = "rcode-editor-t14"
        const val NANOS_PER_MILLI = 1_000_000L
        const val TEN_MIB = 10 * 1024 * 1024
        const val VIEW_WIDTH = 1_080
        const val VIEW_HEIGHT = 1_920

        /** Generous sanity bound. */
        const val FIRST_FRAME_BUDGET_NANOS = 5_000L * NANOS_PER_MILLI

        /**
         * Synthetic 10 MB document shaped like the Rust benchmarks: ~70% ASCII, ~25% CJK,
         * ~5% emoji, average line about 80 bytes.
         */
        fun syntheticDocument(targetBytes: Int): ByteArray {
            val ascii = "the quick brown fox jumps over the lazy dog 0123456789".encodeToByteArray()
            val cjk = "代码编辑器缓冲区渲染性能测试".encodeToByteArray()
            val emoji = "😀".encodeToByteArray()
            val output = ByteArray(targetBytes)
            var position = 0
            var lineBytes = 0
            while (position < targetBytes) {
                when {
                    lineBytes >= 80 -> {
                        output[position++] = '\n'.code.toByte()
                        lineBytes = 0
                    }

                    lineBytes % 20 == 19 && position + cjk.size <= targetBytes -> {
                        cjk.copyInto(output, position)
                        position += cjk.size
                        lineBytes += cjk.size
                    }

                    lineBytes % 40 == 39 && position + emoji.size <= targetBytes -> {
                        emoji.copyInto(output, position)
                        position += emoji.size
                        lineBytes += emoji.size
                    }

                    else -> {
                        val chunk = ascii.size.coerceAtMost(targetBytes - position)
                        ascii.copyInto(output, position, 0, chunk)
                        position += chunk
                        lineBytes += chunk
                    }
                }
            }
            return output
        }
    }
}
