package com.prudii.mail.proto

import com.prudii.mail.data.AccountKind
import com.prudii.mail.mail.pop3.Pop3Security
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AccountFormTest {
    private val filled = AccountForm(id = "a", host = "imap.test", user = "anna")

    private fun hostOf(input: String) = filled.copy(host = input).server()?.host

    @Test
    fun aFilledFormGivesTheServer() {
        assertEquals(emptySet<FormField>(), filled.errors())
        assertEquals(IMAP, filled.server())
        assertEquals("anna", filled.copy(user = " anna ").server()?.user)
    }

    @Test
    fun hostsAreCheckedAndCleanedUp() {
        assertEquals("imap.test", hostOf(" IMAP.test. "))
        assertEquals("xn--mller-kva.example", hostOf("müller.example"))
        assertEquals("192.0.2.1", hostOf("192.0.2.1"))
        for (bad in listOf("", " ", "imap test", "https://imap.test", "imap.test:993", "a@b.test", "-a.test", "a..test")) {
            assertNull(bad, hostOf(bad))
            assertEquals(bad, setOf(FormField.HOST), filled.copy(host = bad).errors())
        }
    }

    @Test
    fun portsAreFrom1To65535() {
        for (good in listOf("1", "993", "65535")) assertEquals(good.toInt(), filled.copy(port = good).server()?.port)
        for (bad in listOf("", "0", "65536", "-1", "99999999999", "x")) {
            assertEquals(bad, setOf(FormField.PORT), filled.copy(port = bad).errors())
        }
    }

    @Test
    fun theUserIsNeeded() {
        assertEquals(setOf(FormField.USER), filled.copy(user = "  ").errors())
    }

    @Test
    fun kindAndSecurityBringTheirPort() {
        val pop3 = filled.withKind(AccountKind.POP3)
        assertEquals("995", pop3.port)
        val startTls = pop3.withSecurity(Pop3Security.STARTTLS)
        assertEquals("110", startTls.port)
        assertEquals("995", startTls.withSecurity(Pop3Security.TLS).port)
        val imap = startTls.withKind(AccountKind.IMAP)
        assertEquals("993", imap.port)
        assertEquals("IMAP is TLS only", Pop3Security.TLS, imap.security)
    }

    @Test
    fun ownPortsStay() {
        val pop3 = filled.withKind(AccountKind.POP3).copy(port = "9995")

        assertEquals("9995", pop3.withSecurity(Pop3Security.STARTTLS).port)
        assertEquals("9995", pop3.withKind(AccountKind.IMAP).port)
    }

    @Test
    fun thePasswordIsNotPartOfTheForm() {
        val names = AccountForm::class.java.declaredFields.filter { it.type == String::class.java }.map { it.name }

        assertEquals(setOf("id", "host", "port", "user"), names.toSet())
        assertTrue(filled.toString(), "anna" !in filled.toString())
    }
}
