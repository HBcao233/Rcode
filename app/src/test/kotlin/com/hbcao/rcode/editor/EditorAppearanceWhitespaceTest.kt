package com.hbcao.rcode.editor

import android.content.ContextWrapper
import android.util.DisplayMetrics
import com.hbcao.rcode.state.EditorViewSettings
import com.hbcao.rcode.ui.theme.DarkEditorColors
import com.hbcao.rcode.ui.theme.LightEditorColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Toggling whitespace marks and switching palettes are painting-only operations.
 */
class EditorAppearanceWhitespaceTest {
    @Test
    fun `show whitespace repaints without touching the layout cache`() {
        val fixture = Fixture()
        val cache = fixture.layout.layoutCache
        val rows = fixture.layout.laidOutRows
        val size = cache.size
        val invalidatesBefore = fixture.host.invalidateCalls

        fixture.appearance.setShowWhitespace(false)

        assertFalse(fixture.layout.showWhitespace)
        assertSame(cache, fixture.layout.layoutCache)
        assertSame(rows, fixture.layout.laidOutRows)
        assertEquals(size, cache.size)
        assertTrue(fixture.host.invalidateCalls > invalidatesBefore)

        val invalidatesAfter = fixture.host.invalidateCalls
        fixture.appearance.setShowWhitespace(false)
        assertEquals(invalidatesAfter, fixture.host.invalidateCalls)

        fixture.appearance.setShowWhitespace(true)
        assertTrue(fixture.layout.showWhitespace)
        assertSame(cache, fixture.layout.layoutCache)
    }

    @Test
    fun `applySettings only repaints when only showWhitespace changes`() {
        val fixture = Fixture()
        val cache = fixture.layout.layoutCache
        val rows = fixture.layout.laidOutRows

        fixture.appearance.applySettings(EditorViewSettings(showWhitespace = false))

        assertFalse(fixture.layout.showWhitespace)
        assertSame(cache, fixture.layout.layoutCache)
        assertSame(rows, fixture.layout.laidOutRows)

        fixture.appearance.applySettings(EditorViewSettings(showWhitespace = true))

        assertTrue(fixture.layout.showWhitespace)
        assertSame(cache, fixture.layout.layoutCache)
        assertSame(rows, fixture.layout.laidOutRows)
    }

    @Test
    fun `palette changes recolour markers without rebuilding rows`() {
        val fixture = Fixture()
        val cache = fixture.layout.layoutCache
        val rows = fixture.layout.laidOutRows

        fixture.appearance.setColors(DarkEditorColors)

        // Platform Paint colours are stubs on the JVM; the palette holder is plain state.
        assertEquals(DarkEditorColors, fixture.paint.colors)
        assertSame(cache, fixture.layout.layoutCache)
        assertSame(rows, fixture.layout.laidOutRows)
    }

    private class Fixture(
        text: String = "a b\nc\td",
    ) {
        val session = FakeEditorSession(text)
        val host = FakeEditorViewHost(session)
        val paint =
            EditorPaintState(
                DisplayMetrics().apply { density = 2f },
                LightEditorColors,
            ).apply {
                lineHeight = 20f
                lineNumbersVisible = true
                gutterDigitWidth = 7f
            }
        val layout = EditorLayoutState(paint)
        val selection = EditorSelectionInteractionState()
        val controller =
            EditorLayoutController(
                host = host,
                paint = paint,
                layout = layout,
                documentId = { 1L },
                clampScrollOffsets = {},
                onCaretGeometryChanged = {},
            )
        val scroll =
            EditorScrollController(
                host = host,
                paint = paint,
                layout = layout,
                pointer = EditorPointerState(ContextWrapper(null)),
                geometry = controller,
                hideSelectionMenuForScroll = {},
                showPendingSelectionMenu = {},
            )
        val appearance =
            EditorAppearance(
                host = host,
                paint = paint,
                layout = layout,
                selection = selection,
                geometry = controller,
                scroll = scroll,
            )

        init {
            controller.loadViewport(rows = 2, anchorRow = 0)
        }
    }
}
