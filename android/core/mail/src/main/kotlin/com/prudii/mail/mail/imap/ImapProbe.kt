package com.prudii.mail.mail.imap

import android.annotation.SuppressLint
import android.content.Context
import android.util.Log
import com.prudii.mail.data.MailSyncer
import com.prudii.mail.data.SyncResult

/** Remembers the last seen inbox state. Holds nothing secret. */
interface ImapStateStore {
    suspend fun load(accountId: String): FolderState?
    suspend fun save(accountId: String, state: FolderState)

    /** Call this when the account was deleted. */
    suspend fun forget(accountId: String)
}

class PrefsImapStateStore(context: Context) : ImapStateStore {
    private val prefs = context.getSharedPreferences("imap-state", Context.MODE_PRIVATE)

    override suspend fun load(accountId: String): FolderState? {
        val fields = prefs.getString(accountId, null)?.split(',') ?: return null
        return FolderState(
            uidValidity = fields.getOrNull(0)?.toLongOrNull() ?: return null,
            uidNext = fields.getOrNull(1)?.toLongOrNull() ?: return null,
            messages = fields.getOrNull(2)?.toIntOrNull() ?: return null,
        )
    }

    // commit, not apply: otherwise the same mails could count again after the process ended.
    @SuppressLint("ApplySharedPref", "UseKtx")
    override suspend fun save(accountId: String, state: FolderState) {
        val value = "${state.uidValidity},${state.uidNext},${state.messages}"
        prefs.edit().putString(accountId, value).commit()
    }

    override suspend fun forget(accountId: String) = prefs.edit().remove(accountId).apply()
}

/** Counts new mails in the inbox without fetching them. */
class ImapProbe(
    private val client: ImapClient,
    private val configs: ImapConfigLookup,
    private val states: ImapStateStore,
) : MailSyncer {
    override suspend fun sync(accountId: String): SyncResult {
        val config = configs.config(accountId) ?: return SyncResult.Failed
        val current = try {
            client.inboxState(config)
        } catch (_: ImapLoginException) {
            return SyncResult.NeedsLogin
        } catch (e: ImapException) {
            Log.w("PrudiiMail", "IMAP failed: ${e.message}")
            return SyncResult.Failed
        }
        val previous = states.load(accountId)
        states.save(accountId, current)
        // UIDs of different validity have nothing to do with each other.
        if (previous == null || previous.uidValidity != current.uidValidity) return SyncResult.Ok(0)
        return SyncResult.Ok((current.uidNext - previous.uidNext).coerceIn(0, Int.MAX_VALUE.toLong()).toInt())
    }
}
