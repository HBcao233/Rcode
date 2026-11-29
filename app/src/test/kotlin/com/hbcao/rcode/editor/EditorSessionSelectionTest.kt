package com.hbcao.rcode.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for the selection contract of [FakeEditorSession] (T-0031).
 *
 * The fake mirrors the Rust session documented in T-0016 (UTF-8 byte offsets,
 * normalized endpoints, no version bump on selection changes). These tests pin the
 * contract the editor UI and the IME path rely on.
 */
class EditorSessionSelectionTest {
    @Test
    fun `selectWordAt selects an identifier`() {
        val session = FakeEditorSession("foo_bar baz")
        val selection = session.selectWordAt(byteOffset = 2)

        assertEquals(0, selection.startByte)
        assertEquals(7, selection.endByte)
        assertEquals(7, session.cursor().byteOffset)
        assertEquals("foo_bar", session.selectedText(Int.MAX_VALUE))
    }

    @Test
    fun `selectWordAt handles dollars and digits`() {
        val dollars = FakeEditorSession("\$var = 123")
        assertEquals(
            EditorSelectionState(0, 4),
            dollars.selectWordAt(byteOffset = 1),
        )

        val digits = FakeEditorSession("\$var = 123")
        assertEquals(
            EditorSelectionState(7, 10),
            digits.selectWordAt(byteOffset = 8),
        )
    }

    @Test
    fun `selectWordAt treats a CJK run as one word`() {
        val session = FakeEditorSession("中文连续汉字")

        val selection = session.selectWordAt(byteOffset = 1)

        assertEquals(0, selection.startByte)
        assertEquals(18, selection.endByte)
    }

    @Test
    fun `selectWordAt leaves an emoji alone between letters`() {
        val session = FakeEditorSession("a\uD83D\uDE00b")

        val selection = session.selectWordAt(byteOffset = 1)

        assertEquals(1, selection.startByte)
        assertEquals(5, selection.endByte)
        assertEquals("\uD83D\uDE00", session.selectedText(64))
    }

    @Test
    fun `selectWordAt on whitespace collapses the selection onto the caret`() {
        val session = FakeEditorSession("ab cd")

        val selection = session.selectWordAt(byteOffset = 2)

        assertTrue(selection.isEmpty)
        assertEquals(2, session.cursor().byteOffset)
    }

    @Test
    fun `selectWordAt never crosses a line break`() {
        val session = FakeEditorSession("abc\ndef")

        val selection = session.selectWordAt(byteOffset = 5)

        assertEquals(4, selection.startByte)
        assertEquals(7, selection.endByte)
    }

    @Test
    fun `setSelection normalizes the endpoints and keeps the focus as caret`() {
        val session = FakeEditorSession("abcdef")

        val selection = session.setSelection(anchorByte = 4, focusByte = 1)

        assertEquals(1, selection.startByte)
        assertEquals(4, selection.endByte)
        assertEquals(1, session.cursor().byteOffset)
        assertEquals("bcd", session.selectedText(64))
    }

    @Test
    fun `setSelection clamps and snaps to a character boundary`() {
        val session = FakeEditorSession("a\uD83D\uDE00b")

        val selection = session.setSelection(anchorByte = 999, focusByte = 2)

        // Byte 2 is inside the surrogate pair: floor to byte 1.
        assertEquals(1, selection.startByte)
        assertEquals(6, selection.endByte)
    }

    @Test
    fun `changing the selection does not change the version`() {
        val session = FakeEditorSession("abcdef")
        val version = session.version()

        session.selectWordAt(0)
        session.setSelection(1, 4)

        assertEquals(version, session.version())
    }

    @Test
    fun `inserting text replaces the selection in one version bump`() {
        val session = FakeEditorSession("hello world")
        session.setSelection(anchorByte = 6, focusByte = 11)
        val version = session.version()

        session.insertText("there")

        assertEquals("hello there", session.text())
        assertEquals(version + 1, session.version())
        assertTrue(session.selection().isEmpty)
        assertEquals("hello there".length, session.cursor().byteOffset)
    }

    @Test
    fun `deleteBackward deletes the selection instead of one character`() {
        val session = FakeEditorSession("hello world")
        session.setSelection(anchorByte = 6, focusByte = 11)

        session.deleteBackward()

        assertEquals("hello ", session.text())
        assertTrue(session.selection().isEmpty)
    }

    @Test
    fun `moving the caret collapses the selection`() {
        val session = FakeEditorSession("hello world")
        session.setSelection(anchorByte = 0, focusByte = 5)

        session.moveCursor(8)

        assertTrue(session.selection().isEmpty)
        assertEquals(8, session.cursor().byteOffset)
    }

    @Test
    fun `selectedText truncates on a character boundary`() {
        val session = FakeEditorSession("a中b")
        session.setSelection(anchorByte = 0, focusByte = 5)

        // Bytes: a = 1, 中 = 3, b = 1. A 2-byte limit cannot include all of 中.
        assertEquals("a", session.selectedText(2))
        assertEquals("a中", session.selectedText(4))
        assertEquals("a中b", session.selectedText(5))
        assertEquals("", session.selectedText(0))
    }

    @Test
    fun `empty selection returns no selected text`() {
        val session = FakeEditorSession("abc")
        session.setSelection(anchorByte = 2, focusByte = 2)

        assertEquals("", session.selectedText(16))
        assertTrue(session.selection().isEmpty)
    }

    @Test
    fun `viewport carries the selection`() {
        val session = FakeEditorSession("one\ntwo")
        session.setSelection(anchorByte = 1, focusByte = 6)

        val snapshot = session.viewport(0, 10)

        assertEquals(1, snapshot.selection.startByte)
        assertEquals(6, snapshot.selection.endByte)
        assertEquals(6, snapshot.cursor.byteOffset)
    }
}
