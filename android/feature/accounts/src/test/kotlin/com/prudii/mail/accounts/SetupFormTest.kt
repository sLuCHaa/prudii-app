package com.prudii.mail.accounts

import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.MailSecurity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SetupFormTest {
    @Test
    fun hostsAreCleaned() {
        assertEquals("mail.example.test", SetupForm.cleanHost(" Mail.Example.Test. "))
        assertNull(SetupForm.cleanHost("bad host"))
        assertNull(SetupForm.cleanHost(""))
    }

    @Test
    fun addressNeedsALocalPartAndADomain() {
        val form = SetupForm(presetId = "custom", address = "me@example.test", user = "me", host = "mail.example.test")
        assertTrue(form.errors().isEmpty())
        for (bad in listOf("", "me", "@example.test", "me@", "me @example.test", "me@@example.test")) {
            assertEquals(setOf(SetupField.ADDRESS), form.copy(address = bad).errors())
        }
    }

    @Test
    fun savedFormComesBackTheSame() {
        val form = SetupForm(presetId = "custom", kind = AccountKind.POP3, address = "a@example.test", userEdited = true,
            security = MailSecurity.STARTTLS, color = 5)
        assertEquals(form, SetupForm.fromSaved(form.toSaved()))
    }

    @Test
    fun toStringHidesTheInput() {
        assertFalse(SetupForm(address = "a@example.test").toString().contains("example"))
    }
}
