package com.prudii.mail.account

import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.CredentialStore
import com.prudii.mail.data.CredentialsNotSavedException
import com.prudii.mail.data.CredentialsUnavailableException
import com.prudii.mail.mail.auth.MicrosoftAuth
import com.prudii.mail.mail.auth.MicrosoftAuthException
import com.prudii.mail.mail.auth.TokenProvider
import com.prudii.mail.mail.auth.TokenUse
import com.prudii.mail.mail.auth.imapAuth
import com.prudii.mail.mail.graph.BellState
import com.prudii.mail.mail.graph.GraphStateStore
import com.prudii.mail.mail.graph.OUTLOOK_IMAP_HOST
import com.prudii.mail.mail.imap.ImapAuth
import com.prudii.mail.mail.imap.ImapConfig
import com.prudii.mail.mail.pop3.Pop3Config
import com.prudii.mail.mail.pop3.Pop3Rule
import com.prudii.mail.mail.pop3.Pop3StateStore
import com.prudii.mail.mail.auth.TokenResult
import com.prudii.mail.mail.imap.ImapLoginException
import com.prudii.mail.mail.imap.ImapUnavailableException
import com.prudii.mail.mail.net.ConnectionTrouble
import com.prudii.mail.mail.smtp.SmtpAuth
import com.prudii.mail.mail.smtp.SmtpConfig
import com.prudii.mail.data.SmtpSettings
import com.prudii.mail.sync.SyncPauseStore
import java.io.IOException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

enum class SaveResult {
    SAVED,
    PASSWORD_NEEDED,
    FAILED,

    /** A sign-in for an existing account came back with another mailbox. Nothing changed. */
    OTHER_ACCOUNT,
}

internal const val GMAIL_HOST = "imap.gmail.com"

/** The one place that builds the outgoing login: the check in the setup and the sender use it. */
internal fun smtpConfig(settings: SmtpSettings, user: String, auth: SmtpAuth) =
    SmtpConfig(settings.host, settings.port, settings.security, user, auth)

/**
 * Keeps server, secret, pauses and probe state of an account in step. The lock makes sure
 * that no connection ever combines an old password with a new server or the other way round.
 */
class AccountLogins(
    private val accounts: MailAccountStore,
    private val secrets: CredentialStore,
    private val pauses: SyncPauseStore,
    private val pop3States: Pop3StateStore,
    private val graphStates: GraphStateStore,
    private val bell: BellState,
    private val tokens: TokenProvider,
    private val microsoft: MicrosoftAuth,
) {
    private val lock = Mutex()

    /** Called after each step of adding and deleting; tests stop the work here, as a killed process would. */
    internal var stepDone: (String) -> Unit = {}

    /**
     * Null without an account or a usable password. Throws [CredentialsUnavailableException]
     * if the password may be readable later.
     */
    suspend fun imap(accountId: String): ImapConfig? = lock.withLock {
        val server = accounts.find(accountId)?.server ?: return null
        when (server.kind) {
            // An app password is a password like any other.
            AccountKind.GMAIL -> if (server.appPassword) {
                ImapConfig(GMAIL_HOST, 993, server.user, ImapAuth.Password(secrets.load(accountId) ?: return null))
            } else {
                // Tokens come from the sign-in; there is no password.
                ImapConfig(GMAIL_HOST, 993, server.user, tokens.imapAuth(accountId, TokenUse.GMAIL_IMAP))
            }
            AccountKind.OUTLOOK ->
                ImapConfig(OUTLOOK_IMAP_HOST, 993, server.user, tokens.imapAuth(accountId, TokenUse.OUTLOOK_IMAP))
            else -> ImapConfig(
                server.host, server.port, server.user,
                ImapAuth.Password(secrets.load(accountId) ?: return null),
            )
        }
    }

    /**
     * The outgoing login. Null without an account, without outgoing settings, without a usable password, and for Outlook,
     * which sends through Graph. Throws [ImapLoginException] or [ImapUnavailableException] if the Google token cannot be had;
     * the sender turns them into "login needed" and "later". Throws [CredentialsUnavailableException] like [imap].
     */
    suspend fun smtp(accountId: String): SmtpConfig? = lock.withLock {
        val account = accounts.find(accountId) ?: return null
        val server = account.server
        val settings = account.smtp ?: return null
        when (server.kind) {
            AccountKind.OUTLOOK -> null
            AccountKind.GMAIL -> if (server.appPassword) {
                smtpConfig(settings, server.user, SmtpAuth.Password(secrets.load(accountId) ?: return null))
            } else {
                val token = when (val result = tokens.token(accountId, TokenUse.GMAIL_IMAP)) {
                    is TokenResult.Ok -> result.token
                    TokenResult.NeedsLogin -> throw ImapLoginException()
                    TokenResult.Offline -> throw ImapUnavailableException("no token", ConnectionTrouble.UNREACHABLE)
                }
                smtpConfig(settings, server.user, SmtpAuth.OAuth(token))
            }
            else -> smtpConfig(settings, server.user, SmtpAuth.Password(secrets.load(accountId) ?: return null))
        }
    }

    /** The server rejected the token of the last [smtp]: the next one must be fresh. */
    suspend fun smtpRefused(accountId: String) {
        val kind = accounts.find(accountId)?.server?.kind
        if (kind == AccountKind.GMAIL) tokens.refused(accountId, TokenUse.GMAIL_IMAP)
    }

    /** The stored password, only to compare it with an entry; null if there is none. Throws [CredentialsUnavailableException]. */
    suspend fun password(accountId: String): String? = lock.withLock { secrets.load(accountId) }

    /** See [imap]. */
    suspend fun pop3(accountId: String): Pop3Config? = login(accountId) { server, password ->
        Pop3Config(server.host, server.port, server.security, server.user, password)
    }

    private suspend fun <T> login(id: String, config: (ServerSettings, String) -> T): T? =
        lock.withLock {
            val account = accounts.find(id) ?: return null
            config(account.server, secrets.load(id) ?: return null)
        }

    /**
     * An empty [password] keeps the stored one, but only for the same mailbox: it must never
     * be sent to a server or for a user it was not entered for.
     */
    suspend fun save(id: String, server: ServerSettings, password: String): SaveResult =
        lock.withLock {
            val old = accounts.find(id)
            val sameMailbox = old != null && old.server.sameMailboxAs(server)
            // The Keystore's part comes first: if it fails, nothing has changed.
            val secret = try {
                if (password.isEmpty() && (!sameMailbox || secrets.load(id) == null)) {
                    return SaveResult.PASSWORD_NEEDED
                }
                if (password.isEmpty()) null else secrets.encrypt(id, password)
            } catch (_: CredentialsUnavailableException) {
                return SaveResult.FAILED
            } catch (_: CredentialsNotSavedException) {
                return SaveResult.FAILED
            }
            // Before the change: late results of the old login no longer count from here on.
            pauses.loginChanged(id)
            try {
                // In this order, a crash in between leaves an account without a password.
                if (!sameMailbox) secrets.delete(id)
                accounts.putServer(id, server)
                if (!sameMailbox) forgetState(id)
                if (secret != null) secrets.save(secret)
            } catch (_: CredentialsNotSavedException) {
                // Nothing of an account the user was told is not saved.
                if (old == null) accounts.remove(id)
                return SaveResult.FAILED
            } catch (_: IOException) {
                return SaveResult.FAILED
            }
            SaveResult.SAVED
        }

    /**
     * Adds a new account; [password] is null for a sign-in with Google or Microsoft. The ID is marked first, so that a
     * stop leaves either a whole account or an ID that the next start cleans up. An account that exists already is
     * left as it is.
     */
    suspend fun add(account: MailAccount, password: String?): SaveResult = lock.withLock {
        val id = account.id
        if (accounts.find(id) != null) return SaveResult.SAVED
        val loginId = account.server.loginId
        try {
            // The Keystore's part comes first: if it fails, nothing has changed.
            val secret = password?.let { secrets.encrypt(id, it) }
            accounts.beginAdd(id, loginId)
            stepDone("marked")
            if (secret != null) secrets.save(secret)
            stepDone("password")
            accounts.finishAdd(account)
            stepDone("written")
        } catch (_: CredentialsUnavailableException) {
            return undoAdd(id, loginId)
        } catch (_: CredentialsNotSavedException) {
            return undoAdd(id, loginId)
        } catch (_: IOException) {
            return undoAdd(id, loginId)
        }
        SaveResult.SAVED
    }

    private suspend fun undoAdd(id: String, loginId: String?): SaveResult {
        try {
            if (id in accounts.unfinished) {
                secrets.delete(id)
                accounts.finished(id)
            }
        } catch (_: Exception) {
            // The ID stays marked: the next start cleans up.
        }
        loginId?.let { release(it) }
        return SaveResult.FAILED
    }

    /** Only the POP3 rule changed: no new login, so nothing of the old one is given up. */
    suspend fun saveRule(id: String, rule: Pop3Rule): SaveResult = lock.withLock {
        try {
            accounts.setPop3Rule(id, rule)
            SaveResult.SAVED
        } catch (_: IOException) {
            SaveResult.FAILED
        }
    }

    /**
     * Saves an account that signed in with Google or Microsoft. For an existing account the
     * mailbox must be the same (upper and lower case do not count), or nothing changes.
     */
    suspend fun saveSignIn(id: String, server: ServerSettings): SaveResult = lock.withLock {
        val old = accounts.find(id)
        val wanted = if (old == null) {
            server
        } else {
            if (old.server.kind != server.kind || !old.server.user.equals(server.user, ignoreCase = true)) {
                // MSAL keeps the login of the account the user picked by mistake.
                server.loginId?.let { release(it) }
                return SaveResult.OTHER_ACCOUNT
            }
            server.copy(user = old.server.user)
        }
        val sameMailbox = old != null && old.server.sameMailboxAs(wanted)
        pauses.loginChanged(id)
        try {
            accounts.putServer(id, wanted)
            // The old app password is of no use for a sign-in: it must not stay behind (but not before the write).
            if (old != null && old.server.appPassword && !wanted.appPassword) secrets.delete(id)
            if (!sameMailbox) forgetState(id)
        } catch (_: IOException) {
            server.loginId?.let { release(it) }
            return SaveResult.FAILED
        }
        val oldLogin = old?.server?.loginId
        if (oldLogin != null && oldLogin != wanted.loginId) release(oldLogin)
        SaveResult.SAVED
    }

    /**
     * Removes the account and marks its ID in one write, then drops the secrets and states. Files and rows are the
     * caller's; it ends with [finished]. A stop in between is finished at the next start.
     */
    suspend fun delete(id: String) = lock.withLock {
        accounts.beginRemove(id)
        stepDone("removed")
        dropSecrets(id, accounts.unfinished[id])
    }

    /** What belongs to an account that is gone: password, login, pauses and probe state. */
    suspend fun dropSecrets(id: String, loginId: String?) {
        secrets.delete(id)
        stepDone("password")
        pauses.loginChanged(id)
        forgetState(id)
        if (loginId != null) release(loginId)
        stepDone("state")
    }

    /** The adding or deleting of the account has ended. */
    suspend fun finished(id: String) = lock.withLock { accounts.finished(id) }

    /** For a login that was signed in but not used (another account, or a failed ask). */
    suspend fun forgetLogin(loginId: String) = lock.withLock { release(loginId) }

    /** MSAL keeps one login for all accounts that use it, so it goes with the last one. */
    private suspend fun release(loginId: String) {
        if (accounts.usesLogin(loginId)) return
        try {
            microsoft.remove(loginId)
        } catch (_: MicrosoftAuthException) {
            // Only a leftover in MSAL's own store; the app no longer knows the login.
        }
    }

    suspend fun forgetState(id: String) {
        pop3States.forget(id)
        graphStates.forget(id)
        bell.forget(id)
    }
}
