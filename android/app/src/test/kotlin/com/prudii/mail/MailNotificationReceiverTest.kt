package com.prudii.mail

import android.app.Notification
import android.app.NotificationManager
import com.prudii.mail.data.db.FolderRole
import com.prudii.mail.data.db.OpType
import com.prudii.mail.mail.imap.FolderState
import com.prudii.mail.proto.ProtoTestBase
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.Shadows.shadowOf

class MailNotificationReceiverTest : ProtoTestBase() {
    private val manager get() = app.getSystemService(NotificationManager::class.java)
    private val notes get() = manager.activeNotifications.filter { it.tag.startsWith("mail:") }
    private val summaries get() = manager.activeNotifications.filter { it.tag.startsWith("mails:") }
    private val folderIds = mutableMapOf<FolderRole, Long>()

    /** The first fetch finds one mail and the folders in [roles]; the next fetch finds [count] more. */
    private fun fetched(id: String, count: Int, vararg roles: FolderRole) {
        app.imap.extraFolders = roles.toList()
        app.imap.answer = { FolderState(1, 2, 1) }
        addAccount(id)
        pass(20)
        app.imap.answer = { FolderState(1, count + 2L, count + 1) }
        sync.fetch(id)
        runBlocking { sync.mail.db.folderDao().folders(id) }.forEach { folderIds[it.role] = it.id }
    }

    private fun ops(mailId: Long) = runBlocking { sync.mail.db.pendingOpDao().forMail(mailId) }

    private fun press(action: String, mailId: Long) =
        runBlocking { MailNotificationReceiver.handle(sync.mail.actions, sync.notifier, action, mailId) }

    @Test
    fun everyNoteHasThreeButtonsThatAreSafe() {
        fetched("a", 2, FolderRole.ARCHIVE)
        for (note in notes) {
            val actions = note.notification.actions
            assertEquals(listOf("Mark as read", "Archive", "Delete"), actions.map { it.title.toString() })
            val intents = actions.map { shadowOf(it.actionIntent).savedIntent }
            assertTrue(intents.all { it.component?.className == MailNotificationReceiver::class.java.name })
            assertTrue(shadowOf(actions[0].actionIntent).isBroadcast)
        }
        val data = notes.map { shadowOf(it.notification.actions[0].actionIntent).savedIntent.data }
        assertEquals("the buttons of two mails never share one", data.size, data.toSet().size)
    }

    @Test
    fun noArchiveFolderNoArchiveButton() {
        fetched("a", 1)
        assertEquals(listOf("Mark as read", "Delete"), notes.single().notification.actions.map { it.title.toString() })
    }

    @Test
    fun buttonsQueueTheActionAndTakeTheNoteDownAtOnce() {
        fetched("a", 3, FolderRole.TRASH, FolderRole.ARCHIVE)
        val ids = sync.notifier.shown()["a"].orEmpty().toList()
        press(MailNotificationReceiver.READ, ids[0])
        // Sent at once (no delay, the fake server is there): the mail counts as read.
        assertTrue(runBlocking { sync.mail.db.mailDao().unreadInboxAmong(listOf(ids[0])) }.isEmpty())
        assertEquals(2, notes.size)
        press(MailNotificationReceiver.DELETE, ids[1])
        assertEquals(listOf(OpType.MOVE), ops(ids[1]).map { it.type })
        assertEquals(folderIds[FolderRole.TRASH], ops(ids[1]).single().targetFolderId)
        // The summary goes with the last two notes.
        assertEquals(1, notes.size)
        assertTrue(summaries.isEmpty())
        press(MailNotificationReceiver.ARCHIVE, ids[2])
        assertEquals(folderIds[FolderRole.ARCHIVE], ops(ids[2]).single().targetFolderId)
        assertTrue(notes.isEmpty())
    }

    @Test
    fun doubleTapIsOneAction() {
        fetched("a", 1, FolderRole.TRASH)
        val id = sync.notifier.shown()["a"].orEmpty().single()
        press(MailNotificationReceiver.DELETE, id)
        press(MailNotificationReceiver.DELETE, id)
        assertEquals(1, ops(id).size)
    }

    @Test
    fun theNoteOpensItsOwnMail() {
        fetched("a", 2)
        val opened = notes.map { n ->
            val id = n.tag.removePrefix("mail:").toLong()
            val intent = shadowOf(n.notification.contentIntent).savedIntent
            assertEquals(MainActivity::class.java.name, intent.component?.className)
            assertEquals(id, intent.getLongExtra(EXTRA_OPEN_MAIL, -1))
            intent.data
        }
        assertNotEquals(opened[0], opened[1])
    }

    @Test
    fun theSummaryOpensTheInboxOfTheAccount() {
        fetched("a", 2)
        val intent = shadowOf(summaries.single().notification.contentIntent).savedIntent
        assertEquals("a", intent.getStringExtra(EXTRA_OPEN_INBOX_OF))
    }

    @Test
    fun lockScreenSettingRenewsTheNotesOnScreen() {
        fetched("a", 2)
        assertTrue(notes.all { it.notification.visibility == Notification.VISIBILITY_PRIVATE })
        sync.settings.lockScreenDetails = true
        sync.notifier.refreshLockScreen()
        assertTrue((notes + summaries).all { it.notification.visibility == Notification.VISIBILITY_PUBLIC })
        assertTrue((notes + summaries).all { it.notification.publicVersion == null })
        sync.settings.lockScreenDetails = false
        sync.notifier.refreshLockScreen()
        assertTrue((notes + summaries).all { it.notification.visibility == Notification.VISIBILITY_PRIVATE })
        assertTrue((notes + summaries).all { it.notification.publicVersion != null })
        assertEquals(2, notes.size)
    }
}
