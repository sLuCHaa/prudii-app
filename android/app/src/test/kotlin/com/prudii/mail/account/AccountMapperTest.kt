package com.prudii.mail.account

import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.MailSecurity
import com.prudii.mail.data.SyncMode
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
@org.robolectric.annotation.Config(application = android.app.Application::class)
class AccountMapperTest {
    private fun account(id: String, email: String = "a@example.com", extra: JSONObject.() -> Unit = {}) = JSONObject()
        .put("id", id).put("email", email).put("display_name", "Anna").put("provider", "custom")
        .put("imap_host", "imap.example.com").put("imap_port", 993).put("smtp_host", "smtp.example.com")
        .put("smtp_port", 465).put("smtp_security", "ssl").put("auth_type", "password").apply(extra)

    private fun map(vararg a: JSONObject, existing: List<MailAccount> = emptyList(), sigs: JSONArray? = null) =
        mapAccounts(JSONArray(a.toList()), existing, sigs)

    private fun phoneAccount(id: String, address: String = "a@example.com", host: String = "imap.example.com") =
        MailAccount(id, ServerSettings(AccountKind.IMAP, host, 993, MailSecurity.TLS, address), address)

    @Test fun sameAddressAndServerIsSkipped() {
        val r = map(account("1"), existing = listOf(phoneAccount("x", "A@Example.com")))
        assertTrue(r.single().alreadyHere)
    }

    @Test fun otherServerIsNotTheSame() {
        assertFalse(map(account("1"), existing = listOf(phoneAccount("x", host = "other.example.com"))).single().alreadyHere)
    }

    @Test fun twoSameInBackupKeepsFirst() {
        val r = map(account("1"), account("2"))
        assertFalse(r[0].alreadyHere)
        assertTrue(r[1].alreadyHere)
    }

    @Test fun newAccountGetsFreshIdIfIdCollides() {
        val r = map(account("1"), existing = listOf(phoneAccount("1", "other@example.com")))
        assertNotEquals("1", r.single().account.id)
        assertEquals("1", r.single().backupId)
    }

    @Test fun signatureComesFromSignaturesJson() {
        val sigs = JSONArray().put(JSONObject().put("id", "s1").put("text", "Anna\nBye"))
        val r = map(account("1") { put("signature_id", "s1"); put("signature_on_reply", false) }, sigs = sigs).single()
        assertEquals("Anna\nBye", r.sender.signature)
        assertTrue(r.sender.onNew)
        assertFalse(r.sender.onReply)
        assertEquals("Anna", r.sender.name)
    }

    @Test fun html_signature_is_kept() {
        val html = "<p>Anna <b>Example</b></p><script>alert(1)</script>"
        val sigs = JSONArray().put(JSONObject().put("id", "s1").put("text", "Anna").put("html", html))
        val r = map(account("1") { put("signature_id", "s1") }, sigs = sigs).single()
        val kept = r.signatureHtml!!
        assertTrue(kept.contains("<b>Example</b>"))
        assertFalse(kept.contains("script"))
        assertEquals("", r.sender.signature)
        val old = map(account("2") { put("signature_html", "<p>Hi</p>") }).single()
        assertTrue(old.signatureHtml!!.contains("Hi"))
        assertNull(map(account("3") { put("signature_text", "plain") }).single().signatureHtml)
    }

    @Test fun oldBackupTakesSignatureFromAccount() {
        val r = map(account("1") { put("signature_text", "old") }).single()
        assertEquals("old", r.sender.signature)
    }

    @Test fun signatureIsCutToTheLimit() {
        val r = map(account("1") { put("signature_text", "x".repeat(5000)) }).single()
        assertEquals(com.prudii.mail.SIGNATURE_MAX, r.sender.signature.length)
    }

    @Test fun plainTextOnlyNoHtmlLeaks() {
        val html = "<p>Hi<br>there</p><script>alert(1)</script><style>p{}</style><b>bold</b>"
        val r = map(account("1") { put("signature_html", html) }).single()
        assertEquals("", r.sender.signature)
        val kept = r.signatureHtml!!
        assertTrue(kept.contains("<b>bold</b>"))
        assertFalse(kept.contains("script"))
        assertFalse(kept.contains("alert"))
    }

    @Test fun tooLargeHtmlFallsBackToDecodedText() {
        // About 1 MB in, 720 KB cleaned of HTML: the import refuses it (over 500 KB), so the text fallback with decoded entities is used.
        val html = "<p>" + "Anna &amp; Co &#39;x&#39; ".repeat(40_000) + "</p>"
        val r = map(account("1") { put("signature_html", html) }).single()
        assertNull(r.signatureHtml)
        assertTrue(r.sender.signature.startsWith("Anna & Co 'x' Anna & Co 'x'"))
        assertEquals(com.prudii.mail.SIGNATURE_MAX, r.sender.signature.length)
    }

    @Test fun oldBackupWithoutNewFieldsIsPlainImap() {
        val r = map(JSONObject().put("id", "1").put("email", "a@b.c").put("imap_host", "h").put("imap_port", 993)).single()
        assertEquals(AccountKind.IMAP, r.account.server.kind)
        assertFalse(r.pop3Source)
        assertNull(r.account.smtp)
        assertEquals(SyncMode.EVERY_15, r.account.mode)
    }

    @Test fun plainSmtpIsDroppedAndNoted() {
        val r = map(account("1") { put("smtp_security", "none") }).single()
        assertNull(r.account.smtp)
        assertTrue(r.smtpDropped)
    }

    @Test fun syncModes() {
        assertEquals(SyncMode.EVERY_5, map(account("1") { put("sync_interval_minutes", 5) }).single().account.mode)
        assertEquals(SyncMode.EVERY_15, map(account("1") { put("sync_interval_minutes", 0) }).single().account.mode)
        assertEquals(SyncMode.EVERY_15, map(account("1") { put("sync_interval_minutes", 60) }).single().account.mode)
        val pop = account("1") { put("incoming_protocol", "pop3"); put("sync_interval_minutes", 5) }
        assertEquals(SyncMode.EVERY_15, map(pop).single().account.mode)
    }

    @Test fun pop3KeepsTheServerAndStartsWithoutDeleting() {
        val pop = account("1") {
            put("incoming_protocol", "pop3"); put("incoming_security", "starttls"); put("pop3_delete_mode", "immediately")
        }
        val r = map(pop).single()
        assertTrue(r.pop3Source)
        assertEquals(MailSecurity.STARTTLS, r.account.server.security)
        assertEquals(com.prudii.mail.mail.pop3.Pop3Keep.KEEP, r.account.server.pop3Rule.keep)
    }

    @Test fun googleAndMicrosoftMapToTheirKinds() {
        val g = account("1") { put("provider", "google"); put("auth_type", "oauth") }
        val m = account("2", "m@outlook.com") { put("provider", "microsoft"); put("auth_type", "oauth") }
        val r = map(g, m)
        assertEquals(AccountKind.GMAIL, r[0].account.server.kind)
        assertEquals(AccountKind.OUTLOOK, r[1].account.server.kind)
        assertNull(r[1].account.smtp)
    }

    @Test fun oddIdIsReplaced() {
        for (odd in listOf("a/b", "..", "a\\b", "x".repeat(65))) {
            val m = map(account(odd)).single()
            assertEquals(odd, m.backupId)
            assertTrue(m.account.id, Regex("[0-9a-f-]{36}").matches(m.account.id))
        }
        assertEquals("acc-1_a", map(account("acc-1_a")).single().account.id)
    }

    @Test fun repeatedIdCountsOnce() {
        val r = map(account("1"), account("1", "b@example.com"))
        assertEquals("a@example.com", r.single().account.address)
    }
}
