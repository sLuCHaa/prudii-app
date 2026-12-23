package com.prudii.mail.data.backup

import com.prudii.mail.data.AccountKind
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class BackupImporterReadTest {
    @get:Rule val tmp = TemporaryFolder()

    private val pass = "test-passwort-123".toCharArray()

    /** The desktop fixture, optionally with its `credentials.enc` added (the min fixture has none). */
    private fun backup(withCredentials: Boolean): File {
        val entries = LinkedHashMap<String, ByteArray>()
        java.util.zip.ZipFile(fixture("desktop-min.zip")).use { z ->
            z.entries().asSequence().forEach { entries[it.name] = z.getInputStream(it).readBytes() }
        }
        if (withCredentials) {
            entries["credentials.enc"] = fixture("credentials-sample.enc").readBytes()
            entries["manifest.json"] = String(entries.getValue("manifest.json")).replace("\"credentials\": false", "\"credentials\": true").toByteArray()
        }
        return zipOf(File(tmp.root, "b${entries.size}${withCredentials}.zip"), entries)
    }

    private fun read(f: File, p: CharArray? = pass, known: KnownAccounts = KnownAccounts { _, _ -> false }) =
        runBlocking { BackupImporter(known).read(f, p) }

    @Test fun previewOfDesktopFixture() {
        val p = read(backup(true))
        assertEquals(listOf(AccountKind.IMAP, AccountKind.POP3, AccountKind.GMAIL, AccountKind.OUTLOOK), p.accounts.map { it.kind })
        assertEquals(2, p.accounts.first { it.kind == AccountKind.POP3 }.pop3Mails)
        assertTrue(p.signaturesFound)
        assertTrue(p.hasCredentials)
        assertEquals(setOf(Skipped.MAILS, Skipped.TASKS, Skipped.SETTINGS), p.skipped)
        // IMAP and POP3 have their passwords, so only Google and Microsoft need to sign in.
        assertEquals(listOf(false, false, true, true), p.accounts.map { it.needsSignIn })
    }

    @Test fun oldBackupGetsDefaults() {
        val manifest = """{"version":1,"schema_version":30,"created_at":"x","includes":{"accounts":true}}"""
        val old = """[{"id":"a","email":"old@x.example","display_name":"Old","provider":"custom","imap_host":"h"}]"""
        val p = read(zipOf(File(tmp.root, "old.zip"), mapOf("manifest.json" to manifest.b(), "accounts.json" to old.b())))
        assertEquals(AccountKind.IMAP, p.accounts.single().kind)
        assertFalse(p.signaturesFound)
        assertFalse(p.hasCredentials)
        assertTrue(p.accounts.single().needsSignIn) // no password in the backup
    }

    @Test fun previewShowsTheServers() {
        val manifest = """{"version":1,"schema_version":30,"created_at":"x","includes":{"accounts":true}}"""
        val accounts = """[
            {"id":"a","email":"a@x.example","imap_host":"imap.x.example","imap_port":1993,"smtp_host":"smtp.x.example","smtp_port":587,"smtp_security":"starttls"},
            {"id":"b","email":"b@x.example","incoming_protocol":"pop3","imap_host":"pop.x.example","smtp_host":"smtp.x.example"},
            {"id":"c","email":"c@x.example","imap_host":"imap.x.example","smtp_host":"smtp.x.example","smtp_security":"none"},
            {"id":"d","email":"d@gmail.com","provider":"google","auth_type":"oauth","imap_host":"imap.gmail.com","smtp_host":"smtp.gmail.com"}
        ]"""
        val p = read(zipOf(File(tmp.root, "srv.zip"), mapOf("manifest.json" to manifest.b(), "accounts.json" to accounts.b())))
        val (a, b, c, d) = p.accounts
        assertEquals(ServerLine("IMAP", "imap.x.example", 1993), a.incoming)
        assertEquals(ServerLine("SMTP", "smtp.x.example", 587), a.outgoing)
        assertEquals(ServerLine("POP3", "pop.x.example", 995), b.incoming)
        assertEquals(ServerLine("SMTP", "smtp.x.example", 465), b.outgoing)
        // Unencrypted SMTP is not taken over, so it is not shown either.
        assertNull(c.outgoing)
        assertNull(d.incoming)
        assertNull(d.outgoing)
    }

    @Test fun googleAndMicrosoftNeedSignIn() {
        val p = read(backup(false))
        assertTrue(p.accounts.first { it.kind == AccountKind.GMAIL }.needsSignIn)
        assertTrue(p.accounts.first { it.kind == AccountKind.OUTLOOK }.needsSignIn)
    }

    @Test fun pop3DeleteSwitchedOff() {
        // The fixture's POP3 account says "after_days" with "delete with local".
        val p = read(backup(false))
        assertEquals(setOf(Note.POP3_DELETE_OFF), p.accounts.first { it.kind == AccountKind.POP3 }.notes)
        assertTrue(p.accounts.first { it.kind == AccountKind.IMAP }.notes.isEmpty())
    }

    @Test fun backupWithCredentialsButNoPassphrase() {
        val importer = BackupImporter()
        val e = assertThrows(BackupException::class.java) { runBlocking { importer.read(backup(true), null) } }
        assertEquals(BackupException.Kind.WRONG_PASSPHRASE, e.kind)
        assertNull(importer.pending)
        val wrong = assertThrows(BackupException::class.java) { runBlocking { importer.read(backup(true), "falsches-passwort".toCharArray()) } }
        assertEquals(BackupException.Kind.WRONG_PASSPHRASE, wrong.kind)
        assertNull(importer.pending)
    }

    @Test fun backupWithoutCredentialsIgnoresPassphrase() {
        assertEquals(4, read(backup(false), "irgendwas".toCharArray()).accounts.size)
        assertEquals(4, read(backup(false), null).accounts.size)
    }

    @Test fun previewHasNoSecret() {
        val importer = BackupImporter()
        val p = runBlocking { importer.read(backup(true), pass) }
        for (s in listOf("Geheim-IMAP", "Geheim-POP3", "test-passwort-123")) assertFalse(p.toString().contains(s))
        assertEquals(2, importer.pending!!.secrets.size)
        val kept = importer.pending!!.secrets
        importer.cancel()
        assertNull(importer.pending)
        assertTrue(kept.all { s -> s.secret.all { it == '\u0000' } })
    }

    @Test fun knownAndDoubledAccountsAreMarked() {
        val manifest = """{"version":1,"schema_version":52,"created_at":"x","includes":{"accounts":true}}"""
        val twice = """[{"id":"a","email":"A@x.example","imap_host":"h"},{"id":"b","email":"a@x.example","imap_host":"H"},{"id":"c","email":"c@x.example","imap_host":"h"}]"""
        val f = zipOf(File(tmp.root, "dup.zip"), mapOf("manifest.json" to manifest.b(), "accounts.json" to twice.b()))
        val p = read(f, known = { address, _ -> address == "c@x.example" })
        assertEquals(listOf(false, true, true), p.accounts.map { it.alreadyHere })
    }

    @Test fun cancelledImportGivesNoPassword() {
        val importer = BackupImporter()
        runBlocking { importer.read(backup(true), pass) }
        val pending = importer.pending!!
        assertEquals("Geheim-POP3-2", pending.passwordOf("acc-pop3"))
        importer.cancel()
        assertThrows(CancellationException::class.java) { pending.passwordOf("acc-pop3") }
    }

    @Test fun readingThatIsCancelledKeepsNothing() {
        lateinit var job: Job
        // Cancelled in the last part of the reading, after the passwords were decrypted.
        val importer = BackupImporter { _, _ -> job.cancel(); false }
        runBlocking {
            job = launch(start = CoroutineStart.LAZY) { importer.read(backup(true), pass) }
            job.join()
        }
        assertTrue(job.isCancelled)
        assertNull(importer.pending)
    }

    @Test fun repeatedIdCountsOnce() {
        val twice = """[{"id":"a","email":"a@x.example","imap_host":"h"},{"id":"a","email":"b@x.example","imap_host":"i"}]"""
        val p = read(zipOf(File(tmp.root, "ids.zip"), mapOf("manifest.json" to GOOD_MANIFEST.b(), "accounts.json" to twice.b())))
        assertEquals("a@x.example", p.accounts.single().address)
    }
}
