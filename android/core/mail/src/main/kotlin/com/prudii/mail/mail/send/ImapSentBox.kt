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
        val config = configs.config(mail.accountId) ?: return Lookup.UNKNOWN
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
        val config = configs.config(mail.accountId) ?: return Filed.LATER
        return try {
            client.mailbox(config) {
                val path = sentPath() ?: return@mailbox Filed.NO_FOLDER
                // Gmail files the mail itself, and a second copy would show twice.
                if (isGmail || isThere(path, mail)) return@mailbox Filed.DONE
                append(path, setOf(MailFlag.SEEN.atom), clock(), copyLength(mail)) { writeCopy(mail, it) }
                Filed.DONE
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: ImapException) {
            Filed.LATER
        }
    }

    private suspend fun ImapMailbox.sentPath(): String? =
        folders().firstOrNull { it.role == FolderRole.SENT && it.selectable }?.path

    private suspend fun ImapMailbox.isThere(path: String, mail: OutgoingMail): Boolean {
        open(path, writable = false)
        return uidsByMessageId(mail.messageId).isNotEmpty()
    }
}
