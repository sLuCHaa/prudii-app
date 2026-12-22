package com.prudii.mail.proto

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.prudii.mail.data.IdleSupport
import com.prudii.mail.data.SyncMode
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
class ProtoAccountStoreTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val store = ProtoAccountStore(context)
    private val prefs = context.getSharedPreferences("proto-accounts", Context.MODE_PRIVATE)

    @Test
    fun accountsSurviveAProcessEnd() = runTest {
        store.putServer("a", IMAP)
        store.putServer("b", POP3)
        store.setMode("a", SyncMode.INSTANT)
        store.setIdle("a", IdleSupport.YES)
        store.markRun("a", 42)

        val expected = listOf(
            ProtoAccount("a", IMAP, SyncMode.INSTANT, IdleSupport.YES, 42),
            ProtoAccount("b", POP3),
        )
        assertEquals(expected, ProtoAccountStore(context).accounts.value)
        assertEquals(expected.map { it.schedule() }, store.schedules())
    }

    @Test
    fun accountsOfStageOneAreStillRead() {
        prefs.edit().putString(
            "accounts",
            """[{"id":"a","kind":"IMAP","host":"imap.test","port":993,"security":"TLS","user":"anna",""" +
                """"mode":"EVERY_15","idle":"UNKNOWN"}]""",
        ).commit()

        val read = ProtoAccountStore(context).accounts.value.single()
        assertEquals("a", read.id)
        assertNull(read.server.loginId)
        assertEquals(IMAP, read.server)
    }

    @Test
    fun theLoginIdIsStoredAndPartOfTheMailbox() {
        store.putServer("o", OUTLOOK)
        assertEquals("login-1", ProtoAccountStore(context).find("o")?.server?.loginId)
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

        val saved = ProtoAccountStore(context).accounts.value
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

        assertEquals(emptyList<ProtoAccount>(), store.accounts.value)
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
        assertEquals(listOf("b"), ProtoAccountStore(context).accounts.value.map { it.id })

        prefs.edit().putString("accounts", "{broken").commit()
        assertEquals(emptyList<ProtoAccount>(), ProtoAccountStore(context).accounts.value)
    }

    @Test
    fun textsForLogsShowNoServerAndNoUser() {
        val text = ProtoAccount("a", IMAP).toString()

        assertFalse(text, IMAP.host in text || IMAP.user in text)
    }
}
