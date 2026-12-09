package com.hbcao.rcode.platform.session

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
import java.io.OutputStream

/**
 * One tab of a persisted session (T-0039): enough to recreate the tab without reading
 * any document content.
 *
 * @property tabId stable tab identity, also the draft primary key.
 * @property documentKey SAF URI of the file-backed tab, `null` when the tab has no
 *   persisted document (`displayName` alone is never a key, ADR-0005 §8).
 * @property displayName file name shown in the tab strip; a user-given name survives a
 *   restart even before the tab is saved.
 * @property path readable location for the header subtitle, `null` when there is none.
 * @property dirty `true` when a draft holds unsaved edits; the tab must be restored from
 *   the draft on first activation.
 * @property caretByte UTF-8 byte offset of the caret, restored with `setSelection` after
 *   the text is loaded.
 * @property scrollX horizontal scroll in pixels.
 * @property scrollY vertical scroll in pixels.
 */
data class SessionTab(
    val tabId: Long,
    val documentKey: DocumentKey?,
    val displayName: String,
    val path: String?,
    val dirty: Boolean,
    val caretByte: Int = 0,
    val scrollX: Float = 0f,
    val scrollY: Float = 0f,
)

/**
 * The tab set of a previous process (T-0039, ADR-0005 §6): display order, active tab and
 * the `tabId` watermark.
 *
 * @property activeTabId tab that was active; must be one of [tabs].
 * @property nextTabId watermark for new tab ids; always greater than every id in [tabs]
 *   and every id on disk, so an id is never reused.
 */
data class SessionSnapshot(
    val activeTabId: Long,
    val nextTabId: Long,
    val tabs: List<SessionTab>,
)

/**
 * Persists the open tab set across process death (T-0039).
 *
 * This is **not** the folder workspace of T-0041: it stores only tab identity, names,
 * URIs, dirty markers and view offsets; document text stays in the drafts (T-0022) or
 * on disk. Implementations perform file I/O and never throw for a corrupt snapshot:
 * [read] returns `null` and deletes the file so startup falls back to the M1 recovery.
 */
interface SessionSnapshotStore {
    /** The last written snapshot, or `null` when absent, corrupt or from a newer version. */
    suspend fun read(): SessionSnapshot?

    /**
     * Atomically replaces the snapshot.
     *
     * @return `true` when the new snapshot is on disk; `false` after a failed write, in
     *   which case the previous snapshot is unchanged.
     */
    suspend fun write(snapshot: SessionSnapshot): Boolean
}

/**
 * [SessionSnapshotStore] backed by one binary file in a private directory.
 *
 * # Layout
 *
 * `filesDir/session/session.rcsnap`, created lazily on the first write. Hand-written
 * big-endian record (`DataOutputStream`), no serialization dependency:
 *
 * ```
 * magic           8 bytes  "RCSNAP01"
 * formatVersion   u16      = 1
 * activeTabId     i64
 * nextTabId       i64
 * tabCount        u32      (1..256)
 * per tab:
 *   tabId         i64
 *   keyLen u32 + documentKey UTF-8      (0 = no URI)
 *   nameLen u32 + displayName UTF-8
 *   pathLen u32 + path UTF-8            (0 = no path)
 *   dirty         u8       0/1
 *   caretByte     u32
 *   scrollX       f32
 *   scrollY       f32
 * ```
 *
 * # Write protocol (A9)
 *
 * Same as [com.hbcao.rcode.platform.draft.FileDraftStore]: write `<target>.tmp`, flush,
 * best-effort `sync`, close, then rename over the target. A failed write deletes the
 * temporary file and leaves the previous snapshot untouched.
 *
 * # Threading
 *
 * Methods block on file I/O; callers switch to an I/O dispatcher. Calls on one instance
 * are serialized by a [Mutex].
 */
class FileSessionSnapshotStore(
    private val directory: File,
    private val logger: (String, Throwable?) -> Unit = { _, _ -> },
    /** Injectable for tests; production writes regular files. */
    private val openOutput: (File) -> OutputStream = { FileOutputStream(it) },
    /** Injectable for tests; production uses [File.renameTo] in the same directory. */
    private val rename: (File, File) -> Boolean = { from, to -> from.renameTo(to) },
) : SessionSnapshotStore {
    private val mutex = Mutex()

    override suspend fun read(): SessionSnapshot? =
        mutex.withLock {
            val file = target()
            if (!file.isFile) return@withLock null
            try {
                DataInputStream(BufferedInputStream(FileInputStream(file), BUFFER_SIZE)).use { input ->
                    val snapshot = readSnapshot(input)
                    if (snapshot == null) {
                        logger("session: dropping corrupt snapshot ${file.path}", null)
                        file.delete()
                    }
                    snapshot
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger("session: reading ${file.path} failed; dropping it", e)
                file.delete()
                null
            }
        }

    override suspend fun write(snapshot: SessionSnapshot): Boolean =
        mutex.withLock {
            var temporary: File? = null
            try {
                validate(snapshot)?.let { throw IOException(it) }
                ensureDirectory()
                val target = target()
                temporary = File(directory, target.name + TEMP_SUFFIX)
                if (temporary.exists() && !temporary.delete()) {
                    throw IOException("cannot remove stale ${temporary.path}")
                }
                writeFile(temporary, snapshot)
                if (!rename(temporary, target)) {
                    throw IOException("cannot rename ${temporary.path} to ${target.path}")
                }
                true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                temporary?.delete()
                logger("session: writing the snapshot failed", e)
                false
            }
        }

    /** The reason [snapshot] cannot be written, or `null` when it is valid. */
    private fun validate(snapshot: SessionSnapshot): String? {
        if (snapshot.tabs.isEmpty()) return "a snapshot needs at least one tab"
        if (snapshot.tabs.size > MAX_TABS) return "too many tabs: ${snapshot.tabs.size}"
        val ids = snapshot.tabs.map { it.tabId }.toSet()
        if (ids.size != snapshot.tabs.size) return "duplicate tab ids"
        if (snapshot.tabs.any { it.tabId <= 0 }) return "tab ids must be positive"
        if (snapshot.activeTabId !in ids) return "active tab ${snapshot.activeTabId} is not in the snapshot"
        if (snapshot.nextTabId <= ids.max()) return "next tab id ${snapshot.nextTabId} is not above every tab"
        if (snapshot.tabs.any { !it.scrollX.isFinite() || !it.scrollY.isFinite() }) return "non-finite scroll offset"
        if (snapshot.tabs.any { it.caretByte < 0 }) return "negative caret offset"
        return null
    }

    private fun ensureDirectory() {
        if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) {
            throw IOException("cannot create session directory ${directory.path}")
        }
    }

    private fun target(): File = File(directory, FILE_NAME)

    private fun writeFile(
        file: File,
        snapshot: SessionSnapshot,
    ) {
        val raw = openOutput(file)
        try {
            val output = DataOutputStream(BufferedOutputStream(raw, BUFFER_SIZE))
            output.write(MAGIC)
            output.writeShort(FORMAT_VERSION)
            output.writeLong(snapshot.activeTabId)
            output.writeLong(snapshot.nextTabId)
            output.writeInt(snapshot.tabs.size)
            for (tab in snapshot.tabs) {
                output.writeLong(tab.tabId)
                writeBytes(output, tab.documentKey?.uri.orEmpty(), MAX_DOCUMENT_KEY_BYTES)
                writeBytes(output, tab.displayName, MAX_NAME_BYTES)
                writeBytes(output, tab.path.orEmpty(), MAX_PATH_BYTES)
                output.writeByte(if (tab.dirty) 1 else 0)
                output.writeInt(tab.caretByte)
                output.writeFloat(tab.scrollX)
                output.writeFloat(tab.scrollY)
            }
            output.flush()
            syncIfPossible(raw)
        } finally {
            raw.close()
        }
    }

    private fun readSnapshot(input: DataInputStream): SessionSnapshot? {
        val magic = ByteArray(MAGIC.size)
        input.readFully(magic)
        if (!magic.contentEquals(MAGIC)) return null
        if (input.readUnsignedShort() != FORMAT_VERSION) return null
        val activeTabId = input.readLong()
        val nextTabId = input.readLong()
        val tabCount = input.readInt()
        if (tabCount !in 1..MAX_TABS) return null

        val tabs = ArrayList<SessionTab>(tabCount)
        repeat(tabCount) {
            val tabId = input.readLong()
            val documentKey = readString(input, MAX_DOCUMENT_KEY_BYTES, allowEmpty = true) ?: return null
            val displayName = readString(input, MAX_NAME_BYTES, allowEmpty = false) ?: return null
            val path = readString(input, MAX_PATH_BYTES, allowEmpty = true) ?: return null
            val dirty =
                when (input.readUnsignedByte()) {
                    0 -> false
                    1 -> true
                    else -> return null
                }
            val caretByte = input.readInt()
            val scrollX = input.readFloat()
            val scrollY = input.readFloat()
            if (tabId <= 0 || caretByte < 0) return null
            if (!scrollX.isFinite() || !scrollY.isFinite()) return null
            tabs +=
                SessionTab(
                    tabId = tabId,
                    documentKey = documentKey.ifEmpty { null }?.let(::DocumentKey),
                    displayName = displayName,
                    path = path.ifEmpty { null },
                    dirty = dirty,
                    caretByte = caretByte,
                    scrollX = scrollX,
                    scrollY = scrollY,
                )
        }

        val snapshot = SessionSnapshot(activeTabId = activeTabId, nextTabId = nextTabId, tabs = tabs)
        return if (validate(snapshot) == null) snapshot else null
    }

    private fun writeBytes(
        output: DataOutputStream,
        value: String,
        limit: Int,
    ) {
        val bytes = value.toByteArray(Charsets.UTF_8)
        if (bytes.size > limit) {
            throw IOException("snapshot field is ${bytes.size} bytes, over the $limit-byte limit")
        }
        output.writeInt(bytes.size)
        output.write(bytes)
    }

    private fun readString(
        input: DataInputStream,
        limit: Int,
        allowEmpty: Boolean,
    ): String? {
        val length = input.readInt()
        if (length < 0 || length > limit) return null
        if (length == 0) return if (allowEmpty) "" else null
        val bytes = ByteArray(length)
        input.readFully(bytes)
        return String(bytes, Charsets.UTF_8)
    }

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

    internal companion object {
        /** File magic of the container format. */
        internal val MAGIC = "RCSNAP01".toByteArray(Charsets.US_ASCII)

        internal const val FORMAT_VERSION = 1

        internal const val FILE_NAME = "session.rcsnap"
        internal const val TEMP_SUFFIX = ".tmp"

        internal const val MAX_TABS = 256
        internal const val MAX_DOCUMENT_KEY_BYTES = 8 * 1024
        internal const val MAX_NAME_BYTES = 4 * 1024
        internal const val MAX_PATH_BYTES = 32 * 1024

        private const val BUFFER_SIZE = 64 * 1024
    }
}
