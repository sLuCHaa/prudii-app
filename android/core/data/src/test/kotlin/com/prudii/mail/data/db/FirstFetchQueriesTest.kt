package com.prudii.mail.data.db

import com.prudii.mail.data.AccountKind
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class FirstFetchQueriesTest {
    private lateinit var db: AppDatabase

    @Before fun setUp() {
        db = openTestDb("first-fetch.db")
        runBlocking { db.accountDao().insertAccount(AccountEntity("a", AccountKind.GMAIL, "a", 0, 0)) }
    }

    @After fun tearDown() { db.close() }

    private fun addFolder(path: String, syncedUpTo: Long?, backfillTo: Long?, selectable: Boolean = true) = runBlocking {
        db.accountDao().insertFolder(folder("a", path).copy(syncedUpTo = syncedUpTo, backfillTo = backfillTo, selectable = selectable))
    }

    @Test fun doneNeedsBothCursors() = runBlocking {
        addFolder("none", null, null)
        addFolder("noBackfill", 5, null)
        addFolder("noSynced", null, 0)
        addFolder("open", 5, 3)
        addFolder("done", 5, 0)
        addFolder("hidden", 5, 0, selectable = false)
        val rows = db.folderDao().firstFetchFolders(setOf("a")).first()
        assertEquals(listOf("none" to false, "noBackfill" to false, "noSynced" to false, "open" to false, "done" to true), rows.map { it.name to it.done })
    }

    @Test fun onlyTheAskedAccounts() = runBlocking {
        db.accountDao().insertAccount(AccountEntity("b", AccountKind.IMAP, "b", 0, 0))
        addFolder("one", 5, 0)
        db.accountDao().insertFolder(folder("b", "two"))
        assertEquals(listOf("one"), db.folderDao().firstFetchFolders(setOf("a")).first().map { it.name })
        assertEquals(emptyList<FirstFetchFolder>(), db.folderDao().firstFetchFolders(emptySet()).first())
    }

    @Test fun loadedMailsCountsAGmailMailOnce() = runBlocking {
        val inbox = addFolder("INBOX", 5, 0)
        val all = addFolder("All", 5, 0)
        val dao = db.accountDao()
        dao.insertMail(mail("a", inbox, "1").copy(gmailId = "g1"))
        dao.insertMail(mail("a", all, "1").copy(gmailId = "g1"))
        dao.insertMail(mail("a", inbox, "2"))
        dao.insertMail(mail("a", inbox, "3"))
        assertEquals(3, dao.loadedMails("a").first())
    }
}
