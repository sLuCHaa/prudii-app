package com.prudii.mail.mail.graph

import android.util.Log
import com.prudii.mail.data.MailSyncer
import com.prudii.mail.data.SyncResult
import com.prudii.mail.mail.auth.TokenProvider
import com.prudii.mail.mail.auth.TokenResult
import com.prudii.mail.mail.auth.TokenUse
import com.prudii.mail.mail.net.ConnectionTrouble

/** Counts new inbox mails of an Outlook account over Graph delta, asking for ids only. */
class OutlookProbe(
    private val tokens: TokenProvider,
    private val graph: GraphClient,
    private val states: GraphStateStore,
    private val clock: () -> Long,
    private val onTrouble: (ConnectionTrouble) -> Unit = {},
) : MailSyncer {
    override suspend fun sync(accountId: String): SyncResult {
        var next = states.load(accountId)
        var baseline = next == null
        var renewed = false
        var restarted = false
        val seen = LinkedHashSet<String>()
        var token = when (val r = tokens.token(accountId, TokenUse.GRAPH)) {
            is TokenResult.Ok -> r.token
            else -> return noToken(r)
        }
        while (true) {
            val page = try {
                graph.inboxDelta(token, next)
            } catch (_: GraphLoginException) {
                if (renewed) return SyncResult.NeedsLogin
                renewed = true
                tokens.refused(accountId, TokenUse.GRAPH)
                token = when (val r = tokens.token(accountId, TokenUse.GRAPH)) {
                    is TokenResult.Ok -> r.token
                    else -> return noToken(r)
                }
                continue
            } catch (_: DeltaExpiredException) {
                if (restarted) return SyncResult.Failed
                restarted = true
                states.forget(accountId)
                next = null
                baseline = true
                seen.clear()
                continue
            } catch (e: GraphBusyException) {
                val seconds = (e.retryAfterSeconds ?: 60L).coerceIn(0L, 3600L)
                return SyncResult.RetryLater(clock() + seconds * 1000)
            } catch (e: GraphUnavailableException) {
                Log.w("PrudiiMail", "Graph failed: ${e.trouble}")
                onTrouble(e.trouble)
                return SyncResult.Failed
            }
            seen += page.changedIds
            val following = page.nextLink
            if (following != null) {
                next = following
                continue
            }
            val delta = page.deltaLink ?: return SyncResult.Failed
            states.save(accountId, delta)
            return SyncResult.Ok(if (baseline) 0 else seen.size)
        }
    }

    private fun noToken(result: TokenResult): SyncResult = when (result) {
        TokenResult.NeedsLogin -> SyncResult.NeedsLogin
        else -> {
            onTrouble(ConnectionTrouble.UNREACHABLE)
            SyncResult.Failed
        }
    }
}
