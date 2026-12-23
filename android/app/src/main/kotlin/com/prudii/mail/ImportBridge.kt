package com.prudii.mail

import android.util.Log
import com.prudii.mail.account.AccountLogins
import com.prudii.mail.account.MailAccountStore
import com.prudii.mail.account.MappedAccount
import com.prudii.mail.account.SaveResult
import com.prudii.mail.account.mapAccounts
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.backup.BackupArchive
import com.prudii.mail.data.backup.BackupImporter
import com.prudii.mail.data.backup.ImportPreview
import com.prudii.mail.data.backup.ImportProgress
import com.prudii.mail.data.backup.ImportResult
import com.prudii.mail.data.backup.ImportSelection
import com.prudii.mail.data.backup.KnownAccounts
import com.prudii.mail.data.db.AppDatabase
import com.prudii.mail.data.db.Pop3MailEntity
import com.prudii.mail.data.db.Pop3State
import com.prudii.mail.mail.pop3.Pop3Store
import com.prudii.mail.mail.pop3.parseRawMail
import com.prudii.mail.settings.ImportHost
import com.prudii.mail.sync.SyncPauseStore
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** A mail source over this size is left out: the POP3 fetch takes the same care with big mails. */
internal const val MAX_IMPORT_MAIL_BYTES = 25L * 1024 * 1024
private const val TAG = "PrudiiImport"

/**
 * Takes accounts, passwords and POP3 mail from a desktop backup (`BackupImporter`) into the stores. Passwords go
 * from memory into the Keystore, never into a file. Accounts come in through [AccountLogins.add], so that a stop
 * leaves a whole account or none. No secret, address or mail text goes into a log.
 */
internal class ImportBridge(
    private val accounts: MailAccountStore,
    private val logins: AccountLogins,
    private val settings: AppSettings,
    private val db: AppDatabase,
    private val pop3: Pop3Store,
    private val pauses: SyncPauseStore,
    private val clock: () -> Long,
    /** An account came in whole and can be fetched. */
    private val saved: (String) -> Unit,
    private val openSignIn: (String) -> Unit = {},
) : ImportHost {
    private val importer = BackupImporter(KnownAccounts { address, host ->
        accounts.accounts.value.any {
            it.address.ifBlank { it.server.user }.equals(address.trim(), true) && it.server.host.equals(host.trim(), true)
        }
    })

    private val state = MutableStateFlow<ImportProgress?>(null)
    override val progress: StateFlow<ImportProgress?> = state.asStateFlow()

    override suspend fun read(file: File, passphrase: CharArray?): ImportPreview = importer.read(file, passphrase)

    override fun cancel() = importer.cancel()

    override fun signIn(accountId: String) = openSignIn(accountId)

    override suspend fun apply(selection: ImportSelection): ImportResult {
        val pending = importer.pending ?: return ImportResult(emptyList(), emptyList(), selection.accountIds.toList(), 0)
        val imported = ArrayList<String>()
        val needSignIn = ArrayList<String>()
        val failed = ArrayList<String>()
        var mails = 0
        var skipped = 0
        try {
            importer.withArchive { archive ->
                val chosen = mapAccounts(
                    archive.json("accounts.json") ?: org.json.JSONArray(), accounts.accounts.value, archive.json("signatures.json"),
                ).filter { it.backupId in selection.accountIds && !it.alreadyHere }
                failed += selection.accountIds - chosen.map { it.backupId }.toSet()
                var done = 0
                val total = chosen.size + if (selection.withPop3Mails) chosen.sumOf { c -> pending.preview.accounts.firstOrNull { it.id == c.backupId }?.pop3Mails ?: 0 } else 0
                state.value = ImportProgress(0, total)
                for (mapped in chosen) {
                    val id = mapped.account.id
                    val kind = mapped.account.server.kind
                    val password = if (kind == AccountKind.GMAIL || kind == AccountKind.OUTLOOK) null else pending.passwordOf(mapped.backupId)
                    val result = try {
                        logins.add(mapped.account, password)
                    } catch (e: RuntimeException) {
                        Log.w(TAG, "Account not added: ${e.javaClass.simpleName}")
                        SaveResult.FAILED
                    }
                    if (result != SaveResult.SAVED) {
                        failed += mapped.backupId
                        continue
                    }
                    imported += id
                    settings.setSender(id, mapped.sender)
                    val needs = password == null
                    if (needs) {
                        // Without a login the planner must not try it again and again: the pause says so.
                        pauses.loginRejected(id, pauses.loginVersion(id))
                        needSignIn += id
                    }
                    done++
                    state.value = ImportProgress(done, total)
                    if (selection.withPop3Mails && mapped.pop3Source) {
                        val r = importMails(archive, mapped) { n -> state.value = ImportProgress(done + n, total) }
                        mails += r.first
                        skipped += r.second
                        done += r.third
                    }
                    if (!needs) saved(id)
                }
            }
        } finally {
            state.value = null
            importer.cancel()
        }
        return ImportResult(imported, needSignIn, failed, mails, skipped)
    }

    /** Returns stored, skipped and rows seen. Marks and mails that are there already stay as they are. */
    private suspend fun importMails(archive: BackupArchive, mapped: MappedAccount, step: (Int) -> Unit): Triple<Int, Int, Int> {
        val id = mapped.account.id
        val dao = db.pop3MailDao()
        val rows = archive.json("pop3_uidls.json") ?: return Triple(0, 0, 0)
        val sources = archive.entries("mail_sources/").toSet()
        val known = dao.forAccount(id)
        val uidls = known.mapNotNullTo(HashSet()) { it.uidl }
        val hashes = known.mapNotNullTo(HashSet()) { it.sha256 }
        val messageIds = known.mapNotNullTo(HashSet()) { it.messageId }
        var stored = 0
        var skipped = 0
        var seen = 0
        for (i in 0 until rows.length()) {
            val row = rows.optJSONObject(i) ?: continue
            if (row.optString("account_id") != mapped.backupId) continue
            seen++
            step(seen)
            val uidl = row.optString("uidl")
            if (uidl.isEmpty() || uidl in uidls) continue
            val source = "mail_sources/" + row.optString("mail_id") + ".eml"
            val has = source in sources
            val gone = row.optString("state") == "server_deleted" ||
                (row.optString("local_deleted_at").let { it.isNotEmpty() && it != "null" } && !has)
            if (gone) {
                // The marker keeps the fetch from bringing the mail back.
                dao.insert(
                    Pop3MailEntity(
                        accountId = id, uidl = uidl, mailId = null, messageId = null, date = null, source = null, sha256 = null,
                        state = Pop3State.DELETED, quiet = true, matched = false, fetchedAt = clock(),
                    ),
                )
                uidls += uidl
                continue
            }
            if (!has) continue
            val name = UUID.randomUUID().toString()
            val file = try {
                pop3.files.write(id, "$name.eml") { out ->
                    archive.stream(source).use { input ->
                        val buffer = ByteArray(64 * 1024)
                        var total = 0L
                        while (true) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            total += n
                            if (total > MAX_IMPORT_MAIL_BYTES) throw IOException("too big")
                            out.write(buffer, 0, n)
                        }
                    }
                }
            } catch (_: IOException) {
                skipped++
                continue
            }
            val mail = parseRawMail(pop3.files.file(id, file.name), name, clock())
            if (file.sha256 in hashes || (mail.messageId != null && mail.messageId in messageIds)) {
                pop3.files.delete(id, file.name)
                continue
            }
            try {
                pop3.save(
                    Pop3MailEntity(
                        accountId = id, uidl = uidl, mailId = null, messageId = null, date = null, source = null, sha256 = null,
                        state = Pop3State.STORED, quiet = true, matched = false, fetchedAt = null,
                    ),
                    file, mail, Pop3State.STORED, announce = false,
                )
            } catch (e: Exception) {
                pop3.files.delete(id, file.name)
                Log.w(TAG, "Mail not stored: ${e.javaClass.simpleName}")
                skipped++
                continue
            }
            uidls += uidl
            hashes += file.sha256
            mail.messageId?.let { messageIds += it }
            stored++
        }
        return Triple(stored, skipped, seen)
    }
}
