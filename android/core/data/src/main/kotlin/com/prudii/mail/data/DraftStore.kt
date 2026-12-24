package com.prudii.mail.data

import androidx.room.withTransaction
import com.prudii.mail.data.db.AppDatabase
import com.prudii.mail.data.db.DraftEntity
import com.prudii.mail.data.db.DraftFileEntity
import com.prudii.mail.data.db.FileState
import java.io.File
import java.io.FilterOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine

const val MAX_FILES_BYTES = 25L * 1024 * 1024
private const val STRAY_AGE_MILLIS = 3600_000L

/** The draft's own copy of the HTML signature, in its folder. An empty file means: left out for this mail. */
const val SIGNATURE_FILE = "signature.html"

data class DraftWithFiles(val draft: DraftEntity, val files: List<DraftFileEntity>) {
    override fun toString() = "DraftWithFiles(redacted)"
}

sealed interface AddResult {
    data class Added(val fileId: Long) : AddResult
    data object TooLarge : AddResult
    data object NoSpace : AddResult
    data object Unreadable : AddResult
}

private class LimitExceeded : IOException()

/** Counts what is written and stops once [room] bytes are exceeded; remembers a failed write (full storage). */
private class LimitedStream(out: OutputStream, private val room: Long) : FilterOutputStream(out) {
    var written = 0L
        private set
    var writeFailed = false
        private set

    private fun add(n: Int) {
        written += n
        if (written > room) throw LimitExceeded()
    }

    private inline fun guarded(block: () -> Unit) {
        try { block() } catch (e: LimitExceeded) { throw e } catch (e: IOException) { if (e.looksFull()) writeFailed = true; throw e }
    }

    override fun write(b: Int) { add(1); guarded { out.write(b) } }
    override fun write(b: ByteArray, off: Int, len: Int) { add(len); guarded { out.write(b, off, len) } }
    override fun flush() = guarded { out.flush() }
    override fun close() = guarded { super.close() }
}

/**
 * Drafts on the device. Files live in `root/<draftId>/<uuid>`; the name the user sees is only in the database. A draft with a
 * row in the outbox is read-only. Nothing here logs or throws with names, addresses or texts.
 */
class DraftStore(private val db: AppDatabase, private val root: File, private val clock: () -> Long) {
    private val dao get() = db.draftDao()

    suspend fun create(draft: DraftEntity): Long {
        val now = clock()
        val id = dao.insert(draft.copy(id = 0, createdAt = now, updatedAt = now))
        File(root, id.toString()).mkdirs()
        return id
    }

    /** The draft and its loading rows in one transaction: a draft cannot be left without the files it was made to carry. */
    suspend fun createWithPending(draft: DraftEntity, files: List<(draftId: Long) -> DraftFileEntity>): Long {
        val now = clock()
        val id = db.withTransaction {
            val id = dao.insert(draft.copy(id = 0, createdAt = now, updatedAt = now))
            for (file in files) dao.insertFile(file(id).copy(id = 0, draftId = id, bytes = 0, file = null, originalFile = null, originalBytes = null, state = FileState.LOADING))
            id
        }
        File(root, id.toString()).mkdirs()
        return id
    }

    /**
     * Files that other apps offered carry no source to load from again. If the process ended while they were loading, the row would
     * stay LOADING for good; at the start of a process nobody is loading any more, so they become FAILED (the user can remove them).
     */
    suspend fun failOrphans(): Int = db.withTransaction {
        val rows = dao.filesIn(FileState.LOADING).filter { it.source == null }
        rows.forEach { dao.updateFile(it.copy(state = FileState.FAILED)) }
        rows.size
    }

    fun draft(id: Long): Flow<DraftWithFiles?> =
        combine(dao.watch(id), dao.watchFiles(id)) { d, f -> d?.let { DraftWithFiles(it, f) } }

    /** Without those in the outbox, newest first. */
    fun openDrafts(): Flow<List<DraftWithFiles>> = combine(dao.watchOpen(), dao.watchOpenFiles()) { drafts, files ->
        val byDraft = files.groupBy { it.draftId }
        drafts.map { DraftWithFiles(it, byDraft[it.id].orEmpty()) }
    }

    /** False: it is in the outbox or gone; nothing was changed. */
    suspend fun save(draft: DraftEntity): Boolean = db.withTransaction {
        val stored = editable(draft.id) ?: return@withTransaction false
        dao.update(
            stored.copy(
                accountId = draft.accountId, originalId = draft.originalId, inReplyTo = draft.inReplyTo, references = draft.references, to = draft.to, cc = draft.cc,
                bcc = draft.bcc, subject = draft.subject, text = draft.text, quoteText = draft.quoteText, quoteHtml = draft.quoteHtml,
                updatedAt = clock(),
            ),
        )
        true
    }

    suspend fun addFile(draftId: Long, name: String, mime: String, original: File? = null, fill: suspend (OutputStream) -> Unit): AddResult {
        if (editable(draftId) == null) return AddResult.Unreadable
        val dir = dirOf(draftId)
        var storedOriginal: String? = null
        var storedOriginalBytes: Long? = null
        val copy = writeFile(dir, draftId, 0, fill)
        if (copy.result != null) return copy.result
        try {
            if (original != null) {
                val target = File(dir, UUID.randomUUID().toString())
                try {
                    original.inputStream().use { input -> File(dir, "${target.name}.part").also { part ->
                        part.outputStream().use { input.copyTo(it) }
                        if (!part.renameTo(target)) throw IOException()
                    } }
                } catch (e: IOException) {
                    File(dir, "${target.name}.part").delete()
                    throw e
                }
                storedOriginal = target.name
                storedOriginalBytes = target.length()
            }
            val id = db.withTransaction {
                if (editable(draftId) == null) return@withTransaction null
                if (dao.outgoingBytes(draftId) + copy.bytes > MAX_FILES_BYTES) return@withTransaction -1L
                dao.insertFile(
                    DraftFileEntity(
                        draftId = draftId, name = name, mime = mime, bytes = copy.bytes, file = copy.name, originalFile = storedOriginal,
                        originalBytes = storedOriginalBytes, useOriginal = false, locationRemoved = false, contentId = null, state = FileState.READY, source = null,
                    ),
                )
            }
            if (id == null || id < 0) {
                File(dir, copy.name).delete(); storedOriginal?.let { File(dir, it).delete() }
                return if (id == null) AddResult.Unreadable else AddResult.TooLarge
            }
            return AddResult.Added(id)
        } catch (e: IOException) {
            File(dir, copy.name).delete(); storedOriginal?.let { File(dir, it).delete() }
            return if (e.looksFull()) AddResult.NoSpace else AddResult.Unreadable
        } catch (e: Throwable) {
            File(dir, copy.name).delete(); storedOriginal?.let { File(dir, it).delete() }
            throw e
        }
    }

    /** Rows in LOADING, for files that come from the original mail. */
    suspend fun addPending(draftId: Long, files: List<DraftFileEntity>): List<Long> = db.withTransaction {
        if (editable(draftId) == null) return@withTransaction emptyList()
        files.map {
            dao.insertFile(it.copy(id = 0, draftId = draftId, bytes = 0, file = null, originalFile = null, originalBytes = null, state = FileState.LOADING))
        }
    }

    /** READY afterwards, FAILED if it did not work. */
    suspend fun fillFile(fileId: Long, fill: suspend (OutputStream) -> Unit): AddResult {
        val row = dao.file(fileId) ?: return AddResult.Unreadable
        if (editable(row.draftId) == null) return AddResult.Unreadable
        val dir = dirOf(row.draftId)
        val copy = writeFile(dir, row.draftId, fileId, fill)
        if (copy.result != null) {
            db.withTransaction { markFailed(fileId) }
            return copy.result
        }
        var old: String? = null
        var result: AddResult = AddResult.Unreadable
        db.withTransaction {
            val current = dao.file(fileId)
            if (current == null || editable(current.draftId) == null) return@withTransaction
            if (dao.outgoingBytes(current.draftId, fileId) + copy.bytes > MAX_FILES_BYTES) {
                markFailed(fileId)
                result = AddResult.TooLarge
                return@withTransaction
            }
            old = current.file
            dao.updateFile(current.copy(file = copy.name, bytes = copy.bytes, state = FileState.READY))
            result = AddResult.Added(fileId)
        }
        if (result !is AddResult.Added) {
            File(dir, copy.name).delete()
            return result
        }
        old?.let { File(dir, it).delete() }
        return result
    }

    /** A file that could not be loaded from the original goes back to LOADING. False: nothing to retry. */
    suspend fun reload(fileId: Long): Boolean = db.withTransaction {
        val row = dao.file(fileId) ?: return@withTransaction false
        if (editable(row.draftId) == null || row.state != FileState.FAILED || row.source == null) return@withTransaction false
        dao.updateFile(row.copy(state = FileState.LOADING))
        true
    }

    /** Only while the draft can still be changed. */
    private suspend fun markFailed(fileId: Long) {
        val row = dao.file(fileId) ?: return
        if (editable(row.draftId) != null) dao.updateFile(row.copy(state = FileState.FAILED))
    }

    /** Changes the details of a file, not its content. */
    suspend fun setFile(file: DraftFileEntity): Boolean = db.withTransaction {
        val stored = dao.file(file.id) ?: return@withTransaction false
        if (editable(stored.draftId) == null) return@withTransaction false
        val useOriginal = file.useOriginal && stored.originalFile != null
        val updated = stored.copy(name = file.name, mime = file.mime, useOriginal = useOriginal, locationRemoved = file.locationRemoved, contentId = file.contentId)
        val size = if (useOriginal && stored.originalBytes != null) stored.originalBytes else stored.bytes
        if (dao.outgoingBytes(stored.draftId, stored.id) + size > MAX_FILES_BYTES) return@withTransaction false
        dao.updateFile(updated)
        true
    }

    suspend fun removeFile(fileId: Long) {
        val row = db.withTransaction {
            val row = dao.file(fileId) ?: return@withTransaction null
            if (editable(row.draftId) == null) return@withTransaction null
            dao.deleteFile(fileId)
            row
        } ?: return
        val dir = dirOf(row.draftId)
        row.file?.let { File(dir, it).delete() }
        row.originalFile?.let { File(dir, it).delete() }
    }

    suspend fun discard(draftId: Long): Boolean {
        val done = db.withTransaction {
            if (editable(draftId) == null) return@withTransaction false
            dao.delete(draftId)
            true
        }
        if (done) dirOf(draftId).deleteRecursively()
        return done
    }

    /** Files without a row, older than one hour. */
    suspend fun sweep() {
        val limit = clock() - STRAY_AGE_MILLIS
        for (dir in root.listFiles { f -> f.isDirectory }.orEmpty()) {
            val known = dir.name.toLongOrNull()?.let { dao.fileNames(it).toSet() }.orEmpty()
            for (f in dir.listFiles().orEmpty()) {
                if (f.name != SIGNATURE_FILE && f.name !in known && f.lastModified() < limit) f.delete()
            }
            if (dir.name.toLongOrNull()?.let { dao.byId(it) } == null && dir.listFiles().isNullOrEmpty()) dir.delete()
        }
    }

    /** The draft's HTML signature; null: no copy yet, empty: left out for this mail. A text that cannot be read counts as none. */
    suspend fun signatureHtml(draftId: Long): String? {
        val file = File(dirOf(draftId), SIGNATURE_FILE)
        return try {
            if (file.isFile) file.readText(Charsets.UTF_8) else null
        } catch (_: IOException) {
            null
        }
    }

    /** Stores the copy ([html] null: removes it, empty: the marker "left out"). False: the draft is not editable. */
    suspend fun setSignatureHtml(draftId: Long, html: String?): Boolean {
        if (editable(draftId) == null) return false
        val dir = dirOf(draftId)
        val file = File(dir, SIGNATURE_FILE)
        if (html == null) {
            file.delete()
            return true
        }
        dir.mkdirs()
        val part = File(dir, "$SIGNATURE_FILE.part")
        try {
            part.writeText(html, Charsets.UTF_8)
            if (!part.renameTo(file)) {
                file.delete()
                if (!part.renameTo(file)) return false
            }
            return true
        } catch (_: IOException) {
            return false
        } finally {
            part.delete()
        }
    }

    private suspend fun editable(draftId: Long): DraftEntity? {
        val draft = dao.byId(draftId) ?: return null
        return if (dao.outboxRows(draftId) == 0) draft else null
    }

    private fun dirOf(draftId: Long) = File(root, draftId.toString())

    private class Written(val name: String = "", val bytes: Long = 0, val result: AddResult? = null)

    /** Writes to `<uuid>.part`, then renames. Stops once the draft would be over the limit. [exceptId] leaves one file out of the sum. */
    private suspend fun writeFile(dir: File, draftId: Long, exceptId: Long, fill: suspend (OutputStream) -> Unit): Written {
        val room = MAX_FILES_BYTES - dao.outgoingBytes(draftId, exceptId)
        val name = UUID.randomUUID().toString()
        val part = File(dir, "$name.part")
        var stream: LimitedStream? = null
        try {
            dir.mkdirs()
            stream = LimitedStream(part.outputStream(), room)
            stream.use { fill(it) }
            if (!part.renameTo(File(dir, name))) throw IOException()
            return Written(name, File(dir, name).length())
        } catch (e: LimitExceeded) {
            part.delete(); return Written(result = AddResult.TooLarge)
        } catch (e: CancellationException) {
            part.delete(); throw e
        } catch (e: IOException) {
            part.delete()
            return Written(result = if (stream?.writeFailed == true || e.looksFull()) AddResult.NoSpace else AddResult.Unreadable)
        } catch (e: Throwable) {
            part.delete(); return Written(result = AddResult.Unreadable)
        }
    }

}

fun IOException.looksFull() = message.orEmpty().let { it.contains("ENOSPC") || it.contains("No space", ignoreCase = true) }
