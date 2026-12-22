package com.prudii.mail.proto

import com.prudii.mail.data.CredentialStore
import com.prudii.mail.data.CredentialsNotSavedException
import com.prudii.mail.data.CredentialsUnavailableException
import com.prudii.mail.mail.imap.ImapAuth
import com.prudii.mail.mail.imap.ImapConfig
import com.prudii.mail.mail.imap.ImapStateStore
import com.prudii.mail.mail.pop3.Pop3Config
import com.prudii.mail.mail.pop3.Pop3StateStore
import com.prudii.mail.sync.SyncPauseStore
import java.io.IOException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

enum class SaveResult { SAVED, PASSWORD_NEEDED, FAILED }

/**
 * Keeps server, secret, pauses and probe state of an account in step. The lock makes sure
 * that no connection ever combines an old password with a new server or the other way round.
 */
class AccountLogins(
    private val accounts: ProtoAccountStore,
    private val secrets: CredentialStore,
    private val pauses: SyncPauseStore,
    private val imapStates: ImapStateStore,
    private val pop3States: Pop3StateStore,
) {
    private val lock = Mutex()

    /**
     * Null without an account or a usable password. Throws [CredentialsUnavailableException]
     * if the password may be readable later.
     */
    suspend fun imap(accountId: String): ImapConfig? = login(accountId) { server, password ->
        ImapConfig(server.host, server.port, server.user, ImapAuth.Password(password))
    }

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

    suspend fun delete(id: String) = lock.withLock {
        secrets.delete(id)
        accounts.remove(id)
        pauses.loginChanged(id)
        forgetState(id)
    }

    suspend fun forgetState(id: String) {
        imapStates.forget(id)
        pop3States.forget(id)
    }
}
