package com.hbcao.rcode.platform.document

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T-0070: the fallback chain, the verification against `persistedUriPermissions`, and the
 * "release only what this call created" rule, all without a device.
 */
class PersistedGrantPolicyTest {
    @Test
    fun aReadWriteGrantIsTakenInOneAttempt() {
        val api = FakeGrantApi(granted = setOf(GRANT_READ or GRANT_WRITE))

        val grant = PersistedGrantPolicy.take(api, URI)

        assertEquals(PersistedGrant.READ_WRITE, grant)
        assertTrue(grant.canWrite)
        assertTrue(grant.persisted)
        assertEquals(listOf(URI to (GRANT_READ or GRANT_WRITE)), api.takes)
    }

    @Test
    fun aReadOnlyProviderFallsBackAndReportsReadOnly() {
        // ACTION_OPEN_DOCUMENT may grant read only; asking for both persists nothing.
        val api = FakeGrantApi(granted = setOf(GRANT_READ))

        val grant = PersistedGrantPolicy.take(api, URI)

        assertEquals(PersistedGrant.READ_ONLY, grant)
        assertFalse(grant.canWrite)
        assertTrue(grant.persisted)
        assertEquals(listOf(URI to (GRANT_READ or GRANT_WRITE), URI to GRANT_READ), api.takes)
    }

    @Test
    fun aWriteOnlyGrantIsNotEnoughToSaveInPlace() {
        // Saving in place needs read as well (T-0010 reads the backup), so the take is
        // persisted but reported as unusable.
        val api = FakeGrantApi(granted = setOf(GRANT_WRITE))

        val grant = PersistedGrantPolicy.take(api, URI)

        assertEquals(PersistedGrant.NONE, grant)
        assertFalse(grant.canWrite)
        assertEquals(listOf(URI to (GRANT_READ or GRANT_WRITE), URI to GRANT_READ, URI to GRANT_WRITE), api.takes)
    }

    @Test
    fun aProviderWithoutPersistableGrantsLeavesOnlyATransientGrant() {
        val api = FakeGrantApi(granted = emptySet())

        val grant = PersistedGrantPolicy.take(api, URI)

        assertEquals(PersistedGrant.NONE, grant)
        assertFalse(grant.persisted)
        assertEquals(3, api.takes.size)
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
    fun aFreshGrantIsReleasedWhenTheReadFails() {
        assertEquals(
            PersistedGrantPolicy.ATTEMPTS,
            PersistedGrantPolicy.releaseAfterFailure(PersistedGrant.READ_ONLY, emptyList(), URI),
        )
    }

    @Test
    fun aGrantAnEarlierOpenHeldIsKept() {
        val held = listOf(HeldGrant(URI, read = true, write = false))

        assertEquals(
            emptyList<Int>(),
            PersistedGrantPolicy.releaseAfterFailure(PersistedGrant.READ_ONLY, held, URI),
        )
    }

    @Test
    fun anUnverifiableResolverKeepsEveryGrant() {
        assertEquals(
            emptyList<Int>(),
            PersistedGrantPolicy.releaseAfterFailure(PersistedGrant.READ_WRITE, null, URI),
        )
    }

    @Test
    fun aTransientOnlyTakeLeavesNothingToRelease() {
        assertEquals(
            emptyList<Int>(),
            PersistedGrantPolicy.releaseAfterFailure(PersistedGrant.NONE, emptyList(), URI),
        )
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
