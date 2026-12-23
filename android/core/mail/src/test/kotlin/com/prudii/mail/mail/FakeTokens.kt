package com.prudii.mail.mail

import com.prudii.mail.mail.auth.TokenProvider
import com.prudii.mail.mail.auth.TokenResult
import com.prudii.mail.mail.auth.TokenUse
import com.prudii.mail.mail.graph.GraphFolder
import com.prudii.mail.mail.graph.GraphMailClient
import com.prudii.mail.mail.graph.MailPage
import com.prudii.mail.mail.graph.MailPlace

internal object NoTokens : TokenProvider {
    override suspend fun token(accountId: String, use: TokenUse): TokenResult = TokenResult.NeedsLogin
    override suspend fun refused(accountId: String, use: TokenUse) = Unit
}

internal object NoGraph : GraphMailClient {
    override suspend fun folders(token: String) = emptyList<GraphFolder>()
    override suspend fun wellKnown(token: String, names: List<String>) = emptyMap<String, String>()
    override suspend fun delta(token: String, folderId: String, link: String?, sinceMillis: Long): MailPage =
        throw UnsupportedOperationException()
    override suspend fun older(token: String, folderId: String, beforeMillis: Long, count: Int, link: String?): MailPage =
        throw UnsupportedOperationException()
    override suspend fun places(token: String, ids: List<String>) = emptyMap<String, MailPlace?>()
    override suspend fun setRead(token: String, id: String, read: Boolean) = Unit
    override suspend fun setStarred(token: String, id: String, starred: Boolean) = Unit
    override suspend fun move(token: String, id: String, folderId: String) = id
    override suspend fun delete(token: String, id: String) = Unit
}
