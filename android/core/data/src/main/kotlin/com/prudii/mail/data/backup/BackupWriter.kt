package com.prudii.mail.data.backup

import com.prudii.mail.data.MailSecurity
import com.prudii.mail.data.SmtpSettings
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.json.JSONArray
import org.json.JSONObject

/**
 * One password account as it goes into a backup. [password] is null if the phone has none for it; [signatureHtml] is cleaned
 * HTML, [signatureText] the plain signature (used when there is no HTML).
 */
class ExportAccount(
    val id: String,
    val address: String,
    val displayName: String,
    val pop3: Boolean,
    val host: String,
    val port: Int,
    val security: MailSecurity,
    val smtp: SmtpSettings?,
    /** Opaque ARGB or null. */
    val color: Int?,
    /** Fetch interval in minutes; 0 for instant and by hand. */
    val syncMinutes: Int,
    val password: String?,
    val signatureHtml: String?,
    val signatureText: String,
    val signatureOnNew: Boolean,
    val signatureOnReply: Boolean,
) {
    override fun toString() = "ExportAccount(redacted)"
}

/**
 * Writes a backup ZIP in the desktop's format (`commands/backup.rs`): `manifest.json`, `accounts.json`, `signatures.json`
 * and the passwords in `credentials.enc`, encrypted with the passphrase. Only the passwords are secret and they are only
 * ever written encrypted; the rest is as readable as in a desktop backup.
 */
object BackupWriter {
    /** @throws IllegalArgumentException if [passphrase] is too short. @throws java.io.IOException if [out] fails. */
    fun write(out: OutputStream, accounts: List<ExportAccount>, passphrase: CharArray, now: Date = Date()) {
        val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).format(now)
        val secrets = accounts.mapNotNull { a ->
            a.password?.let { StoredSecret(a.id, a.address, it.toCharArray(), null) }
        }
        val credentials = try {
            BackupCrypto.encrypt(secrets, passphrase)
        } finally {
            secrets.forEach { it.wipe() }
        }
        val signatures = JSONArray()
        val rows = JSONArray()
        for (a in accounts) {
            val signatureId = signatureOf(a, stamp)?.also { signatures.put(it) }?.getString("id")
            rows.put(row(a, signatureId, stamp))
        }
        ZipOutputStream(out).use { zip ->
            zip.entry("manifest.json", manifest(accounts.size, stamp))
            zip.entry("accounts.json", rows.toString(2))
            if (signatures.length() > 0) zip.entry("signatures.json", signatures.toString(2))
            zip.entry("credentials.enc", credentials)
        }
    }

    private fun ZipOutputStream.entry(name: String, text: String) {
        putNextEntry(ZipEntry(name))
        write(text.toByteArray(Charsets.UTF_8))
        closeEntry()
    }

    private fun manifest(accounts: Int, stamp: String): String {
        val includes = JSONObject()
        for (key in listOf("app_settings", "accounts", "folders", "mails", "attachments", "tasks", "calendar", "credentials")) {
            includes.put(key, key == "accounts" || key == "credentials")
        }
        val stats = JSONObject().put("account_count", accounts)
        for (key in listOf("folder_count", "mail_count", "attachment_count", "task_count", "event_count")) stats.put(key, 0)
        return JSONObject()
            .put("version", 1).put("schema_version", SUPPORTED_BACKUP_SCHEMA).put("created_at", stamp)
            .put("includes", includes).put("stats", stats)
            .toString(2)
    }

    private fun row(a: ExportAccount, signatureId: String?, stamp: String): JSONObject {
        val security = if (a.pop3 && a.security == MailSecurity.STARTTLS) "starttls" else "ssl"
        return JSONObject()
            .put("id", a.id).put("email", a.address).put("display_name", a.displayName)
            .put("provider", "custom")
            .put("color", a.color?.let { "#%06x".format(it and 0xFFFFFF) } ?: "#3b82f6")
            .put("imap_host", a.host).put("imap_port", a.port)
            .put("smtp_host", a.smtp?.host ?: "").put("smtp_port", a.smtp?.port ?: 587)
            .put("smtp_security", if (a.smtp?.security == MailSecurity.STARTTLS) "starttls" else "ssl")
            .put("auth_type", "password")
            .put("signature_id", signatureId ?: JSONObject.NULL)
            .put("sync_interval_minutes", a.syncMinutes)
            .put("signature_on_compose", a.signatureOnNew).put("signature_on_reply", a.signatureOnReply)
            .put("load_external_images", "always")
            .put("created_at", stamp).put("updated_at", stamp)
            .put("incoming_protocol", if (a.pop3) "pop3" else "imap").put("incoming_security", security)
    }

    private fun signatureOf(a: ExportAccount, stamp: String): JSONObject? {
        val html = a.signatureHtml?.takeIf { it.isNotBlank() }
        val text = a.signatureText
        if (html == null && text.isBlank()) return null
        return JSONObject()
            .put("id", "sig-" + a.id).put("name", a.address)
            .put("html", html ?: htmlOf(text)).put("text", if (html == null) text else "")
            .put("created_at", stamp).put("updated_at", stamp)
    }

    private fun htmlOf(text: String): String =
        text.lines().joinToString("<br>") { line ->
            line.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        }.let { "<div>$it</div>" }
}
