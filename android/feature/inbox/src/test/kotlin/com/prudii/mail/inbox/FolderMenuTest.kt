package com.prudii.mail.inbox

import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.FolderRow
import com.prudii.mail.data.MailScope
import com.prudii.mail.data.db.AccountEntity
import com.prudii.mail.data.db.FolderRole
import org.junit.Assert.assertEquals
import org.junit.Test

class FolderMenuTest {
    private val app = HostState(true, emptySet(), emptyMap(), null)
    private fun account(id: String, kind: AccountKind = AccountKind.IMAP) = AccountEntity(id, kind, id, 0, 0)
    private fun folder(id: Long, accountId: String, role: FolderRole, unread: Int = 0) =
        FolderRow(id, accountId, "f$id", role, unread, SYNCED + id, false, true)

    @Test
    fun gmailCopiesAreListedOnce() {
        val roles = listOf(FolderRole.INBOX, FolderRole.ALL, FolderRole.IMPORTANT, FolderRole.STARRED, FolderRole.TRASH)
        val folders = roles.mapIndexed { index, role -> folder(index + 1L, "g", role, unread = 3) }
        val menu = folderMenu(listOf(account("g"), account("x")), folders, app, "g")
        assertEquals(
            listOf(FolderRole.INBOX, FolderRole.TRASH, FolderRole.STARRED, FolderRole.IMPORTANT, FolderRole.ALL),
            menu.folders.map { it.role },
        )
        assertEquals(MailScope.Folder(4), menu.folders[2].scope)
        assertEquals(listOf(3, 0, 0, 0, 0), menu.folders.map { it.unread })
    }

    @Test
    fun countsOnlyWhereUnreadMatters() {
        val folders = FolderRole.entries.mapIndexed { index, role -> folder(index + 1L, "a", role, unread = 2) }
        val counted = folderMenu(listOf(account("a"), account("b")), folders, app, "a").folders.filter { it.unread > 0 }.map { it.role }
        assertEquals(listOf(FolderRole.INBOX, FolderRole.SPAM, FolderRole.CUSTOM), counted)
    }

    @Test
    fun onlyTheChosenLocalAccountCarriesTheInboxOnlyHint() {
        val accounts = listOf(account("a"), account("p", AccountKind.POP3))
        val state = app.copy(localOnly = setOf("p"))
        assertEquals(false, folderMenu(accounts, emptyList(), state, null).inboxOnly)
        assertEquals(false, folderMenu(accounts, emptyList(), state, "a").inboxOnly)
        assertEquals(true, folderMenu(accounts, emptyList(), state, "p").inboxOnly)
        assertEquals("the only account", true, folderMenu(accounts.drop(1), emptyList(), state, null).inboxOnly)
    }

    @Test
    fun outboxAndDraftsAreForAllAccounts() {
        val accounts = listOf(account("a"), account("b"))
        val state = app.copy(outbox = 3, drafts = 2)
        for (chosen in listOf(null, "a", "b")) {
            val menu = folderMenu(accounts, emptyList(), state, chosen)
            assertEquals(3, menu.outbox)
            assertEquals(2, menu.drafts)
        }
        val empty = folderMenu(accounts, emptyList(), app, null)
        assertEquals(0, empty.outbox)
        assertEquals(0, empty.drafts)
    }

    @Test
    fun top_stays_when_account_is_chosen() {
        val accounts = listOf(account("a"), account("b"))
        val folders = listOf(folder(1, "a", FolderRole.INBOX, 2), folder(2, "b", FolderRole.INBOX, 3), folder(3, "b", FolderRole.SENT))
        for (chosen in listOf(null, "a", "b")) {
            val menu = folderMenu(accounts, folders, app, chosen)
            assertEquals(listOf(MailScope.AllOf(FolderRole.INBOX), MailScope.Starred(null)), menu.top.map { it.scope })
            assertEquals(listOf(FolderRole.INBOX, FolderRole.STARRED), menu.top.map { it.role })
        }
        assertEquals(listOf(FolderRole.INBOX, FolderRole.SENT), folderMenu(accounts, folders, app, "b").folders.map { it.role })
        assertEquals(listOf(FolderRole.SENT), folderMenu(accounts, folders, app, null).folders.map { it.role })
    }

    @Test
    fun top_unread_is_sum() {
        val folders = listOf(folder(1, "a", FolderRole.INBOX, 2), folder(2, "b", FolderRole.INBOX, 3), folder(3, "b", FolderRole.SPAM, 9))
        val menu = folderMenu(listOf(account("a"), account("b")), folders, app, "a")
        assertEquals(5, menu.top.first().unread)
        assertEquals(0, menu.top.last().unread)
    }

    @Test
    fun single_account_has_no_top() {
        val menu = folderMenu(listOf(account("a")), listOf(folder(1, "a", FolderRole.INBOX, 2)), app, null)
        assertEquals(emptyList<MenuFolder>(), menu.top)
        assertEquals(listOf(FolderRole.INBOX, FolderRole.STARRED), menu.folders.map { it.role })
        assertEquals(emptyList<MenuFolder>(), folderMenu(emptyList(), emptyList(), app, null).top)
    }

    @Test
    fun accountsTellTheirState() {
        val accounts = listOf(account("ok"), account("busy"), account("out"), account("count", AccountKind.POP3))
        val state = app.copy(fetching = setOf("busy"), needsLogin = mapOf("out" to null), localOnly = setOf("count"))
        val menu = folderMenu(accounts, listOf(folder(1, "ok", FolderRole.INBOX, 5)), state, "gone")
        assertEquals(null, menu.chosen)
        assertEquals(
            listOf(AccountStatus.SYNCED, AccountStatus.RUNNING, AccountStatus.LOGIN, AccountStatus.SYNCED),
            menu.accounts.map { it.status },
        )
        assertEquals(5, menu.accounts[0].unread)
        assertEquals(SYNCED + 1, menu.accounts[0].syncedAt)
    }
}
