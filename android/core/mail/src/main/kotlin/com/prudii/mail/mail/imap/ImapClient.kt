package com.prudii.mail.mail.imap

import android.os.SystemClock
import com.prudii.mail.mail.check.ServerReply
import com.prudii.mail.mail.net.ConnectionTrouble
import com.prudii.mail.mail.net.trouble
import java.io.IOException
import javax.net.ssl.SSLSocketFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.emptyFlow

/** Always implicit TLS with a checked certificate and host name. */
data class ImapConfig(val host: String, val port: Int, val user: String, val auth: ImapAuth) {
    override fun toString() = "ImapConfig(redacted)"
}

sealed interface ImapAuth {
    data class Password(val value: String) : ImapAuth {
        override fun toString() = "Password(redacted)"
    }

    /**
     * [token] is asked before every connection. It may throw [ImapLoginException] if the user
     * has to sign in again; every other exception counts as a temporary failure. If the server
     * refuses a token that [token] delivered, [onRefused] runs and the login is tried once more.
     */
    data class OAuth(
        val accountId: String,
        val onRefused: suspend () -> Unit = {},
        val token: suspend () -> String,
    ) : ImapAuth {
        override fun toString() = "OAuth(redacted)"
    }
}

/** Finds the server settings of an account; null if it has none for IMAP. */
fun interface ImapConfigLookup {
    suspend fun config(accountId: String): ImapConfig?
}

/** [highestModSeq]: the change number (CONDSTORE) of the folder; null if the server does not keep one for it. */
data class FolderState(val uidValidity: Long, val uidNext: Long, val messages: Int, val highestModSeq: Long? = null)

/** Messages never contain server replies, because those may hold addresses. */
sealed class ImapException(message: String) : IOException(message)

/** The server refused the login itself. Trying again with the same login is pointless. */
class ImapLoginException(val reply: ServerReply? = null) : ImapException("login refused")

/** Network, certificate or server trouble, including a temporarily refused login. */
class ImapUnavailableException(
    reason: String,
    val trouble: ConnectionTrouble = ConnectionTrouble.SERVER,
) : ImapException(reason)

/**
 * The server answered a command with NO or BAD. [temporary] is true for answers that pass by
 * themselves (busy, unavailable). Used for actions only; it never holds the reply.
 */
class ImapRefusedException(val temporary: Boolean) : ImapException("refused")

interface ImapClient {
    /** Throws [ImapException]. */
    suspend fun inboxState(config: ImapConfig): FolderState

    /**
     * One connection waiting for new mail. Ends by itself after [IdleEvent.NotSupported],
     * [IdleEvent.NeedsLogin] or [IdleEvent.Lost]. IDLE is renewed on the same connection
     * after [refreshMillis] and on every [renew]. That signal is for a wake-up alarm, because
     * the timer in here stands still while the device sleeps.
     */
    fun idle(
        config: ImapConfig,
        refreshMillis: () -> Long,
        renew: Flow<Unit> = emptyFlow(),
    ): Flow<IdleEvent>

    /**
     * One connection for [work]. A rejected token is renewed once, before [work] starts. Failures
     * of the connection are [ImapException]s; whatever [work] throws itself passes through.
     * The connection ends with [work], or at once when the caller is cancelled.
     */
    suspend fun <T> mailbox(config: ImapConfig, work: suspend ImapMailbox.() -> T): T =
        throw UnsupportedOperationException("mailbox")
}

sealed interface IdleEvent {
    /**
     * The server accepted IDLE, for the first time or after a renewal. Mails that came before
     * the first Ready of a connection are not reported: fetch once then.
     */
    data object Ready : IdleEvent

    data object Changed : IdleEvent

    /** The server reported a message count that is not higher than the known one. For the log only. */
    data object Unchanged : IdleEvent
    data object NotSupported : IdleEvent
    data object NeedsLogin : IdleEvent

    /** [afterMillis] is the time since the first [Ready], 0 if there was none. */
    data class Lost(
        val afterMillis: Long,
        val trouble: ConnectionTrouble = ConnectionTrouble.SERVER,
    ) : IdleEvent
}

internal data class ImapTimeouts(
    val connectMillis: Int = 20_000,
    val readMillis: Int = 30_000,
    val idleSlackMillis: Int = 60_000,
)

class AngusImapClient internal constructor(
    /** Tests pass a factory that trusts their own certificate. */
    private val tls: SSLSocketFactory,
    private val timeouts: ImapTimeouts = ImapTimeouts(),
    private val elapsedMillis: () -> Long = SystemClock::elapsedRealtime,
) : ImapClient {
    constructor() : this(SSLSocketFactory.getDefault() as SSLSocketFactory)

    /** One login with the config of [Attempt], and a second one if a fresh token may help. */
    private class Attempt(config: ImapConfig) {
        private var tokenGiven = false
        val config = when (val auth = config.auth) {
            is ImapAuth.OAuth -> config.copy(
                auth = auth.copy(token = { auth.token().also { tokenGiven = true } }),
            )
            else -> config
        }

        /** True if the server refused a token we delivered, and the provider now knows it. */
        suspend fun refusedToken(): Boolean {
            val auth = config.auth as? ImapAuth.OAuth ?: return false
            if (!tokenGiven) return false
            try {
                auth.onRefused()
            } catch (e: ImapException) {
                throw e
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                throw ImapUnavailableException(e.javaClass.simpleName, e.trouble())
            }
            return true
        }
    }

    override suspend fun inboxState(config: ImapConfig): FolderState {
        val first = Attempt(config)
        return try {
            inboxStateOnce(first.config)
        } catch (e: ImapLoginException) {
            if (!first.refusedToken()) throw e
            inboxStateOnce(Attempt(config).config)
        }
    }

    private suspend fun inboxStateOnce(config: ImapConfig): FolderState {
        val session = ImapSession(tls, timeouts)
        try {
            session.open(config)
            return session.inboxState().also { session.logout() }
        } catch (e: ImapException) {
            throw e
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            throw ImapUnavailableException(e.javaClass.simpleName, e.trouble())
        } finally {
            session.close()
        }
    }

    override suspend fun <T> mailbox(config: ImapConfig, work: suspend ImapMailbox.() -> T): T {
        val session = openSession(config)
        try {
            val result = SessionMailbox(session).work()
            try {
                session.logout()
            } catch (_: IOException) {
                // the work is done
            }
            return result
        } finally {
            session.close()
        }
    }

    /** A logged-in session; a refused token is renewed once. */
    private suspend fun openSession(config: ImapConfig): ImapSession {
        val first = Attempt(config)
        try {
            return openOnce(first.config)
        } catch (e: ImapLoginException) {
            if (!first.refusedToken()) throw e
        }
        return openOnce(Attempt(config).config)
    }

    private suspend fun openOnce(config: ImapConfig): ImapSession {
        val session = ImapSession(tls, timeouts)
        var opened = false
        try {
            session.open(config)
            opened = true
            return session
        } catch (e: ImapException) {
            throw e
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            throw ImapUnavailableException(e.javaClass.simpleName, e.trouble())
        } finally {
            if (!opened) session.close()
        }
    }

    override fun idle(
        config: ImapConfig,
        refreshMillis: () -> Long,
        renew: Flow<Unit>,
    ): Flow<IdleEvent> = channelFlow {
        fun once(config: ImapConfig) =
            IdleConnection(ImapSession(tls, timeouts), timeouts, elapsedMillis) { trySend(it) }
        val first = Attempt(config)
        var end = once(first.config).run(first.config, refreshMillis, renew)
        if (end == IdleEvent.NeedsLogin) {
            val renewed = try {
                first.refusedToken()
            } catch (_: ImapLoginException) {
                false
            } catch (e: ImapUnavailableException) {
                end = IdleEvent.Lost(0, e.trouble)
                false
            }
            if (renewed) {
                val second = Attempt(config).config
                end = once(second).run(second, refreshMillis, renew)
            }
        }
        send(end)
    }.buffer(Channel.UNLIMITED) // a slow collector must not block the reading thread
}
