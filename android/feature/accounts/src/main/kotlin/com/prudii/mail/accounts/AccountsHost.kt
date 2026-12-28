package com.prudii.mail.accounts

import android.app.Activity
import android.content.Intent
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.MailSecurity
import com.prudii.mail.data.SyncMode
import com.prudii.mail.mail.auth.GoogleGrant
import com.prudii.mail.mail.auth.MicrosoftLogin
import com.prudii.mail.mail.check.CheckResult
import com.prudii.mail.mail.check.ServerReply
import com.prudii.mail.mail.pop3.Pop3Rule
import com.prudii.mail.sync.SlowReason
import kotlinx.coroutines.flow.Flow

data class ServerDraft(val host: String, val port: Int, val security: MailSecurity) {
    override fun toString() = "ServerDraft(redacted)"
}

/** Everything the user entered, but no password. */
data class AccountDraft(
    /** Made once per setup, so that saving twice cannot make two accounts. */
    val id: String,
    val presetId: String,
    val kind: AccountKind,
    val address: String,
    val user: String,
    val displayName: String,
    val color: Int?,
    val incoming: ServerDraft,
    val smtp: ServerDraft?,
    val pop3Rule: Pop3Rule = Pop3Rule(),
    val appPassword: Boolean = false,
    val loginId: String? = null,
) {
    override fun toString() = "AccountDraft(redacted)"
}

enum class ServerPart { INCOMING, OUTGOING }

enum class SetupStep { FIND_SERVER, SIGN_IN, SAVE, FETCH }

sealed interface SetupResult {
    data object Done : SetupResult

    data object Offline : SetupResult

    data class Refused(val part: ServerPart, val reply: ServerReply?) : SetupResult

    data class Trouble(val part: ServerPart, val result: CheckResult) : SetupResult

    data class AlreadyThere(val kind: AccountKind) : SetupResult

    data object NoMailbox : SetupResult

    /** Signed in again with another mailbox. */
    data object OtherAccount : SetupResult

    data object NotSaved : SetupResult

    /** A server changed, so the password must be entered again: it goes only to the server it was entered for. */
    data object PasswordNeeded : SetupResult
}

/** What the account screen shows of one account. */
/** Whether new mails of an account are announced. The last two win over its own switch. */
enum class NotifyUi {
    ON,
    OFF,

    /** The one switch above all accounts is on "off". */
    ALL_OFF,

    /** Android does not let the app, or this account, announce anything. */
    BLOCKED,
}

data class AccountUi(
    val id: String,
    val title: String,
    val address: String,
    val kind: AccountKind,
    val presetId: String,
    val color: Int,
    val user: String,
    val incoming: ServerDraft,
    val smtp: ServerDraft?,
    val pop3Rule: Pop3Rule,
    val appPassword: Boolean,
    val mode: SyncMode,
    val minutesNow: Int?,
    val slower: SlowReason?,
    val needsLogin: Boolean,
    val loginSince: Long?,
    val fetching: Boolean,
    val failing: Boolean,
    /** A short code naming why the last fetch failed; no account or server data. Null: not known. */
    val failCause: String? = null,
    val wifiOnly: Boolean = false,
    /** When the last fetch ended; null: none yet. */
    val lastRunAt: Long? = null,
    val notify: NotifyUi = NotifyUi.ON,
) {
    override fun toString() = "AccountUi(redacted)"
}

data class DeviceUi(
    val online: Boolean,
    val notificationsAllowed: Boolean,
    val unrestricted: Boolean,
    val samsung: Boolean,
    val samsungDone: Boolean,
    val keepAlive: Boolean,
    val pause: LongRange?,
)

interface AccountsHost {
    val accounts: Flow<List<AccountUi>>
    val device: Flow<DeviceUi>

    /** [accounts] as they are now, so that a page has its content from the first frame; null: wait for the flow. */
    fun accountsNow(): List<AccountUi>? = null

    /** [device] as it is now, but it always counts as online; null: wait for the flow. */
    fun deviceNow(): DeviceUi? = null

    fun googleAvailable(): Boolean

    fun nextColor(): Int

    /** Checks, then saves, then starts the first fetch. [smtpAnyway]: a failing outgoing server does not stop it. */
    suspend fun add(draft: AccountDraft, password: String, smtpAnyway: Boolean, onStep: (SetupStep) -> Unit): SetupResult

    suspend fun addGoogle(draft: AccountDraft, token: String, onStep: (SetupStep) -> Unit): SetupResult

    suspend fun addMicrosoft(draft: AccountDraft, login: MicrosoftLogin, onStep: (SetupStep) -> Unit): SetupResult

    /** The account asks for a new login: one attempt with the password; only on success is anything saved. */
    suspend fun signInAgain(id: String, password: String): SetupResult

    suspend fun googleAgain(id: String, email: String, token: String): SetupResult

    suspend fun microsoftAgain(id: String, login: MicrosoftLogin): SetupResult

    /**
     * Checks, then saves. An empty [password] keeps the stored one; it is refused with [SetupResult.PasswordNeeded] if
     * a host or the user changed. Only the outgoing server changed: no new fetch.
     */
    suspend fun changeServers(
        id: String,
        user: String,
        incoming: ServerDraft,
        smtp: ServerDraft?,
        password: String,
        smtpAnyway: Boolean,
    ): SetupResult

    fun googleChooser(): Intent

    /** Throws [com.prudii.mail.mail.auth.GoogleAuthException]. */
    suspend fun googleAuthorize(email: String): GoogleGrant

    /** Throws [com.prudii.mail.mail.auth.GoogleAuthException]. */
    fun googleGrant(data: Intent?): GoogleGrant

    /** Throws [com.prudii.mail.mail.auth.MicrosoftAuthException]. */
    suspend fun microsoftSignIn(activity: Activity, loginHint: String?): MicrosoftLogin

    suspend fun exists(id: String): Boolean

    /** How often the account is fetched; saved at once. */
    fun setMode(id: String, mode: SyncMode)

    /** Only on Wi-Fi: on mobile data the account is not fetched by itself. */
    fun setWifiOnly(id: String, on: Boolean)

    /** Whether new mails of the account are announced; its running notes go when it is switched off. */
    fun setNotify(id: String, on: Boolean) {}

    fun setKeepAlive(on: Boolean)

    /** The user says Prudii is in Samsung's list; Prudii cannot check it. */
    fun samsungStepDone()

    /** Reads what the device allows again, after the user came back from the settings. */
    fun refreshDevice()

    /** Asks an Outlook account for the IMAP right; false if it was not given. */
    suspend fun askForImap(id: String, activity: Activity): Boolean

    /** Name and colour of the account; an empty name means the address. The mail list shows both at once. */
    fun setLook(id: String, displayName: String, color: Int)

    /** Only the rule for mails on the server of a POP3 account. */
    fun setPop3Rule(id: String, rule: Pop3Rule)

    /** Name for sending, signature and switches of the account. */
    suspend fun sender(id: String): SenderDraft = SenderDraft()

    /** The HTML signature of the account; null: none. */
    suspend fun signatureHtml(id: String): String? = null

    /** Keeps the HTML signature of the account; null removes it. */
    suspend fun setSignatureHtml(id: String, html: String?) {}

    /** Saves them; an empty name means only the address in From. */
    fun setSender(id: String, sender: SenderDraft) {}

    /** Fetches now, due or not. */
    fun fetch(id: String)

    /** Removes the account with everything of it on this device; a running fetch ends first. */
    fun remove(id: String)

    /** How many actions (moves, deletions, ...) of the account have not reached the server yet. */
    suspend fun waitingActions(id: String): Int

    /** How many mails in the outbox and drafts with content of the account go with it when it is removed. */
    suspend fun unsentMails(id: String): Int = 0
}
