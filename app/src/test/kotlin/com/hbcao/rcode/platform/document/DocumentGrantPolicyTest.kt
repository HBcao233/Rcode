package com.hbcao.rcode.platform.document

import com.hbcao.rcode.platform.workspace.WorkspaceKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** `DocumentIo` grant-source rules exercised with a fake `UriGrantApi`. */
class DocumentGrantPolicyTest {
    private val treeKey = WorkspaceKey(TREE)
    private val treeDoc = DocumentKey("$TREE/document/primary%3AProject%2Fa.txt")
    private val single = DocumentKey("content://p/document/primary%3Anotes.txt")

    @Test
    fun singleFileOpenPersistsItsOwnGrant() {
        val api = FakeGrantApi(granted = setOf(GRANT_READ or GRANT_WRITE))
        val policy = DocumentGrantPolicy(api)

        assertTrue(policy.canWriteFor(single, GrantSource.SingleFile))
        assertEquals(listOf(single.uri to (GRANT_READ or GRANT_WRITE)), api.takes)
        assertTrue(policy.holdsReadGrant(single))
    }

    @Test
    fun singleFileReadOnlyProviderFallsBack() {
        val api = FakeGrantApi(granted = setOf(GRANT_READ))
        val policy = DocumentGrantPolicy(api)

        assertFalse(policy.canWriteFor(single, GrantSource.SingleFile))
        assertEquals(
            listOf(single.uri to (GRANT_READ or GRANT_WRITE), single.uri to GRANT_READ),
            api.takes,
        )
    }

    @Test
    fun treeDocumentNeverTakesOrReleasesASingleDocumentGrant() {
        val api =
            FakeGrantApi(
                preloaded = listOf(HeldGrant(TREE, read = true, write = true)),
            )
        val policy = DocumentGrantPolicy(api)

        assertTrue(policy.canWriteFor(treeDoc, GrantSource.Tree(treeKey)))
        assertTrue(api.takes.isEmpty())

        policy.release(treeDoc)

        assertTrue(api.releases.isEmpty())
        assertTrue(api.persisted.any { it.uri == TREE })
        assertTrue(policy.holdsReadGrant(treeDoc))
    }

    @Test
    fun unverifiableTreeGrantIsReadableButNotWritable() {
        val api = FakeGrantApi(listed = false)
        val policy = DocumentGrantPolicy(api)

        assertFalse(policy.canWriteFor(treeDoc, GrantSource.Tree(treeKey)))
        assertTrue(policy.holdsReadGrant(treeDoc))
        assertTrue(api.takes.isEmpty())
    }

    @Test
    fun readOnlyTreeGrantMakesTreeDocumentsReadOnly() {
        val api = FakeGrantApi(preloaded = listOf(HeldGrant(TREE, read = true, write = false)))
        val policy = DocumentGrantPolicy(api)

        assertFalse(policy.canWriteFor(treeDoc, GrantSource.Tree(treeKey)))
        assertTrue(policy.holdsReadGrant(treeDoc))
        assertTrue(api.takes.isEmpty())
    }

    @Test
    fun missingTreeGrantReportsPermissionDeniedAndNoReadGrant() {
        val api = FakeGrantApi()
        val policy = DocumentGrantPolicy(api)

        try {
            policy.canWriteFor(treeDoc, GrantSource.Tree(treeKey))
            fail("expected PermissionDenied")
        } catch (e: DocumentReadException.PermissionDenied) {
            assertTrue(e.message.orEmpty().contains(TREE))
        }
        assertFalse(policy.holdsReadGrant(treeDoc))
        assertTrue(api.takes.isEmpty())
        assertTrue(api.releases.isEmpty())
    }

    @Test
    fun probeReadAccessFollowsTheGrantSourceWithoutTakingGrants() {
        val api =
            FakeGrantApi(
                preloaded = listOf(HeldGrant(TREE, read = true, write = false)),
            )
        val policy = DocumentGrantPolicy(api)

        assertTrue(policy.hasReadAccess(GrantSource.Tree(treeKey)))
        assertTrue(policy.hasReadAccess(GrantSource.SingleFile))
        assertFalse(
            DocumentGrantPolicy(FakeGrantApi()).hasReadAccess(GrantSource.Tree(treeKey)),
        )
        assertTrue(api.takes.isEmpty())
        assertTrue(api.releases.isEmpty())
    }

    @Test
    fun singleFileReleaseUsesTheExactListedFlags() {
        val api =
            FakeGrantApi(
                preloaded = listOf(HeldGrant(single.uri, read = true, write = false)),
            )
        val policy = DocumentGrantPolicy(api)

        policy.release(single)

        assertEquals(listOf(single.uri to GRANT_READ), api.releases)
        assertTrue(api.persisted.isEmpty())
    }

    private class FakeGrantApi(
        private val granted: Set<Int> = emptySet(),
        private val listed: Boolean = true,
        preloaded: List<HeldGrant> = emptyList(),
    ) : UriGrantApi {
        val takes = mutableListOf<Pair<String, Int>>()
        val releases = mutableListOf<Pair<String, Int>>()
        val persisted = preloaded.toMutableList()

        override fun take(
            uri: String,
            flags: Int,
        ) {
            takes += uri to flags
            if (flags !in granted) throw SecurityException("no persistable grant for $flags")
            persisted +=
                HeldGrant(
                    uri = uri,
                    read = flags and GRANT_READ != 0,
                    write = flags and GRANT_WRITE != 0,
                )
        }

        override fun release(
            uri: String,
            flags: Int,
        ) {
            releases += uri to flags
            val entry = persisted.firstOrNull { it.uri == uri } ?: throw SecurityException("no grant")
            val held = (if (entry.read) GRANT_READ else 0) or (if (entry.write) GRANT_WRITE else 0)
            if (flags != held) throw SecurityException("wrong flags")
            persisted.remove(entry)
        }

        override fun held(): List<HeldGrant>? = if (listed) persisted.toList() else null
    }

    private companion object {
        const val TREE = "content://p/tree/primary%3AProject"
    }
}
