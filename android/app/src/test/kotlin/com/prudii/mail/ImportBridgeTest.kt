package com.prudii.mail

import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.backup.ImportSelection
import com.prudii.mail.data.db.Pop3State
import com.prudii.mail.mail.pop3.Pop3Keep
import com.prudii.mail.proto.ProtoTestBase
import java.io.File
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ImportBridgeTest : ProtoTestBase() {
    @get:Rule val tmp = TemporaryFolder()

    private val dir = File("../../test-fixtures/android/backup")
    private val bridge by lazy { sync.importBridge(saved = {}) }
    private val phrase = "test-passwort-123".toCharArray()

    /** `desktop-min.zip` plus the sample `credentials.enc`; [extra] adds or replaces entries. */
    private fun backup(extra: Map<String, ByteArray> = emptyMap()): File {
        val target = tmp.newFile("b${System.nanoTime()}.zip")
        ZipOutputStream(target.outputStream()).use { out ->
            ZipFile(File(dir, "desktop-min.zip")).use { zip ->
                for (e in zip.entries()) {
                    if (e.name in extra) continue
                    out.putNextEntry(ZipEntry(e.name)); out.write(zip.getInputStream(e).readBytes()); out.closeEntry()
                }
            }
            out.putNextEntry(ZipEntry("credentials.enc")); out.write(File(dir, "credentials-sample.enc").readBytes()); out.closeEntry()
            for ((n, b) in extra) { out.putNextEntry(ZipEntry(n)); out.write(b); out.closeEntry() }
        }
        return target
    }

    private fun applyAll(file: File = backup(), pop3: Boolean = true) = runBlocking {
        val preview = bridge.read(file, phrase)
        bridge.apply(ImportSelection(preview.accounts.map { it.id }.toSet(), pop3))
    }

    @Test fun passwordGoesStraightToStore() {
        val before = filesBelow(app.dataDir)
        val r = applyAll(pop3 = false)
        assertEquals(4, r.imported.size)
        assertEquals("Geheim-IMAP-äö-1", runBlocking { sync.logins.password("acc-imap") })
        assertEquals("Geheim-POP3-2", runBlocking { sync.logins.password("acc-pop3") })
        // No file that is new holds a password in clear text.
        for (f in filesBelow(app.dataDir) - before) {
            val text = f.readBytes().toString(Charsets.ISO_8859_1) + f.readBytes().toString(Charsets.UTF_8)
            assertFalse(f.path, "Geheim-IMAP" in text || "Geheim-POP3" in text)
        }
        assertNull(bridge.progress.value)
    }

    @Test fun oauthAccountsHaveNoToken() {
        val r = applyAll(pop3 = false)
        assertEquals(setOf("acc-google", "acc-ms"), r.needSignIn.toSet())
        assertNull(runBlocking { sync.logins.password("acc-google") })
        assertEquals(AccountKind.GMAIL, sync.currentState().accounts.first { it.account.id == "acc-google" }.account.server.kind)
        assertTrue(account("acc-google").needsLogin)
    }

    @Test fun senderAndSignatureAreKept() {
        applyAll(pop3 = false)
        assertEquals(false, sync.settings.sender("acc-imap").onReply)
        assertEquals("Anna", sync.settings.sender("acc-imap").name)
    }

    @Test fun failureInStoreRollsBack() {
        sync.logins.stepDone = { if (it == "password") throw IOException("full") }
        val r = try { applyAll(pop3 = false) } finally { sync.logins.stepDone = {} }
        assertTrue(r.imported.isEmpty())
        assertEquals(4, r.failed.size)
        assertTrue(sync.currentState().accounts.isEmpty())
    }

    private class Crash : Error()

    @Test fun processDeathBetweenSteps() {
        sync.logins.stepDone = { if (it == "marked") throw Crash() }
        try {
            applyAll(pop3 = false)
        } catch (_: Crash) {
        } finally {
            sync.logins.stepDone = {}
        }
        val next = app.createSync().also { runBlocking { it.finishLeftovers() } }
        assertTrue(next.currentState().accounts.isEmpty())
    }

    @Test fun pop3MailsComeAsStored() {
        val first = applyAll()
        assertEquals(2, first.pop3Mails)
        val rows = runBlocking { sync.mail.db.pop3MailDao().forAccount("acc-pop3") }
        assertEquals(setOf("u1", "u2"), rows.map { it.uidl }.toSet())
        assertTrue(rows.all { it.state == Pop3State.STORED && it.quiet && it.sha256 != null && it.mailId != null })
        assertEquals(0, runBlocking { sync.mail.db.mailDao().unannouncedIds("acc-pop3") }.size)
        // A second run changes nothing: the accounts are there already.
        val second = runBlocking {
            val preview = bridge.read(backup(), phrase)
            bridge.apply(ImportSelection(preview.accounts.map { it.id }.toSet(), true))
        }
        assertTrue(second.imported.isEmpty())
        assertEquals(2, runBlocking { sync.mail.db.pop3MailDao().forAccount("acc-pop3") }.size)
    }

    @Test fun pop3DeleteOffAfterImport() {
        val accounts = String(ZipFile(File(dir, "desktop-min.zip")).use { z -> z.getInputStream(z.getEntry("accounts.json")).readBytes() })
            .replace("\"after_days\"", "\"immediately\"")
        applyAll(backup(mapOf("accounts.json" to accounts.toByteArray())), pop3 = false)
        val rule = sync.currentState().accounts.first { it.account.id == "acc-pop3" }.account.server.pop3Rule
        assertEquals(Pop3Keep.KEEP, rule.keep)
        assertFalse(rule.withLocal)
    }

    @Test fun serverDeletedMailLeavesMarker() {
        val uidls = """[{"account_id":"acc-pop3","uidl":"d1","mail_id":"x","state":"server_deleted","local_deleted_at":null}]"""
        applyAll(backup(mapOf("pop3_uidls.json" to uidls.toByteArray())))
        val rows = runBlocking { sync.mail.db.pop3MailDao().forAccount("acc-pop3") }
        assertEquals(Pop3State.DELETED, rows.single().state)
        assertNull(rows.single().mailId)
    }

    @Test fun tooBigMailIsSkipped() {
        val big = ByteArray((MAX_IMPORT_MAIL_BYTES + 1024).toInt()).also { java.util.Random(1).nextBytes(it) }
        val r = applyAll(backup(mapOf("mail_sources/mail-1.eml" to big)))
        assertEquals(1, r.skipped)
        assertEquals(1, r.pop3Mails)
    }

    /** With the real "saved" step: each account is fetched once, those without a login not at all, and the first run is quiet. */
    @Test fun importedAccountsAreSyncedOnce() {
        exempt(true)
        val real = sync.importBridge()
        val r = runBlocking {
            val preview = real.read(backup(), phrase)
            real.apply(ImportSelection(preview.accounts.map { it.id }.toSet(), false))
        }
        assertEquals(setOf("acc-google", "acc-ms"), r.needSignIn.toSet())
        assertEquals(1, app.imap.configs.size)
        assertEquals(1, app.pop3.configs.size)
        assertEquals(0, runBlocking { sync.mail.db.mailDao().unannouncedIds("acc-imap") }.size)
        assertTrue(account("acc-google").needsLogin)
        assertTrue(account("acc-ms").needsLogin)
        // Coming back to the app does not fetch them again at once, and never the ones that wait for a login.
        sync.returnedToApp()
        assertEquals(1, app.imap.configs.size)
        assertEquals(1, app.pop3.configs.size)
    }

    private fun filesBelow(root: File): Set<File> = root.walkTopDown().filter { it.isFile }.toSet()
}
