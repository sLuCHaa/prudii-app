package com.prudii.mail.inbox

import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.FolderRow
import com.prudii.mail.data.MailScope
import com.prudii.mail.data.SidebarOrder
import com.prudii.mail.data.readFolderOrder
import com.prudii.mail.data.db.AccountEntity
import com.prudii.mail.data.db.FolderRole
import org.junit.Assert.assertEquals
import org.junit.Test

class FolderMenuTest {
    private val app = HostState(true, emptySet(), emptyMap(), null)
    private fun account(id: String, kind: AccountKind = AccountKind.IMAP) = AccountEntity(id, kind, id, 0, 0)
    private fun folder(id: Long, accountId: String, role: FolderRole, unread: Int = 0, total: Int = 0, starred: Int = 0) =
        FolderRow(id, accountId, "f$id", role, unread, SYNCED + id, false, true, total, starred)

    @Test
    fun gmailCopiesAreListedOnce() {
        val roles = listOf(FolderRole.INBOX, FolderRole.ALL, FolderRole.IMPORTANT, FolderRole.STARRED, FolderRole.TRASH)
        val folders = roles.mapIndexed { index, role -> folder(index + 1L, "g", role, unread = 3) }
        val menu = folderMenu(listOf(account("g"), account("x")), folders, app, "g")
        assertEquals(
            listOf(FolderRole.INBOX, FolderRole.STARRED, FolderRole.TRASH, FolderRole.IMPORTANT, FolderRole.ALL),
            menu.folders.map { it.role },
        )
        assertEquals(MailScope.Folder(4), menu.folders[1].scope)
        assertEquals(listOf(3, 0, 0, 0, 0), menu.folders.map { it.unread })
    }

    @Test
    fun countsOnlyWhereUnreadMatters() {
        val folders = FolderRole.entries.mapIndexed { index, role -> folder(index + 1L, "a", role, unread = 2) }
        val counted = folderMenu(listOf(account("a"), account("b")), folders, app, "a", Counts(allFolders = false, cleanup = false, starred = false))
            .folders.filter { it.unread > 0 }.map { it.role }
        assertEquals(listOf(FolderRole.INBOX), counted)
    }

    @Test
    fun counts_follow_switches() {
        val roles = listOf(FolderRole.INBOX, FolderRole.SENT, FolderRole.SPAM, FolderRole.TRASH, FolderRole.CUSTOM)
        val folders = roles.mapIndexed { index, role -> folder(index + 1L, "a", role, unread = 2, total = 7, starred = 3) }
        val accounts = listOf(account("a"), account("b"))
        fun shown(counts: Counts, chosen: String? = "a") =
            folderMenu(accounts, folders, app, chosen, counts).folders.associate { it.role to it.unread }
        // By default spam and trash tell how many mails lie there, the rest only the inbox.
        assertEquals(mapOf(FolderRole.INBOX to 2, FolderRole.SENT to 0, FolderRole.SPAM to 7, FolderRole.TRASH to 7, FolderRole.CUSTOM to 0), shown(Counts()))
        // Without the cleanup switch they are plain folders.
        assertEquals(0, shown(Counts(cleanup = false)).getValue(FolderRole.SPAM))
        assertEquals(2, shown(Counts(allFolders = true, cleanup = false)).getValue(FolderRole.TRASH))
        assertEquals(7, shown(Counts(allFolders = true, cleanup = true)).getValue(FolderRole.TRASH))
        assertEquals(mapOf(FolderRole.SENT to 2, FolderRole.CUSTOM to 2), shown(Counts(allFolders = true)).filterKeys { it == FolderRole.SENT || it == FolderRole.CUSTOM })
        // Starred counts the starred mails of one account, or of all.
        val alone = folderMenu(listOf(account("a")), folders, app, null, Counts(starred = true)).folders
        assertEquals(15, alone.single { it.role == FolderRole.STARRED }.unread)
        assertEquals(0, folderMenu(listOf(account("a")), folders, app, null, Counts()).folders.single { it.role == FolderRole.STARRED }.unread)
        val menu = folderMenu(accounts, folders, app, "a", Counts(starred = true))
        assertEquals(15, menu.top.single { it.role == FolderRole.STARRED }.unread)
        assertEquals(2, menu.top.single { it.role == FolderRole.INBOX }.unread)
        assertEquals(7, folderMenu(accounts, folders, app, null, Counts()).folders.single { it.role == FolderRole.SPAM }.unread)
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

    @Test
    fun fixed_folders_follow_the_saved_order() {
        val roles = listOf(FolderRole.INBOX, FolderRole.SENT, FolderRole.DRAFTS, FolderRole.ARCHIVE, FolderRole.SPAM, FolderRole.TRASH)
        val folders = roles.mapIndexed { index, role -> folder(index + 1L, "a", role) } + folder(20, "b", FolderRole.INBOX) + folder(21, "b", FolderRole.TRASH)
        val order = SidebarOrder(readFolderOrder(listOf("TRASH", "SPAM")))
        val ordered = app.copy(order = order)
        val accounts = listOf(account("a"), account("b"))
        assertEquals(
            listOf(FolderRole.INBOX, FolderRole.TRASH, FolderRole.SPAM, FolderRole.SENT, FolderRole.DRAFTS, FolderRole.ARCHIVE),
            folderMenu(accounts, folders, ordered, "a").folders.map { it.role }.filter { it != FolderRole.STARRED },
        )
        // The same for "All": only the folders that exist somewhere, in the saved order, below the inbox and starred mails.
        assertEquals(
            listOf(FolderRole.TRASH, FolderRole.SPAM, FolderRole.SENT, FolderRole.DRAFTS, FolderRole.ARCHIVE),
            folderMenu(accounts, folders, ordered, null).folders.map { it.role },
        )
    }

    @Test
    fun own_folders_follow_the_saved_paths_of_their_account() {
        fun own(id: Long, path: String) = folder(id, "a", FolderRole.CUSTOM).copy(path = path)
        val folders = listOf(folder(1, "a", FolderRole.INBOX), own(2, "A"), own(3, "B"), own(4, "C"), own(5, "N"))
        val accounts = listOf(account("a"), account("b"))
        val order = SidebarOrder(own = mapOf("a" to listOf("C", "A", "B", "gone"), "b" to listOf("N", "B")))
        val menu = folderMenu(accounts, folders, app.copy(order = order), "a")
        assertEquals(listOf(4L, 2L, 3L, 5L), menu.folders.filter { it.role == FolderRole.CUSTOM }.map { (it.scope as MailScope.Folder).id })
        // Without a saved place they keep the order of the database.
        val plain = folderMenu(accounts, folders, app, "a")
        assertEquals(listOf(2L, 3L, 4L, 5L), plain.folders.filter { it.role == FolderRole.CUSTOM }.map { (it.scope as MailScope.Folder).id })
    }

    @Test
    fun inbox_then_starred_stay_in_front() {
        val folders = listOf(FolderRole.INBOX, FolderRole.SENT, FolderRole.TRASH).mapIndexed { index, role -> folder(index + 1L, "a", role) }
        val order = SidebarOrder(readFolderOrder(listOf("TRASH", "SENT")))
        // One account: the starred mails come right after the inbox, in front of every fixed folder.
        assertEquals(
            listOf(FolderRole.INBOX, FolderRole.STARRED, FolderRole.TRASH, FolderRole.SENT),
            folderMenu(listOf(account("a")), folders, app.copy(order = order), "a").folders.map { it.role },
        )
        // Account chosen of two: they stand above in `top`, so the list holds the rest.
        val two = folderMenu(listOf(account("a"), account("b")), folders, app.copy(order = order), "a")
        assertEquals(listOf(FolderRole.INBOX, FolderRole.STARRED), two.top.map { it.role })
        assertEquals(listOf(FolderRole.INBOX, FolderRole.TRASH, FolderRole.SENT), two.folders.map { it.role })
    }
}
