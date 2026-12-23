package com.prudii.mail.mail.imap

import com.prudii.mail.mail.ActionResult
import com.prudii.mail.mail.RemoteActions
import com.prudii.mail.mail.RemoteMailRef

/**
 * The actions on an IMAP server, each on one connection. Mails are found by UID; the Message-ID
 * only decides whether an earlier, unanswered move did arrive.
 */
class ImapActions(
    private val client: ImapClient,
    private val configs: ImapConfigLookup,
) : RemoteActions {
    override suspend fun markRead(accountId: String, mail: RemoteMailRef, read: Boolean) =
        flag(accountId, mail, MailFlag.SEEN, read)

    override suspend fun star(accountId: String, mail: RemoteMailRef, starred: Boolean) =
        flag(accountId, mail, MailFlag.FLAGGED, starred)

    private suspend fun flag(accountId: String, mail: RemoteMailRef, flag: MailFlag, on: Boolean) =
        session(accountId) {
            val uid = mail.remoteId.toLongOrNull() ?: return@session ActionResult.Gone
            open(mail.folderPath, writable = true)
            if (!isThere(uid)) return@session ActionResult.Gone
            setFlag(uid, flag, on)
            ActionResult.Done
        }

    override suspend fun delete(accountId: String, mail: RemoteMailRef) = session(accountId) {
        val uid = mail.remoteId.toLongOrNull() ?: return@session ActionResult.Gone
        open(mail.folderPath, writable = true)
        if (!isThere(uid)) return@session ActionResult.Gone
        removeFromFolder(uid)
        ActionResult.Done
    }

    override suspend fun move(accountId: String, mail: RemoteMailRef, targetPath: String) = session(accountId) {
        val uid = mail.remoteId.toLongOrNull() ?: return@session ActionResult.Gone
        // An earlier try may have got through without its answer: look in the target first.
        val inTarget = if (mail.knownAttempts > 0 && !mail.messageId.isNullOrBlank()) {
            // SELECT, not EXAMINE: a target the server refuses is a refusal, which counts.
            open(targetPath, writable = true)
            uidsByMessageId(mail.messageId).size
        } else {
            0
        }
        open(mail.folderPath, writable = true)
        when {
            !isThere(uid) ->
                // Exactly one match is our copy. None, or several, prove nothing.
                if (inTarget == 1) ActionResult.Done else ActionResult.Gone
            // Several matches: our copy can not be told from the others. Remove nothing.
            inTarget >= 2 -> ActionResult.Gone
            inTarget == 1 -> {
                // The copy is there, the original is not removed yet. Never copy again.
                removeFromFolder(uid)
                ActionResult.Done
            }
            else -> {
                move(uid, targetPath)
                ActionResult.Done
            }
        }
    }

    /** \Deleted mails count as gone; they only wait for the server to expunge them. */
    private suspend fun ImapMailbox.isThere(uid: Long) = uid in flags(uid, uid)

    /** Marks this mail, and expunges exactly it where the server can. */
    private suspend fun ImapMailbox.removeFromFolder(uid: Long) {
        setFlag(uid, MailFlag.DELETED, true)
        expunge(uid)
    }

    private suspend fun session(accountId: String, work: suspend ImapMailbox.() -> ActionResult): ActionResult {
        val config = configs.config(accountId) ?: return ActionResult.NeedsLogin
        return try {
            client.mailbox(config, work)
        } catch (_: ImapLoginException) {
            ActionResult.NeedsLogin
        } catch (e: ImapRefusedException) {
            if (e.temporary) ActionResult.RetryLater else ActionResult.Refused
        } catch (_: ImapException) {
            ActionResult.RetryLater
        }
    }
}
