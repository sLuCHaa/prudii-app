package com.prudii.mail.mail.imap

import com.prudii.mail.data.db.FolderRole
import com.prudii.mail.mail.ActionResult
import com.prudii.mail.mail.RemoteActions
import com.prudii.mail.mail.RemoteMailRef

/**
 * The actions on an IMAP server, each on one connection. Mails are found by UID, and only while the folder still has the
 * state in which the UID was read. The Message-ID or Gmail's own id only decide where a mail went that is not there any more.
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
            if (!openSame(mail)) return@session ActionResult.RetryLater
            if (!isThere(uid)) return@session ActionResult.Gone
            setFlag(uid, flag, on)
            ActionResult.Done
        }

    override suspend fun delete(accountId: String, mail: RemoteMailRef) = session(accountId) {
        val uid = mail.remoteId.toLongOrNull() ?: return@session ActionResult.Gone
        if (!openSame(mail)) return@session ActionResult.RetryLater
        if (!isThere(uid)) return@session ActionResult.Gone
        removeFromFolder(uid)
        ActionResult.Done
    }

    override suspend fun emptyTrash(accountId: String, folderPath: String) = session(accountId) {
        open(folderPath, writable = true)
        deleteAll()
        ActionResult.Done
    }

    override suspend fun move(accountId: String, mail: RemoteMailRef, targetPath: String) = session(accountId) {
        val uid = mail.remoteId.toLongOrNull() ?: return@session afterLoss(mail, targetPath)
        // An earlier try may have got through without its answer: look in the target first.
        val inTarget = if (mail.knownAttempts > 0 && !mail.messageId.isNullOrBlank()) {
            // SELECT, not EXAMINE: a target the server refuses is a refusal, which counts.
            open(targetPath, writable = true)
            uidsByMessageId(mail.messageId).size
        } else {
            0
        }
        if (!openSame(mail)) return@session ActionResult.RetryLater
        when {
            // Exactly one match is our copy.
            !isThere(uid) -> if (inTarget == 1) ActionResult.Done else afterLoss(mail, targetPath)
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

    /**
     * Opens the folder of the mail for a change. False if the server has numbered it anew: the UID may belong to another
     * mail now, so nothing may be done with it until the next fetch has matched the mails again.
     */
    private suspend fun ImapMailbox.openSame(mail: RemoteMailRef): Boolean {
        val state = open(mail.folderPath, writable = true)
        return mail.uidValidity == null || mail.uidValidity == state.uidValidity
    }

    /**
     * The mail is not in its folder any more: another program, or an earlier try without an answer, took it away. If it is
     * in the target, or the target is the trash and the server has the mail nowhere, the user has what they wanted. On Gmail
     * a mail that was only archived still goes to the trash. Everything else is [ActionResult.Gone], and nothing is touched.
     */
    private suspend fun ImapMailbox.afterLoss(mail: RemoteMailRef, targetPath: String): ActionResult {
        val gmailId = mail.gmailId?.takeIf { isGmail && it.isNotEmpty() }
        val messageId = mail.messageId?.takeIf { it.isNotBlank() }
        if (gmailId == null && messageId == null) return ActionResult.Gone
        // Null: not allowed to look there, so the mail may be in it.
        suspend fun hits(path: String): List<Long>? = try {
            open(path, writable = true)
            val found = if (gmailId != null) uidsByGmailId(gmailId) else uidsByMessageId(messageId!!)
            found.filter { isThere(it) }
        } catch (e: ImapRefusedException) {
            if (e.temporary) throw e
            null
        }
        when (hits(targetPath)?.size) {
            0 -> Unit
            1 -> return ActionResult.Done
            // Several with this Message-ID: which one is ours is not clear. Or there is no such folder.
            else -> return ActionResult.Gone
        }
        val folders = folders()
        if (folders.none { it.path == targetPath && it.role == FolderRole.TRASH }) return ActionResult.Gone
        val allMail = folders.firstOrNull { it.role == FolderRole.ALL && it.selectable }
        // Without "All Mail" (hidden for IMAP) a Gmail mail can lie where this connection does not see it.
        if (isGmail && allMail == null) return ActionResult.Gone
        if (gmailId != null) {
            // The same mail by Gmail's own id, not a copy of it.
            hits(allMail!!.path)?.singleOrNull()?.let { uid ->
                move(uid, targetPath)
                return ActionResult.Done
            }
        }
        for (folder in folders) {
            if (!folder.selectable || folder.path == targetPath) continue
            if (hits(folder.path)?.isEmpty() != true) return ActionResult.Gone
        }
        return ActionResult.Done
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
