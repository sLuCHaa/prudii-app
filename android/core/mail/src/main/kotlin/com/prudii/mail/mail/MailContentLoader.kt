package com.prudii.mail.mail

import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.AccountLocks
import com.prudii.mail.data.MailStore
import com.prudii.mail.data.NewMail
import com.prudii.mail.data.db.AppDatabase
import com.prudii.mail.data.db.AttachmentInfo
import com.prudii.mail.mail.graph.GraphCalls
import com.prudii.mail.mail.graph.GraphException
import com.prudii.mail.mail.graph.GraphGoneException
import com.prudii.mail.mail.graph.GraphLoginException
import com.prudii.mail.mail.graph.GraphUnavailableException
import com.prudii.mail.mail.imap.ImapClient
import com.prudii.mail.mail.imap.ImapConfigLookup
import com.prudii.mail.mail.imap.ImapException
import com.prudii.mail.mail.imap.ImapLoginException
import com.prudii.mail.mail.imap.ImapRefusedException
import com.prudii.mail.mail.imap.ImapUnavailableException
import com.prudii.mail.mail.pop3.Pop3Files
import com.prudii.mail.mail.pop3.extractRawPart
import com.prudii.mail.mail.pop3.parseRawMail
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

sealed interface PartResult {
    data class Ready(val file: File) : PartResult
    data object Offline : PartResult

    /** The mail or the part is no longer on the server. */
    data object Gone : PartResult
    data object NoSpace : PartResult
    data object NeedsLogin : PartResult
    data object Failed : PartResult
}

interface MailContentLoader {
    /** Writes the decoded bytes to [target]; nothing is left behind if it does not work or is cancelled. */
    suspend fun part(mailId: Long, part: AttachmentInfo, target: File, onBytes: (Long) -> Unit): PartResult

    /** For rows with complete = false: fetches text, HTML and details again. False: not possible now. */
    suspend fun complete(mailId: Long): Boolean

    /**
     * Like [complete], but also for a row that is complete: the parts of the mail are read again, so a row stored with the
     * older rules gets the pictures it was missing. Nothing is written when the server's answer has no HTML. False: nothing
     * changed.
     */
    suspend fun refresh(mailId: Long): Boolean = false
}

/** A write to the target failed (full storage); never a fault of the server. */
class SinkException(cause: IOException) : IOException(cause.message, cause)

/** Turns every write error into a [SinkException], and counts what is written. */
private class GuardedOutput(private val out: OutputStream, private val onBytes: (Long) -> Unit) : OutputStream() {
    private var total = 0L

    override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

    override fun write(b: ByteArray, off: Int, len: Int) {
        try {
            out.write(b, off, len)
        } catch (e: IOException) {
            throw SinkException(e)
        }
        total += len
        onBytes(total)
    }

    override fun flush() = try {
        out.flush()
    } catch (e: IOException) {
        throw SinkException(e)
    }
}

/**
 * Loads parts and missing details from the server, under the lock of the account. A part is written to a temporary file
 * beside the target and moved when it is whole, so a failed or cancelled load leaves no half file.
 */
class DefaultMailContentLoader(
    private val db: AppDatabase,
    private val store: MailStore,
    private val locks: AccountLocks,
    private val imap: ImapClient,
    private val imapConfigs: ImapConfigLookup,
    private val graph: GraphCalls,
    private val pop3Files: Pop3Files,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : MailContentLoader {
    override suspend fun part(mailId: Long, part: AttachmentInfo, target: File, onBytes: (Long) -> Unit): PartResult =
        withContext(io) {
            val mail = db.mailDao().byId(mailId) ?: return@withContext PartResult.Gone
            val section = part.part ?: return@withContext PartResult.Failed
            val kind = db.accountDao().accounts().find { it.id == mail.accountId }?.kind ?: return@withContext PartResult.Gone
            val temp = File(target.parentFile, target.name + ".part")
            try {
                target.parentFile?.mkdirs()
                val result = locks.withAccount(mail.accountId) {
                    FileOutputStream(temp).use { file ->
                        val out = GuardedOutput(file, onBytes)
                        when (kind) {
                            AccountKind.IMAP, AccountKind.GMAIL ->
                                imapPart(mail.accountId, mail.folderId, mail.remoteId, section, part.encoding, out)
                            AccountKind.OUTLOOK -> graphPart(mail.accountId, mail.remoteId, section, out)
                            AccountKind.POP3 -> pop3Part(mail.accountId, mailId, section, out)
                        }
                    }
                }
                if (result != null) return@withContext result
                Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
                PartResult.Ready(target)
            } catch (e: CancellationException) {
                throw e
            } catch (_: SinkException) {
                PartResult.NoSpace
            } catch (_: IOException) {
                PartResult.Failed
            } finally {
                temp.delete()
            }
        }

    /** Null: the bytes are written. */
    private suspend fun imapPart(
        accountId: String, folderId: Long, remoteId: String?, section: String, encoding: String?, out: OutputStream,
    ): PartResult? {
        val uid = remoteId?.toLongOrNull() ?: return PartResult.Gone
        val config = imapConfigs.config(accountId) ?: return PartResult.NeedsLogin
        val folder = db.folderDao().folder(folderId) ?: return PartResult.Gone
        return try {
            imap.mailbox(config) {
                open(folder.path, writable = false)
                if (uid !in flags(uid, uid)) return@mailbox PartResult.Gone
                part(uid, section, encoding, out)
                null
            }
        } catch (_: ImapLoginException) {
            PartResult.NeedsLogin
        } catch (_: ImapRefusedException) {
            PartResult.Gone
        } catch (_: ImapUnavailableException) {
            PartResult.Offline
        } catch (_: ImapException) {
            PartResult.Failed
        }
    }

    private suspend fun graphPart(accountId: String, remoteId: String?, attachmentId: String, out: OutputStream): PartResult? {
        val id = remoteId ?: return PartResult.Gone
        return try {
            graph.call(accountId) { token -> attachment(token, id, attachmentId, out) }
            null
        } catch (_: GraphLoginException) {
            PartResult.NeedsLogin
        } catch (_: GraphGoneException) {
            PartResult.Gone
        } catch (_: GraphUnavailableException) {
            PartResult.Offline
        } catch (_: GraphException) {
            PartResult.Failed
        }
    }

    private suspend fun pop3Part(accountId: String, mailId: Long, section: String, out: OutputStream): PartResult? {
        val index = section.toIntOrNull() ?: return PartResult.Failed
        val row = db.pop3MailDao().byMailId(mailId) ?: return PartResult.Gone
        val source = row.source ?: return PartResult.Gone
        val file = pop3Files.file(accountId, source)
        if (!file.isFile) return PartResult.Gone
        return if (extractRawPart(file, index, out)) null else PartResult.Gone
    }

    override suspend fun complete(mailId: Long): Boolean = reload(mailId, force = false)

    override suspend fun refresh(mailId: Long): Boolean = reload(mailId, force = true)

    private suspend fun reload(mailId: Long, force: Boolean): Boolean = withContext(io) {
        val mail = db.mailDao().byId(mailId) ?: return@withContext false
        if (mail.complete && !force) return@withContext true
        val kind = db.accountDao().accounts().find { it.id == mail.accountId }?.kind ?: return@withContext false
        try {
            locks.withAccount(mail.accountId) {
                val fresh = when (kind) {
                    AccountKind.IMAP, AccountKind.GMAIL -> imapMail(mail.accountId, mail.folderId, mail.remoteId)
                    AccountKind.OUTLOOK -> mail.remoteId?.let { id -> graph.call(mail.accountId) { token -> message(token, id) } }
                    AccountKind.POP3 -> pop3Mail(mail.accountId, mailId)
                }
                if (fresh == null || (force && fresh.html == null)) {
                    false
                } else {
                    store.completeMail(mailId, fresh)
                    true
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
    }

    private suspend fun imapMail(accountId: String, folderId: Long, remoteId: String?): NewMail? {
        val uid = remoteId?.toLongOrNull() ?: return null
        val config = imapConfigs.config(accountId) ?: return null
        val folder = db.folderDao().folder(folderId) ?: return null
        return imap.mailbox(config) {
            open(folder.path, writable = false)
            mails(listOf(uid)).firstOrNull()
        }
    }

    private suspend fun pop3Mail(accountId: String, mailId: Long): NewMail? {
        val row = db.pop3MailDao().byMailId(mailId) ?: return null
        val source = row.source ?: return null
        val file = pop3Files.file(accountId, source)
        if (!file.isFile) return null
        return parseRawMail(file, source.removeSuffix(".eml"), row.date ?: 0L)
    }
}
