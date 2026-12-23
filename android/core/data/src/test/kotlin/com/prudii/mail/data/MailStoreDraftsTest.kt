package com.prudii.mail.data

import android.database.sqlite.SQLiteConstraintException
import com.prudii.mail.data.db.AppDatabase
import com.prudii.mail.data.db.AttachmentInfo
import com.prudii.mail.data.db.DraftEntity
import com.prudii.mail.data.db.DraftFileEntity
import com.prudii.mail.data.db.DraftKind
import com.prudii.mail.data.db.FileState
import com.prudii.mail.data.db.OutboxCleanupEntity
import com.prudii.mail.data.db.OutboxEntity
import com.prudii.mail.data.db.OutboxState
import com.prudii.mail.data.db.openTestDb
import com.prudii.mail.rules.Recipient
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class MailStoreDraftsTest {
    private lateinit var db: AppDatabase
    private lateinit var store: MailStore

    @Before fun setUp() { db = openTestDb("drafts.db"); store = MailStore(db) }
    @After fun tearDown() { db.close() }

    private fun draft(accountId: String) = DraftEntity(
        accountId = accountId, kind = DraftKind.REPLY, originalId = 99, inReplyTo = "<o@example.test>", references = listOf("<a@example.test>", "<o@example.test>"),
        to = listOf(Recipient("to@example.test", "Zed")), cc = listOf(Recipient("cc@example.test")), bcc = emptyList(),
        subject = "secret subject", text = "secret text", quoteText = "quoted", quoteHtml = null, createdAt = 1, updatedAt = 2,
    )

    private fun outbox(accountId: String, draftId: Long) = OutboxEntity(
        accountId = accountId, draftId = draftId, messageId = "<out$draftId@example.test>", source = "file$draftId", state = OutboxState.QUEUED,
        owner = null, handedOver = false, attempts = 0, checks = 0, notBefore = 0, reason = null, remoteId = null, remoteReady = false,
        filed = false, queuedAt = 5, changedAt = 5,
    )

    @Test fun referencesStored() = runBlocking {
        db.account("a")
        val folder = store.folder(db, "a")
        val refs = listOf("<r1@example.test>", "<r2@example.test>", "<r3@example.test>")
        val id = store.putPage(folder, listOf(newMail(1).copy(inReplyTo = "<r3@example.test>", references = refs))).single()
        val row = db.mailDao().byId(id)!!
        assertEquals("<r3@example.test>", row.inReplyTo)
        assertEquals(refs, row.references)
        // Outlook: a partial item must not change them.
        val other = store.folder(db, "a", "Other")
        val oid = store.putAccountPage(other, listOf(newMail(2).copy(inReplyTo = "<r3@example.test>", references = refs)), seenAt = 1).single()
        store.putAccountPage(other, listOf(newMail(2).copy(partial = true, inReplyTo = null, references = emptyList())), seenAt = 2)
        val kept = db.mailDao().byId(oid)!!
        assertEquals("<r3@example.test>", kept.inReplyTo)
        assertEquals(refs, kept.references)
    }

    @Test fun queuedDraftStays() = runBlocking {
        db.account("a")
        val draftId = db.draftDao().insert(draft("a"))
        db.draftDao().insertFile(
            DraftFileEntity(draftId = draftId, name = "f.pdf", mime = "application/pdf", bytes = 3, file = "f1", originalFile = null, originalBytes = null,
                useOriginal = false, locationRemoved = false, contentId = null, state = FileState.LOADING, source = AttachmentInfo("f.pdf", 3, "2")),
        )
        db.outboxDao().insert(outbox("a", draftId))
        assertEquals(draft("a").copy(id = draftId), db.draftDao().byId(draftId))
        assertEquals(AttachmentInfo("f.pdf", 3, "2"), db.draftDao().files(draftId).single().source)
        try {
            db.draftDao().delete(draftId)
            fail("a queued draft must not be deletable")
        } catch (e: SQLiteConstraintException) { /* expected */ }
        assertNotNull(db.draftDao().byId(draftId))
        assertEquals(1, db.outboxDao().ofAccount("a").size)

        db.outboxDao().insertCleanup(OutboxCleanupEntity("a", "r1"))
        db.accountDao().deleteAccount("a")
        assertNull(db.draftDao().byId(draftId))
        assertTrue(db.draftDao().files(draftId).isEmpty())
        assertTrue(db.outboxDao().ofAccount("a").isEmpty())
        assertTrue(db.outboxDao().cleanups("a").isEmpty())
    }

    @Test fun redacted() {
        val file = DraftFileEntity(draftId = 1, name = "secret.pdf", mime = "application/pdf", bytes = 3, file = "f1", originalFile = null, originalBytes = null,
            useOriginal = false, locationRemoved = false, contentId = "cid-x", state = FileState.READY, source = null)
        val texts = listOf(
            draft("a").toString(), file.toString(), Recipient("to@example.test", "Zed").toString(), outbox("a", 1).toString(),
            OutboxCleanupEntity("a", "remote-secret").toString(),
        )
        for (text in texts) {
            for (secret in listOf("secret", "example.test", "Zed", "cid-x", "file1", "<out1")) assertFalse("$text has $secret", text.contains(secret))
        }
    }
}
