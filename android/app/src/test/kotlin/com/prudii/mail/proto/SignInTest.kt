package com.prudii.mail.proto

import com.prudii.mail.account.*
import com.prudii.mail.*
import com.prudii.mail.account.FetchOutcome
import android.app.Activity
import android.content.Context
import com.prudii.mail.data.IdleSupport
import com.prudii.mail.data.SyncMode
import com.prudii.mail.mail.auth.GoogleAuthException
import com.prudii.mail.mail.auth.MicrosoftLogin
import com.prudii.mail.mail.auth.MicrosoftTrouble
import com.prudii.mail.mail.graph.DeltaPage
import com.prudii.mail.mail.imap.IdleEvent
import com.prudii.mail.mail.imap.ImapAuth
import com.prudii.mail.mail.imap.ImapLoginException
import com.prudii.mail.mail.net.ConnectionTrouble
import com.prudii.mail.sync.SlowReason
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.Robolectric

class SignInTest : ProtoTestBase() {
    private fun signIn(id: String, server: ServerSettings): SaveResult =
        runBlocking { sync.saveSignIn(id, server) }

    private fun addSignedIn(id: String, server: ServerSettings) =
        assertEquals(SaveResult.SAVED, signIn(id, server))

    private fun prefs(name: String) = app.getSharedPreferences(name, Context.MODE_PRIVATE)

    private val activity: Activity get() = Robolectric.buildActivity(Activity::class.java).get()

    @Test
    fun savingAGmailAccountFetchesOverImapWithItsToken() {
        addSignedIn("g", GMAIL)

        val config = app.imap.configs.single()
        assertEquals("imap.gmail.com", config.host)
        assertEquals(993, config.port)
        assertEquals(GMAIL_USER, config.user)
        val auth = config.auth as ImapAuth.OAuth
        assertEquals(FAKE_TOKEN, runBlocking { auth.token() })
        assertEquals(GMAIL_USER, app.google.authorized.first())
        assertEquals(FetchOutcome.Ok(0), account("g").outcome)
        assertTrue(app.graph.tokens.isEmpty())
    }

    @Test
    fun savingAnOutlookAccountFetchesOverGraph() {
        addSignedIn("o", OUTLOOK)

        assertEquals(listOf(FAKE_TOKEN), app.graph.tokens)
        assertTrue("Outlook is fetched over Graph, not IMAP", app.imap.configs.isEmpty())
        assertEquals(FetchOutcome.Ok(0), account("o").outcome)

        val config = runBlocking { sync.instantConfig("o") }!!
        assertEquals("outlook.office365.com", config.host)
        assertEquals(993, config.port)
        assertEquals(FAKE_TOKEN, runBlocking { (config.auth as ImapAuth.OAuth).token() })
    }

    @Test
    fun aDeniedImapRightKeepsTheAccountRunning() {
        exempt(true)
        app.microsoft.imap = microsoftTrouble(MicrosoftTrouble.NEEDS_LOGIN)
        app.imap.idleScript = { config ->
            flow {
                try {
                    check((config.auth as ImapAuth.OAuth).token().isNotEmpty())
                } catch (_: ImapLoginException) {
                    emit(IdleEvent.NeedsLogin)
                }
            }
        }
        addSignedIn("o", OUTLOOK)
        sync.setMode("o", SyncMode.INSTANT)
        val config = runBlocking { sync.instantConfig("o") }!!

        val rounds = (1..3).map { runBlocking { sync.instantClient.idle(config, { 1 }, flow {}).toList() } }
        assertTrue(rounds[0].single() is IdleEvent.Lost)
        assertTrue(rounds[1].single() is IdleEvent.Lost)
        assertEquals(IdleEvent.NotSupported, rounds[2].single())

        // What the instant service does with that.
        runBlocking { sync.setIdle("o", IdleSupport.NO) }
        assertFalse("the bell never pauses the account", account("o").needsLogin)
        sync.fetch("o")
        assertEquals(FetchOutcome.Ok(0), account("o").outcome)
        assertEquals(SlowReason.NO_IDLE, account("o").slower)
        assertEquals(IdleSupport.NO, account("o").account.idle)
    }

    @Test
    fun theBellIsTriedAgainTheNextDay() {
        app.microsoft.imap = microsoftTrouble(MicrosoftTrouble.NEEDS_LOGIN)
        app.imap.idleScript = { flow { emit(IdleEvent.NotSupported) } }
        addSignedIn("o", OUTLOOK)
        val config = runBlocking { sync.instantConfig("o") }!!
        runBlocking { sync.instantClient.idle(config, { 1 }, flow {}).toList() }
        runBlocking { sync.setIdle("o", IdleSupport.NO) }

        pass(23 * 60)
        sync.fetch("o")
        assertEquals("not yet", IdleSupport.NO, account("o").account.idle)

        pass(61)
        sync.fetch("o")
        assertEquals(IdleSupport.UNKNOWN, account("o").account.idle)
        assertTrue("bell-retry" in runBlocking { sync.exportLog() }.readText())
    }

    @Test
    fun offlineTokensDoNotPauseTheAccount() {
        app.google.authorize = { throw GoogleAuthException(7) }
        app.microsoft.graph = microsoftTrouble(MicrosoftTrouble.TEMPORARY)
        addSignedIn("g", GMAIL)
        addSignedIn("o", OUTLOOK)

        for (id in listOf("g", "o")) {
            assertEquals(id, FetchOutcome.Failed(ConnectionTrouble.UNREACHABLE, if (id == "o") "ms-temporary-7" else null), account(id).outcome)
            assertFalse(id, account(id).needsLogin)
        }
    }

    @Test
    fun aRefusedSignInPausesUntilSignedInAgain() {
        app.microsoft.graph = microsoftTrouble(MicrosoftTrouble.NEEDS_LOGIN)
        addSignedIn("o", OUTLOOK)
        assertTrue(account("o").needsLogin)

        app.microsoft.graph = { FAKE_TOKEN }
        addSignedIn("o", OUTLOOK)
        assertFalse(account("o").needsLogin)
        assertEquals(FetchOutcome.Ok(0), account("o").outcome)
    }

    @Test
    fun signingInWithAnotherAccountChangesNothing() {
        addSignedIn("o", OUTLOOK)
        addSignedIn("g", GMAIL)
        val other = OUTLOOK.copy(user = "otto@outlook.test", loginId = "login-2")

        assertEquals(SaveResult.OTHER_ACCOUNT, signIn("o", other))
        assertEquals(SaveResult.OTHER_ACCOUNT, signIn("g", GMAIL.copy(user = "gabi@gmail.test")))
        assertEquals(OUTLOOK, account("o").account.server)
        assertEquals(GMAIL, account("g").account.server)
        assertEquals("the foreign login does not stay in MSAL", listOf("login-2"), app.microsoft.removed)

        val shouting = OUTLOOK.copy(user = OUTLOOK_USER.uppercase())
        assertEquals(SaveResult.SAVED, signIn("o", shouting))
        assertEquals("the stored spelling stays", OUTLOOK, account("o").account.server)
    }

    @Test
    fun aLoginOfAnotherAccountIsReleasedButNotOneInUse() {
        addSignedIn("o", OUTLOOK)
        addSignedIn("p", OUTLOOK.copy(user = "paul@outlook.test", loginId = "login-3"))

        // Same login as account "p" uses: it must stay.
        assertEquals(SaveResult.OTHER_ACCOUNT, signIn("o", OUTLOOK.copy(user = "paul@outlook.test", loginId = "login-3")))
        assertTrue(app.microsoft.removed.isEmpty())
    }

    @Test
    fun anImapAskAnsweredByAnotherLoginReleasesThatLogin() {
        addSignedIn("o", OUTLOOK)
        app.microsoft.signIn = { MicrosoftLogin("login-2", "otto@outlook.test") }

        assertFalse(runBlocking { sync.askForImap("o", activity) })
        assertEquals(listOf("login-2"), app.microsoft.removed)
        assertEquals(OUTLOOK, account("o").account.server)
    }

    @Test
    fun deletingOneOfTwoEqualMicrosoftAccountsKeepsTheOther() {
        addSignedIn("o1", OUTLOOK)
        addSignedIn("o2", OUTLOOK)

        sync.delete("o1")
        assertTrue(app.microsoft.removed.isEmpty())
        assertEquals(listOf("o2"), sync.currentState().accounts.map { it.account.id })

        sync.delete("o2")
        assertEquals(listOf("login-1"), app.microsoft.removed)
    }

    @Test
    fun aNewAccountDoesNotUseTheOldGraphState() {
        addSignedIn("o", OUTLOOK)
        sync.fetch("o")
        assertNotNull("the delta link is used", app.graph.deltaCalls.last().second)
        prefs("outlook-bell").edit().putLong("retry:o", 1L).commit()

        val other = OUTLOOK.copy(loginId = "login-2")
        addSignedIn("o", other)
        assertNull("a new login starts from scratch", app.graph.deltaCalls.last().second)
        assertTrue(prefs("outlook-bell").all.isEmpty())

        prefs("outlook-bell").edit().putLong("retry:o", 1L).commit()
        sync.delete("o")
        assertTrue(prefs("graph-state").all.isEmpty())
        assertTrue(prefs("outlook-bell").all.isEmpty())
    }

    @Test
    fun anAskedImapRightLetsTheBellTryAgain() {
        app.microsoft.imap = microsoftTrouble(MicrosoftTrouble.NEEDS_LOGIN)
        addSignedIn("o", OUTLOOK)
        runBlocking { sync.setIdle("o", IdleSupport.NO) }

        runBlocking { sync.askForImapIfMissing("o", activity) }
        assertEquals(1, app.microsoft.imapAsks)
        assertEquals(IdleSupport.UNKNOWN, account("o").account.idle)

        runBlocking { sync.setIdle("o", IdleSupport.NO) }
        app.microsoft.signIn = microsoftTrouble(MicrosoftTrouble.DECLINED)
        assertFalse(runBlocking { sync.askForImap("o", activity) })
        assertEquals("a refusal changes nothing", IdleSupport.NO, account("o").account.idle)

        app.microsoft.imap = { FAKE_TOKEN }
        runBlocking { sync.askForImapIfMissing("o", activity) }
        assertEquals("the right is there: no new question", 2, app.microsoft.imapAsks)
    }

    @Test
    fun theLoginIdIsKeptForAnAccountThatSignsInAgainWithTheSameLogin() {
        addSignedIn("o", OUTLOOK)
        app.microsoft.signIn = { MicrosoftLogin("login-1", OUTLOOK_USER) }
        assertEquals(SaveResult.SAVED, signIn("o", OUTLOOK))
        assertTrue(app.microsoft.removed.isEmpty())
        assertEquals("login-1", account("o").account.server.loginId)
    }
}
