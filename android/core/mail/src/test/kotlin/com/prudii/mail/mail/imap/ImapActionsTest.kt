package com.prudii.mail.mail.imap

import com.icegreen.greenmail.util.GreenMail
import com.icegreen.greenmail.util.ServerSetup
import com.prudii.mail.mail.ActionResult
import com.prudii.mail.mail.RemoteMailRef
import jakarta.mail.Message
import jakarta.mail.Session
import jakarta.mail.internet.InternetAddress
import jakarta.mail.internet.MimeMessage
import java.util.Properties
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private const val ACCOUNT = "a"
private const val ARCHIVE = "Archive"

/** GreenMail for real behavior, the scripted server for lost replies, missing abilities and refusals. */
class ImapActionsTest {
    private val closeables = mutableListOf<AutoCloseable>()
    private val password = ImapAuth.Password("secret")
    private val client = AngusImapClient(TestTls.clientSockets, ImapTimeouts()) { System.nanoTime() / 1_000_000 }

    @After
    fun closeServers() = closeables.forEach { it.close() }

    private fun greenMail(): GreenMail {
        val mail = GreenMail(ServerSetup(0, "localhost", ServerSetup.PROTOCOL_IMAPS))
        mail.start()
        mail.setUser("user@example.org", "user", "secret")
        closeables += AutoCloseable { mail.stop() }
        return mail
    }

    private fun GreenMail.actions(): ImapActions {
        val config = ImapConfig("localhost", imaps.port, "user", password)
        return ImapActions(client, ImapConfigLookup { config })
    }

    private fun GreenMail.deliver(id: String) {
        val message = object : MimeMessage(Session.getInstance(Properties())) {
            override fun updateMessageID() = setHeader("Message-ID", id)
        }.apply {
            setFrom(InternetAddress("sender@example.org"))
            setRecipient(Message.RecipientType.TO, InternetAddress("user@example.org"))
            setSubject("hello")
            setText("body")
            saveChanges()
        }
        userManager.getUser("user").deliver(message)
    }

    private fun GreenMail.folder(path: String) {
        managers.imapHostManager.createMailbox(userManager.getUser("user"), path)
    }

    private fun GreenMail.flagsOf(path: String, uid: Long) = runBlocking {
        client.mailbox(ImapConfig("localhost", imaps.port, "user", password)) {
            open(path, writable = false)
            flags(1, 1000)[uid]
        }
    }

    private fun GreenMail.uidsIn(path: String) = runBlocking {
        client.mailbox(ImapConfig("localhost", imaps.port, "user", password)) {
            open(path, writable = false)
            uidsAbove(0)
        }
    }

    private fun ref(path: String, uid: Long, id: String? = "<a@x>", known: Int = 0) =
        RemoteMailRef(path, uid.toString(), id, known)

    // ---------- GreenMail ----------

    @Test
    fun readAndStarSwitchOnAndOff() = runBlocking {
        val mail = greenMail()
        mail.deliver("<a@x>")
        val actions = mail.actions()

        assertEquals(ActionResult.Done, actions.markRead(ACCOUNT, ref("INBOX", 1), true))
        assertEquals(ActionResult.Done, actions.star(ACCOUNT, ref("INBOX", 1), true))
        assertEquals(true, mail.flagsOf("INBOX", 1)?.read)
        assertEquals(true, mail.flagsOf("INBOX", 1)?.starred)

        assertEquals(ActionResult.Done, actions.markRead(ACCOUNT, ref("INBOX", 1), false))
        assertEquals(ActionResult.Done, actions.star(ACCOUNT, ref("INBOX", 1), false))
        assertEquals(false, mail.flagsOf("INBOX", 1)?.read)
        assertEquals(false, mail.flagsOf("INBOX", 1)?.starred)
    }

    @Test
    fun missingUidIsGone() = runBlocking {
        val mail = greenMail()
        mail.deliver("<a@x>")
        val actions = mail.actions()

        assertEquals(ActionResult.Gone, actions.markRead(ACCOUNT, ref("INBOX", 99), true))
        assertEquals(ActionResult.Gone, actions.star(ACCOUNT, ref("INBOX", 99), true))
        assertEquals(ActionResult.Gone, actions.move(ACCOUNT, ref("INBOX", 99), ARCHIVE))
        assertEquals(ActionResult.Gone, actions.delete(ACCOUNT, ref("INBOX", 99)))
        assertEquals(ActionResult.Gone, actions.markRead(ACCOUNT, RemoteMailRef("INBOX", "not-a-uid", null, 0), true))
    }

    @Test
    fun emptyTrashRemovesEverythingThereAndNothingElse() = runBlocking {
        val mail = greenMail()
        mail.folder("Trash")
        mail.folder(ARCHIVE)
        for (id in listOf("<a@x>", "<b@x>", "<c@x>", "<d@x>")) mail.deliver(id)
        val actions = mail.actions()
        assertEquals(ActionResult.Done, actions.move(ACCOUNT, ref("INBOX", 1), "Trash"))
        assertEquals(ActionResult.Done, actions.move(ACCOUNT, ref("INBOX", 2), "Trash"))
        assertEquals(ActionResult.Done, actions.move(ACCOUNT, ref("INBOX", 3), ARCHIVE))
        assertEquals(2, mail.uidsIn("Trash").size)

        assertEquals(ActionResult.Done, actions.emptyTrash(ACCOUNT, "Trash"))

        assertTrue(mail.uidsIn("Trash").isEmpty())
        // The mails of the other folders are untouched.
        assertEquals(listOf(4L), mail.uidsIn("INBOX"))
        assertEquals(1, mail.uidsIn(ARCHIVE).size)
        // An empty trash is not a failure.
        assertEquals(ActionResult.Done, actions.emptyTrash(ACCOUNT, "Trash"))
    }

    @Test
    fun emptyTrashOfAFolderTheServerDoesNotHaveIsRefused() = runBlocking {
        val mail = greenMail()
        mail.deliver("<a@x>")
        assertEquals(ActionResult.Refused, mail.actions().emptyTrash(ACCOUNT, "Nowhere"))
        assertEquals(listOf(1L), mail.uidsIn("INBOX"))
    }

    @Test
    fun moveKeepsOneCopy() = runBlocking {
        val mail = greenMail()
        mail.folder(ARCHIVE)
        mail.deliver("<a@x>")
        mail.deliver("<b@x>")

        assertEquals(ActionResult.Done, mail.actions().move(ACCOUNT, ref("INBOX", 1), ARCHIVE))

        assertEquals(1, mail.uidsIn(ARCHIVE).size)
        assertEquals(listOf(2L), mail.uidsIn("INBOX"))
    }

    @Test
    fun deleteTouchesOnlyThisMail() = runBlocking {
        val mail = greenMail()
        mail.deliver("<a@x>")
        mail.deliver("<b@x>")
        mail.deliver("<c@x>")
        val actions = mail.actions()
        // Another mail already carries \Deleted, set by some other program.
        client.mailbox(ImapConfig("localhost", mail.imaps.port, "user", password)) {
            open("INBOX", writable = true)
            setFlag(2, MailFlag.DELETED, true)
        }

        assertEquals(ActionResult.Done, actions.delete(ACCOUNT, ref("INBOX", 1)))

        val remaining = runBlocking {
            client.mailbox(ImapConfig("localhost", mail.imaps.port, "user", password)) {
                open("INBOX", writable = false)
                uidsAbove(0)
            }
        }
        assertEquals(listOf(2L, 3L), remaining)
    }

    // ---------- scripted server ----------

    private class Rig(val script: GmailScript, val server: ScriptedImapServer, val actions: ImapActions)

    private fun rig(
        script: GmailScript = GmailScript(gmail = false),
        loginReply: String? = null,
        refuse: Map<String, String> = emptyMap(),
    ): Rig {
        script.box("INBOX")
        script.box(ARCHIVE)
        val server = ScriptedImapServer(
            capabilities = script.capabilities,
            loginReply = loginReply,
            custom = { tag, line ->
                val rule = refuse.entries.firstOrNull { line.substringAfter(' ').startsWith(it.key) }
                if (rule != null) {
                    send("$tag ${rule.value}")
                    true
                } else {
                    script.answer(this, tag, line)
                }
            },
        )
        closeables += server
        val config = ImapConfig("localhost", server.port, "user", password)
        return Rig(script, server, ImapActions(client, ImapConfigLookup { config }))
    }

    @Test
    fun lostReplyMakesNoSecondCopy() = runBlocking {
        val rig = rig()
        val uid = rig.script.add("INBOX", "1", messageId = "<m1@x>")
        rig.script.dropAfter = "UID MOVE"

        val first = rig.actions.move(ACCOUNT, ref("INBOX", uid, "<m1@x>", known = 0), ARCHIVE)
        assertEquals(ActionResult.RetryLater, first)

        val second = rig.actions.move(ACCOUNT, ref("INBOX", uid, "<m1@x>", known = 1), ARCHIVE)
        assertEquals(ActionResult.Done, second)
        assertEquals(1, rig.script.boxes.getValue(ARCHIVE).mails.size)
        assertTrue(rig.script.boxes.getValue("INBOX").mails.isEmpty())
    }

    @Test
    fun lostReplyAfterCopy() = runBlocking {
        val rig = rig(GmailScript(gmail = false, move = false))
        val uid = rig.script.add("INBOX", "1", messageId = "<m1@x>")
        rig.script.dropAfter = "UID COPY"

        assertEquals(ActionResult.RetryLater, rig.actions.move(ACCOUNT, ref("INBOX", uid, "<m1@x>"), ARCHIVE))
        val second = rig.actions.move(ACCOUNT, ref("INBOX", uid, "<m1@x>", known = 1), ARCHIVE)

        assertEquals(ActionResult.Done, second)
        assertEquals(1, rig.script.boxes.getValue(ARCHIVE).mails.size)
        assertEquals(1, rig.server.commands.count { "UID COPY" in it })
        // The source copy is gone, or hidden by \Deleted until the server expunges it.
        assertTrue(rig.script.boxes.getValue("INBOX").mails.isEmpty())
    }

    @Test
    fun withoutMoveTheMailIsCopiedFlaggedAndExpunged() = runBlocking {
        val rig = rig(GmailScript(gmail = false, move = false))
        val uid = rig.script.add("INBOX", "1", messageId = "<m1@x>")

        assertEquals(ActionResult.Done, rig.actions.move(ACCOUNT, ref("INBOX", uid, "<m1@x>"), ARCHIVE))

        assertEquals(1, rig.script.boxes.getValue(ARCHIVE).mails.size)
        assertTrue(rig.script.boxes.getValue("INBOX").mails.isEmpty())
        assertFalse(rig.server.commands.any { "UID MOVE" in it })
    }

    @Test
    fun ambiguousTargetIsNotDone() = runBlocking {
        val none = rig()
        assertEquals(ActionResult.Gone, none.actions.move(ACCOUNT, ref("INBOX", 5, id = null, known = 1), ARCHIVE))
        assertEquals(ActionResult.Gone, none.actions.move(ACCOUNT, ref("INBOX", 5, id = "", known = 1), ARCHIVE))

        val twice = rig()
        twice.script.add(ARCHIVE, "1", messageId = "<m1@x>")
        twice.script.add(ARCHIVE, "2", messageId = "<m1@x>")
        assertEquals(ActionResult.Gone, twice.actions.move(ACCOUNT, ref("INBOX", 5, "<m1@x>", known = 1), ARCHIVE))

        // Moved there by another program: what the user wanted is done.
        val first = rig()
        first.script.add(ARCHIVE, "1", messageId = "<m1@x>")
        assertEquals(ActionResult.Done, first.actions.move(ACCOUNT, ref("INBOX", 5, "<m1@x>", known = 0), ARCHIVE))
    }

    @Test
    fun goneMailToTheTrashIsDoneOnlyIfItIsNowhere() = runBlocking {
        val nowhere = rig()
        nowhere.script.box("Trash", "\\Trash")
        assertEquals(ActionResult.Done, nowhere.actions.move(ACCOUNT, ref("INBOX", 5, "<m1@x>"), "Trash"))
        // Nothing says which mail it was.
        assertEquals(ActionResult.Gone, nowhere.actions.move(ACCOUNT, ref("INBOX", 5, id = null), "Trash"))
        // Another target is not reached by a mail that is gone.
        assertEquals(ActionResult.Gone, nowhere.actions.move(ACCOUNT, ref("INBOX", 5, "<m1@x>"), ARCHIVE))

        val elsewhere = rig()
        elsewhere.script.box("Trash", "\\Trash")
        elsewhere.script.add(ARCHIVE, "1", messageId = "<m1@x>")
        assertEquals(ActionResult.Gone, elsewhere.actions.move(ACCOUNT, ref("INBOX", 5, "<m1@x>"), "Trash"))
        assertEquals(1, elsewhere.script.boxes.getValue(ARCHIVE).mails.size)

        val closed = rig(refuse = mapOf("SELECT $ARCHIVE" to "NO not allowed"))
        closed.script.box("Trash", "\\Trash")
        assertEquals(ActionResult.Gone, closed.actions.move(ACCOUNT, ref("INBOX", 5, "<m1@x>"), "Trash"))
    }

    @Test
    fun aRenumberedFolderIsNotTouched() = runBlocking {
        val rig = rig()
        val uid = rig.script.add("INBOX", "1", messageId = "<other@x>")
        val old = ref("INBOX", uid, "<m1@x>").copy(uidValidity = 7)

        assertEquals(ActionResult.RetryLater, rig.actions.move(ACCOUNT, old, ARCHIVE))
        assertEquals(ActionResult.RetryLater, rig.actions.delete(ACCOUNT, old))
        assertEquals(ActionResult.RetryLater, rig.actions.markRead(ACCOUNT, old, true))

        val mail = rig.script.boxes.getValue("INBOX").mails.getValue(uid)
        assertFalse(mail.deleted)
        assertFalse(mail.read)
    }

    @Test
    fun severalCopiesInTargetWithSourceStillThereChangesNothing() = runBlocking {
        val rig = rig()
        val uid = rig.script.add("INBOX", "1", messageId = "<m1@x>")
        rig.script.add(ARCHIVE, "2", messageId = "<m1@x>")
        rig.script.add(ARCHIVE, "3", messageId = "<m1@x>")

        assertEquals(ActionResult.Gone, rig.actions.move(ACCOUNT, ref("INBOX", uid, "<m1@x>", known = 1), ARCHIVE))

        val source = rig.script.boxes.getValue("INBOX").mails
        assertEquals(setOf(uid), source.keys)
        assertFalse(source.getValue(uid).deleted)
        assertEquals(2, rig.script.boxes.getValue(ARCHIVE).mails.size)
    }

    @Test
    fun missingTargetFolderIsRefused() = runBlocking {
        val rig = rig()
        val uid = rig.script.add("INBOX", "1", messageId = "<m1@x>")

        assertEquals(ActionResult.Refused, rig.actions.move(ACCOUNT, ref("INBOX", uid, "<m1@x>", known = 1), "Nope"))
        assertEquals(setOf(uid), rig.script.boxes.getValue("INBOX").mails.keys)
    }

    @Test
    fun busyTargetFolderIsRetriedLater() = runBlocking {
        val rig = rig(refuse = mapOf("SELECT $ARCHIVE" to "NO [INUSE] busy"))
        val uid = rig.script.add("INBOX", "1", messageId = "<m1@x>")

        assertEquals(ActionResult.RetryLater, rig.actions.move(ACCOUNT, ref("INBOX", uid, "<m1@x>", known = 1), ARCHIVE))
    }

    @Test
    fun lostReplyAfterCopyWithoutUidPlus() = runBlocking {
        val rig = rig(GmailScript(gmail = false, move = false, uidPlus = false))
        val uid = rig.script.add("INBOX", "1", messageId = "<m1@x>")
        rig.script.dropAfter = "UID COPY"

        assertEquals(ActionResult.RetryLater, rig.actions.move(ACCOUNT, ref("INBOX", uid, "<m1@x>"), ARCHIVE))
        assertEquals(ActionResult.Done, rig.actions.move(ACCOUNT, ref("INBOX", uid, "<m1@x>", known = 1), ARCHIVE))

        assertEquals(1, rig.server.commands.count { "UID COPY" in it })
        assertEquals(1, rig.script.boxes.getValue(ARCHIVE).mails.size)
        assertTrue(rig.script.boxes.getValue("INBOX").mails.getValue(uid).deleted)
        assertFalse(rig.server.commands.any { "EXPUNGE" in it })
    }

    @Test
    fun deleteWithoutUidPlusSendsNoExpunge() = runBlocking {
        val rig = rig(GmailScript(gmail = false, uidPlus = false))
        val keep = rig.script.add("INBOX", "1")
        val doomed = rig.script.add("INBOX", "2")
        rig.script.boxes.getValue("INBOX").mails.getValue(keep).deleted = true

        assertEquals(ActionResult.Done, rig.actions.delete(ACCOUNT, ref("INBOX", doomed)))

        assertFalse(rig.server.commands.any { "EXPUNGE" in it })
        val mails = rig.script.boxes.getValue("INBOX").mails
        assertEquals(setOf(keep, doomed), mails.keys)
        assertTrue(mails.getValue(doomed).deleted)
    }

    @Test
    fun deletedMailsAreNotThereAnyMore() = runBlocking {
        val rig = rig(GmailScript(gmail = false, uidPlus = false))
        val uid = rig.script.add("INBOX", "1")
        assertEquals(ActionResult.Done, rig.actions.delete(ACCOUNT, ref("INBOX", uid)))

        val flags = client.mailbox(ImapConfig("localhost", rig.server.port, "user", password)) {
            open("INBOX", writable = false)
            flags(1, 1000)
        }
        assertTrue(flags.isEmpty())
    }

    @Test
    fun refusalsAreSortedByKind() = runBlocking {
        suspend fun result(reply: String): ActionResult {
            val rig = rig(refuse = mapOf("UID STORE" to reply))
            val uid = rig.script.add("INBOX", "1")
            return rig.actions.markRead(ACCOUNT, ref("INBOX", uid), true)
        }

        assertEquals(ActionResult.Refused, result("NO not allowed"))
        assertEquals(ActionResult.RetryLater, result("NO [UNAVAILABLE] try later"))
        assertEquals(ActionResult.RetryLater, result("NO [INUSE] busy"))
    }

    @Test
    fun networkTroubleAndLoginRefusalAreNotAttempts() = runBlocking {
        val gone = rig()
        gone.server.close()
        assertEquals("server gone", ActionResult.RetryLater, gone.actions.markRead(ACCOUNT, ref("INBOX", 1), true))

        val login = rig(loginReply = "NO [AUTHENTICATIONFAILED] bad login")
        assertEquals("login refused", ActionResult.NeedsLogin, login.actions.markRead(ACCOUNT, ref("INBOX", 1), true))

        val unknown = ImapActions(client, ImapConfigLookup { null })
        assertEquals("unknown account", ActionResult.NeedsLogin, unknown.markRead(ACCOUNT, ref("INBOX", 1), true))
    }

    @Test
    fun logHoldsNothingFromTheServer() = runBlocking {
        val rig = rig(refuse = mapOf("UID STORE" to "NO secret@example.org"))
        val uid = rig.script.add("INBOX", "1")
        val thrown = runCatching {
            client.mailbox(ImapConfig("localhost", rig.server.port, "user", password)) {
                open("INBOX", writable = true)
                setFlag(uid, MailFlag.SEEN, true)
            }
        }.exceptionOrNull()
        assertTrue(thrown is ImapRefusedException)
        assertFalse(thrown!!.message.orEmpty().contains("secret"))
    }
}
