package com.prudii.mail.data

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderPresetsTest {
    private class Desktop(val id: String, val fields: Map<String, String>)

    private fun desktop(): List<Desktop> {
        val text = File("../../../src/lib/providers.ts").readText()
        val blocks = Regex("""\{\s*id:\s*"[^"]+"[^}]*}""").findAll(text).map { it.value }.toList()
        return blocks.map { block ->
            val fields = Regex("""(\w+):\s*(?:"([^"]*)"|(\d+))""").findAll(block)
                .associate { it.groupValues[1] to it.groupValues[2].ifEmpty { it.groupValues[3] } }
            Desktop(fields.getValue("id"), fields)
        }
    }

    private fun color(hex: String) = (0xFF000000L or hex.removePrefix("#").toLong(16)).toInt()

    @Test
    fun sameAsDesktop() {
        val blocks = desktop()
        assertTrue("found ${blocks.size} blocks", blocks.size >= 8)
        for (d in blocks.filter { it.id != "protonmail" && it.id != "custom" }) {
            val f = d.fields
            val p = ProviderPresets.byId(d.id)
            assertNotNull(d.id, p)
            p!!
            assertEquals(d.id, f["name"], p.name)
            assertEquals(d.id, f["imapHost"], p.imap.host)
            assertEquals(d.id, f.getValue("imapPort").toInt(), p.imap.port)
            assertEquals(d.id, MailSecurity.TLS, p.imap.security)
            assertEquals(d.id, f["smtpHost"], p.smtp.host)
            assertEquals(d.id, f.getValue("smtpPort").toInt(), p.smtp.port)
            val security = if (f["smtpSecurity"] == "ssl") MailSecurity.TLS else MailSecurity.STARTTLS
            assertEquals(d.id, security, p.smtp.security)
            assertEquals(d.id, color(f.getValue("color")), p.color)
            assertEquals(d.id, f["authMethod"] == "oauth", p.signIn != SignInWay.PASSWORD)
            assertEquals(d.id, f["appPasswordUrl"], p.appPasswordUrl)
            assertEquals(d.id, f["pop3AppPasswordUrl"], p.pop3AppPasswordUrl)
            assertEquals(d.id, f["pop3EnableUrl"], p.pop3EnableUrl)
            assertEquals(d.id, f["pop3Host"], p.pop3?.host)
            assertEquals(d.id, f["pop3Port"]?.toInt(), p.pop3?.port)
            if (p.pop3 != null) assertEquals(d.id, MailSecurity.TLS, p.pop3.security)
        }
    }

    @Test
    fun protonIsMissing() {
        val desktopIds = desktop().map { it.id }.toSet()
        val ours = ProviderPresets.all.map { it.id }.toSet()
        assertEquals(setOf("protonmail", "custom"), desktopIds - ours)
        assertEquals(emptySet<String>(), ours - desktopIds)
        assertEquals(listOf("google", "microsoft", "apple", "gmx", "webde", "fastmail"), ProviderPresets.all.map { it.id })
    }

    @Test
    fun whoOffersPop3() {
        val withPop3 = ProviderPresets.all.filter { it.pop3 != null }.map { it.id }.toSet()
        assertEquals(setOf("google", "gmx", "webde", "fastmail"), withPop3)
    }

    @Test
    fun lookups() {
        assertEquals("gmx", ProviderPresets.byHost("imap.gmx.net")?.id)
        assertEquals("gmx", ProviderPresets.byHost("pop.gmx.net")?.id)
        assertEquals("microsoft", ProviderPresets.byHost("outlook.office365.com")?.id)
        assertNull(ProviderPresets.byHost("imap.example.test"))
        assertNull(ProviderPresets.byId("custom"))
        assertEquals(SignInWay.GOOGLE, ProviderPresets.byId("google")?.signIn)
        assertEquals(SignInWay.MICROSOFT, ProviderPresets.byId("microsoft")?.signIn)
        assertTrue(ProviderPresets.byId("apple")!!.appPasswordOnly)
    }
}
