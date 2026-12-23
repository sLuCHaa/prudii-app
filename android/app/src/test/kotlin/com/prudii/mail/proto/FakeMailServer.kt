package com.prudii.mail.proto

import com.prudii.mail.data.AccountKind
import com.prudii.mail.mail.send.Filed
import com.prudii.mail.mail.send.Lookup
import com.prudii.mail.mail.send.MailSender
import com.prudii.mail.mail.send.OutgoingMail
import com.prudii.mail.mail.send.SendResult
import com.prudii.mail.mail.send.SendSteps
import com.prudii.mail.mail.send.SentBox
import java.util.Collections

/** The outgoing side of all kinds, in memory. It lives as long as the test, so a "restarted" app sees the same server. */
class FakeMailServer {
    @Volatile var online = true
    @Volatile var loginOk = true

    /** Kind and Message-ID of every mail the server took. */
    val delivered: MutableList<Pair<AccountKind, String>> = Collections.synchronizedList(mutableListOf())

    /** The text of every mail the server took (without files). Tests use only example addresses. */
    val texts: MutableList<String> = Collections.synchronizedList(mutableListOf())

    /** The whole mail as it went out, files included; for tests of what a reply carries. Example data only. */
    val sources: MutableList<String> = Collections.synchronizedList(mutableListOf())

    /** Runs while the mail is being uploaded, before the server has it. A test can hold the sender here. */
    @Volatile var uploading: suspend () -> Unit = {}

    fun deliveredOf(kind: AccountKind) = delivered.filter { it.first == kind }.map { it.second }

    fun sender(kind: AccountKind): MailSender = object : MailSender {
        override suspend fun send(mail: OutgoingMail, messageId: String, steps: SendSteps): SendResult {
            if (!online) return SendResult.Later(offline = true)
            if (!loginOk) return SendResult.NeedsLogin
            uploading()
            steps.handOver()
            delivered += kind to messageId
            sources += mail.source.readText(Charsets.ISO_8859_1)
            texts += java.io.ByteArrayOutputStream().also { mail.writeSlim(it) }.toString(Charsets.UTF_8)
            return SendResult.Sent
        }
    }

    fun box(kind: AccountKind): SentBox = object : SentBox {
        override val canLook = true
        override suspend fun find(mail: OutgoingMail) =
            if (delivered.any { it.second == mail.messageId }) Lookup.FOUND else Lookup.MISSING
        override suspend fun file(mail: OutgoingMail) = Filed.DONE
    }
}
