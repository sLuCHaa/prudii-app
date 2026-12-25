package com.prudii.mail.account

import com.prudii.mail.proto.*
import com.prudii.mail.*
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.IdleSupport
import com.prudii.mail.data.MailSecurity
import com.prudii.mail.data.SmtpSettings
import com.prudii.mail.data.CUSTOM_PRESET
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
    fun damagedMarkersStayOnDiskWhenAccountsAreWritten() {
        prefs.edit().putString("unfinished", "{broken").commit()
        val damaged = MailAccountStore(context)

        damaged.putServer("a", IMAP)

        assertEquals("{broken", prefs.getString("unfinished", null))
    }

    @Test
    fun accountsSurviveAProcessEnd() = runTest {
        store.putServer("a", IMAP)
        store.putServer("b", POP3)
        store.setMode("a", SyncMode.INSTANT)
        store.setIdle("a", IdleSupport.YES)
        store.markRun("a", 42)

        val expected = listOf(
            MailAccount("a", IMAP, address = "", mode = SyncMode.INSTANT, idle = IdleSupport.YES, lastRunAt = 42),
            MailAccount("b", POP3, address = ""),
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
        assertFalse(read.wifiOnly)
    }

    @Test
    fun oldAccounts() = runTest {
        store.putServer("a", IMAP)
        assertFalse(store.accounts.value.single().wifiOnly)
        store.setWifiOnly("a", true)
        assertTrue(MailAccountStore(context).accounts.value.single().wifiOnly)
        assertTrue(MailAccountStore(context).accounts.value.single().schedule().wifiOnly)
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
        runBlocking { store.setIdle("a", IdleSupport.NO) }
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
        val text = MailAccount("a", IMAP, "anna@example.test", "Privat").toString()

        assertFalse(text, IMAP.host in text || IMAP.user in text || "example.test" in text || "Privat" in text)
    }

    private fun write(json: String) = prefs.edit().putString("accounts", json).commit()

    @Test
    fun oldDataReads() {
        write(
            """[{"id":"i","kind":"IMAP","host":"imap.test","port":993,"security":"TLS","user":"anna@example.test",""" +
                """"mode":"EVERY_5","idle":"YES","lastRunAt":1},""" +
                """{"id":"p","kind":"POP3","host":"pop.test","port":110,"security":"STARTTLS","user":"bert",""" +
                """"pop3Keep":"AFTER_DAYS","pop3Days":30,"pop3WithLocal":true,"mode":"EVERY_30","idle":"NO","lastRunAt":2},""" +
                """{"id":"g","kind":"GMAIL","host":"imap.gmail.com","port":993,"security":"TLS","user":"gerda@gmail.test",""" +
                """"mode":"INSTANT","idle":"UNKNOWN"},""" +
                """{"id":"o","kind":"OUTLOOK","host":"outlook.office365.com","port":993,"security":"TLS","user":"olaf@outlook.test",""" +
                """"loginId":"login-1","mode":"INSTANT","idle":"UNKNOWN","lastRunAt":4}]""",
        )
        val read = MailAccountStore(context).accounts.value
        assertEquals(listOf("i", "p", "g", "o"), read.map { it.id })
        assertEquals(listOf(AccountKind.IMAP, AccountKind.POP3, AccountKind.GMAIL, AccountKind.OUTLOOK), read.map { it.server.kind })
        val p = read[1]
        assertEquals(POP3.copy(port = 110, security = MailSecurity.STARTTLS, pop3Rule = Pop3Rule(Pop3Keep.AFTER_DAYS, 30, true)), p.server)
        assertEquals(listOf(1L, 2L, null, 4L), read.map { it.lastRunAt })
        assertEquals(SyncMode.EVERY_30, p.mode)
        assertEquals(IdleSupport.NO, p.idle)
        assertEquals(listOf("anna@example.test", "", "gerda@gmail.test", "olaf@outlook.test"), read.map { it.address })
        for (a in read) {
            assertEquals("", a.displayName)
            assertNull(a.color)
            assertFalse(a.server.appPassword)
        }
        // Gmail is known by its server; Outlook has no outgoing server of its own.
        assertEquals(listOf(CUSTOM_PRESET, CUSTOM_PRESET, "google", "microsoft"), read.map { it.presetId })
        assertEquals(listOf(false, false, true, false), read.map { it.smtp != null })
        assertEquals("bert", p.title)
    }

    @Test
    fun oldAccountsGetTheirPreset() {
        write(
            """[{"id":"x","kind":"IMAP","host":"imap.gmx.net","port":993,"security":"TLS","user":"anna@example.test",""" +
                """"mode":"EVERY_5","idle":"YES"},""" +
                """{"id":"u","kind":"IMAP","host":"imap.example.test","port":993,"security":"TLS","user":"bert@example.test",""" +
                """"mode":"EVERY_5","idle":"YES"},""" +
                """{"id":"o","kind":"OUTLOOK","host":"outlook.office365.com","port":993,"security":"TLS","user":"olaf@example.test",""" +
                """"loginId":"login-1","mode":"INSTANT","idle":"UNKNOWN"}]""",
        )
        val (gmx, unknown, outlook) = MailAccountStore(context).accounts.value
        assertEquals("gmx", gmx.presetId)
        assertEquals(SmtpSettings("mail.gmx.net", 587, MailSecurity.STARTTLS), gmx.smtp)
        assertEquals(CUSTOM_PRESET, unknown.presetId)
        assertNull(unknown.smtp)
        assertEquals("microsoft", outlook.presetId)
        assertNull(outlook.smtp)
    }

    @Test
    fun newFieldsSurvive() {
        val account = MailAccount(
            "a", GMAIL.copy(appPassword = true), "gerda@gmail.test", "Privat", 0xFF123456.toInt(), "google",
            SmtpSettings("smtp.example.test", 587, MailSecurity.STARTTLS), SyncMode.EVERY_60, IdleSupport.NO, 9,
        )
        store.putServer("a", account.server, account.address, account.presetId)
        store.setLook("a", "Privat", account.color)
        store.setSmtp("a", account.smtp)
        store.setMode("a", SyncMode.EVERY_60)
        runBlocking { store.setIdle("a", IdleSupport.NO) }
        runBlocking { store.markRun("a", 9) }
        assertEquals(account, MailAccountStore(context).find("a"))
    }

    @Test
    fun unknownValues() {
        write(
            """[{"id":"a","kind":"IMAP","host":"imap.test","port":993,"security":"TLS","user":"anna","address":"a@example.test",""" +
                """"presetId":"from-the-future","smtpHost":"smtp.example.test","smtpPort":25,"smtpSecurity":"QUANTUM",""" +
                """"mode":"EVERY_15","idle":"UNKNOWN"}]""",
        )
        val read = MailAccountStore(context).accounts.value.single()
        assertEquals(CUSTOM_PRESET, read.presetId)
        assertNull(read.smtp)
        assertEquals("a@example.test", read.address)
    }

    @Test
    fun lookKeepsTheRest() = runTest {
        store.putServer("a", IMAP)
        store.setMode("a", SyncMode.EVERY_60)
        store.setIdle("a", IdleSupport.YES)
        store.markRun("a", 42)
        val before = store.find("a")!!

        store.setLook("a", "Arbeit", 5)

        val after = store.find("a")!!
        assertEquals("Arbeit", after.displayName)
        assertEquals(5, after.color)
        assertEquals(before.copy(displayName = "Arbeit", color = 5), after)
        assertEquals(42L, after.lastRunAt)
        assertEquals(IdleSupport.YES, after.idle)
        assertEquals(IMAP, after.server)
    }

    @Test
    fun titleFallsBack() {
        assertEquals("Privat", MailAccount("a", IMAP, "x@example.test", "Privat").title)
        assertEquals("x@example.test", MailAccount("a", IMAP, "x@example.test").title)
        assertEquals("anna", MailAccount("a", IMAP, "").title)
    }

    @Test
    fun noSecretOnDisk() {
        val secret = "geheim-äß"
        store.putServer("a", IMAP)
        store.setSmtp("a", SmtpSettings("smtp.example.test", 465, MailSecurity.TLS))
        com.prudii.mail.data.CredentialStore(context).save("a", secret)

        val base = java.io.File(context.applicationInfo.dataDir)
        val bytes = secret.toByteArray()
        val forms = listOf(
            secret,
            java.util.Base64.getEncoder().encodeToString(bytes),
            java.util.Base64.getUrlEncoder().encodeToString(bytes),
            java.util.Base64.getEncoder().withoutPadding().encodeToString(bytes),
        )
        val files = listOf("shared_prefs", "databases").flatMap { dir ->
            java.io.File(base, dir).walkTopDown().filter { it.isFile }.toList()
        }
        assertTrue(files.isNotEmpty())
        for (file in files) {
            val text = file.readBytes().toString(Charsets.ISO_8859_1)
            for (form in forms) {
                assertFalse(file.name, text.contains(form.toByteArray().toString(Charsets.ISO_8859_1)))
            }
        }
    }

    private fun ids(of: MailAccountStore = store) = of.accounts.value.map { it.id }

    @Test
    fun reorder_survives_a_restart() {
        store.putServer("a", IMAP)
        store.putServer("b", IMAP)
        store.putServer("c", IMAP)
        assertFalse(store.ordered)
        store.reorder(listOf("c", "a", "b"))
        assertEquals(listOf("c", "a", "b"), ids())
        assertTrue(store.ordered)
        val again = MailAccountStore(context)
        assertEquals(listOf("c", "a", "b"), ids(again))
        assertTrue(again.ordered)
    }

    @Test
    fun reorder_with_a_deleted_id_changes_nothing_else() {
        store.putServer("a", IMAP)
        store.putServer("b", IMAP)
        store.putServer("c", IMAP)
        store.reorder(listOf("gone", "c", "c", "a"))
        // Only the two that were named swap places; b keeps its own.
        assertEquals(listOf("c", "b", "a"), ids())
        store.reorder(listOf("gone"))
        assertEquals(listOf("c", "b", "a"), ids())
    }

    @Test
    fun a_new_account_comes_last() {
        store.putServer("a", IMAP)
        store.putServer("b", IMAP)
        store.reorder(listOf("b", "a"))
        store.putServer("c", IMAP)
        assertEquals(listOf("b", "a", "c"), ids())
        store.remove("b")
        store.putServer("d", IMAP)
        assertEquals(listOf("a", "c", "d"), ids())
        assertEquals(listOf("a", "c", "d"), ids(MailAccountStore(context)))
    }

    @Test
    fun reset_gives_the_order_of_adding() {
        store.putServer("a", IMAP)
        store.putServer("b", IMAP)
        store.putServer("c", IMAP)
        store.reorder(listOf("c", "b", "a"))
        store.putServer("d", IMAP)
        store.remove("b")
        store.resetOrder()
        assertEquals(listOf("a", "c", "d"), ids())
        assertFalse(store.ordered)
        assertEquals(listOf("a", "c", "d"), ids(MailAccountStore(context)))
    }

    @Test
    fun an_unreadable_list_is_never_overwritten() {
        prefs.edit().putString("accounts", "{kaputt").commit()
        val damaged = MailAccountStore(context)
        damaged.reorder(listOf("a", "b"))
        damaged.resetOrder()
        assertEquals("{kaputt", prefs.getString("accounts", null))
    }
}
