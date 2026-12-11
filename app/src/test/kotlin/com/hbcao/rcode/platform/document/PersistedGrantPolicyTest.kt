package com.hbcao.rcode.platform.document

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T-0070: the fallback chain, the verification against `persistedUriPermissions`, and the
 * exact flags a release hands to the platform, all without a device.
 */
class PersistedGrantPolicyTest {
    @Test
    fun aReadWriteGrantIsTakenInOneAttempt() {
        val api = FakeGrantApi(granted = setOf(GRANT_READ or GRANT_WRITE))

        val grant = PersistedGrantPolicy.take(api, URI)

        assertEquals(PersistedGrant.READ_WRITE, grant)
        assertTrue(grant.canWrite)
        assertEquals(listOf(URI to (GRANT_READ or GRANT_WRITE)), api.takes)
    }

    @Test
    fun aReadOnlyProviderFallsBackAndReportsReadOnly() {
        // ACTION_OPEN_DOCUMENT may grant read only; asking for both persists nothing.
        val api = FakeGrantApi(granted = setOf(GRANT_READ))

        val grant = PersistedGrantPolicy.take(api, URI)

        assertEquals(PersistedGrant.READ_ONLY, grant)
        assertFalse(grant.canWrite)
        assertEquals(listOf(URI to (GRANT_READ or GRANT_WRITE), URI to GRANT_READ), api.takes)
    }

    @Test
    fun aWriteOnlyProviderPersistsNothing() {
        // Saving in place needs read as well (T-0010 reads the backup), so a write-only
        // grant is never requested: persisting it would only take a slot in urigrants.xml.
        val api = FakeGrantApi(granted = setOf(GRANT_WRITE))

        val grant = PersistedGrantPolicy.take(api, URI)

        assertEquals(PersistedGrant.NONE, grant)
        assertFalse(grant.canWrite)
        assertEquals(listOf(URI to (GRANT_READ or GRANT_WRITE), URI to GRANT_READ), api.takes)
    }

    @Test
    fun aProviderWithoutPersistableGrantsLeavesOnlyATransientGrant() {
        val api = FakeGrantApi(granted = emptySet())

        val grant = PersistedGrantPolicy.take(api, URI)

        assertEquals(PersistedGrant.NONE, grant)
        assertEquals(2, api.takes.size)
    }

    @Test
    fun aTakeThatIsNotListedIsNotTrusted() {
        // The platform accepted the call but kept no persistent grant: asking again cannot
        // help, and treating it as read/write is exactly the bug of T-0070.
        val api = FakeGrantApi(granted = setOf(GRANT_READ or GRANT_WRITE), storeGrants = false)

        val grant = PersistedGrantPolicy.take(api, URI)

        assertEquals(PersistedGrant.NONE, grant)
        assertEquals(1, api.takes.size)
    }

    @Test
    fun anUnverifiableResolverTrustsTheTake() {
        // Best effort, like the T-0069 grant check: a ROM that refuses the query must not
        // turn a writable document into a read-only one.
        val api = FakeGrantApi(granted = setOf(GRANT_READ or GRANT_WRITE), listed = false)

        val grant = PersistedGrantPolicy.take(api, URI)

        assertEquals(PersistedGrant.READ_WRITE, grant)
        assertEquals(1, api.takes.size)
    }

    @Test
    fun aReleaseAsksThePlatformForTheExactFlagsItListed() {
        // Releasing a flag set that is not held throws, so a read-only grant must not be
        // released as read+write: one call with exactly what the snapshot lists.
        assertEquals(
            listOf(GRANT_READ or GRANT_WRITE),
            PersistedGrantPolicy.releaseFlags(listOf(HeldGrant(URI, read = true, write = true)), URI),
        )
        assertEquals(
            listOf(GRANT_READ),
            PersistedGrantPolicy.releaseFlags(listOf(HeldGrant(URI, read = true, write = false)), URI),
        )
    }

    @Test
    fun aUriWithoutAListedGrantNeedsNoRelease() {
        // Closing a tab this app never persisted (a `file://` open, a lost grant) must not
        // produce one throwing platform call per attempt.
        assertEquals(emptyList<Int>(), PersistedGrantPolicy.releaseFlags(emptyList(), URI))
        assertEquals(
            emptyList<Int>(),
            PersistedGrantPolicy.releaseFlags(listOf(HeldGrant("content://test/other", read = true, write = true)), URI),
        )
    }

    @Test
    fun anUnverifiableSnapshotFallsBackToTheAttemptChain() {
        assertEquals(PersistedGrantPolicy.ATTEMPTS, PersistedGrantPolicy.releaseFlags(null, URI))
    }

    /** [UriGrantApi] fake that records the attempts and models the platform's grants. */
    private class FakeGrantApi(
        private val granted: Set<Int>,
        private val listed: Boolean = true,
        private val storeGrants: Boolean = true,
    ) : UriGrantApi {
        val takes = mutableListOf<Pair<String, Int>>()
        private val persisted = mutableListOf<HeldGrant>()

        override fun take(
            uri: String,
            flags: Int,
        ) {
            takes += uri to flags
            // Atomic failure: a flag set the picker did not grant persists nothing.
            if (flags !in granted) throw SecurityException("no persistable grant for $flags")
            if (!storeGrants) return
            persisted +=
                HeldGrant(
                    uri = uri,
                    read = flags and GRANT_READ != 0,
                    write = flags and GRANT_WRITE != 0,
                )
        }

        override fun held(): List<HeldGrant>? = if (listed) persisted.toList() else null
    }

    private companion object {
        const val URI = "content://com.android.externalstorage.documents/document/primary%3Anotes.txt"
    }
}
