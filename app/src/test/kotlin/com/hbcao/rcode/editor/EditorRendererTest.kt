package com.hbcao.rcode.editor

import android.util.DisplayMetrics
import com.hbcao.rcode.ui.theme.LightEditorColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Test

/**
 * JVM tests for the renderer's span-application path (T-0077, T-0085 Q-T85-6).
 *
 * `draw` stays with the instrumented tests (a stub `Canvas` has no font metrics and
 * would assert nothing), but the asynchronous highlight pass is pure state: version
 * gating, the single `viewport` refresh and the per-row run rebuild all run on the JVM
 * against the fake host.
 */
class EditorRendererTest {
    @Test
    fun zeroVersionIsIgnored() {
        val fixture = Fixture()
        val calls = fixture.session.viewportCalls.size

        fixture.renderer.applyHighlightedVersion(0)

        assertEquals(calls, fixture.session.viewportCalls.size)
        assertEquals(0, fixture.host.invalidateCalls)
    }

    @Test
    fun theAppliedVersionIsNotRefetched() {
        val fixture = Fixture()
        fixture.layout.appliedHighlightVersion = 1
        val calls = fixture.session.viewportCalls.size

        fixture.renderer.applyHighlightedVersion(1)

        assertEquals(calls, fixture.session.viewportCalls.size)
        assertEquals(0, fixture.host.invalidateCalls)
    }

    @Test
    fun aVersionThatWasNeverLaidOutIsIgnored() {
        val fixture = Fixture()
        val calls = fixture.session.viewportCalls.size

        fixture.renderer.applyHighlightedVersion(7)

        assertEquals(calls, fixture.session.viewportCalls.size)
        assertEquals(0, fixture.host.invalidateCalls)
    }

    @Test
    fun appliesTheHighlightPassOfTheLoadedVersion() {
        val fixture = Fixture()
        fixture.session.viewportHighlightedVersion = 1
        fixture.session.viewportSpans =
            listOf(HighlightSpanState(startByte = 0, endByte = 3, kind = HighlightKind.Keyword))
        val snapshotBefore = fixture.layout.viewportSnapshot

        fixture.renderer.applyHighlightedVersion(1)

        assertEquals(1L, fixture.layout.appliedHighlightVersion)
        assertEquals(1, fixture.host.invalidateCalls)
        assertNotSame(snapshotBefore, fixture.layout.viewportSnapshot)
        assertEquals(RENDER_TEXT.lines().size, fixture.layout.laidOutSlices.size)
        // Row 0 covers bytes 0..3, so it gets the keyword run; row 1 is outside the span.
        assertEquals(listOf(HighlightRun(0, 3, HighlightKind.Keyword)), fixture.layout.laidOutRows[0].runs)
        assertEquals(listOf(HighlightRun(0, 3, null)), fixture.layout.laidOutRows[1].runs)
    }

    @Test
    fun ignoresARefreshWhoseDocumentVersionMoved() {
        val fixture = Fixture()
        fixture.layout.laidOutVersion = 2
        fixture.session.viewportHighlightedVersion = 2
        val appliedBefore = fixture.layout.appliedHighlightVersion
        val snapshotBefore = fixture.layout.viewportSnapshot
        val calls = fixture.session.viewportCalls.size

        fixture.renderer.applyHighlightedVersion(2)

        assertEquals(calls + 1, fixture.session.viewportCalls.size)
        assertEquals(appliedBefore, fixture.layout.appliedHighlightVersion)
        assertSame(snapshotBefore, fixture.layout.viewportSnapshot)
        assertEquals(0, fixture.host.invalidateCalls)
    }

    @Test
    fun ignoresARefreshWhoseHighlightedVersionMoved() {
        val fixture = Fixture()
        fixture.session.viewportHighlightedVersion = 4
        val appliedBefore = fixture.layout.appliedHighlightVersion
        val snapshotBefore = fixture.layout.viewportSnapshot

        fixture.renderer.applyHighlightedVersion(1)

        assertEquals(appliedBefore, fixture.layout.appliedHighlightVersion)
        assertSame(snapshotBefore, fixture.layout.viewportSnapshot)
        assertEquals(0, fixture.host.invalidateCalls)
    }

    /**
     * Renderer over a three-line document whose first six rows were loaded by the
     * layout controller. Loading leaves `laidOutVersion = 1` and
     * `appliedHighlightVersion = 0`, which is the state a real pending pass arrives in.
     */
    private class Fixture(
        text: String = RENDER_TEXT,
    ) {
        val session = FakeEditorSession(text)
        val host = FakeEditorViewHost(session)
        val paint =
            EditorPaintState(DisplayMetrics().apply { density = 2f }, LightEditorColors).apply {
                this.lineHeight = 20f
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
        val renderer =
            EditorRenderer(
                host = host,
                paint = paint,
                layout = layout,
                selection = selection,
                geometry = controller,
                verticalThumb = { null },
                horizontalThumb = { null },
            )

        init {
            controller.loadViewport(rows = 2, anchorRow = 0)
        }
    }
}

private const val RENDER_TEXT = "abc\ndef\nghi"
