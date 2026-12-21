package com.hbcao.rcode.platform.workspace

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Startup restore decisions for stored workspace, grant and root probe. */
class WorkspaceRecoveryPolicyTest {
    private val key = WorkspaceKey("content://p/tree/primary%3AProject")
    private val stored = WorkspaceState(key, "Project", canWrite = true, addedAtMillis = 10L)

    @Test
    fun missingWorkspaceStaysNone() {
        assertEquals(
            WorkspaceRestoreOutcome.None,
            WorkspaceRecoveryPolicy.decide(null, TreeGrant.READ_WRITE, RootCheck("Project")),
        )
    }

    @Test
    fun verifiedReadWriteGrantAndRootRestoreWritable() {
        val outcome =
            WorkspaceRecoveryPolicy.decide(
                stored,
                TreeGrant.READ_WRITE,
                RootCheck(displayName = "Project"),
            )

        assertEquals(WorkspaceRestoreOutcome.Active(stored), outcome)
    }

    @Test
    fun verifiedReadOnlyGrantDowngradesTheStoredWorkspace() {
        val outcome =
            WorkspaceRecoveryPolicy.decide(
                stored,
                TreeGrant.READ_ONLY,
                RootCheck(displayName = "Project"),
            )

        val state = (outcome as WorkspaceRestoreOutcome.Active).state
        assertFalse(state.canWrite)
        assertEquals("Project", state.displayName)
        assertEquals(key, state.key)
    }

    @Test
    fun missingGrantMarksTheWorkspaceUnavailable() {
        val outcome = WorkspaceRecoveryPolicy.decide(stored, TreeGrant.UNAVAILABLE, null)

        val unavailable = outcome as WorkspaceRestoreOutcome.Unavailable
        assertEquals(WorkspaceFailure.PermissionDenied, unavailable.failure)
        assertFalse(unavailable.state.canWrite)
        assertEquals("Project", unavailable.state.displayName)
    }

    @Test
    fun missingOrUnsupportedRootMarksTheWorkspaceUnavailable() {
        for (failure in listOf(WorkspaceFailure.RootNotFound, WorkspaceFailure.UnsupportedProvider)) {
            val outcome =
                WorkspaceRecoveryPolicy.decide(
                    stored,
                    TreeGrant.READ_WRITE,
                    RootCheck(failure = failure),
                )

            val unavailable = outcome as WorkspaceRestoreOutcome.Unavailable
            assertEquals(failure, unavailable.failure)
            assertEquals(key, unavailable.state.key)
        }
    }

    @Test
    fun unverifiableGrantKeepsTheStoredAccessLevel() {
        val outcome =
            WorkspaceRecoveryPolicy.decide(
                stored,
                null,
                RootCheck(displayName = "Project"),
            )

        val state = (outcome as WorkspaceRestoreOutcome.Active).state
        assertTrue(state.canWrite)
    }
}
