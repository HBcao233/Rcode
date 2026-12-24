package com.hbcao.rcode.platform.document

/** Decision of the pure external-change comparison policy. */
sealed interface ExternalChangeDecision {
    /** No baseline exists, so the file is not compared. */
    data object NoBaseline : ExternalChangeDecision

    /** The metadata or head hash matches the baseline. */
    data object Unchanged : ExternalChangeDecision

    /** Metadata is comparable but not sufficient; compare the first 128 KiB hash. */
    data object NeedsHeadHash : ExternalChangeDecision

    /** The metadata already differs from the baseline. */
    data class Changed(
        val fingerprint: DocumentFingerprint,
    ) : ExternalChangeDecision
}

/**
 * Pure comparison policy for external file changes.
 *
 * Metadata (`SIZE` + `LAST_MODIFIED`) is compared first when both sides have both
 * values: equal values mean unchanged without opening the stream. Missing metadata or
 * a baseline without a timestamp falls back to the head SHA-256. Any single field that
 * differs is a change.
 */
object ExternalChangePolicy {
    /** First comparison using provider metadata; may return [ExternalChangeDecision.NeedsHeadHash]. */
    fun compareMetadata(
        baseline: DocumentBaseline?,
        metadata: DocumentMetadata,
    ): ExternalChangeDecision {
        if (baseline == null) return ExternalChangeDecision.NoBaseline
        if (baseline.size < 0L || baseline.headSha256.isEmpty()) {
            return ExternalChangeDecision.NoBaseline
        }
        val size = metadata.size
        if (size != null && size != baseline.size) {
            return ExternalChangeDecision.Changed(
                DocumentFingerprint(size = size, lastModifiedMillis = metadata.lastModifiedMillis, headSha256 = null),
            )
        }
        val modified = metadata.lastModifiedMillis
        val baselineModified = baseline.lastModifiedMillis
        if (modified != null && baselineModified != null && modified != baselineModified) {
            return ExternalChangeDecision.Changed(
                DocumentFingerprint(size = size, lastModifiedMillis = modified, headSha256 = null),
            )
        }
        if (size != null && size == baseline.size && modified != null && baselineModified != null) {
            return ExternalChangeDecision.Unchanged
        }
        return ExternalChangeDecision.NeedsHeadHash
    }

    /** Final comparison when metadata was insufficient (or only the head hash is available). */
    fun compareHeadHash(
        baseline: DocumentBaseline?,
        metadata: DocumentMetadata,
        headSha256: String,
    ): ExternalChangeDecision {
        if (baseline == null) return ExternalChangeDecision.NoBaseline
        if (baseline.size < 0L || baseline.headSha256.isEmpty()) {
            return ExternalChangeDecision.NoBaseline
        }
        val fingerprint =
            DocumentFingerprint(
                size = metadata.size,
                lastModifiedMillis = metadata.lastModifiedMillis,
                headSha256 = headSha256,
            )
        if (metadata.size != null && metadata.size != baseline.size) {
            return ExternalChangeDecision.Changed(fingerprint)
        }
        if (headSha256.equals(baseline.headSha256, ignoreCase = true)) {
            return ExternalChangeDecision.Unchanged
        }
        return ExternalChangeDecision.Changed(fingerprint)
    }

    /** Decision as a [DocumentProbeResult], mapping the intermediate state to a hash need. */
    internal fun toProbeResult(
        decision: ExternalChangeDecision,
        needHash: () -> DocumentProbeResult,
    ): DocumentProbeResult =
        when (decision) {
            ExternalChangeDecision.NoBaseline -> DocumentProbeResult.NoBaseline
            ExternalChangeDecision.Unchanged -> DocumentProbeResult.Unchanged
            ExternalChangeDecision.NeedsHeadHash -> needHash()
            is ExternalChangeDecision.Changed -> DocumentProbeResult.Changed(decision.fingerprint)
        }
}
