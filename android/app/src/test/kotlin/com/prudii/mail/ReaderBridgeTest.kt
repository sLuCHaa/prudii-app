package com.prudii.mail

import com.prudii.mail.data.db.FolderEntity
import com.prudii.mail.data.db.FolderRole
import com.prudii.mail.data.db.MailBodyEntity
import com.prudii.mail.data.db.MailEntity
import com.prudii.mail.proto.IMAP
import com.prudii.mail.proto.ProtoTestBase
import com.prudii.mail.proto.START
import com.prudii.mail.reader.ReaderMail
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class ReaderBridgeTest : ProtoTestBase() {
    private val bridge by lazy { ReaderBridge(app, sync) }
    private var folder = 0L
    private var count = 0

    private fun read(recipients: String): ReaderMail = runBlocking {
        if (folder == 0L) {
            addAccount("a", IMAP.copy(user = "anna@example.test"))
            folder = sync.mail.db.folderDao().insert(
                FolderEntity(
                    accountId = "a", path = "p", name = "p", role = FolderRole.CUSTOM, selectable = true, uidValidity = 1, syncedUpTo = 0,
                    backfillTo = 0, serverUidNext = 1, serverMessages = 1, flagsCheckedAt = null, syncedAt = null,
                ),
            )
        }
        val id = sync.mail.db.mailDao().insertMail(
            MailEntity(
                accountId = "a", folderId = folder, remoteId = "${++count}", messageId = null, gmailId = null, subject = "Termin",
                fromName = "Mara Klein", fromAddress = "mara@example.test", recipients = recipients, receivedAt = START, preview = "",
                read = true, starred = false, attachments = emptyList(),
            ),
        )
        sync.mail.db.mailDao().insertBody(MailBodyEntity(id, "Termin", "mara@example.test", "Hallo", null))
        bridge.mail(id).first()!!
    }

    private fun people(recipients: String) = read(recipients).let { Triple(it.toMe, it.firstRecipient, it.moreRecipients) }

    @Test
    fun counts_recipients_and_knows_own_address() {
        assertEquals(Triple(true, "ANNA@Example.test", 0), people("ANNA@Example.test"))
        assertEquals(Triple(true, "Bob Beispiel", 2), people("Bob Beispiel <bob@example.test>, Anna <anna@example.test>, cem@example.test, BOB@example.test"))
        assertEquals("not to the user: the first one stands for them", Triple(false, "Bob Beispiel", 1), people("Bob Beispiel <bob@example.test>, cem@example.test"))
        assertEquals(Triple(false, "bob@example.test", 0), people("bob@example.test"))
        assertEquals(Triple(false, "", 0), people(""))
    }
}
