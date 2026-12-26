package com.prudii.mail.data.backup

import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.MailSecurity
import com.prudii.mail.data.SmtpSettings
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.zip.ZipFile
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class BackupWriterTest {
    @get:Rule val tmp = TemporaryFolder()

    // Made up for every run: no password stands in the code.
    private val pass = ("p" + UUID.randomUUID()).toCharArray()
    private val secret = UUID.randomUUID().toString()

    private fun account(id: String, pop3: Boolean = false, password: String? = secret, html: String? = null, text: String = "") = ExportAccount(
        id = id, address = "$id@example.test", displayName = "Name $id", pop3 = pop3, host = "mail.example.test",
        port = if (pop3) 995 else 993, security = if (pop3) MailSecurity.STARTTLS else MailSecurity.TLS,
        smtp = SmtpSettings("smtp.example.test", 587, MailSecurity.STARTTLS), color = 0xFF112233.toInt(), syncMinutes = 15,
        password = password, signatureHtml = html, signatureText = text, signatureOnNew = true, signatureOnReply = false,
    )

    private fun write(accounts: List<ExportAccount>, p: CharArray = pass): File {
        val out = ByteArrayOutputStream()
        BackupWriter.write(out, accounts, p)
        File(tmp.root, "out.zip").writeBytes(out.toByteArray())
        return File(tmp.root, "out.zip")
    }

    private fun read(f: File, p: CharArray?) = runBlocking { BackupImporter().read(f, p) }

    @Test fun theBackupIsReadBackWithItsPasswords() {
        val importer = BackupImporter()
        val preview = runBlocking { importer.read(write(listOf(account("one"), account("two", pop3 = true))), pass) }
        assertEquals(listOf(AccountKind.IMAP, AccountKind.POP3), preview.accounts.map { it.kind })
        assertEquals(listOf("one@example.test", "two@example.test"), preview.accounts.map { it.address })
        assertTrue(preview.hasCredentials)
        assertEquals(listOf(false, false), preview.accounts.map { it.needsSignIn })
        assertEquals(secret, importer.pending!!.passwordOf("one"))
        assertEquals(secret, importer.pending!!.passwordOf("two"))
        assertEquals("imap" to 993, preview.accounts[0].incoming!!.let { it.protocol.lowercase() to it.port })
        assertEquals("SMTP", preview.accounts[0].outgoing!!.protocol)
        importer.cancel()
    }

    @Test fun anAccountWithoutPasswordNeedsASignIn() {
        val preview = read(write(listOf(account("one", password = null))), pass)
        assertTrue(preview.accounts.single().needsSignIn)
    }

    @Test fun aWrongPassphraseFails() {
        val file = write(listOf(account("one")))
        val e = assertThrows(BackupException::class.java) { read(file, (String(pass) + "x").toCharArray()) }
        assertEquals(BackupException.Kind.WRONG_PASSPHRASE, e.kind)
    }

    @Test fun aTooShortPassphraseIsRefusedAndNothingIsWritten() {
        val out = ByteArrayOutputStream()
        assertThrows(IllegalArgumentException::class.java) { BackupWriter.write(out, listOf(account("one")), "1234567".toCharArray()) }
        assertEquals(0, out.size())
        // Counted in characters: eight emoji are long enough although they take 16 UTF-16 units.
        assertTrue(isLongEnough("😀😀😀😀😀😀😀😀".toCharArray()))
        assertFalse(isLongEnough("😀😀😀😀😀😀😀".toCharArray()))
    }

    @Test fun noPasswordIsInTheFilesInTheClear() {
        val file = write(listOf(account("one")))
        ZipFile(file).use { zip ->
            for (entry in zip.entries()) {
                val text = zip.getInputStream(entry).readBytes().toString(Charsets.UTF_8)
                assertFalse(entry.name, secret in text)
            }
            assertTrue(zip.getEntry("credentials.enc") != null)
        }
    }

    @Test fun theManifestHasWhatTheDesktopNeeds() {
        val file = write(listOf(account("one")))
        val manifest = ZipFile(file).use { JSONObject(it.getInputStream(it.getEntry("manifest.json")).readBytes().toString(Charsets.UTF_8)) }
        assertEquals(1, manifest.getInt("version"))
        assertEquals(SUPPORTED_BACKUP_SCHEMA, manifest.getInt("schema_version"))
        val includes = manifest.getJSONObject("includes")
        for (key in listOf("app_settings", "accounts", "folders", "mails", "attachments", "tasks", "calendar", "credentials")) {
            assertTrue(key, includes.has(key))
        }
        assertTrue(includes.getBoolean("accounts") && includes.getBoolean("credentials") && !includes.getBoolean("mails"))
        for (key in listOf("account_count", "folder_count", "mail_count", "attachment_count")) assertTrue(key, manifest.getJSONObject("stats").has(key))
    }

    @Test fun signaturesComeAlongAsHtmlAndAsText() {
        val file = write(listOf(account("html", html = "<div>Hello</div>"), account("plain", text = "A & B\nline two"), account("none")))
        val zip = ZipFile(file)
        val signatures = zip.use { org.json.JSONArray(it.getInputStream(it.getEntry("signatures.json")).readBytes().toString(Charsets.UTF_8)) }
        assertEquals(2, signatures.length())
        assertEquals("<div>Hello</div>", signatures.getJSONObject(0).getString("html"))
        assertEquals("<div>A &amp; B<br>line two</div>", signatures.getJSONObject(1).getString("html"))
        val preview = read(file, pass)
        assertTrue(preview.signaturesFound)
    }

    @Test fun noSignatureMeansNoSignatureFile() {
        ZipFile(write(listOf(account("one")))).use { assertEquals(null, it.getEntry("signatures.json")) }
    }
}
