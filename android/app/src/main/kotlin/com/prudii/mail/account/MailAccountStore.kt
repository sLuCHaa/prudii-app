package com.prudii.mail.account

import com.prudii.mail.proto.*
import com.prudii.mail.*
import android.annotation.SuppressLint
import android.content.Context
import android.util.Log
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.AccountSchedule
import com.prudii.mail.data.AccountStore
import com.prudii.mail.data.IdleSupport
import com.prudii.mail.data.SyncMode
import com.prudii.mail.mail.pop3.Pop3Keep
import com.prudii.mail.mail.pop3.Pop3Rule
import com.prudii.mail.mail.pop3.Pop3Security
import java.io.IOException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

internal const val TAG = "PrudiiApp"

/** Where an account lives. [security] matters for POP3 only; IMAP always uses TLS. */
data class ServerSettings(
    val kind: AccountKind,
    val host: String,
    val port: Int,
    val security: Pop3Security,
    val user: String,
    /** MSAL account id of an Outlook account; no secret. */
    val loginId: String? = null,
    /** What a POP3 fetch does with the mail on the server; old account data without it reads as the default. */
    val pop3Rule: Pop3Rule = Pop3Rule(),
) {
    fun sameMailboxAs(other: ServerSettings) =
        kind == other.kind && host == other.host && user == other.user && loginId == other.loginId

    override fun toString() = "ServerSettings(redacted)"
}

data class MailAccount(
    val id: String,
    val server: ServerSettings,
    val mode: SyncMode = SyncMode.EVERY_15,
    val idle: IdleSupport = IdleSupport.UNKNOWN,
    val lastRunAt: Long? = null,
) {
    fun schedule() = AccountSchedule(id, server.kind, mode, idle, lastRunAt)
}

/**
 * The accounts of the test app, without their secrets. Changes are made one after the other
 * and touch only their own fields, because fetches run while the user edits.
 */
class MailAccountStore(context: Context) : AccountStore {
    private val prefs = context.getSharedPreferences("proto-accounts", Context.MODE_PRIVATE)
    private val state = MutableStateFlow(read())

    val accounts: StateFlow<List<MailAccount>> = state.asStateFlow()

    fun find(id: String): MailAccount? = state.value.find { it.id == id }

    /** True if an account uses this Microsoft login. */
    fun usesLogin(loginId: String): Boolean = state.value.any { it.server.loginId == loginId }

    /** Adds the account or changes its server. Throws [IOException] if it cannot be written. */
    fun putServer(id: String, server: ServerSettings) = edit { accounts ->
        // The new server or login has neither run nor shown whether it knows IDLE.
        fun MailAccount.moved() =
            copy(server = server, idle = IdleSupport.UNKNOWN, lastRunAt = null)
        if (accounts.any { it.id == id }) {
            accounts.map { if (it.id == id) it.moved() else it }
        } else {
            accounts + MailAccount(id, server)
        }
    }

    /** Only the rule: unlike [putServer] it leaves the idle state and the last run alone. Throws [IOException] if it cannot be written. */
    fun setPop3Rule(id: String, rule: Pop3Rule) = edit { accounts ->
        accounts.map { if (it.id == id) it.copy(server = it.server.copy(pop3Rule = rule)) else it }
    }

    /** Throws [IOException] if it cannot be written. */
    fun setMode(id: String, mode: SyncMode) = edit { accounts ->
        accounts.map {
            when {
                it.id != id || it.mode == mode -> it
                it.server.kind == AccountKind.POP3 && mode == SyncMode.INSTANT -> it
                mode == SyncMode.MANUAL -> it.copy(mode = mode)
                // Due at once: time under the old mode must not count as a missed run.
                else -> it.copy(mode = mode, lastRunAt = null)
            }
        }
    }

    /** Throws [IOException] if it cannot be written. */
    fun remove(id: String) = edit { accounts -> accounts.filterNot { it.id == id } }

    override suspend fun schedules() = state.value.map { it.schedule() }

    override suspend fun markRun(id: String, at: Long) = keep(id) { it.copy(lastRunAt = at) }

    override suspend fun setIdle(id: String, idle: IdleSupport) = keep(id) { it.copy(idle = idle) }

    /** A full disk must not stop the fetch: the value then lives as long as the process. */
    @Synchronized
    private fun keep(id: String, change: (MailAccount) -> MailAccount) {
        val changed = state.value.map { if (it.id == id) change(it) else it }
        if (changed == state.value) return
        if (!write(changed)) Log.w(TAG, "Account state not written")
        state.value = changed
    }

    @Synchronized
    private fun edit(change: (List<MailAccount>) -> List<MailAccount>) {
        val changed = change(state.value)
        if (changed == state.value) return
        if (!write(changed)) throw IOException("accounts not written")
        state.value = changed
    }

    // commit, not apply: a run must be on disk before the process may end.
    @SuppressLint("ApplySharedPref", "UseKtx")
    private fun write(accounts: List<MailAccount>): Boolean {
        val json = JSONArray(accounts.map { it.toJson() })
        return prefs.edit().putString("accounts", json.toString()).commit()
    }

    private fun read(): List<MailAccount> = try {
        val json = JSONArray(prefs.getString("accounts", null) ?: "[]")
        (0 until json.length()).mapNotNull { fromJson(json.getJSONObject(it)) }
    } catch (e: JSONException) {
        Log.w(TAG, "Accounts not readable: ${e.javaClass.simpleName}")
        emptyList()
    }
}

private fun MailAccount.toJson() = JSONObject()
    .put("id", id)
    .put("kind", server.kind.name)
    .put("host", server.host)
    .put("port", server.port)
    .put("security", server.security.name)
    .put("user", server.user)
    .put("loginId", server.loginId) // null leaves it out
    .put("pop3Keep", server.pop3Rule.keep.name)
    .put("pop3Days", server.pop3Rule.days)
    .put("pop3WithLocal", server.pop3Rule.withLocal)
    .put("mode", mode.name)
    .put("idle", idle.name)
    .put("lastRunAt", lastRunAt) // null leaves it out

/** Account data from before the rule existed has none; a damaged rule reads as the default too, never as "delete". */
private fun readRule(json: JSONObject): Pop3Rule = try {
    if (!json.has("pop3Keep")) {
        Pop3Rule()
    } else {
        Pop3Rule(
            keep = Pop3Keep.valueOf(json.getString("pop3Keep")),
            days = json.getInt("pop3Days").coerceIn(1, 365),
            withLocal = json.getBoolean("pop3WithLocal"),
        )
    }
} catch (_: Exception) {
    Pop3Rule()
}

/** Null for a damaged account. */
private fun fromJson(json: JSONObject): MailAccount? = try {
    MailAccount(
        id = json.getString("id"),
        server = ServerSettings(
            kind = AccountKind.valueOf(json.getString("kind")),
            host = json.getString("host"),
            port = json.getInt("port"),
            security = Pop3Security.valueOf(json.getString("security")),
            user = json.getString("user"),
            loginId = if (json.has("loginId")) json.getString("loginId") else null,
            pop3Rule = readRule(json),
        ),
        mode = SyncMode.valueOf(json.getString("mode")),
        idle = IdleSupport.valueOf(json.getString("idle")),
        lastRunAt = if (json.has("lastRunAt")) json.getLong("lastRunAt") else null,
    )
} catch (e: Exception) {
    Log.w(TAG, "Account not readable: ${e.javaClass.simpleName}")
    null
}
