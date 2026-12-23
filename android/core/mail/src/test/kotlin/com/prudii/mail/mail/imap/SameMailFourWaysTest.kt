package com.prudii.mail.mail.imap

import com.prudii.mail.data.NewMail
import com.prudii.mail.mail.graph.OkHttpGraphClient
import com.prudii.mail.mail.pop3.parseRawMail
import java.io.File
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** One mail as IMAP, Gmail, Graph and POP3 read it: the same headers, reply-to, references and attachment names. */
@RunWith(RobolectricTestRunner::class)
class SameMailFourWaysTest {
    private val closeables = mutableListOf<AutoCloseable>()
    private val client = AngusImapClient(TestTls.clientSockets, ImapTimeouts()) { System.nanoTime() / 1_000_000 }

    @After
    fun close() = closeables.forEach { it.close() }

    private val headerBlock = "References: <a@example.test> <b@example.test>\r\nIn-Reply-To: <b@example.test>\r\n" +
        "Reply-To: Re <reply@example.test>\r\nAuthentication-Results: mx.example.test; spf=pass\r\nList-Id: <l.example.test>\r\n"

    private val address = "((\"A\" NIL \"a\" \"example.org\"))"
    private val envelope = "ENVELOPE (\"Mon, 1 Dec 2026 10:00:00 +0000\" \"s\" $address $address $address NIL NIL NIL NIL \"<1@example.org>\")"
    private val structure = "((\"TEXT\" \"HTML\" (\"CHARSET\" \"UTF-8\") NIL NIL \"7BIT\" 9 1 NIL NIL NIL)" +
        "(\"APPLICATION\" \"PDF\" (\"NAME\" \"a.pdf\") NIL NIL \"BASE64\" 12345 NIL (\"ATTACHMENT\" (\"FILENAME\" \"a.pdf\")) NIL)" +
        " \"MIXED\" (\"BOUNDARY\" \"m\") NIL NIL)"

    private fun imapServer(capabilities: String) = ScriptedImapServer(
        capabilities = capabilities,
        custom = { tag, line ->
            val fetch = Regex("UID FETCH ([0-9,]+) \\((.*)\\)").find(line)
            when {
                fetch == null -> false
                Regex("BODY\\.PEEK\\[[0-9.]+\\]<").containsMatchIn(fetch.groupValues[2]) -> {
                    sendLiteral("* 1 FETCH (UID 1 BODY[1]<0>", "<p>hi</p>".toByteArray(), ")")
                    send("$tag OK done")
                    true
                }
                else -> {
                    val head = "* 1 FETCH (UID 1 FLAGS (\\Seen) INTERNALDATE \"01-Dec-2026 10:00:00 +0000\" $envelope BODYSTRUCTURE $structure" +
                        (if ("X-GM-THRID" in fetch.groupValues[2]) " X-GM-THRID 1850000000000000001" else "")
                    sendLiteral("$head BODY[HEADER.FIELDS (REFERENCES)]", "$headerBlock\r\n".toByteArray(), ")")
                    send("$tag OK done")
                    true
                }
            }
        },
    ).also { closeables += it }

    private fun viaImap(capabilities: String): NewMail {
        val server = imapServer(capabilities)
        return runBlocking { client.mailbox(ImapConfig("localhost", server.port, "user", ImapAuth.Password("secret"))) { mails(listOf(1)) } }.single()
    }

    private fun viaGraph(): NewMail {
        val server = MockWebServer().apply { start() }
        closeables += AutoCloseable { server.close() }
        val graph = OkHttpGraphClient({ 0L }, server.url("/").toString().trimEnd('/'))
        fun answer(body: String) = MockResponse.Builder().code(200).body(body).build()
        server.enqueue(
            answer(
                """{"value":[{"id":"m1","subject":"s","receivedDateTime":"2026-12-01T10:00:00Z","hasAttachments":true,
                "body":{"contentType":"html","content":"<p>hi</p>"},"replyTo":[{"emailAddress":{"address":"reply@example.test"}}],
                "internetMessageHeaders":[{"name":"References","value":"<a@example.test> <b@example.test>"},
                {"name":"In-Reply-To","value":"<b@example.test>"},{"name":"Reply-To","value":"Re <reply@example.test>"},
                {"name":"Authentication-Results","value":"mx.example.test; spf=pass"},{"name":"List-Id","value":"<l.example.test>"}]}],
                "@odata.deltaLink":"d"}""",
            ),
        )
        server.enqueue(answer("""{"responses":[{"id":"0","status":200,"body":{"value":[{"id":"x","name":"a.pdf","size":1,"isInline":false}]}}]}"""))
        return runBlocking { graph.delta("t", "f1", null, 0) }.mails.single().mail
    }

    private fun viaPop3(): NewMail {
        val file = File.createTempFile("mail", ".eml").also { it.deleteOnExit() }
        file.writeText(
            "From: a@example.test\r\nSubject: s\r\n$headerBlock" +
                "MIME-Version: 1.0\r\nContent-Type: multipart/mixed; boundary=\"m\"\r\n\r\n--m\r\n" +
                "Content-Type: text/html; charset=utf-8\r\n\r\n<p>hi</p>\r\n--m\r\nContent-Type: application/pdf; name=\"a.pdf\"\r\n" +
                "Content-Disposition: attachment; filename=\"a.pdf\"\r\n\r\nABC\r\n--m--\r\n",
        )
        return parseRawMail(file, "p1", 1_800_000_000_000)
    }

    @Test
    fun sameMailFourWays() {
        val mails = listOf(
            viaImap("IMAP4rev1 IDLE AUTH=PLAIN"), viaImap("IMAP4rev1 IDLE AUTH=PLAIN X-GM-EXT-1"), viaGraph(), viaPop3(),
        )
        for (mail in mails) {
            assertEquals(mapOf("authentication-results" to "mx.example.test; spf=pass", "list-id" to "<l.example.test>"), mail.headers)
            assertEquals(listOf("reply@example.test"), mail.replyTo)
            assertEquals(listOf("a.pdf"), mail.attachments.map { it.name })
            assertEquals(listOf("<a@example.test>", "<b@example.test>"), mail.references)
            assertEquals("<b@example.test>", mail.inReplyTo)
        }
    }
}
