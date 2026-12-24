package com.hbcao.rcode.editor

private val UTF8_BOM = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())

/**
 * Test-only decoder mirroring the Rust codec rules: UTF-8 only, one leading BOM
 * stripped, `\r\n` normalized to `\n` and the dominant line ending detected.
 *
 * [FakeEditorSession.replaceDocument] uses this so JVM tests accept and reject the
 * same inputs as the production bridge. Production decoding stays in Rust.
 */
internal fun decodeDocumentBytes(bytes: ByteArray): Pair<String, DocumentFormat> {
    detectUnsupportedEncoding(bytes)?.let { throw DocumentOpenException.UnsupportedEncoding(it) }
    val hasBom = bytes.size >= UTF8_BOM.size && bytes.copyOfRange(0, UTF8_BOM.size).contentEquals(UTF8_BOM)
    val body = if (hasBom) bytes.copyOfRange(UTF8_BOM.size, bytes.size) else bytes
    val bomOffset = bytes.size - body.size
    val invalidOffset = firstInvalidUtf8Offset(body)
    if (invalidOffset != null) {
        val nul = body.indexOf(0)
        if (nul >= 0) {
            throw DocumentOpenException.UnsupportedEncoding(UnsupportedEncodingKind.Binary(bomOffset + nul))
        }
        throw DocumentOpenException.NotUtf8(bomOffset + invalidOffset)
    }
    val nul = body.indexOf(0)
    if (nul >= 0) {
        throw DocumentOpenException.UnsupportedEncoding(UnsupportedEncodingKind.Binary(bomOffset + nul))
    }
    val bodyText = body.toString(Charsets.UTF_8)
    val (text, lineEnding) = normalizeLineEndings(bodyText)
    return text to DocumentFormat(bom = hasBom, lineEnding = lineEnding)
}

private fun detectUnsupportedEncoding(bytes: ByteArray): UnsupportedEncodingKind? =
    when {
        bytes.startsWith(byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0x00, 0x00)) ->
            UnsupportedEncodingKind.Utf32Le

        bytes.startsWith(byteArrayOf(0x00, 0x00, 0xFE.toByte(), 0xFF.toByte())) ->
            UnsupportedEncodingKind.Utf32Be

        bytes.startsWith(byteArrayOf(0xFF.toByte(), 0xFE.toByte())) ->
            UnsupportedEncodingKind.Utf16Le

        bytes.startsWith(byteArrayOf(0xFE.toByte(), 0xFF.toByte())) ->
            UnsupportedEncodingKind.Utf16Be

        else -> null
    }

private fun ByteArray.startsWith(prefix: ByteArray): Boolean {
    if (size < prefix.size) return false
    for (index in prefix.indices) {
        if (this[index] != prefix[index]) return false
    }
    return true
}

/** Returns the offset of the first invalid UTF-8 sequence, or `null` when valid. */
private fun firstInvalidUtf8Offset(bytes: ByteArray): Int? {
    var index = 0
    while (index < bytes.size) {
        val first = bytes[index].toInt() and 0xFF
        val length =
            when {
                first <= 0x7F -> 1
                first in 0xC2..0xDF -> 2
                first in 0xE0..0xEF -> 3
                first in 0xF0..0xF4 -> 4
                else -> return index
            }
        if (index + length > bytes.size) return index
        for (offset in 1 until length) {
            val next = bytes[index + offset].toInt() and 0xFF
            if (next !in 0x80..0xBF) return index
        }
        if (length == 3) {
            val second = bytes[index + 1].toInt() and 0xFF
            if (first == 0xE0 && second < 0xA0) return index
            if (first == 0xED && second >= 0xA0) return index
        } else if (length == 4) {
            val second = bytes[index + 1].toInt() and 0xFF
            if (first == 0xF0 && second < 0x90) return index
            if (first == 0xF4 && second > 0x8F) return index
        }
        index += length
    }
    return null
}

private fun normalizeLineEndings(body: String): Pair<String, LineEnding> {
    if ('\r' !in body) return body to LineEnding.LF
    val text = StringBuilder(body.length)
    var lf = 0
    var crlf = 0
    var first = LineEnding.LF
    var seen = false
    var start = 0
    while (true) {
        val newline = body.indexOf('\n', start)
        if (newline < 0) {
            text.append(body, start, body.length)
            break
        }
        var pieceEnd = newline
        val isCrlf = newline > start && body[newline - 1] == '\r'
        if (isCrlf) pieceEnd = newline - 1
        text.append(body, start, pieceEnd)
        text.append('\n')
        if (isCrlf) crlf += 1 else lf += 1
        if (!seen) {
            first = if (isCrlf) LineEnding.CRLF else LineEnding.LF
            seen = true
        }
        start = newline + 1
    }
    val dominant =
        when {
            crlf > lf -> LineEnding.CRLF
            lf > crlf -> LineEnding.LF
            else -> first
        }
    return text.toString() to dominant
}
