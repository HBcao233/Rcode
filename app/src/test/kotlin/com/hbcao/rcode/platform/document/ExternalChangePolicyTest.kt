package com.hbcao.rcode.platform.document

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure baseline/comparison policy tests. */
class ExternalChangePolicyTest {
    private fun baseline(
        bytes: ByteArray,
        mtime: Long? = 1_000L,
    ): DocumentBaseline = DocumentBaseline.fromBytes(bytes, mtime)

    @Test
    fun `baseline stores size, head sha256 and mtime`() {
        val bytes = "hello\n".toByteArray()
        val baseline = baseline(bytes, 123L)

        assertEquals(6L, baseline.size)
        assertEquals(64, baseline.headSha256.length)
        assertTrue(baseline.headSha256.all { it in '0'..'9' || it in 'a'..'f' })
        assertEquals(123L, baseline.lastModifiedMillis)
        assertEquals(DocumentBaseline.sha256Hex(bytes, bytes.size), baseline.headSha256)
    }

    @Test
    fun `only the first 128 kilobytes are hashed`() {
        val base = ByteArray(300_000) { 1 }
        val inside = base.copyOf().also { it[100_000] = 2 }
        val outside = base.copyOf().also { it[200_000] = 3 }
        val first = DocumentBaseline.fromBytes(base)
        val changedInside = DocumentBaseline.fromBytes(inside)
        val changedOutside = DocumentBaseline.fromBytes(outside)

        assertEquals(128 * 1024, DocumentBaseline.HEAD_BYTES)
        assertEquals(base.size.toLong(), first.size)
        assertNotEquals(first.headSha256, changedInside.headSha256)
        assertEquals(first.headSha256, changedOutside.headSha256)
        assertEquals(
            DocumentBaseline.sha256Hex(base, DocumentBaseline.HEAD_BYTES),
            first.headSha256,
        )
    }

    @Test
    fun `no baseline never reports a change`() {
        val metadata = DocumentMetadata(size = 12, lastModifiedMillis = 5)
        assertEquals(
            ExternalChangeDecision.NoBaseline,
            ExternalChangePolicy.compareMetadata(null, metadata),
        )
        assertEquals(
            ExternalChangeDecision.NoBaseline,
            ExternalChangePolicy.compareHeadHash(null, metadata, "deadbeef"),
        )
    }

    @Test
    fun `equal comparable metadata is unchanged without a hash`() {
        val baseline = baseline("alpha".toByteArray(), 99L)
        val decision =
            ExternalChangePolicy.compareMetadata(
                baseline,
                DocumentMetadata(size = baseline.size, lastModifiedMillis = 99L),
            )
        assertEquals(ExternalChangeDecision.Unchanged, decision)
    }

    @Test
    fun `size or mtime mismatch is a change`() {
        val baseline = baseline("alpha".toByteArray(), 99L)
        val sizeChanged =
            ExternalChangePolicy.compareMetadata(
                baseline,
                DocumentMetadata(size = 6, lastModifiedMillis = 99L),
            ) as ExternalChangeDecision.Changed
        assertEquals(6L, sizeChanged.fingerprint.size)

        val mtimeChanged =
            ExternalChangePolicy.compareMetadata(
                baseline,
                DocumentMetadata(size = 5, lastModifiedMillis = 100L),
            ) as ExternalChangeDecision.Changed
        assertEquals(100L, mtimeChanged.fingerprint.lastModifiedMillis)
    }

    @Test
    fun `missing metadata or baseline mtime needs the head hash`() {
        val baseline = baseline("alpha".toByteArray(), null)
        assertEquals(
            ExternalChangeDecision.NeedsHeadHash,
            ExternalChangePolicy.compareMetadata(baseline, DocumentMetadata(size = 5, lastModifiedMillis = 99L)),
        )
        assertEquals(
            ExternalChangeDecision.NeedsHeadHash,
            ExternalChangePolicy.compareMetadata(baseline("alpha".toByteArray(), 99L), DocumentMetadata(size = 5, null)),
        )
        assertEquals(
            ExternalChangeDecision.NeedsHeadHash,
            ExternalChangePolicy.compareMetadata(baseline("alpha".toByteArray(), 99L), DocumentMetadata(null, null)),
        )
    }

    @Test
    fun `head hash still reports a size change`() {
        val bytes = "alpha".toByteArray()
        val baseline = baseline(bytes, 99L)
        val sameHead = DocumentBaseline.sha256Hex(bytes, bytes.size)
        val decision =
            ExternalChangePolicy.compareHeadHash(
                baseline,
                DocumentMetadata(size = 6L, lastModifiedMillis = null),
                sameHead,
            )
        assertTrue(decision is ExternalChangeDecision.Changed)
    }

    @Test
    fun `head hash decides when metadata is insufficient`() {
        val bytes = "alpha".toByteArray()
        val baseline = baseline(bytes, 99L)
        val metadata = DocumentMetadata(size = 5, lastModifiedMillis = null)
        val same = DocumentBaseline.sha256Hex(bytes, bytes.size)
        assertEquals(
            ExternalChangeDecision.Unchanged,
            ExternalChangePolicy.compareHeadHash(baseline, metadata, same),
        )
        val changed = ExternalChangePolicy.compareHeadHash(baseline, metadata, "0".repeat(64))
        assertTrue(changed is ExternalChangeDecision.Changed)
    }
}
