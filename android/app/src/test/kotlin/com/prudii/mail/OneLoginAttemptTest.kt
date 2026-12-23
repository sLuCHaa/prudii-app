package com.prudii.mail

import com.prudii.mail.account.SaveResult
import com.prudii.mail.account.ServerSettings
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.MailSecurity
import com.prudii.mail.data.SyncMode
import com.prudii.mail.mail.imap.ScriptedImapServer
import com.prudii.mail.mail.imap.scriptedImapClient
import com.prudii.mail.proto.PASSWORD
import com.prudii.mail.proto.ProtoTestBase
import com.prudii.mail.proto.testDatabase
import com.prudii.mail.sync.SyncTrigger
import java.util.concurrent.Executor
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The real IMAP client against a scripted server that counts the sign-in attempts. */
class OneLoginAttemptTest : ProtoTestBase() {
    @Volatile
    private var accepts = false

    private val server = ScriptedImapServer(
        capabilities = "IMAP4rev1 IDLE",
        custom = { tag, line ->
            val login = line.split(' ').getOrNull(1) == "LOGIN"
            if (login) send("$tag ${if (accepts) "OK in" else "NO [AUTHENTICATIONFAILED] Authentication failed"}")
            login
        },
    )

    @After
    fun closeServer() = server.close()

    private val attempts: Int
        get() = server.commands.count { it.split(' ').getOrNull(1) in setOf("LOGIN", "AUTHENTICATE") }

    private fun awaitAttempts(count: Int) {
        val end = System.currentTimeMillis() + 10_000
        while (attempts < count && System.currentTimeMillis() < end) Thread.sleep(10)
    }

    /** Lets work that is still on its way to the server finish, so that a missing attempt is not just a late one. */
    private fun settle() = Thread.sleep(300)

    private fun settings() = ServerSettings(AccountKind.IMAP, "localhost", server.port, MailSecurity.TLS, "anna")

    @Test
    fun oneAttempt() {
        val real = AppSync(
            app, scriptedImapClient(), app.pop3, { app.now }, Executor { it.run() }.asCoroutineDispatcher(),
            database = testDatabase(app),
        )
        assertEquals(SaveResult.SAVED, runBlocking { real.save("a", settings(), PASSWORD) })
        awaitAttempts(1)
        assertEquals("the save is the one attempt", 1, attempts)
        settle()
        assertTrue(real.currentState().accounts.single().needsLogin)

        // Every way to ask for mail: by hand, by alarm, for the account, and the instant mode.
        real.fetch("a")
        runBlocking { real.core.runner.runDue(SyncTrigger.ALARM) }
        runBlocking { real.core.runner.runAccounts(setOf("a"), SyncTrigger.ALARM) }
        real.setMode("a", SyncMode.INSTANT)
        runBlocking { real.instantConfig("a") }
        real.returnedToApp()
        pass(30)
        real.fetch("a")
        runBlocking { real.core.runner.runDue(SyncTrigger.ALARM) }
        settle()
        assertEquals("no connection while a login is needed", 1, attempts)
        assertEquals(1, server.connections)

        // Saved again: one more attempt is allowed, and now it goes through.
        accepts = true
        assertEquals(SaveResult.SAVED, runBlocking { real.save("a", settings(), "neu") })
        awaitAttempts(2)
        assertTrue("saving again tries again", attempts >= 2)
        settle()
        assertFalse(real.currentState().accounts.single().needsLogin)
        val afterSave = attempts

        // Rejected again: exactly one more attempt, then quiet.
        accepts = false
        real.fetch("a")
        awaitAttempts(afterSave + 1)
        real.fetch("a")
        runBlocking { real.core.runner.runDue(SyncTrigger.ALARM) }
        settle()
        assertEquals(afterSave + 1, attempts)
        assertEquals(afterSave + 1, attempts)
    }
}
