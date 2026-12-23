package com.prudii.mail.proto

import com.prudii.mail.*
import com.prudii.mail.account.*
import com.prudii.mail.data.AccountKind
import com.prudii.mail.mail.pop3.Pop3Keep
import com.prudii.mail.mail.pop3.Pop3Rule
import com.prudii.mail.data.MailSecurity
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
        val startTls = pop3.withSecurity(MailSecurity.STARTTLS)
        assertEquals("110", startTls.port)
        assertEquals("995", startTls.withSecurity(MailSecurity.TLS).port)
        val imap = startTls.withKind(AccountKind.IMAP)
        assertEquals("993", imap.port)
        assertEquals("IMAP is TLS only", MailSecurity.TLS, imap.security)
    }

    @Test
    fun ownPortsStay() {
        val pop3 = filled.withKind(AccountKind.POP3).copy(port = "9995")

        assertEquals("9995", pop3.withSecurity(MailSecurity.STARTTLS).port)
        assertEquals("9995", pop3.withKind(AccountKind.IMAP).port)
    }

    @Test
    fun thePasswordIsNotPartOfTheForm() {
        val names = AccountForm::class.java.declaredFields.filter { it.type == String::class.java }.map { it.name }

        assertEquals(setOf("id", "host", "port", "user", "daysText"), names.toSet())
        assertTrue(filled.toString(), "anna" !in filled.toString())
    }

    @Test
    fun theRuleSurvivesEveryOtherEdit() {
        val rule = Pop3Rule(Pop3Keep.AFTER_DAYS, 30, true)
        val form = AccountForm(MailAccount("a", POP3.copy(pop3Rule = rule), ""))
        assertEquals(rule, form.server()?.pop3Rule)
        assertEquals(rule, form.copy(host = "pop.other.test", passwordTyped = true, submitted = true).server()?.pop3Rule)
        assertEquals(rule, form.withSecurity(MailSecurity.STARTTLS).server()?.pop3Rule)
    }

    @Test
    fun theDaysAreFrom1To365() {
        val form = AccountForm(MailAccount("a", POP3, "")).withKeep(Pop3Keep.AFTER_DAYS)
        for (good in listOf("1", "14", "365")) {
            assertEquals(good, emptySet<FormField>(), form.withDaysText(good).errors())
            assertEquals(good.toInt(), form.withDaysText(good).server()?.pop3Rule?.days)
        }
        for (bad in listOf("", " ", "0", "366", "-1", "1.5", "x", "99999999999")) {
            assertEquals(bad, setOf(FormField.DAYS), form.withDaysText(bad).errors())
            assertNull(bad, form.withDaysText(bad).server())
        }
        // The days only matter while "after N days" is chosen.
        assertEquals(emptySet<FormField>(), form.withDaysText("0").withKeep(Pop3Keep.AFTER_FETCH).errors())
    }
}
