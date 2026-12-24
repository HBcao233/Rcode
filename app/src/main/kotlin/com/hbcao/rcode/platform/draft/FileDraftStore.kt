package com.hbcao.rcode.platform.draft

import com.hbcao.rcode.editor.DocumentFormat
import com.hbcao.rcode.editor.LineEnding
import com.hbcao.rcode.platform.document.DocumentKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.CRC32

/**
 * [DraftStore] backed by one file per tab in a private directory.
 *
 * # Layout
 *
 * Files live in `filesDir/drafts/`, created lazily on the first write. The name is
 * `<tabId>.rcdraft` (the tab id is a `Long`, so no URI or file name reaches the
 * filesystem); the id is also stored in the header and [read] requires both to match.
 *
 * Each file is a hand-written big-endian record (`DataOutputStream`), no serialization
 * dependency:
 *
 * ```
 * magic           8 bytes  "RCDRAFT1"
 * formatVersion   u16      = 4
 * bom             u8       0/1
 * lineEnding      u8       0 = LF, 1 = CRLF
 * documentVersion u64
 * savedAtMillis   u64
 * tabId           i64
 * keyLen u32 + documentKey UTF-8         (0 = no URI)
 * pathLen u32 + path UTF-8                (0 = no path)
 * nameLen u32 + displayName UTF-8
 * externalSize    i64      (-1 = no baseline)
 * externalMtime   i64      (-1 = no mtime)
 * hashLen u32 + externalHash UTF-8       (0 = no hash, else 64 hex)
 * payloadLen u32 + payload
 * crc32 u32                               (over the payload)
 * ```
 *
 * Version 4 stores the external baseline whose head hash covers 128 KiB. Version 3 has
 * the same header but its baseline was hashed over 4 KiB, so its baseline fields are
 * validated and then dropped (read as "no baseline"); the draft text is still kept.
 * Version 2 has the same header without the three external-baseline fields and is
 * still read as "no baseline". Version 1 used a `sha256(key)` file name and a non-null
 * key; the app has never been released, so v1 records are skipped instead of being
 * migrated.
 *
 * Reads validate the magic, the format version, every length (document key ≤ 8 KiB,
 * path ≤ 32 KiB, name ≤ 4 KiB, payload ≤ 32 MiB) and the checksum; anything that does
 * not match makes [read] return `null` instead of throwing.
 *
 * # Write protocol (A9)
 *
 * The record is written to `<target>.tmp` in the same directory, flushed, synced
 * best-effort, closed, and only then renamed over the target. If any step fails the
 * temporary file is deleted and the previous draft keeps its bytes; the failure is
 * returned as [DraftWriteResult.Failure]. This guarantees **failure atomicity**: a
 * failed write, or a process killed while writing, leaves the previous draft intact.
 * It does not promise directory-entry durability after power loss; disk-level crash
 * recovery is an M2 evaluation.
 *
 * # Threading
 *
 * Methods block on file I/O; callers switch to an I/O dispatcher. Calls on one
 * instance are serialized by a [Mutex].
 */
class FileDraftStore(
    private val directory: File,
    private val clock: () -> Long = System::currentTimeMillis,
    private val logger: (String, Throwable?) -> Unit = { _, _ -> },
    /** Injectable for tests; production writes regular files. */
    private val openOutput: (File) -> OutputStream = { FileOutputStream(it) },
    /** Injectable for tests; production uses [File.renameTo] in the same directory. */
    private val rename: (File, File) -> Boolean = { from, to -> from.renameTo(to) },
) : DraftStore {
    private val mutex = Mutex()

    /** Last written version/baseline per tabId, so stale queue entries are skipped. */
    private val writtenStates = mutableMapOf<Long, WrittenState>()

    private data class WrittenState(
        val version: Long,
        val documentKey: DocumentKey?,
        val path: String?,
        val displayName: String,
        val format: DocumentFormat,
        val externalSize: Long?,
        val externalMtimeMillis: Long?,
        val externalHash: String?,
    )

    private fun DraftRecord.writtenState(): WrittenState =
        WrittenState(
            version = documentVersion,
            documentKey = documentKey,
            path = path,
            displayName = displayName,
            format = format,
            externalSize = externalSize,
            externalMtimeMillis = externalMtimeMillis,
            externalHash = externalHash,
        )

    override suspend fun write(record: DraftRecord): DraftWriteResult =
        mutex.withLock {
            val last = writtenStates[record.tabId]
            if (last != null) {
                if (record.documentVersion < last.version) {
                    return@withLock DraftWriteResult.Skipped(record.documentVersion)
                }
                if (record.documentVersion == last.version && record.writtenState() == last) {
                    return@withLock DraftWriteResult.Skipped(record.documentVersion)
                }
            }

            var temporary: File? = null
            try {
                ensureDirectory()
                val target = fileFor(record.tabId)
                temporary = File(directory, target.name + TEMP_SUFFIX)
                if (temporary.exists() && !temporary.delete()) {
                    throw IOException("cannot remove stale ${temporary.path}")
                }
                writeFile(temporary, record)

                if (!rename(temporary, target)) {
                    throw IOException("cannot rename ${temporary.path} to ${target.path}")
                }
                writtenStates[record.tabId] = record.writtenState()
                DraftWriteResult.Written(record.documentVersion)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                temporary?.delete()
                logger("draft: writing ${record.tabId} failed", e)
                DraftWriteResult.Failure(e)
            }
        }

    override suspend fun read(tabId: Long): DraftRecord? =
        mutex.withLock {
            val file = fileFor(tabId)
            if (!file.isFile) return@withLock null
            try {
                DataInputStream(BufferedInputStream(FileInputStream(file), BUFFER_SIZE)).use { input ->
                    val header = readHeader(input) ?: return@withLock null
                    if (header.tabId != tabId) return@withLock null
                    val payload = readPayload(input, header.payloadLength) ?: return@withLock null
                    if (!checksumMatches(input, payload)) return@withLock null
                    header.toRecord(payload)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger("draft: reading $tabId failed", e)
                null
            }
        }

    override suspend fun list(): List<DraftMetadata> =
        mutex.withLock {
            val files = directory.listFiles { file -> file.isFile && file.name.endsWith(EXTENSION) }
            if (files == null) return@withLock emptyList()
            files.mapNotNull { file -> readMetadata(file) }
        }

    override suspend fun delete(tabId: Long) {
        mutex.withLock {
            writtenStates.remove(tabId)
            val file = fileFor(tabId)
            if (file.exists() && !file.delete()) {
                logger("draft: deleting ${file.path} failed", null)
            }
        }
    }

    override suspend fun deleteExpired(nowMillis: Long) {
        mutex.withLock {
            val files = directory.listFiles() ?: return@withLock
            val draftCutoff = nowMillis - RETENTION_MS
            val temporaryCutoff = nowMillis - TEMPORARY_RETENTION_MS
            for (file in files) {
                if (!file.isFile) continue
                val cutoff =
                    when {
                        file.name.endsWith(TEMP_SUFFIX) -> temporaryCutoff
                        file.name.endsWith(EXTENSION) -> draftCutoff
                        else -> continue
                    }
                if (file.lastModified() >= cutoff) continue
                if (!file.delete()) {
                    logger("draft: deleting expired ${file.path} failed", null)
                }
            }
        }
    }

    private fun ensureDirectory() {
        if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) {
            throw IOException("cannot create draft directory ${directory.path}")
        }
    }

    private fun writeFile(
        file: File,
        record: DraftRecord,
    ) {
        val raw = openOutput(file)
        try {
            val output = DataOutputStream(BufferedOutputStream(raw, BUFFER_SIZE))
            writeHeader(output, record)
            output.writeInt(record.payload.size)
            output.write(record.payload)
            output.writeInt(checksum(record.payload).toInt())
            output.flush()
            syncIfPossible(raw)
        } finally {
            raw.close()
        }
    }

    private fun writeHeader(
        output: DataOutputStream,
        record: DraftRecord,
    ) {
        output.write(MAGIC)
        output.writeShort(FORMAT_VERSION)
        output.writeByte(if (record.format.bom) 1 else 0)
        output.writeByte(
            when (record.format.lineEnding) {
                LineEnding.LF -> LINE_ENDING_LF
                LineEnding.CRLF -> LINE_ENDING_CRLF
            },
        )
        output.writeLong(record.documentVersion)
        output.writeLong(if (record.savedAtMillis > 0) record.savedAtMillis else clock())
        output.writeLong(record.tabId)
        writeBytes(output, record.documentKey?.uri.orEmpty(), MAX_DOCUMENT_KEY_BYTES)
        writeBytes(output, record.path.orEmpty(), MAX_PATH_BYTES)
        writeBytes(output, record.displayName, MAX_NAME_BYTES)
        output.writeLong(record.externalSize ?: NO_EXTERNAL_VALUE)
        output.writeLong(record.externalMtimeMillis ?: NO_EXTERNAL_VALUE)
        writeBytes(output, record.externalHash.orEmpty(), MAX_HASH_BYTES)
    }

    private fun writeBytes(
        output: DataOutputStream,
        value: String,
        limit: Int,
    ) {
        val bytes = value.toByteArray(Charsets.UTF_8)
        if (bytes.size > limit) {
            throw IOException("draft field is ${bytes.size} bytes, over the $limit-byte limit")
        }
        output.writeInt(bytes.size)
        output.write(bytes)
    }

    /** Parses the fixed header and the variable fields; `null` means a corrupt record. */
    private fun readHeader(input: DataInputStream): Header? {
        val magic = ByteArray(MAGIC.size)
        input.readFully(magic)
        if (!magic.contentEquals(MAGIC)) return null
        val version = input.readUnsignedShort()
        if (version != 2 && version != 3 && version != 4) return null
        val bom = input.readUnsignedByte()
        if (bom > 1) return null
        val lineEnding =
            when (input.readUnsignedByte()) {
                LINE_ENDING_LF -> LineEnding.LF
                LINE_ENDING_CRLF -> LineEnding.CRLF
                else -> return null
            }
        val documentVersion = input.readLong()
        val savedAtMillis = input.readLong()
        val tabId = input.readLong()
        val documentKey = readString(input, MAX_DOCUMENT_KEY_BYTES, allowEmpty = true) ?: return null
        val path = readString(input, MAX_PATH_BYTES, allowEmpty = true) ?: return null
        val displayName = readString(input, MAX_NAME_BYTES, allowEmpty = true) ?: return null
        val externalSize: Long?
        val externalMtime: Long?
        val externalHash: String?
        if (version >= 3) {
            val sizeValue = input.readLong()
            if (sizeValue != NO_EXTERNAL_VALUE && sizeValue < 0L) return null
            val mtimeValue = input.readLong()
            if (mtimeValue != NO_EXTERNAL_VALUE && mtimeValue < 0L) return null
            val hash = readString(input, MAX_HASH_BYTES, allowEmpty = true) ?: return null
            if (hash.isNotEmpty() && !isValidHash(hash)) return null
            if (version >= 4) {
                externalSize = sizeValue.takeIf { it != NO_EXTERNAL_VALUE }
                externalMtime = mtimeValue.takeIf { it != NO_EXTERNAL_VALUE }
                externalHash = hash.ifEmpty { null }
            } else {
                externalSize = null
                externalMtime = null
                externalHash = null
            }
        } else {
            externalSize = null
            externalMtime = null
            externalHash = null
        }
        val payloadLength = readLength(input, MAX_PAYLOAD_BYTES) ?: return null
        return Header(
            tabId = tabId,
            documentKey = documentKey,
            path = path,
            displayName = displayName,
            documentVersion = documentVersion,
            savedAtMillis = savedAtMillis,
            format = DocumentFormat(bom = bom == 1, lineEnding = lineEnding),
            payloadLength = payloadLength,
            externalSize = externalSize,
            externalMtimeMillis = externalMtime,
            externalHash = externalHash,
        )
    }

    private fun readString(
        input: DataInputStream,
        limit: Int,
        allowEmpty: Boolean,
    ): String? {
        val length = readLength(input, limit) ?: return null
        if (length == 0) return if (allowEmpty) "" else null
        val bytes = ByteArray(length)
        input.readFully(bytes)
        return String(bytes, Charsets.UTF_8)
    }

    private fun readLength(
        input: DataInputStream,
        limit: Int,
    ): Int? {
        val length = input.readInt()
        if (length < 0 || length > limit) return null
        return length
    }

    private fun isValidHash(hash: String): Boolean = hash.length == HASH_LENGTH && hash.all { it in '0'..'9' || it in 'a'..'f' }

    private fun readPayload(
        input: DataInputStream,
        length: Int,
    ): ByteArray? {
        val payload = ByteArray(length)
        input.readFully(payload)
        return payload
    }

    private fun checksumMatches(
        input: DataInputStream,
        payload: ByteArray,
    ): Boolean {
        val stored = input.readInt().toLong() and 0xFFFF_FFFFL
        return stored == checksum(payload)
    }

    private fun checksum(payload: ByteArray): Long = CRC32().apply { update(payload) }.value

    private fun readMetadata(file: File): DraftMetadata? {
        return try {
            DataInputStream(BufferedInputStream(FileInputStream(file), BUFFER_SIZE)).use { input ->
                val header = readHeader(input) ?: return null
                if (!skipFully(input, header.payloadLength.toLong())) return null
                DraftMetadata(
                    tabId = header.tabId,
                    documentKey = header.documentKey.ifEmpty { null }?.let(::DocumentKey),
                    path = header.path.ifEmpty { null },
                    displayName = header.displayName,
                    documentVersion = header.documentVersion,
                    savedAtMillis = header.savedAtMillis,
                    format = header.format,
                    externalSize = header.externalSize,
                    externalMtimeMillis = header.externalMtimeMillis,
                    externalHash = header.externalHash,
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger("draft: reading metadata of ${file.path} failed", e)
            null
        }
    }

    /** Skips [count] bytes; returns `false` when the stream ends first. */
    private fun skipFully(
        input: InputStream,
        count: Long,
    ): Boolean {
        var remaining = count
        val buffer = ByteArray(SKIP_BUFFER_SIZE)
        while (remaining > 0) {
            val skipped = input.read(buffer, 0, minOf(remaining, buffer.size.toLong()).toInt())
            if (skipped < 0) return false
            remaining -= skipped
        }
        return true
    }

    private fun fileFor(tabId: Long): File = File(directory, fileName(tabId))

    private fun fileName(tabId: Long): String = tabId.toString() + EXTENSION

    /** Best-effort `fsync`: a stream from a test double may not support it. */
    private fun syncIfPossible(stream: OutputStream) {
        if (stream is FileOutputStream) {
            try {
                stream.fd.sync()
            } catch (_: IOException) {
                // Best effort: the rename still publishes a fully flushed file.
            }
        }
    }

    private class Header(
        val tabId: Long,
        val documentKey: String,
        val path: String,
        val displayName: String,
        val documentVersion: Long,
        val savedAtMillis: Long,
        val format: DocumentFormat,
        val payloadLength: Int,
        val externalSize: Long?,
        val externalMtimeMillis: Long?,
        val externalHash: String?,
    ) {
        fun toRecord(payload: ByteArray): DraftRecord =
            DraftRecord(
                tabId = tabId,
                documentKey = documentKey.ifEmpty { null }?.let(::DocumentKey),
                path = path.ifEmpty { null },
                displayName = displayName,
                documentVersion = documentVersion,
                savedAtMillis = savedAtMillis,
                format = format,
                payload = payload,
                externalSize = externalSize,
                externalMtimeMillis = externalMtimeMillis,
                externalHash = externalHash,
            )
    }

    internal companion object {
        /** File magic; also the version tag of the container format. */
        internal val MAGIC = "RCDRAFT1".toByteArray(Charsets.US_ASCII)

        internal const val FORMAT_VERSION = 4

        internal const val EXTENSION = ".rcdraft"
        internal const val TEMP_SUFFIX = ".tmp"

        internal const val LINE_ENDING_LF = 0
        internal const val LINE_ENDING_CRLF = 1

        internal const val MAX_DOCUMENT_KEY_BYTES = 8 * 1024
        internal const val MAX_PATH_BYTES = 32 * 1024
        internal const val MAX_NAME_BYTES = 4 * 1024
        internal const val MAX_HASH_BYTES = 64
        internal const val MAX_PAYLOAD_BYTES = 32 * 1024 * 1024

        internal const val HASH_LENGTH = 64
        internal const val NO_EXTERNAL_VALUE = -1L

        /** Q5: an untouched draft is kept for seven days. */
        internal const val RETENTION_MS = 7L * 24 * 60 * 60 * 1000

        /** Leftover `.tmp` files from a killed process are removed after one hour. */
        internal const val TEMPORARY_RETENTION_MS = 60L * 60 * 1000

        private const val BUFFER_SIZE = 64 * 1024
        private const val SKIP_BUFFER_SIZE = 8 * 1024
    }
}
