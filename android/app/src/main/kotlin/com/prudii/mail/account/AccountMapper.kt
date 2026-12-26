package com.prudii.mail.account

import com.prudii.mail.mail.imap.decodeHtmlEntities
import com.prudii.mail.SIGNATURE_MAX
import com.prudii.mail.rules.SignatureResult
import com.prudii.mail.rules.importSignature
import com.prudii.mail.SenderSettings
import com.prudii.mail.SENDER_NAME_MAX
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.CUSTOM_PRESET
import com.prudii.mail.data.MailSecurity
import com.prudii.mail.data.ProviderPresets
import com.prudii.mail.data.SmtpSettings
import com.prudii.mail.data.SyncMode
import com.prudii.mail.data.backup.kindOf
import com.prudii.mail.mail.graph.OUTLOOK_IMAP_HOST
import com.prudii.mail.mail.pop3.Pop3Rule
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

/**
 * One account of a desktop backup as it would stand on the phone. [backupId] is the ID in the backup (passwords and
 * UIDL rows are keyed by it); [account] has its own, new ID if the backup's ID is taken or odd. [smtpDropped]: the desktop
 * sent without TLS, which the phone refuses: "set up sending again".
 */
class MappedAccount(
    val backupId: String,
    val account: MailAccount,
    val sender: SenderSettings,
    val pop3Source: Boolean,
    val alreadyHere: Boolean,
    val smtpDropped: Boolean,
    /** The cleaned HTML signature of the account; null: none. When it is set, [sender] has no text signature. */
    val signatureHtml: String? = null,
) {
    override fun toString() = "MappedAccount(redacted)"
}

/** Account IDs become folder names. */
private val PLAIN_ID = Regex("[A-Za-z0-9_-]{1,64}")

private const val GMAIL_IMAP_HOST = "imap.gmail.com"

/**
 * All accounts of `accounts.json`, in order. Pure: no Android classes. An address on a server that is on the phone
 * already, or that came earlier in the backup, is [MappedAccount.alreadyHere]; the first one of two wins.
 */
fun mapAccounts(accounts: JSONArray, existing: List<MailAccount>, signatures: JSONArray?): List<MappedAccount> {
    val bySignature = signaturesById(signatures)
    val taken = existing.mapTo(HashSet()) { it.id }
    val seen = existing.mapTo(HashSet()) { key(it.address.ifBlank { it.server.user }, it.server.host) }
    val ids = HashSet<String>()
    val result = ArrayList<MappedAccount>()
    for (i in 0 until accounts.length()) {
        val json = accounts.optJSONObject(i) ?: continue
        if (json.optString("id").isEmpty() || json.optString("email").isEmpty()) continue
        if (!ids.add(json.getString("id"))) continue // as in the preview
        val mapped = mapAccount(json, taken, bySignature)
        val duplicate = !seen.add(key(mapped.account.address, mapped.account.server.host))
        taken += mapped.account.id
        result += if (duplicate) MappedAccount(
            mapped.backupId, mapped.account, mapped.sender, mapped.pop3Source, true, mapped.smtpDropped, mapped.signatureHtml,
        ) else mapped
    }
    return result
}

private fun signaturesById(signatures: JSONArray?): Map<String, JSONObject> {
    val bySignature = HashMap<String, JSONObject>()
    for (i in 0 until (signatures?.length() ?: 0)) {
        val s = signatures?.optJSONObject(i) ?: continue
        bySignature[s.optString("id")] = s
    }
    return bySignature
}

/** The signature one backup account carries: [html] cleaned (null: none), otherwise the plain [text]. */
class BackupSignature(val address: String, val html: String?, val text: String) {
    override fun toString() = "BackupSignature(redacted)"
}

/**
 * The accounts of `accounts.json` that carry a signature, one per address (the first wins). Nothing else of the
 * account is read: this is for "signatures only", which creates no account.
 */
fun backupSignatures(accounts: JSONArray, signatures: JSONArray?): List<BackupSignature> {
    val bySignature = signaturesById(signatures)
    val seen = HashSet<String>()
    val result = ArrayList<BackupSignature>()
    for (i in 0 until accounts.length()) {
        val json = accounts.optJSONObject(i) ?: continue
        if (json.optString("id").isEmpty() || json.optString("email").isEmpty()) continue
        val address = json.getString("email").trim()
        if (!seen.add(address.lowercase())) continue
        val html = signatureHtmlOf(json, bySignature)
        val text = if (html != null) "" else signatureOf(json, bySignature)
        if (html != null || text.isNotBlank()) result += BackupSignature(address, html, text)
    }
    return result
}

private fun key(address: String, host: String) = address.trim().lowercase() + "|" + host.trim().lowercase()

/** [takenIds]: IDs on the phone; a backup ID among them, or one that is no [PLAIN_ID], gets a new one. */
fun mapAccount(json: JSONObject, takenIds: Set<String>, signatures: Map<String, JSONObject>): MappedAccount {
    val backupId = json.getString("id")
    val address = json.getString("email").trim()
    val kind = kindOf(json)
    val id = if (backupId in takenIds || !PLAIN_ID.matches(backupId)) UUID.randomUUID().toString() else backupId
    val pop3 = kind == AccountKind.POP3
    val host = when (kind) {
        AccountKind.GMAIL -> GMAIL_IMAP_HOST
        AccountKind.OUTLOOK -> OUTLOOK_IMAP_HOST
        else -> json.optString("imap_host").trim()
    }
    val port = if (kind == AccountKind.GMAIL || kind == AccountKind.OUTLOOK) 993 else json.optInt("imap_port", if (pop3) 995 else 993)
    // IMAP always runs over TLS; POP3 may use STARTTLS. Plain text is not offered: the connection check will then ask.
    val security = if (pop3 && json.optString("incoming_security") == "starttls") MailSecurity.STARTTLS else MailSecurity.TLS
    val smtpSecurity = when (json.optString("smtp_security", "ssl")) {
        "ssl" -> MailSecurity.TLS
        "starttls" -> MailSecurity.STARTTLS
        else -> null
    }
    val smtpHost = json.optString("smtp_host").trim()
    val hasSmtp = smtpHost.isNotEmpty() && kind != AccountKind.OUTLOOK
    val smtp = if (hasSmtp && smtpSecurity != null) SmtpSettings(smtpHost, json.optInt("smtp_port", 465), smtpSecurity) else null
    val interval = json.optInt("sync_interval_minutes", 0)
    // IMAP-like accounts may use IDLE until a fetch shows otherwise; POP3 never can.
    val mode = if (interval in 1..14 && !pop3) SyncMode.EVERY_5 else SyncMode.EVERY_15
    val account = MailAccount(
        id = id,
        server = ServerSettings(
            kind = kind, host = host, port = port, security = security, user = address,
            pop3Rule = Pop3Rule(),
        ),
        address = address,
        displayName = json.optString("display_name").trim(),
        color = colorOf(json.optString("color")),
        presetId = ProviderPresets.byHost(host)?.id ?: CUSTOM_PRESET,
        smtp = smtp,
        mode = mode,
    )
    val name = json.optString("display_name").filterNot { it == '\n' || it == '\r' }.take(SENDER_NAME_MAX).trim()
    val html = signatureHtmlOf(json, signatures)
    return MappedAccount(
        backupId = backupId,
        account = account,
        sender = SenderSettings(
            name = name,
            signature = if (html != null) "" else signatureOf(json, signatures),
            onNew = json.optBoolean("signature_on_compose", true),
            onReply = json.optBoolean("signature_on_reply", true),
        ),
        pop3Source = pop3,
        alreadyHere = false,
        smtpDropped = hasSmtp && smtpSecurity == null,
        signatureHtml = html,
    )
}

/** The HTML signature, cleaned; null if the backup has none or nothing of it is left. */
private fun signatureHtmlOf(json: JSONObject, signatures: Map<String, JSONObject>): String? {
    val entry = json.optString("signature_id").takeIf { it.isNotEmpty() && it != "null" }?.let(signatures::get)
    val raw = if (entry != null) entry.optString("html") else json.optString("signature_html")
    if (raw.isBlank() || raw == "null") return null
    return (importSignature(raw.toByteArray(Charsets.UTF_8)) as? SignatureResult.Ok)?.import?.html
}

/** The signature as plain text. Old backups carry it in the account itself. */
private fun signatureOf(json: JSONObject, signatures: Map<String, JSONObject>): String {
    val entry = json.optString("signature_id").takeIf { it.isNotEmpty() && it != "null" }?.let(signatures::get)
    val text = when {
        entry != null -> entry.optString("text").ifBlank { plain(entry.optString("html")) }
        else -> json.optString("signature_text").ifBlank { plain(json.optString("signature_html")) }
    }
    return text.take(SIGNATURE_MAX)
}

private val DROPPED = Regex("(?is)<(script|style|head)\\b.*?</\\1\\s*>|<!--.*?-->")
private val BREAKS = Regex("(?i)<br\\s*/?>|</(p|div|li|tr)\\s*>")
private val TAGS = Regex("(?s)<[^>]*>")

/** Tags gone, script and style content dropped; nothing of the HTML survives. */
internal fun plain(html: String): String {
    if (html.isBlank()) return ""
    val text = html.replace(DROPPED, "").replace(BREAKS, "\n").replace(TAGS, "")
    return decodeHtmlEntities(text).lines().joinToString("\n") { it.trim() }.replace(Regex("\n{3,}"), "\n\n").trim()
}

/** `#rrggbb` as an opaque ARGB colour; null for anything else. */
private fun colorOf(text: String): Int? {
    val hex = text.trim().removePrefix("#")
    if (hex.length != 6) return null
    val value = hex.toIntOrNull(16) ?: return null
    return (0xFF shl 24) or value
}
