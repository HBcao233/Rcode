package com.hbcao.rcode.platform.document

import android.content.Intent

/**
 * Read/write grant flags requested from the SAF picker.
 *
 * Declared as constants so [PersistedGrantPolicy] can be exercised on the JVM: `Intent`
 * constants are inlined at compile time and the policy never touches the platform.
 */
internal const val GRANT_READ: Int = Intent.FLAG_GRANT_READ_URI_PERMISSION
internal const val GRANT_WRITE: Int = Intent.FLAG_GRANT_WRITE_URI_PERMISSION

/**
 * How much of a picked document the app still holds after persisting the picker's grant.
 *
 * Only [READ_WRITE] and [READ_ONLY] were verified in
 * `ContentResolver.persistedUriPermissions`, so only they survive a reboot; [NONE] means
 * the picker's *transient* grant is all the app has, and the system drops it at reboot.
 */
internal enum class PersistedGrant {
    /** Verified persisted read+write grant: the document can be saved in place, also after a restart. */
    READ_WRITE,

    /** Verified persisted read grant: the document opens after a restart, but save must go to "save as". */
    READ_ONLY,

    /** Nothing persisted; only the transient grant from the picker result is held. */
    NONE,
    ;

    /** `true` only for [READ_WRITE]: saving in place needs both flags. */
    val canWrite: Boolean get() = this == READ_WRITE
}

/** One entry of `ContentResolver.persistedUriPermissions`, as far as the policy cares. */
internal data class HeldGrant(
    val uri: String,
    val read: Boolean,
    val write: Boolean,
)

/**
 * The two grant calls [PersistedGrantPolicy] needs.
 *
 * Kept as an interface so the decision logic is plain Kotlin: the platform layer passes
 * a `ContentResolver`-backed implementation, the unit tests pass a recording fake.
 */
internal interface UriGrantApi {
    /**
     * Takes the persistable grant for [uri] with [flags].
     *
     * @throws SecurityException when the picker did not grant those flags persistably.
     */
    fun take(
        uri: String,
        flags: Int,
    )

    /**
     * Releases [uri] with [flags]; the exact set must be one the platform lists.
     *
     * @throws SecurityException when the flag set is not held.
     */
    fun release(
        uri: String,
        flags: Int,
    )

    /**
     * Snapshot of the persisted grants, or `null` when the platform refuses to list them
     * (a ROM quirk must not turn a writable document into a read-only one).
     */
    fun held(): List<HeldGrant>?
}

/**
 * Persists the picker's grant and reports what actually survived.
 *
 * `ContentResolver.takePersistableUriPermission` is the only way to make a picked URI
 * usable after the process dies, and it fails atomically: asking for read+write when the
 * provider granted read only throws `SecurityException` and persists **nothing**, which
 * leaves the caller with the transient grant of the picker result. That transient grant
 * survives the app process (it lives in system_server) but not a reboot, which looks
 * exactly like "the permission disappeared after restarting the device".
 *
 * Hence the two rules this policy adds on top of the old code:
 *
 * 1. try the flag combinations in [ATTEMPTS] order, stopping at the first success;
 * 2. verify the take in `persistedUriPermissions` instead of trusting it, so
 *    "provider refused a persistent grant" is a distinct, reportable outcome.
 */
internal object PersistedGrantPolicy {
    /**
     * Flag combinations to try, in order.
     *
     * Read+write first because it is the only one that allows saving in place; read only
     * falls back for pickers/providers that grant no write.
     */
    val ATTEMPTS: List<Int> = listOf(GRANT_READ or GRANT_WRITE, GRANT_READ)

    /**
     * Persists the grant of [uri] through [api] and returns what was actually obtained.
     *
     * A take that throws is retried with the next [ATTEMPTS] entry. A take that succeeds
     * but does not appear in [UriGrantApi.held] stops the chain and reports
     * [PersistedGrant.NONE]: the platform accepted the call but kept no persistent grant,
     * so asking again cannot help. When [UriGrantApi.held] is unavailable the take is
     * trusted, mirroring the best-effort grant check of.
     */
    fun take(
        api: UriGrantApi,
        uri: String,
    ): PersistedGrant {
        for (flags in ATTEMPTS) {
            if (!takeFlags(api, uri, flags)) continue
            val held = api.held() ?: return unverified(flags)
            return outcomeOf(held.firstOrNull { it.uri == uri }, flags)
        }
        return PersistedGrant.NONE
    }

    /**
     * Flag sets to hand to `releasePersistableUriPermission` for [uri], in order.
     *
     * `releasePersistableUriPermission` throws for a flag set that is not held, so the
     * snapshot is asked first: one exact flag set when [held] lists the grant (a read-only
     * grant must not be released as read+write), [ATTEMPTS] when the grants cannot be
     * listed at all (best effort, the platform rejects what it does not hold), and an empty
     * list when the snapshot says there is nothing to release, which keeps a normal tab
     * close from throwing and logging once per attempt.
     */
    fun releaseFlags(
        held: List<HeldGrant>?,
        uri: String,
    ): List<Int> {
        if (held == null) return ATTEMPTS
        val entry = held.firstOrNull { it.uri == uri } ?: return emptyList()
        val flags = (if (entry.read) GRANT_READ else 0) or (if (entry.write) GRANT_WRITE else 0)
        return if (flags == 0) emptyList() else listOf(flags)
    }

    private fun takeFlags(
        api: UriGrantApi,
        uri: String,
        flags: Int,
    ): Boolean =
        try {
            api.take(uri, flags)
            true
        } catch (e: SecurityException) {
            // Expected: the picker or the provider did not grant these flags persistably.
            false
        }

    /** The take could not be verified; report what the flags imply (best effort). */
    private fun unverified(flags: Int): PersistedGrant =
        if (flags and GRANT_WRITE != 0) PersistedGrant.READ_WRITE else PersistedGrant.READ_ONLY

    private fun outcomeOf(
        entry: HeldGrant?,
        requested: Int,
    ): PersistedGrant =
        when {
            entry == null -> PersistedGrant.NONE
            entry.read && entry.write && (requested and GRANT_WRITE) != 0 -> PersistedGrant.READ_WRITE
            entry.read && (requested and GRANT_READ) != 0 -> PersistedGrant.READ_ONLY
            else -> PersistedGrant.NONE
        }
}
