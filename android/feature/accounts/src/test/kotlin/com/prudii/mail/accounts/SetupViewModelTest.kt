package com.prudii.mail.accounts

import android.app.Activity
import android.app.PendingIntent
import android.content.Intent
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.MailSecurity
import com.prudii.mail.mail.auth.GoogleGrant
import com.prudii.mail.mail.check.CheckResult
import com.prudii.mail.mail.net.ConnectionTrouble
import com.prudii.mail.mail.pop3.Pop3Keep
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class SetupViewModelTest {
    private val dispatcher = UnconfinedTestDispatcher()
    private val host = FakeAccountsHost()
    private var ids = 0

    @Before
    fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun model(saved: SavedStateHandle = SavedStateHandle()) =
        SetupViewModel(host, saved) { "id-${ids++}" }

    private fun test(body: suspend () -> Unit) = runTest(dispatcher) { body() }

    private val SetupViewModel.now get() = state.value

    private fun SetupViewModel.fill(address: String = "me@example.test", password: String = "secret") {
        setAddress(address)
        setPassword(password)
    }

    private fun pending(action: String) = PendingIntent.getActivity(
        ApplicationProvider.getApplicationContext(), 0, Intent(action), PendingIntent.FLAG_IMMUTABLE,
    )

    private fun activity() = Robolectric.buildActivity(Activity::class.java).get()

    private fun copyOf(saved: SavedStateHandle) = SavedStateHandle(saved.keys().associateWith { saved.get<Any>(it) })

    /** Pages seen while [steps] run, each step after the first showing the page it ended on. */
    private fun SetupViewModel.walk(vararg steps: SetupViewModel.() -> Unit): List<SetupPage> {
        val seen = mutableListOf(now.page)
        for (step in steps) {
            step()
            if (seen.last() != now.page) seen += now.page
        }
        return seen
    }

    private fun gated() = CompletableDeferred<Unit>().also { host.gate = it }

    @Test
    fun pagesPerWay() = test {
        host.list.value = listOf(account())
        // Template with a password
        var gate = gated()
        var m = model()
        assertEquals(
            listOf(SetupPage.PROVIDER, SetupPage.SIGN_IN, SetupPage.CHECK, SetupPage.FETCH),
            m.walk({ choose("gmx") }, { fill() }, { next() }, { gate.complete(Unit) }),
        )
        // Template, POP3
        gate = gated()
        m = model()
        assertEquals(
            listOf(SetupPage.PROVIDER, SetupPage.SIGN_IN, SetupPage.POP3_RULE, SetupPage.CHECK, SetupPage.FETCH),
            m.walk({ choose("gmx") }, { setKind(AccountKind.POP3) }, { fill() }, { next() }, { next() }, { gate.complete(Unit) }),
        )
        // Manual, IMAP
        gate = gated()
        m = model()
        assertEquals(
            listOf(SetupPage.PROVIDER, SetupPage.SIGN_IN, SetupPage.SERVERS, SetupPage.CHECK, SetupPage.FETCH),
            m.walk({ choose("custom") }, { fill() }, { next() }, { setHost("mail.example.test") }, { next() }, { gate.complete(Unit) }),
        )
        // Manual, POP3
        gate = gated()
        m = model()
        assertEquals(
            listOf(SetupPage.PROVIDER, SetupPage.SIGN_IN, SetupPage.SERVERS, SetupPage.POP3_RULE, SetupPage.CHECK, SetupPage.FETCH),
            m.walk(
                { choose("custom") }, { setKind(AccountKind.POP3) }, { fill() }, { next() },
                { setHost("mail.example.test") }, { next() }, { next() }, { gate.complete(Unit) },
            ),
        )
        // Google and Microsoft
        gate = gated()
        m = model()
        assertEquals(
            listOf(SetupPage.PROVIDER, SetupPage.BROWSER, SetupPage.CHECK, SetupPage.FETCH),
            m.walk({ choose("google") }, { onGoogleAccount("me@example.test") }, { gate.complete(Unit) }),
        )
        gate = gated()
        m = model()
        assertEquals(
            listOf(SetupPage.PROVIDER, SetupPage.BROWSER, SetupPage.CHECK, SetupPage.FETCH),
            m.walk({ choose("microsoft") }, { signInWithMicrosoft(activity()) }, { gate.complete(Unit) }),
        )
        assertEquals(AccountKind.OUTLOOK, host.microsoftAdds.single().first.kind)
        assertNull(host.microsoftAdds.single().first.smtp)
    }

    @Test
    fun welcomeOnlyWithoutAccounts() = test {
        assertEquals(SetupPage.WELCOME, model().now.page)
        val m = model()
        assertFalse(m.back())
        m.next()
        assertEquals(SetupPage.PROVIDER, m.now.page)
        assertTrue(m.back())
        assertEquals(SetupPage.WELCOME, m.now.page)

        host.list.value = listOf(account())
        assertEquals(SetupPage.PROVIDER, model().now.page)
        assertFalse(model().back())
    }

    private fun account() = AccountUi(
        "a", "A", "a@example.test", AccountKind.IMAP, "custom", 0, "a@example.test",
        ServerDraft("imap.example.test", 993, MailSecurity.TLS), null, com.prudii.mail.mail.pop3.Pop3Rule(),
        false, com.prudii.mail.data.SyncMode.INSTANT, null, null, false, null, false, false,
    )

    @Test
    fun backGoesTheSameWay() = test {
        host.list.value = listOf(account())
        val gate = gated()
        val m = model()
        m.choose("custom")
        m.setKind(AccountKind.POP3)
        m.fill()
        m.next()
        m.setHost("mail.example.test")
        m.next()
        assertEquals(SetupPage.POP3_RULE, m.now.page)
        m.next()
        assertEquals(SetupPage.CHECK, m.now.page)
        // From the check to the filled fields, and the job is gone.
        assertTrue(m.back())
        assertEquals(SetupPage.POP3_RULE, m.now.page)
        assertEquals("secret", m.now.password)
        assertEquals("mail.example.test", m.now.form.host)
        assertFalse(m.now.busy)
        assertTrue(m.back())
        assertEquals(SetupPage.SERVERS, m.now.page)
        assertTrue(m.back())
        assertEquals(SetupPage.SIGN_IN, m.now.page)
        assertTrue(m.back())
        assertEquals(SetupPage.PROVIDER, m.now.page)
        assertFalse(m.back())

        // After the fetch there is no way back into the form.
        m.choose("gmx")
        m.fill()
        m.next()
        gate.complete(Unit)
        assertEquals(SetupPage.FETCH, m.now.page)
        assertFalse(m.back())
    }

    @Test
    fun presetWithBoth() = test {
        var m = model()
        m.choose("gmx")
        assertTrue(m.now.form.canChooseKind)
        assertEquals(AccountKind.IMAP, m.now.form.kind)
        m.setKind(AccountKind.POP3)
        assertEquals(Triple("pop.gmx.net", "995", MailSecurity.TLS), Triple(m.now.form.host, m.now.form.port, m.now.form.security))
        m.setKind(AccountKind.IMAP)
        assertEquals("imap.gmx.net", m.now.form.host)

        m = model()
        m.choose("webde")
        assertTrue(m.now.form.canChooseKind)
        m.setKind(AccountKind.POP3)
        assertEquals("pop3.web.de", m.now.form.host)

        m = model()
        m.choose("apple")
        assertFalse(m.now.form.canChooseKind)
        assertEquals(AccountKind.IMAP, m.now.form.kind)
    }

    @Test
    fun portFollows() = test {
        val m = model()
        m.choose("custom")
        assertEquals("993", m.now.form.port)
        m.setSecurity(MailSecurity.STARTTLS)
        assertEquals("143", m.now.form.port)
        m.setSecurity(MailSecurity.TLS)
        assertEquals("993", m.now.form.port)
        m.setPort("1234")
        m.setSecurity(MailSecurity.STARTTLS)
        assertEquals("1234", m.now.form.port)

        m.setSecurity(MailSecurity.TLS)
        m.setPort("993")
        m.setKind(AccountKind.POP3)
        assertEquals("995", m.now.form.port)
        m.setSecurity(MailSecurity.STARTTLS)
        assertEquals("110", m.now.form.port)
        m.setPort("2110")
        m.setSecurity(MailSecurity.TLS)
        assertEquals("2110", m.now.form.port)

        assertEquals("587", m.now.form.smtpPort)
        m.setSmtpSecurity(MailSecurity.TLS)
        assertEquals("465", m.now.form.smtpPort)
        m.setSmtpSecurity(MailSecurity.STARTTLS)
        assertEquals("587", m.now.form.smtpPort)
        m.setSmtpPort("25")
        m.setSmtpSecurity(MailSecurity.TLS)
        assertEquals("25", m.now.form.smtpPort)
    }

    @Test
    fun userFollowsAddress() = test {
        val m = model()
        m.choose("custom")
        m.setAddress("a@example.test")
        assertEquals("a@example.test", m.now.form.user)
        m.setAddress("b@example.test")
        assertEquals("b@example.test", m.now.form.user)
        m.setUser("login")
        m.setAddress("c@example.test")
        assertEquals("login", m.now.form.user)
    }

    @Test
    fun cleanInput() = test {
        val m = model()
        m.choose("custom")
        m.setAddress("  me@example.test \t")
        m.setPassword("sec ret\r\n")
        m.setHost("mail.example.test.")
        m.setSmtpHost(" smtp.example.test. ")
        m.connect()
        val (draft, password, anyway) = host.adds.single()
        assertEquals("me@example.test", draft.address)
        assertEquals("me@example.test", draft.user)
        assertEquals("sec ret", password)
        assertEquals("mail.example.test", draft.incoming.host)
        assertEquals("smtp.example.test", draft.smtp?.host)
        assertEquals(587, draft.smtp?.port)
        assertFalse(anyway)
        assertEquals("id-0", draft.id)

        // A Google app password is shown in groups.
        host.google = false
        val g = model()
        g.choose("google")
        assertEquals(SetupPage.SIGN_IN, g.now.page)
        assertTrue(g.now.form.appPassword)
        g.fill(password = "abcd efgh ijkl mnop")
        g.connect()
        val google = host.adds.last()
        assertEquals("abcdefghijklmnop", google.second)
        assertEquals(AccountKind.GMAIL, google.first.kind)
        assertTrue(google.first.appPassword)
    }

    @Test
    fun invalidInputDoesNotConnect() = test {
        val m = model()
        m.choose("custom")
        m.fill(address = "no address", password = "")
        m.setHost("bad host")
        m.connect()
        assertTrue(host.adds.isEmpty())
        assertEquals(SetupPage.SIGN_IN, m.now.page)
        assertEquals(
            setOf(SetupField.ADDRESS, SetupField.PASSWORD, SetupField.HOST),
            m.now.errors,
        )
        m.setAddress("me@example.test")
        assertFalse(SetupField.ADDRESS in m.now.errors)
    }

    @Test
    fun errorsKeepInput() = test {
        val m = model()
        m.choose("custom")
        m.fill()
        m.setHost("mail.example.test")
        m.setSmtpHost("smtp.example.test")
        val form = m.now.form

        fun fails(result: SetupResult, marked: Set<SetupField>) {
            host.result = result
            m.connect()
            assertEquals(form, m.now.form)
            assertEquals("secret", m.now.password)
            assertEquals(marked, m.now.errors)
            assertEquals(SetupPage.CHECK, m.now.page)
            assertFalse(m.now.busy)
            assertNotNull(m.now.problem)
        }
        fails(SetupResult.Refused(ServerPart.INCOMING, null), setOf(SetupField.ADDRESS, SetupField.PASSWORD))
        fails(
            SetupResult.Trouble(ServerPart.INCOMING, CheckResult.Failed(ConnectionTrouble.HOST_NOT_FOUND)),
            setOf(SetupField.HOST),
        )
        fails(
            SetupResult.Trouble(ServerPart.OUTGOING, CheckResult.Failed(ConnectionTrouble.HOST_NOT_FOUND)),
            setOf(SetupField.SMTP_HOST),
        )
        fails(SetupResult.Trouble(ServerPart.INCOMING, CheckResult.Locked), emptySet())
        fails(SetupResult.Offline, emptySet())
        assertEquals(5, host.adds.size)
    }

    @Test
    fun outgoingFailureOffersAnyway() = test {
        val m = model()
        m.choose("gmx")
        m.fill()
        host.result = SetupResult.Trouble(ServerPart.OUTGOING, CheckResult.Failed(ConnectionTrouble.UNREACHABLE))
        m.connect()
        assertTrue(m.now.canConnectAnyway)
        host.result = SetupResult.Done
        m.connectAnyway()
        assertTrue(host.adds.last().third)
        assertEquals(SetupPage.FETCH, m.now.page)
        assertEquals("", m.now.password)
    }

    @Test
    fun rotationDuringCheck() = test {
        val gate = gated()
        val m = model()
        m.choose("gmx")
        m.fill()
        m.connect()
        // A new activity shows the same model and taps nothing new, or taps again.
        assertTrue(m.now.busy)
        m.connect()
        gate.complete(Unit)
        assertEquals(1, host.adds.size)
        assertEquals(SetupPage.FETCH, m.now.page)
    }

    @Test
    fun rotationDuringMicrosoft() = test {
        val gate = CompletableDeferred<Unit>().also { host.microsoftGate = it }
        val m = model()
        m.choose("microsoft")
        m.signInWithMicrosoft(activity())
        assertTrue(m.now.busy)
        m.signInWithMicrosoft(activity())
        gate.complete(Unit)
        assertEquals(1, host.microsoftCalls)
        assertEquals(1, host.microsoftAdds.size)
        assertEquals("user@example.test", host.microsoftAdds.single().first.address)
        assertEquals(SetupPage.FETCH, m.now.page)
    }

    @Test
    fun doubleTap() = test {
        val gate = gated()
        val m = model()
        m.choose("gmx")
        m.fill()
        m.connect()
        m.connect()
        m.connect()
        assertEquals(1, host.adds.size)
        gate.complete(Unit)
    }

    @Test
    fun cancelGoesBackToTheFields() = test {
        gated()
        val m = model()
        m.choose("gmx")
        m.fill()
        m.connect()
        m.cancel()
        assertEquals(SetupPage.SIGN_IN, m.now.page)
        assertFalse(m.now.busy)
        assertEquals("secret", m.now.password)
    }

    @Test
    fun homeDuringCheck() = test {
        val saved = SavedStateHandle()
        val gate = gated()
        val m = model(saved)
        m.choose("custom")
        m.fill(password = "pw-very-secret")
        m.setHost("mail.example.test")
        m.connect()
        assertTrue(m.now.busy)
        // Home: the view model lives on and goes on checking.
        assertTrue(m.now.busy)
        // Home and then the system ends the process: the form comes back without the password.
        for (key in saved.keys()) assertFalse(saved.get<Any>(key).toString().contains("pw-very-secret"))
        val again = model(copyOf(saved))
        assertFalse(again.now.busy)
        assertEquals("me@example.test", again.now.form.address)
        assertEquals("mail.example.test", again.now.form.host)
        assertEquals("", again.now.password)
        assertEquals(SetupNotice.PASSWORD_LOST, again.now.notice)
        gate.complete(Unit)
    }

    @Test
    fun processDeath() = test {
        val saved = SavedStateHandle()
        val m = model(saved)
        m.choose("custom")
        m.fill(password = "pw-very-secret")
        m.setHost("mail.example.test")
        for (key in saved.keys()) assertFalse(saved.get<Any>(key).toString().contains("pw-very-secret"))

        var again = model(copyOf(saved))
        assertEquals(SetupPage.SIGN_IN, again.now.page)
        assertEquals("me@example.test", again.now.form.address)
        assertEquals("mail.example.test", again.now.form.host)
        assertEquals("", again.now.password)
        assertEquals(SetupNotice.PASSWORD_LOST, again.now.notice)

        // In the check, with nothing saved yet.
        gated()
        m.setPassword("pw-very-secret")
        m.connect()
        for (key in saved.keys()) assertFalse(saved.get<Any>(key).toString().contains("pw-very-secret"))
        again = model(copyOf(saved))
        assertEquals(SetupPage.SERVERS, again.now.page)
        assertEquals("", again.now.password)
        assertEquals(SetupNotice.PASSWORD_LOST, again.now.notice)

        // The account was saved before the process died.
        host.existing += host.adds.single().first.id
        again = model(copyOf(saved))
        assertEquals(SetupPage.FETCH, again.now.page)

        // In the browser.
        val browser = SavedStateHandle()
        model(browser).choose("microsoft")
        again = model(copyOf(browser))
        assertEquals(SetupPage.PROVIDER, again.now.page)
        assertEquals(SetupNotice.BROWSER_LOST, again.now.notice)
    }

    @Test
    fun googleTwice() = test {
        val m = model()
        m.choose("google")
        host.authorizeGrant = GoogleGrant.Consent(pending("first"))
        host.consentResults += GoogleGrant.Consent(pending("second"))
        host.consentResults += GoogleGrant.Consent(pending("third"))
        m.onGoogleAccount("me@example.test")
        assertNotNull(m.now.consent)
        m.consentLaunched()
        assertNull(m.now.consent)

        m.onGoogleConsent(Intent())
        assertNotNull(m.now.consent)
        assertNull(m.now.problem)
        m.consentLaunched()

        m.onGoogleConsent(Intent())
        assertNull(m.now.consent)
        assertEquals(SetupProblem.GoogleAskedAgain, m.now.problem)
        assertEquals(SetupPage.BROWSER, m.now.page)
        assertTrue(host.googleAdds.isEmpty())
    }

    @Test
    fun googleToken() = test {
        val m = model()
        m.choose("google")
        host.authorizeGrant = GoogleGrant.Consent(pending("first"))
        host.consentResults += GoogleGrant.Token("tok")
        m.onGoogleAccount("me@example.test")
        m.onGoogleConsent(Intent())
        assertEquals("tok", host.googleAdds.single().second)
        assertEquals(AccountKind.GMAIL, host.googleAdds.single().first.kind)
        assertFalse(host.googleAdds.single().first.appPassword)
        assertEquals(SetupPage.FETCH, m.now.page)
    }

    @Test
    fun googleChooserClosed() = test {
        val m = model()
        m.choose("google")
        m.onGoogleAccount(null)
        assertNotNull(m.now.problem)
        assertEquals(SetupPage.BROWSER, m.now.page)
    }

    @Test
    fun pop3RuleGoesToTheDraft() = test {
        val m = model()
        m.choose("gmx")
        m.setKind(AccountKind.POP3)
        m.setKeep(Pop3Keep.AFTER_DAYS)
        m.setDays("30")
        m.fill()
        m.connect()
        assertEquals(Pop3Keep.AFTER_DAYS, host.adds.single().first.pop3Rule.keep)
        assertEquals(30, host.adds.single().first.pop3Rule.days)
    }
}
