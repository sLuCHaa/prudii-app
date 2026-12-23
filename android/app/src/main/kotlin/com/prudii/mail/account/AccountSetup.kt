package com.prudii.mail.account

import com.prudii.mail.accounts.AccountDraft
import com.prudii.mail.accounts.ServerDraft
import com.prudii.mail.accounts.ServerPart
import com.prudii.mail.accounts.SetupResult
import com.prudii.mail.accounts.SetupStep
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.CredentialsUnavailableException
import com.prudii.mail.data.MailSecurity
import com.prudii.mail.data.SmtpSettings
import com.prudii.mail.data.SyncMode
import com.prudii.mail.data.db.ACCOUNT_COLORS
import com.prudii.mail.mail.auth.MicrosoftAuth
import com.prudii.mail.mail.auth.MicrosoftLogin
import com.prudii.mail.mail.auth.TokenResult
import com.prudii.mail.mail.auth.TokenUse
import com.prudii.mail.mail.check.AccountCheck
import com.prudii.mail.mail.check.CheckResult
import com.prudii.mail.mail.check.MailboxCheck
import com.prudii.mail.mail.check.MailboxResult
import com.prudii.mail.mail.graph.OUTLOOK_IMAP_HOST
import com.prudii.mail.mail.imap.ImapAuth
import com.prudii.mail.mail.imap.ImapConfig
import com.prudii.mail.mail.net.ConnectionTrouble
import com.prudii.mail.mail.pop3.Pop3Config
import com.prudii.mail.mail.smtp.SmtpAuth
import com.prudii.mail.mail.smtp.SmtpConfig
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext

/** Failures that look the same when the network went away during the check. */
private val OFFLINE_LOOKALIKES = setOf(ConnectionTrouble.UNREACHABLE, ConnectionTrouble.HOST_NOT_FOUND)

/**
 * Adding an account without any screen: network? address known? incoming server, outgoing server, save, first fetch.
 * Until the save, nothing is written. From the save on, the work ends on [scope] even if the caller is cancelled.
 * Passwords, addresses, servers and replies never go into a log or a message.
 */
class AccountSetup(
    private val online: () -> Boolean,
    private val accounts: MailAccountStore,
    private val logins: AccountLogins,
    private val check: AccountCheck,
    private val mailbox: MailboxCheck,
    private val microsoft: MicrosoftAuth,
    private val scope: CoroutineScope,
    /** The account is saved: starts its first fetch. Called once per saved account. */
    private val saved: (String) -> Unit,
    /** Saves server and password; a change of the mailbox also resets what the old server left (the app wires that in). */
    private val savePassword: suspend (String, ServerSettings, String) -> SaveResult = logins::save,
    private val saveSignIn: suspend (String, ServerSettings) -> SaveResult = logins::saveSignIn,
    /** A new login or new servers are saved for an existing account: what waited for them may go on. */
    private val signedIn: suspend (String) -> Unit = {},
) {
    fun nextColor(): Int {
        val used = accounts.accounts.value.mapNotNull { it.color }.toSet()
        return ACCOUNT_COLORS.firstOrNull { it !in used } ?: ACCOUNT_COLORS[accounts.accounts.value.size % ACCOUNT_COLORS.size]
    }

    fun exists(id: String) = accounts.find(id) != null

    suspend fun add(draft: AccountDraft, password: String, smtpAnyway: Boolean, onStep: (SetupStep) -> Unit): SetupResult {
        onStep(SetupStep.FIND_SERVER)
        known(draft, draft.address)?.let { return it }
        if (!online()) return SetupResult.Offline
        onStep(SetupStep.SIGN_IN)
        val incoming = if (draft.kind == AccountKind.POP3) {
            check.incoming(
                Pop3Config(draft.incoming.host, draft.incoming.port, draft.incoming.security, draft.user, password),
            )
        } else {
            val auth = ImapAuth.Password(password)
            check.incoming(ImapConfig(draft.incoming.host, draft.incoming.port, draft.user, auth))
        }
        verdict(ServerPart.INCOMING, incoming)?.let { return it }
        draft.smtp?.let { smtp ->
            val config = smtpConfig(SmtpSettings(smtp.host, smtp.port, smtp.security), draft.user, SmtpAuth.Password(password))
            if (!smtpAnyway) verdict(ServerPart.OUTGOING, check.outgoing(config))?.let { return it }
        }
        return save(draft, password, onStep)
    }

    /** The token comes from the Google sign-in; the mailbox is checked with it before anything is saved. */
    suspend fun addGoogle(draft: AccountDraft, token: String, onStep: (SetupStep) -> Unit): SetupResult {
        onStep(SetupStep.FIND_SERVER)
        known(draft, draft.address)?.let { return it }
        if (!online()) return SetupResult.Offline
        onStep(SetupStep.SIGN_IN)
        when (val result = mailbox.gmail(draft.address, token)) {
            MailboxResult.Ok -> Unit
            MailboxResult.NoMailbox -> return SetupResult.NoMailbox
            is MailboxResult.Failed -> verdict(ServerPart.INCOMING, result.result)?.let { return it }
        }
        return save(draft.copy(appPassword = false), null, onStep)
    }

    /**
     * A login that is not used in the end is forgotten again, whatever the reason. Once the save has begun,
     * the login belongs to the save, which ends on [scope] even if the caller is cancelled.
     */
    suspend fun addMicrosoft(draft: AccountDraft, login: MicrosoftLogin, onStep: (SetupStep) -> Unit): SetupResult {
        var result: SetupResult? = null
        var saving = false
        try {
            result = microsoftFlow(draft, login) { step ->
                if (step == SetupStep.SAVE) saving = true
                onStep(step)
            }
        } finally {
            val keep = result == SetupResult.Done || (saving && result == null)
            if (!keep) withContext(NonCancellable) { logins.forgetLogin(login.loginId) }
        }
        return result
    }

    private suspend fun microsoftFlow(draft: AccountDraft, login: MicrosoftLogin, onStep: (SetupStep) -> Unit): SetupResult {
        onStep(SetupStep.FIND_SERVER)
        known(draft, draft.address, login.user)?.let { return it }
        if (!online()) return SetupResult.Offline
        onStep(SetupStep.SIGN_IN)
        val token = when (val asked = microsoft.token(login.loginId, TokenUse.GRAPH)) {
            is TokenResult.Ok -> asked.token
            TokenResult.NeedsLogin -> return SetupResult.Trouble(ServerPart.INCOMING, CheckResult.LoginRefused(null))
            TokenResult.Offline -> return SetupResult.Offline
        }
        when (val result = mailbox.outlook(token)) {
            MailboxResult.Ok -> Unit
            MailboxResult.NoMailbox -> return SetupResult.NoMailbox
            is MailboxResult.Failed -> verdict(ServerPart.INCOMING, result.result)?.let { return it }
        }
        val address = login.user.ifBlank { draft.address }
        val whole = draft.copy(
            kind = AccountKind.OUTLOOK, address = address, user = address, smtp = null, appPassword = false,
            loginId = login.loginId, incoming = ServerDraft(OUTLOOK_IMAP_HOST, 993, MailSecurity.TLS),
        )
        return save(whole, null, onStep)
    }

    /**
     * The account asks for a new login: one attempt with this password at the account's own server. Only on success is
     * anything saved (and the pause ended); an error leaves the account as it was.
     */
    suspend fun signInAgain(id: String, password: String): SetupResult {
        val server = accounts.find(id)?.server ?: return SetupResult.NotSaved
        if (!usesPassword(server)) return SetupResult.NotSaved
        if (!online()) return SetupResult.Offline
        verdict(ServerPart.INCOMING, checkIncoming(server, password))?.let { return it }
        return finish(id) { savePassword(id, server, password) }
    }

    suspend fun googleAgain(id: String, email: String, token: String): SetupResult {
        val server = accounts.find(id)?.server ?: return SetupResult.NotSaved
        if (server.kind != AccountKind.GMAIL || server.appPassword) return SetupResult.NotSaved
        if (!server.user.equals(email.trim(), ignoreCase = true)) return SetupResult.OtherAccount
        if (!online()) return SetupResult.Offline
        when (val result = mailbox.gmail(server.user, token)) {
            MailboxResult.Ok -> Unit
            MailboxResult.NoMailbox -> return SetupResult.NoMailbox
            is MailboxResult.Failed -> verdict(ServerPart.INCOMING, result.result)?.let { return it }
        }
        return finish(id) { saveSignIn(id, server) }
    }

    /** As [addMicrosoft]: a login that is not used in the end is forgotten again. */
    suspend fun microsoftAgain(id: String, login: MicrosoftLogin): SetupResult {
        var result: SetupResult? = null
        var saving = false
        try {
            result = microsoftAgainFlow(id, login) { saving = true }
        } finally {
            val keep = result == SetupResult.Done || (saving && result == null)
            if (!keep) withContext(NonCancellable) { logins.forgetLogin(login.loginId) }
        }
        return result
    }

    private suspend fun microsoftAgainFlow(id: String, login: MicrosoftLogin, onSave: () -> Unit): SetupResult {
        val server = accounts.find(id)?.server ?: return SetupResult.NotSaved
        if (server.kind != AccountKind.OUTLOOK) return SetupResult.NotSaved
        if (!server.user.equals(login.user.trim(), ignoreCase = true)) return SetupResult.OtherAccount
        if (!online()) return SetupResult.Offline
        val token = when (val asked = microsoft.token(login.loginId, TokenUse.GRAPH)) {
            is TokenResult.Ok -> asked.token
            TokenResult.NeedsLogin -> return SetupResult.Trouble(ServerPart.INCOMING, CheckResult.LoginRefused(null))
            TokenResult.Offline -> return SetupResult.Offline
        }
        when (val result = mailbox.outlook(token)) {
            MailboxResult.Ok -> Unit
            MailboxResult.NoMailbox -> return SetupResult.NoMailbox
            is MailboxResult.Failed -> verdict(ServerPart.INCOMING, result.result)?.let { return it }
        }
        onSave()
        return finish(id) { saveSignIn(id, server.copy(loginId = login.loginId)) }
    }

    /**
     * Servers of an account with a password. Check first, then save; an error leaves the old account unchanged. An
     * empty [password] keeps the stored one, but only while no host and no user changed. Only the outgoing server
     * changed: no new fetch.
     */
    suspend fun changeServers(
        id: String,
        user: String,
        incoming: ServerDraft,
        smtp: ServerDraft?,
        password: String,
        smtpAnyway: Boolean,
    ): SetupResult {
        val account = accounts.find(id) ?: return SetupResult.NotSaved
        val old = account.server
        if (!usesPassword(old)) return SetupResult.NotSaved
        val gmail = old.kind == AccountKind.GMAIL
        val server = old.copy(
            host = if (gmail) old.host else incoming.host.trim(),
            port = if (gmail) old.port else incoming.port,
            security = if (gmail) old.security else incoming.security,
            user = user.trim().ifEmpty { old.user },
        )
        val newSmtp = smtp?.let { SmtpSettings(it.host.trim(), it.port, it.security) }
        val incomingChanged = server != old
        val smtpChanged = newSmtp != account.smtp
        val hostChanged = !server.host.equals(old.host, ignoreCase = true) || server.user != old.user
        val smtpHostChanged = newSmtp != null && !newSmtp.host.equals(account.smtp?.host, ignoreCase = true)
        if (password.isEmpty() && (hostChanged || smtpHostChanged)) return SetupResult.PasswordNeeded
        val stored = try {
            logins.password(id)
        } catch (_: CredentialsUnavailableException) {
            return SetupResult.NotSaved
        }
        val used = password.ifEmpty { stored ?: return SetupResult.PasswordNeeded }
        val passwordChanged = password.isNotEmpty() && password != stored
        if (!incomingChanged && !smtpChanged && !passwordChanged) return SetupResult.Done
        if (!online()) return SetupResult.Offline
        val mailboxChanged = incomingChanged || passwordChanged
        if (mailboxChanged) verdict(ServerPart.INCOMING, checkIncoming(server, used))?.let { return it }
        if (newSmtp != null && !smtpAnyway && (smtpChanged || mailboxChanged)) {
            val config = smtpConfig(newSmtp, server.user, SmtpAuth.Password(used))
            verdict(ServerPart.OUTGOING, check.outgoing(config))?.let { return it }
        }
        return scope.async {
            try {
                if (smtpChanged) accounts.setSmtp(id, newSmtp)
            } catch (_: IOException) {
                return@async SetupResult.NotSaved
            }
            if (!mailboxChanged) {
                signedIn(id)
                return@async SetupResult.Done
            }
            when (savePassword(id, server, password)) {
                SaveResult.SAVED -> {
                    signedIn(id)
                    saved(id)
                    SetupResult.Done
                }
                else -> {
                    // Nothing of the new state stays behind.
                    try {
                        if (smtpChanged) accounts.setSmtp(id, account.smtp)
                    } catch (_: IOException) {
                    }
                    SetupResult.NotSaved
                }
            }
        }.await()
    }

    private fun usesPassword(server: ServerSettings) =
        server.kind == AccountKind.IMAP || server.kind == AccountKind.POP3 ||
            (server.kind == AccountKind.GMAIL && server.appPassword)

    private suspend fun checkIncoming(server: ServerSettings, password: String): CheckResult =
        if (server.kind == AccountKind.POP3) {
            check.incoming(Pop3Config(server.host, server.port, server.security, server.user, password))
        } else {
            val host = if (server.kind == AccountKind.GMAIL) GMAIL_HOST else server.host
            val port = if (server.kind == AccountKind.GMAIL) 993 else server.port
            check.incoming(ImapConfig(host, port, server.user, ImapAuth.Password(password)))
        }

    /** The save goes on if the caller is cancelled. */
    private suspend fun finish(id: String, save: suspend () -> SaveResult): SetupResult = scope.async {
        when (save()) {
            SaveResult.SAVED -> {
                signedIn(id)
                saved(id)
                SetupResult.Done
            }
            SaveResult.OTHER_ACCOUNT -> SetupResult.OtherAccount
            else -> SetupResult.NotSaved
        }
    }.await()

    /** The same address, or the same ID after a retry: nothing to do or nothing to try. */
    private fun known(draft: AccountDraft, vararg addresses: String): SetupResult? {
        if (accounts.find(draft.id) != null) return SetupResult.Done
        val wanted = addresses.map { it.trim().lowercase() }.filter { it.isNotEmpty() }
        val there = accounts.accounts.value.firstOrNull { account ->
            account.address.ifBlank { account.server.user }.trim().lowercase() in wanted
        }
        return there?.let { SetupResult.AlreadyThere(it.server.kind) }
    }

    /** Null: it worked. */
    private fun verdict(part: ServerPart, result: CheckResult): SetupResult? = when (result) {
        CheckResult.Ok -> null
        is CheckResult.LoginRefused -> SetupResult.Refused(part, result.reply)
        // The network may have gone while the check ran.
        is CheckResult.Failed ->
            if (result.trouble in OFFLINE_LOOKALIKES && !online()) SetupResult.Offline
            else SetupResult.Trouble(part, result)
        else -> SetupResult.Trouble(part, result)
    }

    /** Goes on if the caller is cancelled. */
    private suspend fun save(draft: AccountDraft, password: String?, onStep: (SetupStep) -> Unit): SetupResult {
        onStep(SetupStep.SAVE)
        val account = MailAccount(
            id = draft.id,
            server = ServerSettings(
                kind = draft.kind, host = draft.incoming.host, port = draft.incoming.port,
                security = draft.incoming.security, user = draft.user, loginId = draft.loginId,
                pop3Rule = draft.pop3Rule, appPassword = draft.appPassword,
            ),
            address = draft.address.trim(),
            displayName = draft.displayName.trim(),
            color = draft.color,
            presetId = draft.presetId,
            smtp = draft.smtp?.let { SmtpSettings(it.host, it.port, it.security) },
            // POP3 cannot be instant.
            mode = if (draft.kind == AccountKind.POP3) SyncMode.EVERY_5 else SyncMode.INSTANT,
        )
        return scope.async {
            when (logins.add(account, password)) {
                SaveResult.SAVED -> {
                    onStep(SetupStep.FETCH)
                    saved(account.id)
                    SetupResult.Done
                }
                else -> SetupResult.NotSaved
            }
        }.await()
    }
}
