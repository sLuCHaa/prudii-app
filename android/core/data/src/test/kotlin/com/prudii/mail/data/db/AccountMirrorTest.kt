package com.prudii.mail.data.db

import kotlinx.coroutines.flow.first
import android.database.sqlite.SQLiteException
import org.robolectric.RobolectricTestRunner
import com.prudii.mail.data.AccountKind
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(RobolectricTestRunner::class)
class AccountMirrorTest {
    private lateinit var db: AppDatabase

    @Before fun setUp() { db = openTestDb("mirror.db") }
    @After fun tearDown() { db.close() }

    @Test fun mirrorNeverDeletes() = runBlocking {
        val mirror = AccountMirror(db)
        mirror.update(listOf(AccountInfo("a", AccountKind.IMAP, "A")))
        val folderId = db.accountDao().insertFolder(folder("a", "INBOX"))
        db.accountDao().insertMail(mail("a", folderId, "1"))
        mirror.update(emptyList())
        assertEquals(1, db.accountDao().accounts().size)
        assertEquals(1, db.accountDao().mailCount("a"))
    }

    @Test fun mirrorKeepsColor() = runBlocking {
        val mirror = AccountMirror(db)
        mirror.update(listOf(AccountInfo("a", AccountKind.IMAP, "A"), AccountInfo("b", AccountKind.GMAIL, "B")))
        val before = db.accountDao().accounts().associateBy { it.id }
        assertNotEquals(before.getValue("a").color, before.getValue("b").color)
        assertEquals(ACCOUNT_COLORS[0], before.getValue("a").color)
        assertEquals(ACCOUNT_COLORS[1], before.getValue("b").color)
        mirror.update(listOf(AccountInfo("a", AccountKind.IMAP, "Renamed"), AccountInfo("b", AccountKind.GMAIL, "B")))
        val after = db.accountDao().accounts().associateBy { it.id }
        assertEquals("Renamed", after.getValue("a").name)
        assertEquals(before.getValue("a").color, after.getValue("a").color)
        mirror.update(listOf(AccountInfo("c", AccountKind.IMAP, "C")))
        assertEquals(ACCOUNT_COLORS[2], db.accountDao().accounts().first { it.id == "c" }.color)
    }

    @Test fun mirrorColor() = runBlocking {
        val mirror = AccountMirror(db)
        mirror.update(listOf(AccountInfo("a", AccountKind.IMAP, "A"), AccountInfo("b", AccountKind.IMAP, "B", color = 77)))
        val first = db.accountDao().accounts().associateBy { it.id }
        assertEquals(ACCOUNT_COLORS[0], first.getValue("a").color)
        assertEquals(77, first.getValue("b").color)
        // Null keeps the colour; a value replaces it; the name is the title that comes in.
        mirror.update(listOf(AccountInfo("a", AccountKind.IMAP, "Privat", null), AccountInfo("b", AccountKind.IMAP, "Arbeit", 88)))
        val then = db.accountDao().accounts().associateBy { it.id }
        assertEquals(ACCOUNT_COLORS[0], then.getValue("a").color)
        assertEquals("Privat", then.getValue("a").name)
        assertEquals(88, then.getValue("b").color)
        assertEquals("Arbeit", then.getValue("b").name)
    }

    @Test fun deleteRemovesOnlyThisAccount() = runBlocking {
        db.seedAccount("a")
        db.seedAccount("b")
        AccountMirror(db).delete("a")
        val dao = db.accountDao()
        assertEquals(listOf("b"), dao.accounts().map { it.id })
        assertEquals(0, dao.folderCount("a"))
        assertEquals(0, dao.mailCount("a"))
        assertEquals(0, dao.bodyCount("a"))
        assertEquals(0, dao.opCount("a"))
        assertEquals(1, dao.folderCount("b"))
        assertEquals(1, dao.mailCount("b"))
        assertEquals(1, dao.bodyCount("b"))
        assertEquals(1, dao.opCount("b"))
    }

    @Test fun searchFindsSubjectSenderAndText() = runBlocking {
        val dao = db.accountDao()
        dao.insertAccount(AccountEntity("a", AccountKind.IMAP, "A", ACCOUNT_COLORS[0], 0))
        val folderId = dao.insertFolder(folder("a", "INBOX"))
        val mailId = dao.insertMail(mail("a", folderId, "1"))
        dao.insertBody(MailBodyEntity(mailId, "Rechnung", "Absender", "Gruss an Herrn Müller", null))
        assertEquals(listOf(mailId), dao.searchMailIds("müller"))
        assertEquals(listOf(mailId), dao.searchMailIds("rechnung"))
        assertEquals(listOf(mailId), dao.searchMailIds("absender"))
        dao.deleteMail(mailId)
        assertTrue(dao.searchMailIds("müller").isEmpty())
    }

    @Test fun sameUidTwiceIsRefused() = runBlocking {
        val dao = db.accountDao()
        dao.insertAccount(AccountEntity("a", AccountKind.IMAP, "A", ACCOUNT_COLORS[0], 0))
        val folderId = dao.insertFolder(folder("a", "INBOX"))
        dao.insertMail(mail("a", folderId, "7"))
        val refused = runCatching { dao.insertMail(mail("a", folderId, "7")) }.exceptionOrNull()
        assertTrue(refused is SQLiteException)
        dao.insertMail(mail("a", folderId, null))
        dao.insertMail(mail("a", folderId, null))
        assertEquals(3, dao.mailCount("a"))
    }

    @Test fun positions_follow_the_settings() = runBlocking {
        val mirror = AccountMirror(db)
        mirror.update(listOf(AccountInfo("a", AccountKind.IMAP, "A", position = 0), AccountInfo("b", AccountKind.IMAP, "B", position = 1)))
        assertEquals(listOf("a", "b"), db.accountDao().accounts().map { it.id })
        mirror.update(listOf(AccountInfo("a", AccountKind.IMAP, "A", position = 1), AccountInfo("b", AccountKind.IMAP, "B", position = 0)))
        assertEquals(listOf("b", "a"), db.accountDao().accounts().map { it.id })
        assertEquals(listOf("b", "a"), db.accountDao().accountsFlow().first().map { it.id })
    }

    @Test fun ensure_of_one_account_keeps_the_order() = runBlocking {
        val settings = listOf("c", "a", "b").mapIndexed { index, id -> AccountInfo(id, AccountKind.IMAP, id, position = index) }
        val mirror = AccountMirror(db)
        mirror.update(settings)
        // The gate hands over one account with its place in the whole list.
        mirror.update(settings.filter { it.id == "b" })
        assertEquals(listOf("c", "a", "b"), db.accountDao().accounts().map { it.id })
    }
}
