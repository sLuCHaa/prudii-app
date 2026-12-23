package com.prudii.mail.mail.send

import com.prudii.mail.data.db.FolderRole
import com.prudii.mail.mail.imap.ImapClient
import com.prudii.mail.mail.imap.ImapConfigLookup
import com.prudii.mail.mail.imap.ImapException
import com.prudii.mail.mail.imap.ImapMailbox
import com.prudii.mail.mail.imap.MailFlag
import kotlinx.coroutines.CancellationException

/**
 * The Sent folder of an IMAP account, found by its role. Gmail keeps its own copy: it is looked for, never written.
 * One connection per call.
 */
class ImapSentBox(
    private val client: ImapClient,
    private val configs: ImapConfigLookup,
    private val clock: () -> Long = System::currentTimeMillis,
) : SentBox {
    override val canLook = true

    override suspend fun find(mail: OutgoingMail): Lookup {
        val config = config(mail) ?: return Lookup.UNKNOWN
        return try {
            client.mailbox(config) {
                val path = sentPath() ?: return@mailbox Lookup.MISSING
                if (isThere(path, mail)) Lookup.FOUND else Lookup.MISSING
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: ImapException) {
            Lookup.UNKNOWN
        }
    }

    override suspend fun file(mail: OutgoingMail): Filed {
        val config = config(mail) ?: return Filed.LATER
        return try {
            client.mailbox(config) {
                // Gmail files the mail itself, and a second copy would show twice. Its folder may be hidden from IMAP.
                if (isGmail) return@mailbox Filed.DONE
                val path = sentPath() ?: return@mailbox Filed.NO_FOLDER
                if (isThere(path, mail)) return@mailbox Filed.DONE
                append(path, setOf(MailFlag.SEEN.atom), clock(), copyLength(mail)) { writeCopy(mail, it) }
                Filed.DONE
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: ImapException) {
            Filed.LATER
        }
    }

    /** Null also when the stored login cannot be read right now. */
    private suspend fun config(mail: OutgoingMail) = try {
        configs.config(mail.accountId)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    private suspend fun ImapMailbox.sentPath(): String? =
        folders().firstOrNull { it.role == FolderRole.SENT && it.selectable }?.path

    private suspend fun ImapMailbox.isThere(path: String, mail: OutgoingMail): Boolean {
        open(path, writable = false)
        return uidsByMessageId(mail.messageId).isNotEmpty()
    }
}
