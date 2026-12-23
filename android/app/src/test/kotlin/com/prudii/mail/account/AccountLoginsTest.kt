package com.prudii.mail.account

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.prudii.mail.data.CredentialStore
import com.prudii.mail.mail.auth.MicrosoftAuth
import com.prudii.mail.mail.auth.TokenProvider
import com.prudii.mail.mail.auth.TokenResult
import com.prudii.mail.mail.auth.TokenUse
import com.prudii.mail.mail.graph.BellState
import com.prudii.mail.mail.graph.PrefsGraphStateStore
import com.prudii.mail.mail.imap.ImapAuth
import com.prudii.mail.mail.pop3.PrefsPop3StateStore
import com.prudii.mail.proto.*
import com.prudii.mail.sync.SyncPauseStore
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AccountLoginsTest : ProtoTestBase() {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val accounts = MailAccountStore(context)
    private val secrets = CredentialStore(context)
    private var tokenAsks = 0
    private var tokenAnswer: TokenResult = TokenResult.Ok(FAKE_TOKEN)
    private val tokens = object : TokenProvider {
        override suspend fun token(accountId: String, use: TokenUse): TokenResult {
            tokenAsks++
            return tokenAnswer
        }

        override suspend fun refused(accountId: String, use: TokenUse) = Unit
    }
    private val logins = AccountLogins(
        accounts, secrets, SyncPauseStore(context), PrefsPop3StateStore(context), PrefsGraphStateStore(context),
        BellState(context), tokens, MicrosoftAuth(FakeMicrosoft()),
    )

    @Test
    fun gmailAppPassword() = runTest {
        assertEquals(SaveResult.SAVED, logins.save("g", GMAIL.copy(appPassword = true), PASSWORD))

        val auth = logins.imap("g")!!.auth
        assertEquals(ImapAuth.Password(PASSWORD), auth)
        assertEquals(0, tokenAsks)

        // The Google sign-in for the same address replaces the password.
        assertEquals(SaveResult.SAVED, logins.saveSignIn("g", GMAIL))
        assertFalse(accounts.find("g")!!.server.appPassword)
        assertTrue(logins.imap("g")!!.auth is ImapAuth.OAuth)
        assertNull(secrets.load("g"))
    }

    @Test
    fun gmailWithoutAppPasswordUsesAToken() = runTest {
        assertEquals(SaveResult.SAVED, logins.saveSignIn("g", GMAIL))
        val auth = logins.imap("g")!!.auth as ImapAuth.OAuth
        auth.token()
        assertEquals(1, tokenAsks)
    }

    @Test
    fun failedSignInKeepsTheAppPassword() = runTest {
        assertEquals(SaveResult.SAVED, logins.save("g", GMAIL.copy(appPassword = true), PASSWORD))
        val failing = object : android.content.ContextWrapper(context) {
            override fun getSharedPreferences(name: String, mode: Int): android.content.SharedPreferences {
                val real = super.getSharedPreferences(name, mode)
                return object : android.content.SharedPreferences by real {
                    override fun edit(): android.content.SharedPreferences.Editor {
                        val editor = real.edit()
                        return object : android.content.SharedPreferences.Editor by editor {
                            override fun putString(key: String, value: String?) = apply { editor.putString(key, value) }
                            override fun commit() = false
                        }
                    }
                }
            }
        }
        val broken = AccountLogins(
            MailAccountStore(failing), secrets, SyncPauseStore(context), PrefsPop3StateStore(context),
            PrefsGraphStateStore(context), BellState(context), tokens, MicrosoftAuth(FakeMicrosoft()),
        )

        assertEquals(SaveResult.FAILED, broken.saveSignIn("g", GMAIL))

        assertEquals(PASSWORD, secrets.load("g"))
    }

    private val anna =MailAccount("n", IMAP, "anna@example.test")

    private val smtpSettings = com.prudii.mail.data.SmtpSettings("smtp.example.test", 587, com.prudii.mail.data.MailSecurity.STARTTLS)

    @Test
    fun smtpTokenTroubleIsTyped() = runTest {
        val gmailSmtp = com.prudii.mail.data.SmtpSettings("smtp.gmail.com", 587, com.prudii.mail.data.MailSecurity.STARTTLS)
        assertEquals(SaveResult.SAVED, logins.add(MailAccount("go", GMAIL, GMAIL_USER, smtp = gmailSmtp), null))

        tokenAnswer = TokenResult.NeedsLogin
        try {
            logins.smtp("go")
            org.junit.Assert.fail("no login: the sender must hear of it")
        } catch (_: com.prudii.mail.mail.imap.ImapLoginException) {
        }
        tokenAnswer = TokenResult.Offline
        try {
            logins.smtp("go")
            org.junit.Assert.fail("no network: the sender must hear of it")
        } catch (_: com.prudii.mail.mail.imap.ImapUnavailableException) {
        }
    }

    @Test
    fun smtpLogin() = runTest {
        // Password account: same values as the check in the setup.
        assertEquals(SaveResult.SAVED, logins.add(MailAccount("p", IMAP, "anna@example.test", smtp = smtpSettings), PASSWORD))
        val plain = logins.smtp("p")!!
        assertEquals("smtp.example.test", plain.host)
        assertEquals(587, plain.port)
        assertEquals(com.prudii.mail.data.MailSecurity.STARTTLS, plain.security)
        assertEquals("anna", plain.user)
        assertEquals(PASSWORD, (plain.auth as com.prudii.mail.mail.smtp.SmtpAuth.Password).value)

        // Gmail with an app password.
        val gmailSmtp = com.prudii.mail.data.SmtpSettings("smtp.gmail.com", 587, com.prudii.mail.data.MailSecurity.STARTTLS)
        assertEquals(SaveResult.SAVED, logins.add(MailAccount("ga", GMAIL.copy(appPassword = true), GMAIL_USER, smtp = gmailSmtp), PASSWORD))
        val app = logins.smtp("ga")!!
        assertEquals(GMAIL_USER, app.user)
        assertEquals(PASSWORD, (app.auth as com.prudii.mail.mail.smtp.SmtpAuth.Password).value)
        assertEquals(0, tokenAsks)

        // Gmail with the sign-in: a token, asked for when the config is built.
        assertEquals(SaveResult.SAVED, logins.add(MailAccount("go", GMAIL, GMAIL_USER, smtp = gmailSmtp), null))
        val oauth = logins.smtp("go")!!
        assertEquals("smtp.gmail.com", oauth.host)
        assertEquals(FAKE_TOKEN, (oauth.auth as com.prudii.mail.mail.smtp.SmtpAuth.OAuth).token)

        // Outlook sends through Graph; no account without settings either.
        assertEquals(SaveResult.SAVED, logins.add(MailAccount("o", OUTLOOK, OUTLOOK_USER), null))
        assertNull(logins.smtp("o"))
        assertEquals(SaveResult.SAVED, logins.add(MailAccount("n2", IMAP, "b@example.test"), PASSWORD))
        assertNull(logins.smtp("n2"))
        assertNull(logins.smtp("unknown"))
    }

    @Test
    fun addTwice() = runTest {
        assertEquals(SaveResult.SAVED, logins.add(anna, PASSWORD))
        assertEquals(SaveResult.SAVED, logins.add(anna, "other"))

        assertEquals(1, accounts.accounts.value.size)
        assertEquals(PASSWORD, secrets.load("n"))
        assertTrue(accounts.unfinished.isEmpty())
    }

    @Test
    fun keystoreBusy() = runTest {
        FakeAndroidKeyStore.broken = true
        assertEquals(SaveResult.FAILED, logins.add(anna, PASSWORD))
        assertNull(accounts.find("n"))
        assertTrue(accounts.unfinished.isEmpty())

        FakeAndroidKeyStore.broken = false
        assertEquals(SaveResult.SAVED, logins.save("o", IMAP, PASSWORD))
        FakeAndroidKeyStore.broken = true
        // Keeping the password needs it to be read; a new one needs the key.
        assertEquals(SaveResult.FAILED, logins.save("o", IMAP.copy(port = 143), ""))
        assertEquals(SaveResult.FAILED, logins.save("o", IMAP.copy(port = 143), "new"))
        FakeAndroidKeyStore.broken = false

        assertEquals(PASSWORD, secrets.load("o"))
        assertEquals(993, accounts.find("o")!!.server.port)
    }
}
