package com.prudii.mail

import com.prudii.mail.mail.ActionResult
import com.prudii.mail.mail.RemoteActions
import com.prudii.mail.mail.RemoteMailRef

/** Answers every action with [answer] and counts them. */
class FakeRemote(private val answer: () -> ActionResult) : RemoteActions {
    var calls = 0
        private set

    private fun go(): ActionResult { calls++; return answer() }
    override suspend fun markRead(accountId: String, mail: RemoteMailRef, read: Boolean) = go()
    override suspend fun star(accountId: String, mail: RemoteMailRef, starred: Boolean) = go()
    override suspend fun move(accountId: String, mail: RemoteMailRef, targetPath: String) = go()
    override suspend fun delete(accountId: String, mail: RemoteMailRef) = go()
    override suspend fun emptyTrash(accountId: String, folderPath: String) = go()
}
