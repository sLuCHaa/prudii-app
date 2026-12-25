package com.prudii.mail.account

import android.annotation.SuppressLint
import android.content.Context
import android.util.Log
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.AccountSchedule
import com.prudii.mail.data.AccountStore
import com.prudii.mail.data.CUSTOM_PRESET
import com.prudii.mail.data.MailSecurity
import com.prudii.mail.data.ProviderPresets
import com.prudii.mail.data.SmtpSettings
import com.prudii.mail.data.IdleSupport
import com.prudii.mail.data.SyncMode
import com.prudii.mail.data.withShown
import com.prudii.mail.mail.pop3.Pop3Keep
import com.prudii.mail.mail.pop3.Pop3Rule
import java.io.IOException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Presets this version knows. */
private val KNOWN_PRESETS = ProviderPresets.all.map { it.id }.toSet() + CUSTOM_PRESET

internal const val TAG = "PrudiiApp"

/** Where an account lives. [security] matters for POP3 only; IMAP always uses TLS. */
data class ServerSettings(
    val kind: AccountKind,
    val host: String,
    val port: Int,
    val security: MailSecurity,
    val user: String,
    /** MSAL account id of an Outlook account; no secret. */
    val loginId: String? = null,
    /** What a POP3 fetch does with the mail on the server; old account data without it reads as the default. */
    val pop3Rule: Pop3Rule = Pop3Rule(),
    /** A Gmail account with an app password instead of the Google sign-in. */
    val appPassword: Boolean = false,
) {
    fun sameMailboxAs(other: ServerSettings) =
        kind == other.kind && host == other.host && user == other.user && loginId == other.loginId

    override fun toString() = "ServerSettings(redacted)"
}

data class MailAccount(
    val id: String,
    val server: ServerSettings,
    val address: String,
    val displayName: String = "",
    /** Null: the mirror picks one. */
    val color: Int? = null,
    val presetId: String = CUSTOM_PRESET,
    val smtp: SmtpSettings? = null,
    val mode: SyncMode = SyncMode.EVERY_15,
    val idle: IdleSupport = IdleSupport.UNKNOWN,
    val lastRunAt: Long? = null,
    val wifiOnly: Boolean = false,
) {
    val title: String get() = displayName.ifBlank { address.ifBlank { server.user } }

    fun schedule() = AccountSchedule(id, server.kind, mode, idle, lastRunAt, wifiOnly)

    override fun toString() = "MailAccount(redacted)"
}

/**
 * The accounts of the test app, without their secrets. Changes are made one after the other
 * and touch only their own fields, because fetches run while the user edits.
 */
class MailAccountStore(context: Context) : AccountStore {
    private val prefs = context.getSharedPreferences("proto-accounts", Context.MODE_PRIVATE)
    private var listReadable = true
    private var pendingReadable = true
    private val state = MutableStateFlow(read())

    /** IDs in the order of adding; set at the first reordering, null before. Kept up to date with the list. */
    private var addedOrder: List<String>? = readAdded()
    private val pending = MutableStateFlow(readPending())

    val accounts: StateFlow<List<MailAccount>> = state.asStateFlow()

    /**
     * IDs whose adding or deleting has begun but not ended, with the MSAL login if there is one. They are written
     * together with the account list, so that a stop never separates the two.
     */
    val unfinished: Map<String, String?> get() = pending.value

    /** False if the account list could not be read: then a missing account says nothing. */
    val readable: Boolean get() = listReadable

    fun find(id: String): MailAccount? = state.value.find { it.id == id }

    /** True if an account uses this Microsoft login. */
    fun usesLogin(loginId: String): Boolean = state.value.any { it.server.loginId == loginId }

    /**
     * Adds the account or changes its server. [address] and [presetId] null: a new account takes the user name
     * if it holds an @ (and the custom preset), an old one keeps what it has. Throws [IOException] if it cannot be written.
     */
    fun putServer(id: String, server: ServerSettings, address: String? = null, presetId: String? = null) = edit { accounts ->
        // The new server or login has neither run nor shown whether it knows IDLE.
        fun MailAccount.moved() =
            copy(
                server = server, address = address ?: this.address, presetId = presetId ?: this.presetId,
                idle = IdleSupport.UNKNOWN, lastRunAt = null,
            )
        if (accounts.any { it.id == id }) {
            accounts.map { if (it.id == id) it.moved() else it }
        } else {
            accounts + MailAccount(id, server, address ?: addressOf(server.user), presetId = presetId ?: CUSTOM_PRESET)
        }
    }

    /** Only the rule: unlike [putServer] it leaves the idle state and the last run alone. Throws [IOException] if it cannot be written. */
    fun setPop3Rule(id: String, rule: Pop3Rule) = edit { accounts ->
        accounts.map { if (it.id == id) it.copy(server = it.server.copy(pop3Rule = rule)) else it }
    }

    /** Only name and colour; null colour: the mirror picks one. Throws [IOException] if it cannot be written. */
    fun setLook(id: String, displayName: String, color: Int?) = edit { accounts ->
        accounts.map { if (it.id == id) it.copy(displayName = displayName, color = color) else it }
    }

    /** Only the outgoing server. Throws [IOException] if it cannot be written. */
    fun setSmtp(id: String, smtp: SmtpSettings?) = edit { accounts ->
        accounts.map { if (it.id == id) it.copy(smtp = smtp) else it }
    }

    /** Throws [IOException] if it cannot be written. */
    fun setWifiOnly(id: String, wifiOnly: Boolean) = edit { accounts ->
        accounts.map { if (it.id == id) it.copy(wifiOnly = wifiOnly) else it }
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

    /**
     * The accounts in the order of [ids]. IDs that are not in [ids] keep their place, unknown and double ones are skipped.
     * An unreadable list is left alone. Throws [IOException] if it cannot be written.
     */
    @Synchronized
    fun reorder(ids: List<String>) {
        if (!listReadable) return
        val current = state.value
        val known = current.map { it.id }.toSet()
        val shown = ids.filter { it in known }.distinct()
        val ordered = current.withShown(shown.map { id -> current.first { it.id == id } })
        if (ordered == current) return
        val base = addedOrder ?: current.map { it.id }
        if (!write(ordered, added = base)) throw IOException("accounts not written")
        addedOrder = base
        state.value = ordered
    }

    /** The accounts in the order they were added. Throws [IOException] if it cannot be written. */
    @Synchronized
    fun resetOrder() {
        val added = addedOrder ?: return
        if (!listReadable) return
        val current = state.value
        val ordered = current.sortedBy { account -> added.indexOf(account.id).let { if (it < 0) Int.MAX_VALUE else it } }
        if (ordered == current) return
        if (!write(ordered)) throw IOException("accounts not written")
        state.value = ordered
    }

    /** True if the order differs from the order of adding. */
    val ordered: Boolean
        get() {
            val added = addedOrder ?: return false
            val ids = state.value.map { it.id }
            return ids != added.filter { it in ids } + ids.filter { it !in added }
        }

    /** Throws [IOException] if it cannot be written. */
    fun remove(id: String) = edit { accounts -> accounts.filterNot { it.id == id } }

    /** Marks the adding of [id] as begun; the account is not in the list yet. Throws [IOException]. */
    @Synchronized
    fun beginAdd(id: String, loginId: String?) = commit(state.value, pending.value + (id to loginId))

    /** Adds the account and strikes its ID in one write. Throws [IOException]. */
    @Synchronized
    fun finishAdd(account: MailAccount) =
        commit(state.value.filterNot { it.id == account.id } + account, pending.value - account.id)

    /** Removes the account and marks its deleting as begun in one write. Throws [IOException]. */
    @Synchronized
    fun beginRemove(id: String) =
        commit(state.value.filterNot { it.id == id }, pending.value + (id to find(id)?.server?.loginId))

    /** The adding or deleting of [id] has ended. Throws [IOException]. */
    @Synchronized
    fun finished(id: String) {
        if (id in pending.value) commit(state.value, pending.value - id)
    }

    private fun commit(accounts: List<MailAccount>, open: Map<String, String?>) {
        if (!write(accounts, open)) throw IOException("accounts not written")
        state.value = accounts
        if (open != pending.value) pendingReadable = true
        pending.value = open
    }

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
    private fun write(accounts: List<MailAccount>, open: Map<String, String?> = pending.value, added: List<String>? = addedOrder): Boolean {
        val json = JSONArray(accounts.map { it.toJson() })
        val begun = JSONArray(open.map { (id, login) -> JSONObject().put("id", id).put("loginId", login) })
        val editor = prefs.edit().putString("accounts", json.toString())
        // Damaged markers stay as they are until a change of the markers has to replace them.
        if (pendingReadable || open != pending.value) editor.putString("unfinished", begun.toString())
        // New accounts come last in the order of adding, deleted ones leave it.
        val kept = added?.let { list ->
            val ids = accounts.map { it.id }
            list.filter { it in ids } + ids.filter { it !in list }
        }
        if (kept != null && accounts.isNotEmpty()) editor.putString("addedOrder", JSONArray(kept).toString())
        val done = editor.commit()
        if (done && kept != null && accounts.isNotEmpty()) addedOrder = kept
        return done
    }

    private fun readAdded(): List<String>? = try {
        prefs.getString("addedOrder", null)?.let { text ->
            val json = JSONArray(text)
            (0 until json.length()).map { json.getString(it) }
        }
    } catch (_: Exception) {
        null
    }

    private fun readPending(): Map<String, String?> = try {
        val json = JSONArray(prefs.getString("unfinished", null) ?: "[]")
        (0 until json.length()).associate {
            val entry = json.getJSONObject(it)
            entry.getString("id") to (if (entry.has("loginId")) entry.getString("loginId") else null)
        }
    } catch (e: JSONException) {
        Log.w(TAG, "Unfinished not readable: ${e.javaClass.simpleName}")
        pendingReadable = false
        emptyMap()
    }

    private fun read(): List<MailAccount> = try {
        val json = JSONArray(prefs.getString("accounts", null) ?: "[]")
        (0 until json.length()).mapNotNull { fromJson(json.getJSONObject(it)) }
    } catch (e: JSONException) {
        Log.w(TAG, "Accounts not readable: ${e.javaClass.simpleName}")
        listReadable = false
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
    .put("appPassword", server.appPassword.takeIf { it }) // false leaves it out
    .put("address", address)
    .put("displayName", displayName)
    .put("color", color) // null leaves it out
    .put("presetId", presetId)
    .put("smtpHost", smtp?.host)
    .put("smtpPort", smtp?.port)
    .put("smtpSecurity", smtp?.security?.name)
    .put("pop3Keep", server.pop3Rule.keep.name)
    .put("pop3Days", server.pop3Rule.days)
    .put("pop3WithLocal", server.pop3Rule.withLocal)
    .put("mode", mode.name)
    .put("idle", idle.name)
    .put("lastRunAt", lastRunAt) // null leaves it out
    .put("wifiOnly", wifiOnly)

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

/** The user name of data from before the address existed, if it can be one. */
private fun addressOf(user: String) = if ('@' in user) user else ""

private fun readSmtp(json: JSONObject): SmtpSettings? = try {
    if (!json.has("smtpHost")) {
        null
    } else {
        SmtpSettings(
            json.getString("smtpHost"), json.getInt("smtpPort"), MailSecurity.valueOf(json.getString("smtpSecurity")),
        )
    }
} catch (_: Exception) {
    null
}

/** The preset an account of the old data belongs to: by its server, the custom one if no provider matches. */
private fun presetOf(host: String) = ProviderPresets.byHost(host)

/** Null for a damaged account. */
private fun fromJson(json: JSONObject): MailAccount? = try {
    val stored = json.optString("presetId", "").takeIf { it in KNOWN_PRESETS }
    // Data without a (readable) preset gets it from the server; Microsoft sends through its own login, so no outgoing server.
    val guessed = if (stored == null) presetOf(json.getString("host")) else null
    MailAccount(
        id = json.getString("id"),
        server = ServerSettings(
            kind = AccountKind.valueOf(json.getString("kind")),
            host = json.getString("host"),
            port = json.getInt("port"),
            security = MailSecurity.valueOf(json.getString("security")),
            user = json.getString("user"),
            loginId = if (json.has("loginId")) json.getString("loginId") else null,
            pop3Rule = readRule(json),
            appPassword = json.optBoolean("appPassword", false),
        ),
        address = if (json.has("address")) json.getString("address") else addressOf(json.getString("user")),
        displayName = json.optString("displayName", ""),
        color = if (json.has("color")) json.getInt("color") else null,
        presetId = stored ?: guessed?.id ?: CUSTOM_PRESET,
        smtp = readSmtp(json) ?: guessed?.takeIf { it.id != "microsoft" }?.smtp?.let { SmtpSettings(it.host, it.port, it.security) },
        mode = SyncMode.valueOf(json.getString("mode")),
        idle = IdleSupport.valueOf(json.getString("idle")),
        lastRunAt = if (json.has("lastRunAt")) json.getLong("lastRunAt") else null,
        wifiOnly = json.optBoolean("wifiOnly", false),
    )
} catch (e: Exception) {
    Log.w(TAG, "Account not readable: ${e.javaClass.simpleName}")
    null
}
