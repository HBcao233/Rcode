package com.hbcao.rcode.platform.workspace

import com.hbcao.rcode.platform.document.DocumentKey
import com.hbcao.rcode.platform.document.GrantSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Tree/document URI distinction and prefix matching, pure JVM. */
class WorkspaceModelTest {
    private val tree = WorkspaceKey("content://p/tree/primary%3AProject")

    @Test
    fun documentInsideTreeMatchesTheTreePrefix() {
        assertTrue(tree.containsDocument("content://p/tree/primary%3AProject/document/1"))
        assertTrue(tree.containsDocument("content://p/tree/primary%3AProject/document/1/child"))
        assertTrue(tree.containsDocument(tree.treeUri))
    }

    @Test
    fun prefixMatchRejectsSiblingTreesAndSingleFiles() {
        assertFalse(tree.containsDocument("content://p/tree/primary%3AProject2/document/1"))
        assertFalse(tree.containsDocument("content://p/document/primary%3AProject"))
        assertFalse(WorkspaceKey("").containsDocument("content://p/document/1"))
    }

    @Test
    fun treeKeyOfExtractsTheRootUriFromATreeDocument() {
        val doc = DocumentKey("content://p/tree/primary%3AProject/document/primary%3AProject%2Fa.txt")

        assertEquals(tree, treeKeyOf(doc))
        assertNull(treeKeyOf(DocumentKey("content://p/document/primary%3Aa.txt")))
        assertNull(treeKeyOf(DocumentKey("content://p/tree/primary%3AProject")))
        assertNull(treeKeyOf(DocumentKey("content://p/tree//document/1")))
    }

    @Test
    fun grantSourceFollowsTheDocumentUriKind() {
        assertEquals(GrantSource.SingleFile, grantSourceFor(DocumentKey("content://p/document/a.txt")))
        assertEquals(
            GrantSource.Tree(tree),
            grantSourceFor(DocumentKey("content://p/tree/primary%3AProject/document/1")),
        )
    }
}
