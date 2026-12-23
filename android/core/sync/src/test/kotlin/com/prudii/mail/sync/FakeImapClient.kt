package com.prudii.mail.sync

import com.prudii.mail.mail.imap.FolderState
import com.prudii.mail.mail.imap.IdleEvent
import com.prudii.mail.mail.imap.ImapAuth
import com.prudii.mail.mail.imap.ImapClient
import com.prudii.mail.mail.imap.ImapConfig
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch

/** Uses the account id as user name, so that tests can tell the connections apart. */
internal fun fakeConfig(accountId: String) =
    ImapConfig("localhost", 993, accountId, ImapAuth.Password("secret"))

/** Every connection only does what the test tells it to. */
internal class FakeImapClient : ImapClient {
    class Connection(val account: String, val refreshMillis: () -> Long) {
        val events = Channel<IdleEvent>(Channel.UNLIMITED)
        var open = true
        var renewals = 0

        fun send(event: IdleEvent) {
            events.trySend(event)
        }
    }

    val connections = mutableListOf<Connection>()
    val accounts get() = connections.map { it.account }
    val open get() = connections.filter { it.open }.map { it.account }

    var inboxStateCalls = 0

    override suspend fun inboxState(config: ImapConfig): FolderState {
        inboxStateCalls++
        awaitCancellation()
    }

    override fun idle(
        config: ImapConfig,
        refreshMillis: () -> Long,
        renew: Flow<Unit>,
    ): Flow<IdleEvent> = flow {
        val connection = Connection(config.user, refreshMillis)
        connections += connection
        try {
            coroutineScope {
                val renewals = launch { renew.collect { connection.renewals++ } }
                for (event in connection.events) {
                    emit(event)
                    if (event !is IdleEvent.Ready && event !is IdleEvent.Changed) break
                }
                renewals.cancel()
            }
        } finally {
            connection.open = false
        }
    }
}
