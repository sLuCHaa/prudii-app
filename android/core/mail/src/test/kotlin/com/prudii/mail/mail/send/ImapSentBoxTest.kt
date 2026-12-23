package com.prudii.mail.mail.send

import com.prudii.mail.mail.imap.AngusImapClient
import com.prudii.mail.mail.imap.GmailScript
import com.prudii.mail.mail.imap.ImapAuth
import com.prudii.mail.mail.imap.ImapConfig
import com.prudii.mail.mail.imap.ImapConfigLookup
import com.prudii.mail.mail.imap.ImapTimeouts
import com.prudii.mail.mail.imap.ScriptedImapServer
import com.prudii.mail.mail.imap.TestTls
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

private const val SENT = "Sent"

@RunWith(RobolectricTestRunner::class)
class ImapSentBoxTest {
    @get:Rule val tmp = TemporaryFolder()
    private val closeables = mutableListOf<AutoCloseable>()
    private lateinit var script: GmailScript
    private lateinit var server: ScriptedImapServer
    private lateinit var box: ImapSentBox

    @After fun tearDown() = closeables.forEach { it.close() }

    private fun begin(gmail: Boolean = false, sentPath: String? = SENT, attributes: String = "\\HasNoChildren \\Sent") {
        script = GmailScript(gmail)
        script.box("INBOX")
        if (sentPath != null) script.box(sentPath, attributes)
        server = ScriptedImapServer(capabilities = script.capabilities, custom = { tag, line -> script.answer(this, tag, line) })
        closeables += server
        val config = ImapConfig("localhost", server.port, "user", ImapAuth.Password("secret"))
        val client = AngusImapClient(TestTls.clientSockets, ImapTimeouts()) { System.nanoTime() / 1_000_000 }
        box = ImapSentBox(client, ImapConfigLookup { config }, { 1_800_000_000_000L })
    }

    private fun source(text: String = "Message-ID: <one@example.test>\r\nSubject: s\r\n\r\nbody\r\n") =
        tmp.newFile().also { it.writeBytes(text.toByteArray(Charsets.ISO_8859_1)) }

    private fun mails(path: String = SENT) = script.boxes.getValue(path).mails.values.toList()
    private fun appends() = server.commands.count { " APPEND " in it }

    @Test fun oneCopy() {
        begin()
        val mail = outgoing(source())
        assertEquals(Filed.DONE, runBlocking { box.file(mail) })
        assertEquals(Filed.DONE, runBlocking { box.file(mail) })
        assertEquals(1, mails().size)
        assertTrue(mails().single().read)
        assertEquals(1, appends())
    }

    @Test fun oneCopyAfterLostAnswer() {
        begin()
        script.dropAfter = "APPEND"
        val mail = outgoing(source())
        assertEquals(Filed.LATER, runBlocking { box.file(mail) })
        assertEquals(1, mails().size)
        assertEquals(Filed.DONE, runBlocking { box.file(mail) })
        assertEquals(1, mails().size)
        assertEquals(1, appends())
    }

    @Test fun serverWasFaster() {
        begin()
        script.add(SENT, "7", read = true, messageId = "<one@example.test>")
        assertEquals(Lookup.FOUND, runBlocking { box.find(outgoing(source())) })
        assertEquals(Filed.DONE, runBlocking { box.file(outgoing(source())) })
        assertEquals(0, appends())
        assertEquals(1, mails().size)
    }

    @Test fun findMissingAndOther() {
        begin()
        script.add(SENT, "7", messageId = "<other@example.test>")
        assertEquals(Lookup.MISSING, runBlocking { box.find(outgoing(source())) })
    }

    @Test fun gmailKeepsItsOwnCopy() {
        begin(gmail = true, sentPath = "[Gmail]/Sent Mail")
        assertEquals(Lookup.MISSING, runBlocking { box.find(outgoing(source())) })
        assertEquals(Filed.DONE, runBlocking { box.file(outgoing(source())) })
        assertEquals(0, appends())
        assertTrue(mails("[Gmail]/Sent Mail").isEmpty())
        script.add("[Gmail]/Sent Mail", "9", messageId = "<one@example.test>")
        assertEquals(Lookup.FOUND, runBlocking { box.find(outgoing(source())) })
    }

    @Test fun gmailWithAHiddenSentFolderIsDone() {
        begin(gmail = true, sentPath = null)
        assertEquals(Filed.DONE, runBlocking { box.file(outgoing(source())) })
        assertEquals(0, appends())
    }

    @Test fun anUnreadableLoginIsNoThrow() {
        begin()
        val broken = ImapSentBox(AngusImapClient(TestTls.clientSockets, ImapTimeouts()) { 0 }, { throw IllegalStateException("x") })
        assertEquals(Lookup.UNKNOWN, runBlocking { broken.find(outgoing(source())) })
        assertEquals(Filed.LATER, runBlocking { broken.file(outgoing(source())) })
    }

    @Test fun appendExactBytes() {
        begin()
        val text = buildString {
            append("Message-ID: <one@example.test>\r\nSubject: =?UTF-8?B?w6TDtsO8?=\r\n\r\n")
            append("\u00e4\u00f6\u00fc\u00df ")
            repeat(5 * 1024 * 1024 / 8) { append("abcdefg\n") }
        }
        // Bytes above 127 as they are: the file holds UTF-8, not text of this program.
        val bytes = text.toByteArray(Charsets.UTF_8)
        val file = tmp.newFile().also { it.writeBytes(bytes) }
        assertEquals(Filed.DONE, runBlocking { box.file(outgoing(file)) })
        assertArrayEquals(bytes, mails().single().raw)
        // The sent file stays as it was.
        assertArrayEquals(bytes, file.readBytes())
    }

    @Test fun bccOnlyInTheCopy() {
        begin()
        val file = source()
        val before = file.readBytes()
        assertEquals(Filed.DONE, runBlocking { box.file(outgoing(file, bcc = listOf("hidden@example.test", "x@example.test"))) })
        val copy = String(mails().single().raw!!, Charsets.ISO_8859_1)
        assertTrue(copy, copy.startsWith("Bcc: hidden@example.test, x@example.test\r\nMessage-ID: <one@example.test>\r\n"))
        assertArrayEquals(before, file.readBytes())
    }

    @Test fun sentFolderByRole() {
        begin(sentPath = "Gesendete Objekte")
        assertEquals(Filed.DONE, runBlocking { box.file(outgoing(source())) })
        assertEquals(1, mails("Gesendete Objekte").size)
        script.add("Gesendete Objekte", "8", messageId = "<two@example.test>")
        assertEquals(Lookup.FOUND, runBlocking { box.find(outgoing(source(), messageId = "<two@example.test>")) })
    }

    @Test fun noSentFolder() {
        begin(sentPath = null)
        assertEquals(Lookup.MISSING, runBlocking { box.find(outgoing(source())) })
        assertEquals(Filed.NO_FOLDER, runBlocking { box.file(outgoing(source())) })
        assertFalse(server.commands.any { " APPEND " in it })
    }

    @Test fun offlineIsUnknown() {
        begin()
        server.close()
        assertEquals(Lookup.UNKNOWN, runBlocking { box.find(outgoing(source())) })
        assertEquals(Filed.LATER, runBlocking { box.file(outgoing(source())) })
    }
}
