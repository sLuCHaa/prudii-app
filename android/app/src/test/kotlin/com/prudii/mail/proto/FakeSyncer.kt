package com.prudii.mail.proto

import com.prudii.mail.account.*
import com.prudii.mail.*
import com.prudii.mail.data.FetchScope
import com.prudii.mail.data.MailboxSyncer
import com.prudii.mail.data.OlderResult
import com.prudii.mail.data.SyncResult

/** A syncer that does what a test says; used in place of the IMAP one. */
class FakeSyncer : MailboxSyncer {
    val synced = mutableListOf<String>()
    val scopes = mutableListOf<FetchScope>()
    val folders = mutableListOf<Pair<String, Long>>()
    val olders = mutableListOf<String>()

    var onSync: suspend (accountId: String) -> SyncResult = { SyncResult.Ok(0) }
    var onFolder: suspend (accountId: String, folderId: Long) -> SyncResult = { _, _ -> SyncResult.Ok(0) }
    var onOlder: suspend (accountId: String, folderId: Long) -> OlderResult = { _, _ -> OlderResult.NONE_LEFT }

    override suspend fun sync(accountId: String, scope: FetchScope): SyncResult {
        synced += accountId
        scopes += scope
        return onSync(accountId)
    }

    override suspend fun syncFolder(accountId: String, folderId: Long): SyncResult {
        folders += accountId to folderId
        return onFolder(accountId, folderId)
    }

    override suspend fun loadOlder(accountId: String, folderId: Long): OlderResult {
        olders += accountId
        return onOlder(accountId, folderId)
    }
}
