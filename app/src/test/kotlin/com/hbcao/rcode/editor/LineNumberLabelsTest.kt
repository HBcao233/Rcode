package com.hbcao.rcode.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** T-0021 U10: the line-number strings are cached by first line, rows, version and size. */
class LineNumberLabelsTest {
    private val labels = LineNumberLabels()

    @Test
    fun `labels are one based and cover the requested range`() {
        assertTrue(labels.refresh(firstLine = 0, count = 3, version = 1, textSizePx = 40f, totalLines = 10))

        assertEquals(3, labels.size)
        assertEquals("1", labels.labelAt(0))
        assertEquals("2", labels.labelAt(1))
        assertEquals("3", labels.labelAt(2))
        assertNull(labels.labelAt(3))
        assertNull(labels.labelAt(-1))
    }

    @Test
    fun `the same key does not rebuild`() {
        labels.refresh(firstLine = 0, count = 3, version = 1, textSizePx = 40f, totalLines = 10)

        val rebuilt = labels.refresh(firstLine = 0, count = 3, version = 1, textSizePx = 40f, totalLines = 10)

        assertFalse(rebuilt)
        assertFalse(labels.regenerated)
        assertEquals("3", labels.labelAt(2))
    }

    @Test
    fun `a scrolled first line rebuilds`() {
        labels.refresh(firstLine = 0, count = 3, version = 1, textSizePx = 40f, totalLines = 10)

        assertTrue(labels.refresh(firstLine = 2, count = 3, version = 1, textSizePx = 40f, totalLines = 10))
        assertEquals("3", labels.labelAt(2))
        assertEquals("5", labels.labelAt(4))
        assertNull("rows before the new range are dropped", labels.labelAt(0))
    }

    @Test
    fun `a different row count rebuilds`() {
        labels.refresh(firstLine = 0, count = 3, version = 1, textSizePx = 40f, totalLines = 10)

        assertTrue(labels.refresh(firstLine = 0, count = 4, version = 1, textSizePx = 40f, totalLines = 10))
        assertEquals(4, labels.size)
    }

    @Test
    fun `a new document version rebuilds`() {
        labels.refresh(firstLine = 0, count = 3, version = 1, textSizePx = 40f, totalLines = 10)

        assertTrue(labels.refresh(firstLine = 0, count = 3, version = 2, textSizePx = 40f, totalLines = 10))
    }

    @Test
    fun `a new text size rebuilds`() {
        labels.refresh(firstLine = 0, count = 3, version = 1, textSizePx = 40f, totalLines = 10)

        assertTrue(labels.refresh(firstLine = 0, count = 3, version = 1, textSizePx = 60f, totalLines = 10))
    }

    @Test
    fun `labels past the last line are not generated`() {
        labels.refresh(firstLine = 8, count = 5, version = 1, textSizePx = 40f, totalLines = 10)

        assertEquals(2, labels.size)
        assertEquals("9", labels.labelAt(8))
        assertEquals("10", labels.labelAt(9))
        assertNull(labels.labelAt(10))
    }

    @Test
    fun `an empty document generates nothing`() {
        labels.refresh(firstLine = 0, count = 4, version = 1, textSizePx = 40f, totalLines = 0)

        assertEquals(0, labels.size)
        assertNull(labels.labelAt(0))
    }

    @Test
    fun `clear drops the cached range`() {
        labels.refresh(firstLine = 0, count = 3, version = 1, textSizePx = 40f, totalLines = 10)

        labels.clear()

        assertEquals(0, labels.size)
        assertNull(labels.labelAt(0))
        assertTrue(labels.refresh(firstLine = 0, count = 3, version = 1, textSizePx = 40f, totalLines = 10))
    }
}
