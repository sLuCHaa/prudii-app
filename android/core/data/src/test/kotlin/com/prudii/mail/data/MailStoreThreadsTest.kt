package com.prudii.mail.data

import com.prudii.mail.data.db.AppDatabase
import com.prudii.mail.data.db.AttachmentInfo
import com.prudii.mail.data.db.folder
import com.prudii.mail.data.db.openTestDb
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class MailStoreThreadsTest {
    private lateinit var db: AppDatabase
    private lateinit var store: MailStore

    @Before fun setUp() { db = openTestDb("threads.db"); store = MailStore(db) }
    @After fun tearDown() { db.close() }

    @Test fun putPageStoresTheNewFields() = runBlocking {
        db.account("a")
        val folder = store.folder(db, "a")
        val inline = AttachmentInfo("pic.png", 5, "2", "image/png", "cid1@example.test", "base64")
        val mail = newMail(1, messageId = "<m1@example.test>").copy(
            inReplyTo = "<p@example.test>", references = listOf("<r@example.test>", "<p@example.test>"), replyTo = listOf("r@example.test"),
            headers = mapOf("x-mailer" to "m", "subject" to "no", "list-id" to "l".repeat(300)), inlineParts = listOf(inline),
        )
        val id = store.putPage(folder, listOf(mail)).single()
        val row = db.mailDao().byId(id)!!
        assertEquals("<r@example.test>", row.threadKey)
        assertEquals(listOf("r@example.test"), row.replyTo)
        assertEquals(setOf("x-mailer", "list-id"), row.headers.keys)
        assertEquals(200, row.headers.getValue("list-id").length)
        assertEquals(listOf(inline), row.inlineParts)
        assertTrue(row.complete)
        assertNull(row.scamLevel)
        assertEquals("[]", row.scamReasons)
    }

    @Test fun replyBeforeOriginalSharesTheKey() = runBlocking {
        db.account("a")
        val folder = store.folder(db, "a")
        val reply = store.putPage(folder, listOf(newMail(2, messageId = "<re@example.test>").copy(inReplyTo = "<o@example.test>", references = listOf("<o@example.test>")))).single()
        val orig = store.putPage(folder, listOf(newMail(1, messageId = "<o@example.test>"))).single()
        assertEquals(db.mailDao().byId(orig)!!.threadKey, db.mailDao().byId(reply)!!.threadKey)
    }

    @Test fun replyToOldMailTakesItsKey() = runBlocking {
        db.account("a")
        val folder = store.folder(db, "a")
        val old = store.putPage(folder, listOf(newMail(1, messageId = "<old@example.test>").copy(serverThreadId = "T9"))).single()
        val reply = store.putPage(folder, listOf(newMail(2, messageId = "<new@example.test>").copy(inReplyTo = "<old@example.test>"))).single()
        assertEquals("T9", db.mailDao().byId(old)!!.threadKey)
        assertEquals("T9", db.mailDao().byId(reply)!!.threadKey)
    }

    @Test fun threadPerAccount() = runBlocking {
        db.account("a"); db.account("b")
        val fa = store.folder(db, "a")
        val fb = store.folder(db, "b")
        store.putPage(fa, listOf(newMail(1, messageId = "<x@example.test>").copy(serverThreadId = "TA")))
        val reply = store.putPage(fb, listOf(newMail(2, messageId = "<y@example.test>").copy(inReplyTo = "<x@example.test>"))).single()
        assertEquals("<x@example.test>", db.mailDao().byId(reply)!!.threadKey)
    }

    @Test fun partialKeepsDetails() = runBlocking {
        db.account("a")
        val folder = store.folder(db, "a")
        val inline = AttachmentInfo("pic.png", 5, "2", "image/png", "cid1@example.test")
        val full = newMail(1, messageId = "<m@example.test>").copy(
            serverThreadId = "T1", replyTo = listOf("r@example.test"), headers = mapOf("x-mailer" to "m"), inlineParts = listOf(inline),
        )
        store.putAccountPage(folder, listOf(full), 1)
        val id = db.mailDao().byRemote(folder.id, "1")!!.id
        val before = db.mailDao().byId(id)!!
        val partial = NewMail("1", null, null, "", "", "", "", 0, MailFlags(true, false), emptyList(), "", null, partial = true, hasStar = false)
        store.putAccountPage(folder, listOf(partial), 2)
        val after = db.mailDao().byId(id)!!
        assertEquals(before.copy(read = true, seenAt = 2), after)
        assertFalse(after.threadKey == null)
    }
}
