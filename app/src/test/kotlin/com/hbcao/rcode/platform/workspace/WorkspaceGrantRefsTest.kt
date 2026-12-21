package com.hbcao.rcode.platform.workspace

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Prefix reference counting, last-reference release and the four-grant cap. */
class WorkspaceGrantRefsTest {
    private val t1 = tree("T1")
    private val t2 = tree("T2")
    private val t3 = tree("T3")
    private val t4 = tree("T4")
    private val t5 = tree("T5")

    @Test
    fun switchKeepsTheOldGrantWhileATabStillReferencesIt() {
        val refs = WorkspaceGrantRefs()

        refs.switchTo(t1, 1L, listOf(doc(t1, "a")))
        val released = refs.switchTo(t2, 2L, listOf(doc(t1, "a"), doc(t2, "b")))

        assertTrue(released.isEmpty())
        assertTrue(refs.isTracked(t1))
        assertTrue(refs.isTracked(t2))
        assertEquals(t2, refs.activeKey())
        assertEquals(1, refs.referenceCount(t1))
    }

    @Test
    fun theLastReferenceClosingReleasesTheOldGrant() {
        val refs = WorkspaceGrantRefs()
        refs.switchTo(t1, 1L, listOf(doc(t1, "a")))
        refs.switchTo(t2, 2L, listOf(doc(t1, "a"), doc(t2, "b")))

        val released = refs.syncReferences(listOf(doc(t2, "b")))

        assertEquals(listOf(t1), released)
        assertFalse(refs.isTracked(t1))
        assertTrue(refs.isTracked(t2))
    }

    @Test
    fun switchingWithNoOpenTabReleasesTheOldGrantImmediately() {
        val refs = WorkspaceGrantRefs()
        refs.switchTo(t1, 1L, emptyList())

        val released = refs.switchTo(t2, 2L, emptyList())

        assertEquals(listOf(t1), released)
        assertFalse(refs.isTracked(t1))
        assertEquals(listOf(t2), refs.trackedKeys())
    }

    @Test
    fun theLongestMatchingTreeOwnsANestedDocument() {
        val outer = WorkspaceKey("content://p/tree/out")
        val inner = WorkspaceKey("content://p/tree/out/inner")
        val refs = WorkspaceGrantRefs()
        refs.switchTo(outer, 1L, listOf(doc(outer, "a")))
        refs.switchTo(inner, 2L, listOf(doc(outer, "a"), doc(inner, "b")))

        assertEquals(1, refs.referenceCount(outer))
        assertEquals(1, refs.referenceCount(inner))

        val released = refs.syncReferences(listOf(doc(inner, "b")))

        assertEquals(listOf(outer), released)
        assertTrue(refs.isTracked(inner))
    }

    @Test
    fun theCapReleasesOnlyTheOldestUnreferencedGrant() {
        val refs = WorkspaceGrantRefs()
        refs.switchTo(t1, 1L, listOf(doc(t1, "1")))
        refs.switchTo(t2, 2L, listOf(doc(t1, "1"), doc(t2, "2")))
        refs.switchTo(t3, 3L, listOf(doc(t1, "1"), doc(t2, "2"), doc(t3, "3")))
        refs.switchTo(t4, 4L, listOf(doc(t1, "1"), doc(t2, "2"), doc(t3, "3"), doc(t4, "4")))
        assertEquals(4, refs.trackedKeys().size)

        // T1 loses its last reference while T2-T4 stay referenced: only T1 is released.
        val released =
            refs.switchTo(
                t5,
                5L,
                listOf(doc(t2, "2"), doc(t3, "3"), doc(t4, "4"), doc(t5, "5")),
            )

        assertEquals(listOf(t1), released)
        assertEquals(4, refs.trackedKeys().size)
        assertTrue(refs.isTracked(t2))
        assertTrue(refs.isTracked(t3))
        assertTrue(refs.isTracked(t4))
        assertTrue(refs.isTracked(t5))
    }

    @Test
    fun referencedGrantsAreNeverReleasedEvenAboveTheCap() {
        val logs = mutableListOf<String>()
        val refs = WorkspaceGrantRefs(logger = { message, _ -> logs += message })
        val docs =
            listOf(
                doc(t1, "1"),
                doc(t2, "2"),
                doc(t3, "3"),
                doc(t4, "4"),
                doc(t5, "5"),
            )
        refs.switchTo(t1, 1L, docs)
        refs.switchTo(t2, 2L, docs)
        refs.switchTo(t3, 3L, docs)
        refs.switchTo(t4, 4L, docs)

        val released = refs.switchTo(t5, 5L, docs)

        assertTrue(released.isEmpty())
        assertEquals(5, refs.trackedKeys().size)
        assertTrue(logs.any { it.contains("all referenced") })
    }

    @Test
    fun restoredOldTabsAreAdoptedAndReleasedWhenTheirLastTabCloses() {
        val refs = WorkspaceGrantRefs()
        refs.addActive(t2, 2L)
        val documents = listOf(doc(t1, "a"), doc(t2, "b"))

        assertTrue(refs.syncReferences(documents).isEmpty())
        assertTrue(refs.isTracked(t1))
        assertEquals(1, refs.referenceCount(t1))

        val released = refs.syncReferences(listOf(doc(t2, "b")))

        assertEquals(listOf(t1), released)
        assertFalse(refs.isTracked(t1))
        assertTrue(refs.isTracked(t2))
    }

    @Test
    fun switchToSeedsAnUntrackedReferencedOldTree() {
        val refs = WorkspaceGrantRefs()
        val released = refs.switchTo(t2, 2L, listOf(doc(t1, "a"), doc(t2, "b")))

        assertTrue(released.isEmpty())
        assertTrue(refs.isTracked(t1))
        assertEquals(1, refs.referenceCount(t1))
        assertEquals(1, refs.referenceCount(t2))
    }

    @Test
    fun switchingToTheActiveWorkspaceIsANoOpForGrants() {
        val refs = WorkspaceGrantRefs()
        refs.switchTo(t1, 1L, listOf(doc(t1, "1")))

        val released = refs.switchTo(t1, 2L, listOf(doc(t1, "1")))

        assertTrue(released.isEmpty())
        assertEquals(listOf(t1), refs.trackedKeys())
    }

    private fun tree(id: String): WorkspaceKey = WorkspaceKey("content://p/tree/primary%3A$id")

    private fun doc(
        tree: WorkspaceKey,
        id: String,
    ): String = "${tree.treeUri}/document/$id"
}
