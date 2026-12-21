package com.hbcao.rcode.platform.workspace

import com.hbcao.rcode.platform.document.GRANT_READ
import com.hbcao.rcode.platform.document.GRANT_WRITE
import com.hbcao.rcode.platform.document.HeldGrant
import com.hbcao.rcode.platform.document.UriGrantApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Tree grant fallback, verification and exact-flag release without a device. */
class TreePermissionsTest {
    private val key = WorkspaceKey(TREE)

    @Test
    fun readWriteGrantIsTakenInOneAttemptAndReportedWritable() {
        val api = FakeGrantApi(granted = setOf(GRANT_READ or GRANT_WRITE))

        val grant = TreePermissions(api).take(key)

        assertEquals(TreeGrant.READ_WRITE, grant)
        assertTrue(grant.canWrite)
        assertEquals(listOf(TREE to (GRANT_READ or GRANT_WRITE)), api.takes)
    }

    @Test
    fun readOnlyProviderFallsBackAndReportsReadOnly() {
        val api = FakeGrantApi(granted = setOf(GRANT_READ))

        val grant = TreePermissions(api).take(key)

        assertEquals(TreeGrant.READ_ONLY, grant)
        assertFalse(grant.canWrite)
        assertEquals(
            listOf(TREE to (GRANT_READ or GRANT_WRITE), TREE to GRANT_READ),
            api.takes,
        )
    }

    @Test
    fun providerWithoutPersistableGrantLeavesWorkspaceUnavailable() {
        val api = FakeGrantApi(granted = emptySet())

        assertEquals(TreeGrant.UNAVAILABLE, TreePermissions(api).take(key))
        assertEquals(2, api.takes.size)
    }

    @Test
    fun takeThatIsNotListedIsNotTrusted() {
        val api = FakeGrantApi(granted = setOf(GRANT_READ or GRANT_WRITE), storeGrants = false)

        assertEquals(TreeGrant.UNAVAILABLE, TreePermissions(api).take(key))
        assertEquals(1, api.takes.size)
    }

    @Test
    fun checkReportsVerifiedLevelsWithoutTaking() {
        val api =
            FakeGrantApi(
                preloaded =
                    listOf(
                        HeldGrant(TREE, read = true, write = true),
                    ),
            )

        val permissions = TreePermissions(api)

        assertEquals(TreeGrant.READ_WRITE, permissions.check(key))
        assertTrue(api.takes.isEmpty())

        val readOnly =
            FakeGrantApi(preloaded = listOf(HeldGrant(TREE, read = true, write = false)))
        assertEquals(TreeGrant.READ_ONLY, TreePermissions(readOnly).check(key))
        assertTrue(readOnly.takes.isEmpty())

        val missing = FakeGrantApi()
        assertEquals(TreeGrant.UNAVAILABLE, TreePermissions(missing).check(key))
        val writeOnly =
            FakeGrantApi(preloaded = listOf(HeldGrant(TREE, read = false, write = true)))
        assertEquals(TreeGrant.UNAVAILABLE, TreePermissions(writeOnly).check(key))
    }

    @Test
    fun unverifiableSnapshotDoesNotDowngradeTheWorkspace() {
        val api = FakeGrantApi(listed = false)

        assertNull(TreePermissions(api).check(key))
    }

    @Test
    fun releaseUsesTheExactFlagsListedByThePlatform() {
        val api =
            FakeGrantApi(
                preloaded = listOf(HeldGrant(TREE, read = true, write = true)),
            )

        TreePermissions(api).release(key)

        assertEquals(listOf(TREE to (GRANT_READ or GRANT_WRITE)), api.releases)
        assertTrue(api.persisted.isEmpty())

        val readOnlyApi =
            FakeGrantApi(preloaded = listOf(HeldGrant(TREE, read = true, write = false)))
        TreePermissions(readOnlyApi).release(key)
        assertEquals(listOf(TREE to GRANT_READ), readOnlyApi.releases)
    }

    @Test
    fun releasingAnUnlistedTreeIsANoOp() {
        val api = FakeGrantApi()

        TreePermissions(api).release(key)

        assertTrue(api.releases.isEmpty())
        assertEquals(emptyList<Pair<String, Int>>(), api.takes)
    }

    private class FakeGrantApi(
        private val granted: Set<Int> = emptySet(),
        private val listed: Boolean = true,
        private val storeGrants: Boolean = true,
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
            if (!storeGrants) return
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
        const val TREE = "content://com.android.externalstorage.documents/tree/primary%3AProject"
    }
}
