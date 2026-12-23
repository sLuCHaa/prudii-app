package com.prudii.mail.account

import com.prudii.mail.accounts.AccountDraft
import com.prudii.mail.accounts.ServerDraft
import com.prudii.mail.accounts.ServerPart
import com.prudii.mail.accounts.SetupResult
import com.prudii.mail.accounts.SetupStep
import com.prudii.mail.data.AccountKind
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
            val config = SmtpConfig(smtp.host, smtp.port, smtp.security, draft.user, SmtpAuth.Password(password))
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
