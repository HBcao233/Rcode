package com.hbcao.rcode.platform.document

import java.security.MessageDigest

/**
 * Immutable snapshot of the external file state used to detect changes.
 *
 * @property size file size in bytes.
 * @property headSha256 lowercase hex SHA-256 of the first [HEAD_BYTES] bytes (or all
 *   bytes when the file is shorter).
 * @property lastModifiedMillis provider `LAST_MODIFIED` value, or `null` when the
 *   provider does not report it.
 */
data class DocumentBaseline(
    val size: Long,
    val headSha256: String,
    val lastModifiedMillis: Long?,
) {
    companion object {
        /** Number of leading bytes hashed by the fallback probe and the save transaction. */
        const val HEAD_BYTES: Int = 4096

        /** Computes a baseline from bytes already held by the caller, with no extra read. */
        fun fromBytes(
            bytes: ByteArray,
            lastModifiedMillis: Long? = null,
        ): DocumentBaseline =
            DocumentBaseline(
                size = bytes.size.toLong(),
                headSha256 = sha256Hex(bytes, minOf(bytes.size, HEAD_BYTES)),
                lastModifiedMillis = lastModifiedMillis,
            )

        /** Lowercase hex SHA-256 of `bytes[0 until length]`. */
        fun sha256Hex(
            bytes: ByteArray,
            length: Int,
        ): String {
            val digest = MessageDigest.getInstance("SHA-256")
            digest.update(bytes, 0, length.coerceIn(0, bytes.size))
            return digest.digest().toHex()
        }

        private fun ByteArray.toHex(): String {
            val chars = CharArray(size * 2)
            forEachIndexed { index, byte ->
                val value = byte.toInt() and 0xFF
                chars[index * 2] = HEX_DIGITS[value ushr 4]
                chars[index * 2 + 1] = HEX_DIGITS[value and 0x0F]
            }
            return String(chars)
        }

        private const val HEX_DIGITS = "0123456789abcdef"
    }
}

/** Comparable provider metadata of one document. */
data class DocumentMetadata(
    val size: Long?,
    val lastModifiedMillis: Long?,
)

/** Stable fingerprint of an observed external file version, used to avoid repeat prompts. */
data class DocumentFingerprint(
    val size: Long?,
    val lastModifiedMillis: Long?,
    val headSha256: String?,
)

/**
 * Typed failure of a platform probe or head read.
 *
 * Mirrors provider failures without leaking exceptions to the UI.
 */
enum class DocumentProbeFailure {
    /** The provider has no document for the URI. */
    NotFound,

    /** The app does not hold a read grant for the URI. */
    PermissionDenied,

    /** The provider does not support the operation. */
    Unavailable,

    /** Any other provider or stream failure. */
    Io,
}

/** Outcome of a [DocumentIo.probe] call. */
sealed interface DocumentProbeResult {
    /** The tab has no baseline (untitled or v2 draft): changes are not reported. */
    data object NoBaseline : DocumentProbeResult

    /** Metadata comparison or the head hash matched the baseline. */
    data object Unchanged : DocumentProbeResult

    /** The external file differs from the baseline. */
    data class Changed(
        val fingerprint: DocumentFingerprint,
    ) : DocumentProbeResult

    /** The provider could not be queried; no conflict is raised (Q-T51-5). */
    data class Failed(
        val failure: DocumentProbeFailure,
    ) : DocumentProbeResult
}
