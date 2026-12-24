package com.prudii.mail.data.backup

import com.prudii.mail.data.AccountKind
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** Tells whether this address on this server is already set up on the phone. */
fun interface KnownAccounts {
    suspend fun exists(address: String, host: String): Boolean
}

private const val MAX_CREDENTIALS = 1L * 1024 * 1024

/** Which kind of account one `accounts.json` entry is. Old backups lack `incoming_protocol`: IMAP then. */
fun kindOf(account: JSONObject): AccountKind {
    val oauth = account.optString("auth_type", "password") != "password"
    return when {
        oauth && account.optString("provider") == "google" -> AccountKind.GMAIL
        oauth && account.optString("provider") == "microsoft" -> AccountKind.OUTLOOK
        account.optString("incoming_protocol") == "pop3" -> AccountKind.POP3
        else -> AccountKind.IMAP
    }
}

/** The SMTP server the phone would use (same rules as the account mapping), or null. */
internal fun smtpLine(account: JSONObject, kind: AccountKind): ServerLine? {
    if (kind == AccountKind.GMAIL || kind == AccountKind.OUTLOOK) return null
    val host = account.optString("smtp_host").trim()
    if (host.isEmpty() || account.optString("smtp_security", "ssl") !in setOf("ssl", "starttls")) return null
    return ServerLine("SMTP", host, account.optInt("smtp_port", 465))
}

/** Reads a desktop backup. Decrypted passwords stay in memory in [pending], apart from the preview. */
class BackupImporter(private val known: KnownAccounts = KnownAccounts { _, _ -> false }) {
    /** What `apply` (8B) needs: the file and the passwords, never part of [ImportPreview]. */
    class Pending(val file: File, val preview: ImportPreview, internal val secrets: List<StoredSecret>) {
        private var wiped = false

        /**
         * The password of a backup account, as a copy; null if the backup has none for it.
         * @throws CancellationException after [wipe]: the import was cancelled.
         */
        @Synchronized
        fun passwordOf(accountId: String): String? {
            if (wiped) throw CancellationException("import cancelled")
            return secrets.firstOrNull { it.accountId == accountId }?.secret?.let { String(it) }
        }

        @Synchronized
        internal fun wipe() {
            wiped = true
            secrets.forEach { it.wipe() }
        }
    }

    @Volatile
    var pending: Pending? = null
        private set

    /** @throws BackupException; nothing is kept then. */
    suspend fun read(file: File, passphrase: CharArray?): ImportPreview {
        cancel()
        var mine: Pending? = null
        try {
            return withContext(Dispatchers.IO) {
                val found = readPending(file, passphrase)
                mine = found
                ensureActive()
                pending = found
                found.preview
            }
        } catch (e: Throwable) {
            // Also when the caller was cancelled just as the reading ended.
            mine?.let {
                it.wipe()
                if (pending === it) pending = null
            }
            throw e
        }
    }

    private suspend fun readPending(file: File, passphrase: CharArray?): Pending {
        var secrets = emptyList<StoredSecret>()
        try {
            return BackupArchive.open(file).use { archive ->
                val hasCredentials = "credentials.enc" in archive.entries("credentials.enc")
                if (hasCredentials) {
                    if (passphrase == null || passphrase.isEmpty()) {
                        throw BackupException(BackupException.Kind.WRONG_PASSPHRASE)
                    }
                    val text = archive.stream("credentials.enc").use { s ->
                        val bytes = s.readBytes(MAX_CREDENTIALS)
                        String(bytes, Charsets.UTF_8)
                    }
                    val (accounts, others) = BackupCrypto.decrypt(text, passphrase).partition { it.kind == null }
                    others.forEach { it.wipe() }
                    secrets = accounts
                }
                Pending(file, preview(archive, hasCredentials, secrets), secrets)
            }
        } catch (e: Throwable) {
            secrets.forEach { it.wipe() }
            throw e
        }
    }

    /** Runs [block] on the archive that [read] checked; null if nothing is pending. The file is opened anew each time. */
    suspend fun <T> withArchive(block: suspend (BackupArchive) -> T): T? = withContext(Dispatchers.IO) {
        val file = pending?.file ?: return@withContext null
        BackupArchive.open(file).use { block(it) }
    }

    /** Forgets the passwords. Call after `apply` and when the user backs out. */
    fun cancel() {
        pending?.wipe()
        pending = null
    }

    private suspend fun preview(archive: BackupArchive, hasCredentials: Boolean, secrets: List<StoredSecret>): ImportPreview {
        val accounts = archive.json("accounts.json") ?: JSONArray()
        val uidls = archive.json("pop3_uidls.json") ?: JSONArray()
        val sources = archive.entries("mail_sources/").map { it.removePrefix("mail_sources/").removeSuffix(".eml") }.toSet()
        val withPassword = secrets.map { it.accountId }.toSet()
        val seen = HashSet<String>()
        val ids = HashSet<String>()
        val list = ArrayList<ImportAccount>()
        for (i in 0 until accounts.length()) {
            val a = accounts.optJSONObject(i) ?: continue
            val id = a.optString("id")
            val address = a.optString("email")
            // Passwords and mails are keyed by the ID, so it counts only once.
            if (id.isEmpty() || address.isEmpty() || !ids.add(id)) continue
            val kind = kindOf(a)
            val host = a.optString("imap_host")
            val key = address.lowercase() + "|" + host.lowercase()
            val duplicate = !seen.add(key) || known.exists(address, host)
            val pop3Mails = if (kind != AccountKind.POP3) 0 else (0 until uidls.length()).count { n ->
                val u = uidls.optJSONObject(n)
                u != null && u.optString("account_id") == id && u.optString("mail_id") in sources
            }
            val oauth = kind == AccountKind.GMAIL || kind == AccountKind.OUTLOOK
            list += ImportAccount(
                id = id,
                address = address,
                displayName = a.optString("display_name").ifEmpty { address },
                kind = kind,
                needsSignIn = oauth || id !in withPassword,
                pop3Mails = pop3Mails,
                alreadyHere = duplicate,
                notes = if (kind == AccountKind.POP3) setOf(Note.POP3_DELETE_OFF) else emptySet(),
                incoming = if (oauth || host.isBlank()) null
                else ServerLine(if (kind == AccountKind.POP3) "POP3" else "IMAP", host.trim(), a.optInt("imap_port", if (kind == AccountKind.POP3) 995 else 993)),
                outgoing = smtpLine(a, kind),
            )
        }
        val includes = archive.manifest.includes
        val skipped = buildSet {
            if ("mails" in includes) add(Skipped.MAILS)
            if ("attachments" in includes) add(Skipped.ATTACHMENTS)
            if ("tasks" in includes) add(Skipped.TASKS)
            if ("calendar" in includes) add(Skipped.CALENDAR)
            if ("app_settings" in includes) add(Skipped.SETTINGS)
            if (archive.json("drafts.json")?.length().let { it != null && it > 0 }) add(Skipped.DRAFTS)
            if (archive.json("mail_rules.json")?.length().let { it != null && it > 0 }) add(Skipped.RULES)
        }
        return ImportPreview(
            createdAt = archive.manifest.createdAt,
            accounts = list,
            signaturesFound = (archive.json("signatures.json")?.length() ?: 0) > 0,
            hasCredentials = hasCredentials,
            skipped = skipped,
        )
    }
}

/** Reads at most [max] bytes; more is a [BackupException.Kind.TOO_BIG]. */
private fun java.io.InputStream.readBytes(max: Long): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buf = ByteArray(8192)
    while (true) {
        val n = read(buf)
        if (n < 0) break
        if (out.size() + n > max) throw BackupException(BackupException.Kind.TOO_BIG)
        out.write(buf, 0, n)
    }
    return out.toByteArray()
}
