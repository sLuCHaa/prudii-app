package com.prudii.mail.mail.imap

import com.prudii.mail.mail.net.ConnectionTrouble
import com.prudii.mail.mail.net.forFetch
import com.prudii.mail.mail.net.trouble
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Keeps one session in IDLE and turns its end into a final event. */
internal class IdleConnection(
    private val session: ImapSession,
    private val timeouts: ImapTimeouts,
    private val elapsedMillis: () -> Long,
    private val emit: (IdleEvent) -> Unit,
) {
    private val onNewMail = { isNew: Boolean -> emit(if (isNew) IdleEvent.Changed else IdleEvent.Unchanged) }

    /** Returns the final event; [emit] gets the others. */
    suspend fun run(config: ImapConfig, refreshMillis: () -> Long, renew: Flow<Unit>): IdleEvent {
        var readyAt: Long? = null
        try {
            session.open(config)
            if (!session.canIdle()) return IdleEvent.NotSupported
            session.examineInbox()
            while (true) {
                if (!session.startIdle(onNewMail)) {
                    // A BAD after IDLE has worked once is a hiccup, not a missing feature.
                    return readyAt?.let { IdleEvent.Lost(elapsedMillis() - it, ConnectionTrouble.SERVER) }
                        ?: IdleEvent.NotSupported
                }
                if (readyAt == null) readyAt = elapsedMillis()
                emit(IdleEvent.Ready)
                idleUntilRenewal(refreshMillis(), renew)
            }
        } catch (_: ImapLoginException) {
            return IdleEvent.NeedsLogin
        } catch (e: Exception) {
            // A cancellation from inside, such as a timeout of the token request, is a failure.
            currentCoroutineContext().ensureActive()
            return IdleEvent.Lost(
                readyAt?.let { elapsedMillis() - it } ?: 0,
                ((e as? ImapUnavailableException)?.trouble ?: e.trouble()).forFetch(),
            )
        } finally {
            session.close()
        }
    }

    private suspend fun idleUntilRenewal(refreshMillis: Long, renew: Flow<Unit>) = coroutineScope {
        val renewal = async {
            withTimeoutOrNull(refreshMillis) { renew.firstOrNull() ?: awaitCancellation() }
        }
        val guard = launch {
            renewal.await()
            // Cancelling this short write would close a healthy connection.
            withContext(NonCancellable) { session.requestIdleEnd() }
            // The blocked read has the long timeout, so a dead connection is noticed here.
            delay(timeouts.readMillis.toLong())
            session.close()
        }
        session.awaitIdleEnd(refreshMillis + timeouts.idleSlackMillis, onNewMail)
        // Starting over at once could become an endless loop.
        if (!renewal.isCompleted) throw ImapUnavailableException("server ended IDLE")
        guard.cancel()
    }
}
