package com.prudii.mail.mail.graph

import com.prudii.mail.mail.auth.TokenProvider
import com.prudii.mail.mail.auth.TokenResult
import com.prudii.mail.mail.auth.TokenUse
import com.prudii.mail.mail.net.ConnectionTrouble

/**
 * Token handling for syncer and actions: one renewal after 401, then [GraphLoginException]. The caller holds the
 * account lock.
 */
class GraphCalls(private val tokens: TokenProvider, val client: GraphMailClient) {
    suspend fun <T> call(accountId: String, work: suspend GraphMailClient.(token: String) -> T): T {
        var renewed = false
        var token = token(accountId)
        while (true) {
            try {
                return client.work(token)
            } catch (e: GraphLoginException) {
                if (renewed) throw e
                renewed = true
                tokens.refused(accountId, TokenUse.GRAPH)
                token = token(accountId)
            }
        }
    }

    private suspend fun token(accountId: String): String = when (val r = tokens.token(accountId, TokenUse.GRAPH)) {
        is TokenResult.Ok -> r.token
        TokenResult.NeedsLogin -> throw GraphLoginException()
        TokenResult.Offline -> throw GraphUnavailableException(ConnectionTrouble.UNREACHABLE)
    }
}
