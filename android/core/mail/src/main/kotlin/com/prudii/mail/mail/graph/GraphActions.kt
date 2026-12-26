package com.prudii.mail.mail.graph

import com.prudii.mail.mail.ActionResult
import com.prudii.mail.mail.RemoteActions
import com.prudii.mail.mail.RemoteMailRef
import com.prudii.mail.mail.net.ConnectionTrouble
import com.prudii.mail.mail.net.reportTrouble
import kotlinx.coroutines.CancellationException

/**
 * The actions on an Outlook account. Ids are immutable: a mail keeps its id when it moves, so the id of the row finds
 * it wherever it is. [RemoteMailRef.folderPath] is the Graph folder id of the row. The caller holds the account lock.
 */
class GraphActions(
    private val calls: GraphCalls,
    private val clock: () -> Long,
    private val onTrouble: (ConnectionTrouble) -> Unit,
) : RemoteActions {
    override suspend fun markRead(accountId: String, mail: RemoteMailRef, read: Boolean) =
        answer { calls.call(accountId) { token -> setRead(token, mail.remoteId, read) }; ActionResult.Done }

    override suspend fun star(accountId: String, mail: RemoteMailRef, starred: Boolean) =
        answer { calls.call(accountId) { token -> setStarred(token, mail.remoteId, starred) }; ActionResult.Done }

    override suspend fun delete(accountId: String, mail: RemoteMailRef) =
        answer { calls.call(accountId) { token -> delete(token, mail.remoteId) }; ActionResult.Done }

    override suspend fun emptyTrash(accountId: String, folderPath: String) =
        answer { calls.call(accountId) { token -> emptyFolder(token, folderPath) }; ActionResult.Done }

    override suspend fun move(accountId: String, mail: RemoteMailRef, targetPath: String) = answer {
        if (mail.knownAttempts > 0 || mail.folderPath == targetPath) {
            // An earlier try may have got through without its answer, or the row is out of date: look where the mail is. Elsewhere, even in a
            // third folder (moved at the PC meanwhile), the action of the user wins.
            val place = calls.call(accountId) { token -> places(token, listOf(mail.remoteId)) }[mail.remoteId]
                ?: return@answer ActionResult.Gone
            if (place.folderId == targetPath) return@answer ActionResult.Moved(mail.remoteId)
        }
        ActionResult.Moved(calls.call(accountId) { token -> move(token, mail.remoteId, targetPath) })
    }

    /** Errors carry no server text; nothing of them is logged here. */
    private suspend fun answer(work: suspend () -> ActionResult): ActionResult = try {
        work()
    } catch (e: CancellationException) {
        throw e
    } catch (_: GraphLoginException) {
        ActionResult.NeedsLogin
    } catch (e: GraphBusyException) {
        ActionResult.Pause(clock() + (e.retryAfterSeconds ?: 60L).coerceIn(0L, 3600L) * 1000)
    } catch (_: GraphGoneException) {
        ActionResult.Gone
    } catch (_: GraphRefusedException) {
        ActionResult.Refused
    } catch (e: GraphUnavailableException) {
        reportTrouble(e.trouble)
        onTrouble(e.trouble)
        ActionResult.RetryLater
    } catch (_: DeltaExpiredException) {
        ActionResult.RetryLater
    }
}
