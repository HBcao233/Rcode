package com.hbcao.rcode

import android.graphics.Color
import androidx.activity.ComponentActivity
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hbcao.rcode.bridge.UniffiEditorSession
import com.hbcao.rcode.editor.EditorSessionApi
import com.hbcao.rcode.editor.EditorView
import com.hbcao.rcode.ui.theme.EditorColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * T-0038 on a device: the editor side of the ADR-0005 §3 tab hand-over, against two
 * real Rust sessions.
 *
 * Covers V4: `scrollX`/`scrollY` are saved and restored per document and clamped to
 * the new content, a composition is committed (or abandoned) on the old session only,
 * and input after the rebind reaches the new session.
 */
@RunWith(AndroidJUnit4::class)
class EditorTabSwitchInstrumentedTest {
    @Test
    fun scrollOffsetsFollowEachDocument() {
        val first = UniffiEditorSession()
        val second = UniffiEditorSession()
        try {
            withEditor(first, LONG_DOCUMENT) { view ->
                view.scrollContentForTest(0f, SCROLLED_PIXELS)
                val (savedX, savedY) = view.scrollOffsets()
                assertTrue("the document must be tall enough to scroll", savedY > 0f)

                view.rebindSession(second, documentId = 1L, scrollX = 0f, scrollY = 0f)
                assertEquals(0f, view.scrollOffsets().second)

                view.rebindSession(first, documentId = 0L, scrollX = savedX, scrollY = savedY)
                assertEquals(savedX, view.scrollOffsets().first)
                assertEquals(savedY, view.scrollOffsets().second)
            }
        } finally {
            first.close()
            second.close()
        }
    }

    @Test
    fun restoringClampsToTheNewDocumentsRange() {
        val first = UniffiEditorSession()
        val second = UniffiEditorSession()
        try {
            withEditor(first, LONG_DOCUMENT) { view ->
                // A short document cannot scroll that far, and its single line does not
                // scroll horizontally either (T-0038: restore clamps, no fling).
                view.rebindSession(second, documentId = 1L, scrollX = 10_000f, scrollY = 1_000_000f)

                assertTrue(view.scrollOffsets().second <= view.maxScrollYPixels())
                assertTrue(view.scrollOffsets().first <= view.maxScrollXPixels())
            }
        } finally {
            first.close()
            second.close()
        }
    }

    @Test
    fun switchingCommitsTheCompositionToTheOldSessionOnly() {
        val first = UniffiEditorSession()
        val second = UniffiEditorSession()
        try {
            withEditor(first, "") { view ->
                view.setComposingText("に", 1)
                assertTrue(view.isComposing())

                view.commitComposition()
                assertFalse(view.isComposing())
                assertEquals("に", first.text())

                view.rebindSession(second, documentId = 1L)

                // The rebind restarted the IME: new input goes to the new session.
                view.commitText("x", 1)
                assertEquals("x", second.text())
                assertEquals("に", first.text())
            }
        } finally {
            first.close()
            second.close()
        }
    }

    @Test
    fun discardingACompositionNeverReachesTheNewSession() {
        val first = UniffiEditorSession()
        val second = UniffiEditorSession()
        try {
            withEditor(first, "") { view ->
                view.setComposingText("漢", 1)
                assertTrue(view.isComposing())

                view.abandonComposition()
                assertFalse(view.isComposing())
                view.rebindSession(second, documentId = 1L)

                assertEquals("", second.text())
                assertFalse(view.isComposing())
            }
        } finally {
            first.close()
            second.close()
        }
    }

    private fun withEditor(
        session: EditorSessionApi,
        text: String,
        block: (EditorView) -> Unit,
    ) {
        val scenario = ActivityScenario.launch(ComponentActivity::class.java)
        try {
            scenario.onActivity { activity ->
                session.open(text.encodeToByteArray())
                val view = EditorView(activity, session, colors())
                activity.setContentView(view)
                view.layout(0, 0, VIEW_WIDTH, VIEW_HEIGHT)
                view.refreshViewport()
                block(view)
            }
        } finally {
            scenario.close()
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

    private companion object {
        const val VIEW_WIDTH = 480
        const val VIEW_HEIGHT = 800
        const val SCROLLED_PIXELS = 480f
        val LONG_DOCUMENT = (0 until 500).joinToString("\n") { "line $it" }
    }
}
