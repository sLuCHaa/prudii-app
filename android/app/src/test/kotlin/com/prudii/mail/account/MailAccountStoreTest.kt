package com.prudii.mail.account

import com.prudii.mail.proto.*
import com.prudii.mail.*
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.prudii.mail.data.IdleSupport
import com.prudii.mail.data.SyncMode
import com.prudii.mail.mail.pop3.Pop3Keep
import com.prudii.mail.mail.pop3.Pop3Rule
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MailAccountStoreTest : ProtoTestBase() {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val store = MailAccountStore(context)
    private val prefs = context.getSharedPreferences("proto-accounts", Context.MODE_PRIVATE)

    @Test
    fun namesOnDiskStay() = runTest {
        store.putServer("a", IMAP)
        sync.samsungStepDone()
        com.prudii.mail.data.CredentialStore(context).save("a", PASSWORD)

        val files = java.io.File(context.applicationInfo.dataDir, "shared_prefs").list().orEmpty().toSet()
        for (name in listOf("proto-accounts", "proto-settings", "credentials")) {
            assertTrue(name, "$name.xml" in files)
        }
        assertTrue(prefs.contains("accounts"))
    }

    @Test
    fun accountsSurviveAProcessEnd() = runTest {
        store.putServer("a", IMAP)
        store.putServer("b", POP3)
        store.setMode("a", SyncMode.INSTANT)
        store.setIdle("a", IdleSupport.YES)
        store.markRun("a", 42)

        val expected = listOf(
            MailAccount("a", IMAP, SyncMode.INSTANT, IdleSupport.YES, 42),
            MailAccount("b", POP3),
        )
        assertEquals(expected, MailAccountStore(context).accounts.value)
        assertEquals(expected.map { it.schedule() }, store.schedules())
    }

    @Test
    fun accountsOfStageOneAreStillRead() {
        prefs.edit().putString(
            "accounts",
            """[{"id":"a","kind":"IMAP","host":"imap.test","port":993,"security":"TLS","user":"anna",""" +
                """"mode":"EVERY_15","idle":"UNKNOWN"}]""",
        ).commit()

        val read = MailAccountStore(context).accounts.value.single()
        assertEquals("a", read.id)
        assertNull(read.server.loginId)
        assertEquals(IMAP, read.server)
    }

    @Test
    fun oldAccountJson() {
        prefs.edit().putString(
            "accounts",
            """[{"id":"p","kind":"POP3","host":"pop.test","port":995,"security":"TLS","user":"bert",""" +
                """"mode":"EVERY_30","idle":"NO","lastRunAt":7}]""",
        ).commit()

        val read = MailAccountStore(context).accounts.value.single()
        assertEquals(Pop3Rule(Pop3Keep.KEEP, 14, false), read.server.pop3Rule)
        assertEquals(POP3, read.server)
        assertEquals(SyncMode.EVERY_30, read.mode)
        assertEquals(IdleSupport.NO, read.idle)
        assertEquals(7L, read.lastRunAt)
    }

    @Test
    fun theRuleIsStoredAndNotPartOfTheMailbox() {
        val rule = Pop3Rule(Pop3Keep.AFTER_DAYS, 30, true)
        store.putServer("p", POP3.copy(pop3Rule = rule))
        assertEquals(rule, MailAccountStore(context).find("p")?.server?.pop3Rule)
        assertTrue(POP3.sameMailboxAs(POP3.copy(pop3Rule = rule)))
    }

    @Test
    fun theLoginIdIsStoredAndPartOfTheMailbox() {
        store.putServer("o", OUTLOOK)
        assertEquals("login-1", MailAccountStore(context).find("o")?.server?.loginId)
        assertFalse(OUTLOOK.sameMailboxAs(OUTLOOK.copy(loginId = "login-2")))
    }

    @Test
    fun backgroundUpdatesAndEditsDoNotOverwriteEachOther() {
        store.putServer("a", IMAP)
        store.putServer("b", POP3)
        val workers = listOf<(Int) -> Unit>(
            { runBlocking { store.markRun("a", it.toLong()) } },
            { runBlocking { store.setIdle("b", IdleSupport.NO) } },
            { store.putServer("new-$it", IMAP) },
        ).map { work -> thread { for (i in 1..50) work(i) } }
        workers.forEach { it.join() }

        val saved = MailAccountStore(context).accounts.value
        assertEquals(52, saved.size)
        assertEquals(50L, saved.single { it.id == "a" }.lastRunAt)
        assertEquals(IdleSupport.NO, saved.single { it.id == "b" }.idle)
    }

    @Test
    fun aLateRunDoesNotBringADeletedAccountBack() = runTest {
        store.putServer("a", IMAP)
        store.remove("a")
        store.markRun("a", 42)
        store.setIdle("a", IdleSupport.YES)

        assertEquals(emptyList<MailAccount>(), store.accounts.value)
    }

    @Test
    fun aNewServerStartsFresh() = runTest {
        store.putServer("a", IMAP)
        store.setMode("a", SyncMode.EVERY_60)
        store.setIdle("a", IdleSupport.NO)
        store.markRun("a", 42)
        store.putServer("a", IMAP.copy(host = "other.test"))

        val account = store.find("a")!!
        assertEquals(SyncMode.EVERY_60, account.mode)
        assertEquals(IdleSupport.UNKNOWN, account.idle)
        assertNull(account.lastRunAt)
    }

    @Test
    fun pop3IsNeverInstant() {
        store.putServer("b", POP3)
        store.setMode("b", SyncMode.INSTANT)

        assertEquals(SyncMode.EVERY_15, store.find("b")!!.mode)
    }

    @Test
    fun aDamagedAccountDoesNotTakeTheOthersAlong() {
        store.putServer("a", IMAP)
        store.putServer("b", POP3)
        val json = prefs.getString("accounts", null)!!
        prefs.edit().putString("accounts", json.replace("\"IMAP\"", "\"??\"")).commit()
        assertEquals(listOf("b"), MailAccountStore(context).accounts.value.map { it.id })

        prefs.edit().putString("accounts", "{broken").commit()
        assertEquals(emptyList<MailAccount>(), MailAccountStore(context).accounts.value)
    }

    @Test
    fun textsForLogsShowNoServerAndNoUser() {
        val text = MailAccount("a", IMAP).toString()

        assertFalse(text, IMAP.host in text || IMAP.user in text)
    }
}
