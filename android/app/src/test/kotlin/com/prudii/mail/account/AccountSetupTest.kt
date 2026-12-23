package com.prudii.mail.account

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.prudii.mail.accounts.AccountDraft
import com.prudii.mail.accounts.ServerDraft
import com.prudii.mail.accounts.ServerPart
import com.prudii.mail.accounts.SetupResult
import com.prudii.mail.accounts.SetupStep
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.CredentialStore
import com.prudii.mail.data.MailSecurity
import com.prudii.mail.data.SmtpSettings
import com.prudii.mail.data.SyncMode
import com.prudii.mail.mail.auth.MicrosoftAuth
import com.prudii.mail.mail.auth.MicrosoftLogin
import com.prudii.mail.mail.auth.TokenProvider
import com.prudii.mail.mail.auth.TokenResult
import com.prudii.mail.mail.auth.TokenUse
import com.prudii.mail.mail.check.AccountCheck
import com.prudii.mail.mail.check.CheckResult
import com.prudii.mail.mail.check.MailboxCheck
import com.prudii.mail.mail.check.ServerReply
import com.prudii.mail.mail.graph.BellState
import com.prudii.mail.mail.graph.FakeGraphMailbox
import com.prudii.mail.mail.graph.PrefsGraphStateStore
import com.prudii.mail.mail.imap.ImapLoginException
import com.prudii.mail.mail.imap.ImapUnavailableException
import com.prudii.mail.mail.net.ConnectionTrouble
import com.prudii.mail.mail.pop3.PrefsPop3StateStore
import com.prudii.mail.mail.pop3.Pop3Listing
import com.prudii.mail.mail.smtp.SmtpClient
import com.prudii.mail.mail.smtp.SmtpConfig
import com.prudii.mail.proto.*
import com.prudii.mail.sync.SyncPauseStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private class FakeSmtp : SmtpClient {
    val configs = mutableListOf<SmtpConfig>()
    var answer: CheckResult = CheckResult.Ok

    override suspend fun check(config: SmtpConfig): CheckResult {
        configs += config
        return answer
    }
}

class AccountSetupTest : ProtoTestBase() {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val accounts = MailAccountStore(context)
    private val secrets = CredentialStore(context)
    private val notices = mutableListOf<Pair<String, Boolean>>()
    private val pauses = SyncPauseStore(context, onLogin = { id, needed -> notices += id to needed })
    private val microsoftApi = FakeMicrosoft()
    private val microsoft = MicrosoftAuth(microsoftApi)
    private val tokens = object : TokenProvider {
        override suspend fun token(accountId: String, use: TokenUse): TokenResult = TokenResult.Ok(FAKE_TOKEN)

        override suspend fun refused(accountId: String, use: TokenUse) = Unit
    }
    private val logins = AccountLogins(
        accounts, secrets, pauses, PrefsPop3StateStore(context), PrefsGraphStateStore(context),
        BellState(context), tokens, microsoft,
    )
    private val imap = FakeImap()
    private val pop3 = FakePop3()
    private val smtp = FakeSmtp()
    private var graph = FakeGraphMailbox().also { it.folder("inbox", "Inbox", wellKnown = "inbox") }
    private var online = true
    private val fetches = mutableListOf<String>()
    private val check = AccountCheck(imap, pop3, smtp)
    private val moved = mutableListOf<ServerSettings>()
    private fun setup() = AccountSetup(
        { online }, accounts, logins, check, MailboxCheck(graph, check), microsoft,
        CoroutineScope(Dispatchers.Unconfined), { fetches += it },
        savePassword = { id, server, password -> moved += server; logins.save(id, server, password) },
    )

    private val tls = MailSecurity.TLS
    private fun imapDraft(id: String, address: String = "anna@example.test") = AccountDraft(
        id, "custom", AccountKind.IMAP, address, address, "Privat", 0xFF3B82F6.toInt(),
        ServerDraft("imap.example.test", 993, tls), ServerDraft("smtp.example.test", 465, tls),
    )

    private fun pop3Draft(id: String, address: String = "bert@example.test") = AccountDraft(
        id, "custom", AccountKind.POP3, address, "bert", "", null,
        ServerDraft("pop.example.test", 995, tls), ServerDraft("smtp.example.test", 587, MailSecurity.STARTTLS),
    )

    private fun gmailDraft(id: String, appPassword: Boolean = false) = AccountDraft(
        id, "google", AccountKind.GMAIL, "gerda@example.test", "gerda@example.test", "", null,
        ServerDraft("imap.gmail.com", 993, tls), ServerDraft("smtp.gmail.com", 465, tls), appPassword = appPassword,
    )

    private fun outlookDraft(id: String) = AccountDraft(
        id, "microsoft", AccountKind.OUTLOOK, "olaf@example.test", "olaf@example.test", "Arbeit", null,
        ServerDraft("outlook.office365.com", 993, tls), null,
    )

    private val login = MicrosoftLogin("login-1", "olaf@example.test")
    private val steps = mutableListOf<SetupStep>()
    private fun step(s: SetupStep) {
        steps += s
    }

    private suspend fun add(draft: AccountDraft, anyway: Boolean = false) = setup().add(draft, PASSWORD, anyway, ::step)

    private fun assertNothingSaved(id: String) {
        assertNull(accounts.find(id))
        assertNull(secrets.load(id))
        assertTrue(accounts.unfinished.isEmpty())
        assertFalse(pauses.needsLogin(id))
        assertTrue(fetches.isEmpty())
    }

    @Test
    fun allFourKinds() = runTest {
        assertEquals(SetupResult.Done, add(imapDraft("i")))
        assertEquals(SetupResult.Done, add(pop3Draft("p")))
        assertEquals(SetupResult.Done, setup().addGoogle(gmailDraft("g"), FAKE_TOKEN, ::step))
        assertEquals(SetupResult.Done, setup().addMicrosoft(outlookDraft("o"), login, ::step))

        val i = accounts.find("i")!!
        assertEquals(AccountKind.IMAP, i.server.kind)
        assertEquals("Privat", i.displayName)
        assertEquals(0xFF3B82F6.toInt(), i.color)
        assertEquals("custom", i.presetId)
        assertEquals(SmtpSettings("smtp.example.test", 465, tls), i.smtp)
        assertEquals(SyncMode.INSTANT, i.mode)
        assertEquals(PASSWORD, secrets.load("i"))

        val p = accounts.find("p")!!
        assertEquals(SyncMode.EVERY_5, p.mode)
        assertEquals(MailSecurity.STARTTLS, p.smtp!!.security)
        assertEquals("bert", p.server.user)

        val g = accounts.find("g")!!
        assertEquals(SyncMode.INSTANT, g.mode)
        assertFalse(g.server.appPassword)
        assertNull(secrets.load("g"))

        val o = accounts.find("o")!!
        assertEquals("login-1", o.server.loginId)
        assertEquals(SyncMode.INSTANT, o.mode)
        assertNull(o.smtp)
        assertNull(secrets.load("o"))

        assertEquals(SetupResult.Done, add(gmailDraft("a", appPassword = true).copy(address = "gina@example.test", user = "gina@example.test")))
        assertTrue(accounts.find("a")!!.server.appPassword)

        // Once for each account.
        assertEquals(listOf("i", "p", "g", "o", "a"), fetches)
        assertTrue(accounts.unfinished.isEmpty())
        assertTrue(SetupStep.FETCH in steps)
    }

    @Test
    fun nothingBeforeSuccess() = runTest {
        val refused = ImapLoginException(ServerReply.of("denied"))
        val cases = listOf<Pair<AccountDraft, () -> Unit>>(
            imapDraft("a") to { imap.answer = { throw refused } },
            imapDraft("b") to { imap.answer = { throw ImapUnavailableException("x", ConnectionTrouble.INSECURE) } },
            imapDraft("c") to { smtp.answer = CheckResult.LoginRefused(null) },
            pop3Draft("d") to { pop3.answer = { Pop3Listing.InUse } },
            pop3Draft("e") to { pop3.answer = { Pop3Listing.TooSoon } },
            pop3Draft("f") to { pop3.answer = { Pop3Listing.NeedsLogin() } },
            imapDraft("g") to { online = false },
        )
        for ((draft, arrange) in cases) {
            arrange()
            val result = add(draft)
            assertTrue(result.toString(), result != SetupResult.Done)
            assertNothingSaved(draft.id)
            imap.answer = { com.prudii.mail.mail.imap.FolderState(uidValidity = 1, uidNext = 5, messages = 4) }
            pop3.answer = { Pop3Listing.Uidls(listOf("a"), null) }
            smtp.answer = CheckResult.Ok
            online = true
        }
        graph = FakeGraphMailbox()
        assertEquals(SetupResult.NoMailbox, setup().addMicrosoft(outlookDraft("o"), login, ::step))
        assertNothingSaved("o")
        assertTrue(accounts.accounts.value.isEmpty())
    }

    @Test
    fun offlineFirst() = runTest {
        online = false
        assertEquals(SetupResult.Offline, add(imapDraft("a")))
        assertEquals(SetupResult.Offline, add(pop3Draft("b")))
        assertTrue(imap.configs.isEmpty() && pop3.configs.isEmpty() && smtp.configs.isEmpty())

        online = true
        imap.answer = { throw ImapUnavailableException("x", ConnectionTrouble.HOST_NOT_FOUND) }
        assertEquals(
            SetupResult.Trouble(ServerPart.INCOMING, CheckResult.Failed(ConnectionTrouble.HOST_NOT_FOUND)),
            add(imapDraft("a")),
        )

        // The network went while the check ran: that is no unknown server.
        imap.answer = { online = false; throw ImapUnavailableException("x", ConnectionTrouble.UNREACHABLE) }
        assertEquals(SetupResult.Offline, add(imapDraft("a")))
        assertNothingSaved("a")
    }

    @Test
    fun smtpFails() = runTest {
        val reply = ServerReply.of("no")
        smtp.answer = CheckResult.LoginRefused(reply)
        assertEquals(SetupResult.Refused(ServerPart.OUTGOING, reply), add(imapDraft("a")))
        assertNothingSaved("a")

        assertEquals(SetupResult.Done, add(imapDraft("a"), anyway = true))
        assertEquals(SmtpSettings("smtp.example.test", 465, tls), accounts.find("a")!!.smtp)
        assertEquals(listOf("a"), fetches)
    }

    @Test
    fun incomingFails() = runTest {
        imap.answer = { throw ImapLoginException(null) }
        assertEquals(SetupResult.Refused(ServerPart.INCOMING, null), add(imapDraft("a")))
        assertTrue(smtp.configs.isEmpty())
        assertNothingSaved("a")
    }

    @Test
    fun sameAddress() = runTest {
        assertEquals(SetupResult.Done, add(pop3Draft("p", "alex@example.test")))
        fetches.clear()
        smtp.configs.clear()

        assertEquals(SetupResult.AlreadyThere(AccountKind.POP3), add(imapDraft("i", "Alex@Example.test")))
        assertTrue(imap.configs.isEmpty() && smtp.configs.isEmpty())
        assertNull(accounts.find("i"))

        assertEquals(SetupResult.Done, setup().addMicrosoft(outlookDraft("o"), login, ::step))
        // The same login again, for the same address: the login of the account stays.
        assertEquals(
            SetupResult.AlreadyThere(AccountKind.OUTLOOK),
            setup().addMicrosoft(outlookDraft("o2").copy(address = "OLAF@example.test"), login, ::step),
        )
        assertTrue(microsoftApi.removed.isEmpty())
        // Another login for it: the new one goes.
        assertEquals(
            SetupResult.AlreadyThere(AccountKind.OUTLOOK),
            setup().addMicrosoft(outlookDraft("o3"), MicrosoftLogin("login-2", "olaf@example.test"), ::step),
        )
        assertEquals(listOf("login-2"), microsoftApi.removed)
        assertEquals("login-1", accounts.find("o")!!.server.loginId)
    }

    @Test
    fun cancelled() = runTest {
        imap.answer = { awaitCancellation() }
        val job = launch(Dispatchers.Unconfined) { add(imapDraft("a")) }
        assertEquals(1, imap.configs.size)
        job.cancel()
        job.join()
        assertNothingSaved("a")

        imap.answer = { com.prudii.mail.mail.imap.FolderState(uidValidity = 1, uidNext = 5, messages = 4) }
        val saving = launch(Dispatchers.Unconfined, start = CoroutineStart.LAZY) { add(imapDraft("b")) }
        logins.stepDone = { if (it == "marked") saving.cancel() }
        saving.start()
        saving.join()

        assertNotNull(accounts.find("b"))
        assertEquals(PASSWORD, secrets.load("b"))
        assertTrue(accounts.unfinished.isEmpty())
        assertEquals(listOf("b"), fetches)
    }

    @Test
    fun cancelledWhileSavingMicrosoft() = runTest {
        // The save runs on its own scope and has not started yet when the caller is cancelled.
        val queued = AccountSetup(
            { online }, accounts, logins, check, MailboxCheck(graph, check), microsoft,
            CoroutineScope(StandardTestDispatcher(testScheduler)), { fetches += it },
        )
        val job = launch(Dispatchers.Unconfined) {
            val self = coroutineContext[kotlinx.coroutines.Job]!!
            queued.addMicrosoft(outlookDraft("o"), login) { if (it == SetupStep.SAVE) self.cancel() }
        }
        job.join()
        testScheduler.advanceUntilIdle()

        assertTrue(microsoftApi.removed.isEmpty())
        assertEquals("login-1", accounts.find("o")!!.server.loginId)
        assertTrue(accounts.unfinished.isEmpty())
        assertEquals(listOf("o"), fetches)
    }

    @Test
    fun cancelledWhileCheckingMicrosoft() = runTest {
        graph = FakeGraphMailbox()
        val job = launch(Dispatchers.Unconfined, start = CoroutineStart.LAZY) {
            setup().addMicrosoft(outlookDraft("o"), login, ::step)
        }
        job.start()
        job.cancel()
        job.join()
        assertEquals(listOf("login-1"), microsoftApi.removed)
        assertNothingSaved("o")
    }

    @Test
    fun offlineDuringCheck() = runTest {
        imap.answer = { online = false; throw ImapUnavailableException("x", ConnectionTrouble.HOST_NOT_FOUND) }
        assertEquals(SetupResult.Offline, add(imapDraft("a")))
        assertNothingSaved("a")
    }

    @Test
    fun outlookWithoutMailbox() = runTest {
        graph = FakeGraphMailbox()
        assertEquals(SetupResult.NoMailbox, setup().addMicrosoft(outlookDraft("o"), login, ::step))
        assertEquals(listOf("login-1"), microsoftApi.removed)
        assertNothingSaved("o")
    }

    @Test
    fun keystoreBusy() = runTest {
        FakeAndroidKeyStore.broken = true
        try {
            assertEquals(SetupResult.NotSaved, add(imapDraft("a")))
            assertNothingSaved("a")
        } finally {
            FakeAndroidKeyStore.broken = false
        }
        assertEquals(SetupResult.Done, add(imapDraft("a")))
        assertEquals(PASSWORD, secrets.load("a"))
        assertEquals(listOf("a"), fetches)
    }

    private fun needLogin(id: String) {
        pauses.loginRejected(id, pauses.loginVersion(id))
        assertTrue(pauses.needsLogin(id))
        notices.clear()
        fetches.clear()
        imap.configs.clear()
        smtp.configs.clear()
    }

    private val smtpDraft = ServerDraft("smtp.example.test", 465, tls)

    @Test
    fun again() = runTest {
        assertEquals(SetupResult.Done, add(imapDraft("a")))
        needLogin("a")
        notices += "a" to true

        imap.answer = { throw ImapLoginException(null) }
        assertEquals(SetupResult.Refused(ServerPart.INCOMING, null), setup().signInAgain("a", "wrong"))
        assertEquals(1, imap.configs.size)
        assertTrue(pauses.needsLogin("a"))
        assertEquals(PASSWORD, secrets.load("a"))
        assertEquals(listOf("a" to true), notices)
        assertTrue(fetches.isEmpty())

        imap.answer = { com.prudii.mail.mail.imap.FolderState(uidValidity = 1, uidNext = 5, messages = 4) }
        assertEquals(SetupResult.Done, setup().signInAgain("a", "new-secret"))
        assertFalse(pauses.needsLogin("a"))
        assertEquals("a" to false, notices.last())
        assertEquals("new-secret", secrets.load("a"))
        assertEquals(listOf("a"), fetches)
    }

    @Test
    fun againOtherAccount() = runTest {
        assertEquals(SetupResult.Done, setup().addGoogle(gmailDraft("g"), FAKE_TOKEN, ::step))
        assertEquals(SetupResult.Done, setup().addMicrosoft(outlookDraft("o"), login, ::step))
        needLogin("g")
        needLogin("o")

        assertEquals(SetupResult.OtherAccount, setup().googleAgain("g", "other@example.test", FAKE_TOKEN))
        assertTrue(pauses.needsLogin("g"))
        assertTrue(fetches.isEmpty())

        val foreign = MicrosoftLogin("login-2", "other@example.test")
        assertEquals(SetupResult.OtherAccount, setup().microsoftAgain("o", foreign))
        assertEquals(listOf("login-2"), microsoftApi.removed)
        assertEquals("login-1", accounts.find("o")!!.server.loginId)
        assertTrue(pauses.needsLogin("o"))
        assertTrue(fetches.isEmpty())

        assertEquals(SetupResult.Done, setup().googleAgain("g", "Gerda@Example.test", FAKE_TOKEN))
        assertEquals(SetupResult.Done, setup().microsoftAgain("o", login))
        assertFalse(pauses.needsLogin("g") || pauses.needsLogin("o"))
        assertEquals(listOf("g", "o"), fetches)
    }

    @Test
    fun againWhileFetching() = runTest {
        assertEquals(SetupResult.Done, add(imapDraft("a")))
        val before = pauses.loginVersion("a")
        assertEquals(SetupResult.Done, setup().signInAgain("a", "new-secret"))
        // The fetch that began with the old password is refused late: that no longer counts.
        assertFalse(pauses.loginRejected("a", before))
        assertFalse(pauses.needsLogin("a"))
    }

    @Test
    fun hostNeedsPassword() = runTest {
        assertEquals(SetupResult.Done, add(imapDraft("a")))
        needLogin("a")
        val user = "anna@example.test"

        val otherHost = ServerDraft("imap2.example.test", 993, tls)
        assertEquals(SetupResult.PasswordNeeded, setup().changeServers("a", user, otherHost, smtpDraft, "", false))
        val otherSmtp = ServerDraft("smtp2.example.test", 465, tls)
        assertEquals(
            SetupResult.PasswordNeeded,
            setup().changeServers("a", user, ServerDraft("imap.example.test", 993, tls), otherSmtp, "", false),
        )
        assertTrue(imap.configs.isEmpty() && smtp.configs.isEmpty())
        assertEquals("imap.example.test", accounts.find("a")!!.server.host)
        assertEquals(PASSWORD, secrets.load("a"))

        // Only port and security: the stored password is enough.
        assertEquals(
            SetupResult.Done,
            setup().changeServers(
                "a", user, ServerDraft("imap.example.test", 143, MailSecurity.STARTTLS),
                ServerDraft("smtp.example.test", 587, MailSecurity.STARTTLS), "", false,
            ),
        )
        assertEquals(143, accounts.find("a")!!.server.port)
        assertEquals(587, accounts.find("a")!!.smtp!!.port)
        assertEquals(PASSWORD, secrets.load("a"))
        assertEquals(1, imap.configs.size)
        assertEquals(1, smtp.configs.size)
    }

    @Test
    fun newMailbox() = runTest {
        assertEquals(SetupResult.Done, add(imapDraft("a")))
        moved.clear()
        val other = ServerDraft("imap2.example.test", 993, tls)
        assertEquals(SetupResult.Done, setup().changeServers("a", "anna@example.test", other, smtpDraft, "new-secret", false))
        // The change of the mailbox goes through the hook that resets what the old server left.
        assertEquals("imap2.example.test", moved.single().host)
        assertEquals("new-secret", secrets.load("a"))
        assertEquals(listOf("a", "a"), fetches)

        // A refused check changes nothing.
        imap.answer = { throw ImapLoginException(null) }
        moved.clear()
        val refused = setup().changeServers("a", "anna@example.test", ServerDraft("imap3.example.test", 993, tls), smtpDraft, "x", false)
        assertEquals(SetupResult.Refused(ServerPart.INCOMING, null), refused)
        assertTrue(moved.isEmpty())
        assertEquals("imap2.example.test", accounts.find("a")!!.server.host)
    }

    @Test
    fun onlySmtp() = runTest {
        assertEquals(SetupResult.Done, add(imapDraft("a")))
        accounts.markRun("a", 1234L)
        needLogin("a")
        moved.clear()

        val other = ServerDraft("smtp2.example.test", 587, MailSecurity.STARTTLS)
        assertEquals(SetupResult.Done, setup().changeServers("a", "anna@example.test", imapDraft("a").incoming, other, PASSWORD, false))
        assertEquals("smtp2.example.test", accounts.find("a")!!.smtp!!.host)
        assertTrue(fetches.isEmpty())
        assertTrue(moved.isEmpty())
        assertTrue(imap.configs.isEmpty())
        assertEquals(1, smtp.configs.size)
        assertEquals(1234L, accounts.find("a")!!.lastRunAt)

        // The outgoing check fails: nothing changes, unless the user saves anyway.
        smtp.answer = CheckResult.LoginRefused(null)
        val again = ServerDraft("smtp3.example.test", 587, MailSecurity.STARTTLS)
        assertEquals(
            SetupResult.Refused(ServerPart.OUTGOING, null),
            setup().changeServers("a", "anna@example.test", imapDraft("a").incoming, again, PASSWORD, false),
        )
        assertEquals("smtp2.example.test", accounts.find("a")!!.smtp!!.host)
        assertEquals(
            SetupResult.Done,
            setup().changeServers("a", "anna@example.test", imapDraft("a").incoming, again, PASSWORD, true),
        )
        assertEquals("smtp3.example.test", accounts.find("a")!!.smtp!!.host)
    }

    @Test
    fun oldAccountWithoutSmtp() = runTest {
        assertEquals(SetupResult.Done, add(imapDraft("a").copy(smtp = null)))
        assertNull(accounts.find("a")!!.smtp)
        fetches.clear()

        // Filled in later.
        assertEquals(
            SetupResult.Done,
            setup().changeServers("a", "anna@example.test", imapDraft("a").incoming, smtpDraft, PASSWORD, false),
        )
        assertEquals(SmtpSettings("smtp.example.test", 465, tls), accounts.find("a")!!.smtp)
        assertTrue(fetches.isEmpty())
    }
}
