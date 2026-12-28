package com.prudii.mail

import com.prudii.mail.data.db.AttachmentInfo
import com.prudii.mail.mail.MailContentLoader
import com.prudii.mail.mail.PartResult
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Loaded attachments on the device. The file name is fixed (`<mailId>/<number>`): the name from the mail is only for
 * display and sharing, see [shareName]. When the size passes [limitBytes], the files that were not used for the
 * longest time go first; the file that was just opened never does.
 */
class PartCache(
    private val root: File,
    private val loader: MailContentLoader,
    private val limitBytes: Long = 200L shl 20,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val locks = ConcurrentHashMap<String, Mutex>()

    /** Counts what the load of this part has written so far; for the progress of the attachment row. */
    @Volatile var onProgress: (mailId: Long, part: AttachmentInfo, bytes: Long) -> Unit = { _, _, _ -> }

    suspend fun get(mailId: Long, part: AttachmentInfo): PartResult {
        val file = fileOf(mailId, part)
        // One load per part: a second tap waits for the first.
        return locks.getOrPut(file.path) { Mutex() }.withLock {
            val result = if (file.isFile && file.length() > 0) {
                PartResult.Ready(file)
            } else {
                loader.part(mailId, part, file) { onProgress(mailId, part, it) }
            }
            if (result is PartResult.Ready) {
                file.setLastModified(clock())
                trim(except = file)
            }
            result
        }
    }

    /** The file if it is here; loads nothing. Being shown counts as being used. */
    fun cached(mailId: Long, part: AttachmentInfo): File? =
        fileOf(mailId, part).takeIf { it.isFile && it.length() > 0 }?.also { it.setLastModified(clock()) }

    /** Whether the mail was fetched again for its missing pictures (and that worked): this is kept with its parts, so it is asked once, not at every opening. */
    fun refetched(mailId: Long): Boolean = File(File(root, mailId.toString()), REFETCHED).isFile

    fun markRefetched(mailId: Long) {
        val dir = File(root, mailId.toString())
        if (dir.isDirectory || dir.mkdirs()) runCatching { File(dir, REFETCHED).createNewFile() }
    }

    fun size(): Long = root.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    fun clear() {
        root.deleteRecursively()
    }

    /** The files of mails that are gone (a deleted account, a removed mail). */
    fun drop(mailIds: Collection<Long>) {
        for (id in mailIds) File(root, id.toString()).deleteRecursively()
    }

    private fun fileOf(mailId: Long, part: AttachmentInfo): File = File(File(root, mailId.toString()), numberOf(part))

    private fun trim(except: File) {
        val files = root.walkTopDown().filter { it.isFile && !it.name.endsWith(".part") && it.name != REFETCHED }.toMutableList()
        var total = files.sumOf { it.length() }
        if (total <= limitBytes) return
        for (file in files.sortedBy { it.lastModified() }) {
            if (total <= limitBytes) break
            // Neither the file that was just opened nor the others of its mail: the viewer may show them next.
            if (file == except || file.parentFile == except.parentFile) continue
            total -= file.length()
            file.delete()
            file.parentFile?.takeIf { it.list().isNullOrEmpty() }?.delete()
        }
    }

    private fun numberOf(part: AttachmentInfo): String {
        val digest = MessageDigest.getInstance("SHA-256").digest((part.part ?: part.name).toByteArray())
        return digest.take(8).joinToString("") { "%02x".format(it) }
    }
}

/** An empty file beside the parts of a mail; the other names are 16 hex digits. */
private const val REFETCHED = "refetched"

private val ENDINGS = mapOf(
    "application/pdf" to "pdf", "image/jpeg" to "jpg", "image/png" to "png", "image/gif" to "gif", "image/webp" to "webp",
    "text/plain" to "txt", "text/html" to "html", "application/zip" to "zip", "message/rfc822" to "eml",
)

/**
 * A name that is safe to hand to another app: no folders, no control characters, at most 100 characters, never empty,
 * and with an ending (taken from the type if the name has none). [taken] are the names already given in this mail.
 */
fun shareName(name: String, mime: String, taken: Set<String> = emptySet()): String {
    val last = name.substringAfterLast('/').substringAfterLast('\\')
    var clean = last.filter { it >= ' ' && it != '\u007f' && it !in "<>:\"|?*" }.trim().trim('.')
    if (clean.isEmpty()) clean = "attachment"
    if ('.' !in clean) ENDINGS[mime.lowercase(Locale.ROOT)]?.let { clean += ".$it" }
    if (clean.length > 100) {
        val ending = clean.substringAfterLast('.', "").takeIf { it.length in 1..10 }
        clean = if (ending == null) clean.take(100) else clean.substringBeforeLast('.').take(99 - ending.length) + "." + ending
    }
    if (clean !in taken) return clean
    val stem = clean.substringBeforeLast('.', clean)
    val ending = clean.substringAfterLast('.', "").let { if (it.isEmpty() || stem == clean) "" else ".$it" }
    var n = 2
    while ("$stem ($n)$ending" in taken) n++
    return "$stem ($n)$ending"
}
