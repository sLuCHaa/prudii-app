package com.prudii.mail.data.db

import androidx.sqlite.db.SimpleSQLiteQuery
import com.prudii.mail.data.MailFlags
import com.prudii.mail.data.MailRepository
import com.prudii.mail.data.MailRow
import com.prudii.mail.data.MailStore
import com.prudii.mail.data.NewMail
import com.prudii.mail.data.SearchFilter
import com.prudii.mail.data.account
import com.prudii.mail.data.all
import com.prudii.mail.data.folder
import com.prudii.mail.data.newMail
import com.prudii.mail.data.op
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class MailDaoSearchTest {
    private lateinit var db: AppDatabase
    private lateinit var store: MailStore
    private lateinit var repo: MailRepository

    @Before fun setUp() { db = openTestDb("search.db"); store = MailStore(db); repo = MailRepository(db) }
    @After fun tearDown() { db.close() }

    private fun mail(uid: Long, subject: String, text: String = "text", from: String = "from", at: Long = uid, read: Boolean = false, files: Boolean = false, gmailId: String? = null) =
        newMail(uid, at, gmailId = gmailId, read = read).copy(
            subject = subject, text = text, fromName = from,
            attachments = if (files) listOf(AttachmentInfo("a.pdf", 10)) else emptyList(),
        )

    private suspend fun search(input: String, filter: SearchFilter = SearchFilter()): List<String> = repo.searchSource(input, filter).all().map { it.subject }

    @Test fun specialCharacters() = runBlocking {
        db.account("a")
        store.putPage(store.folder(db, "a"), listOf(mail(1, "Messe in Berlin")))
        for (input in listOf("\"", "*", "-messe", "OR", "NEAR", "a:b", "(", "\uD83D\uDE00", " ", "x".repeat(5_000), "a\u0000b", "\"\"\"x*", "NEAR/2 \"a\" OR b")) search(input)
        assertEquals(listOf("Messe in Berlin"), search("-messe"))
    }

    @Test fun finds() = runBlocking {
        db.account("a")
        store.putPage(
            store.folder(db, "a"),
            listOf(mail(1, "Messe"), mail(2, "Rechnung", from = "Müller"), mail(3, "Plan", text = "Treffen am Freitag", from = "Anna"), mail(4, "合同 签署", from = "王")),
        )
        assertEquals(listOf("Messe"), search("mess"))
        assertEquals(listOf("Rechnung"), search("MÜLLER"))
        assertEquals(listOf("Plan"), search("anna freitag"))
        assertEquals(listOf("合同 签署"), search("合同"))
        assertTrue(search("合同 xyz").isEmpty())
        assertTrue(search("").isEmpty())
    }

    @Test fun pendingCount() = runBlocking {
        db.account("a")
        val folder = store.folder(db, "a")
        val ids = store.putPage(folder, listOf(mail(1, "Messe eins"), mail(2, "Messe zwei")))
        assertEquals(listOf("Messe zwei", "Messe eins"), search("messe"))
        db.accountDao().insertOp(op("a", ids[0], OpType.DELETE))
        assertEquals(listOf("Messe zwei"), search("messe"))
        db.accountDao().insertOp(op("a", ids[1], OpType.READ, true))
        assertTrue(search("messe", SearchFilter(unread = true)).isEmpty())
    }

    @Test fun filters() = runBlocking {
        db.account("a"); db.account("b")
        val fa = store.folder(db, "a"); val fb = store.folder(db, "b")
        store.putPage(fa, listOf(mail(1, "Messe alt", at = 100, read = true), mail(2, "Messe neu", at = 500, files = true)))
        store.putPage(fb, listOf(mail(3, "Messe b", at = 600)))
        assertEquals(listOf("Messe b"), search("messe", SearchFilter(accountId = "b")))
        assertEquals(listOf("Messe b", "Messe neu"), search("messe", SearchFilter(since = 200)))
        assertEquals(listOf("Messe b", "Messe neu"), search("messe", SearchFilter(unread = true)))
        assertEquals(listOf("Messe neu"), search("messe", SearchFilter(withFiles = true)))
        assertEquals(listOf("Messe neu"), search("messe", SearchFilter(accountId = "a", since = 200, unread = true, withFiles = true)))
    }

    @Test fun spamAndTrashOnlyWhenSearchedFrom() = runBlocking {
        db.account("a")
        val inbox = store.folder(db, "a")
        val spam = store.folder(db, "a", "Spam", FolderRole.SPAM)
        val trash = store.folder(db, "a", "Trash", FolderRole.TRASH)
        store.putPage(inbox, listOf(mail(1, "Messe inbox")))
        store.putPage(spam, listOf(mail(2, "Messe spam")))
        store.putPage(trash, listOf(mail(3, "Messe trash")))
        assertEquals(listOf("Messe inbox"), search("messe"))
        assertEquals(listOf("Messe spam", "Messe inbox"), search("messe", SearchFilter(from = FolderRole.SPAM)))
        assertEquals(listOf("Messe trash", "Messe inbox"), search("messe", SearchFilter(from = FolderRole.TRASH)))
    }

    @Test fun gmailCopiesAppearOnce() = runBlocking {
        db.account("a")
        val inbox = store.folder(db, "a")
        val all = store.folder(db, "a", "All", FolderRole.ARCHIVE)
        store.putPage(inbox, listOf(mail(1, "Messe", gmailId = "g1")))
        store.putPage(all, listOf(mail(1, "Messe", gmailId = "g1")))
        assertEquals(1, search("messe").size)
    }

    @Test fun fast() = runBlocking {
        db.account("a")
        val folder = store.folder(db, "a")
        val dao = db.accountDao()
        db.runInTransaction {
            runBlocking {
                for (i in 1..50_000) {
                    val id = dao.insertMail(mail("a", folder.id, i.toString()).copy(subject = "Betreff $i", receivedAt = i.toLong()))
                    dao.insertBody(MailBodyEntity(id, "Betreff $i", "Absender", if (i % 5_000 == 0) "Messe $i" else "Text $i", null))
                }
            }
        }
        val start = System.nanoTime()
        val rows: List<MailRow> = repo.searchSource("mess", SearchFilter()).all()
        val ms = (System.nanoTime() - start) / 1_000_000
        assertEquals(10, rows.size)
        assertTrue("first page took $ms ms", ms < 500)
        val plan = db.openHelper.readableDatabase.query(SimpleSQLiteQuery("EXPLAIN QUERY PLAN " + SEARCH_FTS_SQL, arrayOf<Any?>("\"mess*\"", null, null, null, 0, 0))).use { c ->
            buildString { while (c.moveToNext()) append(c.getString(c.getColumnCount() - 1)).append('\n') }
        }
        assertTrue(plan, "mail_fts" in plan)
    }
}
