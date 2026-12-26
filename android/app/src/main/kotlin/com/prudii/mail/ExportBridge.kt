package com.prudii.mail

import com.prudii.mail.account.AccountLogins
import com.prudii.mail.account.MailAccount
import com.prudii.mail.account.MailAccountStore
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.SignatureStore
import com.prudii.mail.data.SyncMode
import com.prudii.mail.data.backup.BackupWriter
import com.prudii.mail.data.backup.ExportAccount
import com.prudii.mail.settings.ExportEntry
import com.prudii.mail.settings.ExportHost
import com.prudii.mail.settings.ExportPlan
import java.io.OutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** True if the backup can hold this account: IMAP and POP3 with a password, also Gmail with an app password. */
internal fun MailAccount.exportable(): Boolean = when (server.kind) {
    AccountKind.IMAP, AccountKind.POP3 -> true
    AccountKind.GMAIL -> server.appPassword
    else -> false
}

/** The fetch interval of [mode] in minutes as the desktop keeps it; 0 where it has no interval. */
internal fun syncMinutes(mode: SyncMode): Int = when (mode) {
    SyncMode.EVERY_5 -> 5
    SyncMode.EVERY_15 -> 15
    SyncMode.EVERY_30 -> 30
    SyncMode.EVERY_60 -> 60
    SyncMode.INSTANT, SyncMode.MANUAL -> 0
}

/**
 * Writes the accounts of the phone into a backup of the desktop's format ([BackupWriter]). Passwords come from the
 * Keystore into memory and leave only inside the encrypted file; nothing secret goes into a log or a temporary file.
 */
internal class ExportBridge(
    private val accounts: MailAccountStore,
    private val logins: AccountLogins,
    private val settings: AppSettings,
    private val signatures: SignatureStore?,
) : ExportHost {
    private fun entry(a: MailAccount) = ExportEntry(a.id, a.title, a.address.ifBlank { a.server.user })

    override suspend fun plan(): ExportPlan {
        val (included, left) = accounts.accounts.value.partition { it.exportable() }
        return ExportPlan(included.map(::entry), left.map(::entry))
    }

    override suspend fun write(out: OutputStream, passphrase: CharArray): Int = withContext(Dispatchers.IO) {
        val chosen = accounts.accounts.value.filter { it.exportable() }
        val list = chosen.map { a ->
            val sender = settings.sender(a.id)
            ExportAccount(
                id = a.id, address = a.address.ifBlank { a.server.user }.trim(), displayName = a.displayName,
                pop3 = a.server.kind == AccountKind.POP3, host = a.server.host, port = a.server.port,
                security = a.server.security, smtp = a.smtp, color = a.color, syncMinutes = syncMinutes(a.mode),
                password = logins.password(a.id), signatureHtml = signatures?.html(a.id), signatureText = sender.signature,
                signatureOnNew = sender.onNew, signatureOnReply = sender.onReply,
            )
        }
        BackupWriter.write(out, list, passphrase)
        list.size
    }
}
