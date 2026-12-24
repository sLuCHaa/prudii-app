package com.prudii.mail

import android.app.NotificationManager
import com.prudii.mail.account.SaveResult
import com.prudii.mail.mail.imap.FolderState
import com.prudii.mail.mail.pop3.Pop3Listing
import com.prudii.mail.proto.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.Shadows.shadowOf

class AccountSyncerNotifyTest : ProtoTestBase() {
    private val manager get() = app.getSystemService(NotificationManager::class.java)
    private val noteTags get() = manager.activeNotifications.map { it.tag }.filter { it.startsWith("mail:") }.sorted()
    private val summaryTags get() = manager.activeNotifications.map { it.tag }.filter { it.startsWith("mails:") }

    private fun unannounced(id: String) = runBlocking { sync.mail.db.mailDao().unannouncedIds(id) }

    /** The first fetch finds [first] mails; the next one finds those up to [next]. */
    private fun fetched(id: String, first: Int, next: Int) {
        app.imap.answer = { FolderState(1, first + 1L, first) }
        addAccount(id)
        pass(20)
        app.imap.answer = { FolderState(1, next + 1L, next) }
        sync.fetch(id)
    }

    @Test
    fun groupOfThreeNeverTwice() {
        fetched("a", 2, 5)
        assertEquals(3, noteTags.size)
        assertEquals(listOf("mails:a"), summaryTags)
        assertTrue(unannounced("a").isEmpty())
        val before = manager.activeNotifications.map { it.tag to it.notification.`when` }.sortedBy { it.first }
        pass(20)
        sync.fetch("a")
        assertEquals(before, manager.activeNotifications.map { it.tag to it.notification.`when` }.sortedBy { it.first })
    }

    @Test
    fun accountOffAppOpenAndNoPermissionOnlyClearTheMarks() {
        app.imap.answer = { FolderState(1, 2, 1) }
        addAccount("a")
        sync.settings.setNotify("a", false)
        pass(20)
        app.imap.answer = { FolderState(1, 4, 3) }
        sync.fetch("a")
        assertTrue(noteTags.isEmpty())
        assertTrue(unannounced("a").isEmpty())
        // Switched on again: the old mails are not announced.
        sync.settings.setNotify("a", true)
        pass(20)
        sync.fetch("a")
        assertTrue(noteTags.isEmpty())
        // App open.
        sync.returnedToApp()
        pass(20)
        app.imap.answer = { FolderState(1, 6, 5) }
        sync.fetch("a")
        assertTrue(noteTags.isEmpty())
        assertTrue(unannounced("a").isEmpty())
        sync.leftApp()
        // No permission.
        shadowOf(manager).setNotificationsEnabled(false)
        pass(20)
        app.imap.answer = { FolderState(1, 8, 7) }
        sync.fetch("a")
        assertTrue(noteTags.isEmpty())
        assertTrue(unannounced("a").isEmpty())
        shadowOf(manager).setNotificationsEnabled(true)
        pass(20)
        sync.fetch("a")
        assertTrue(noteTags.isEmpty())
    }

    @Test
    fun readOnTheTabletTakesTheNoteDown() {
        fetched("a", 1, 4)
        val ids = sync.notifier.shown()["a"].orEmpty().toList()
        assertEquals(3, ids.size)
        runBlocking { sync.mail.actions.markRead(setOf(ids.first()), true) }
        pass(20)
        sync.fetch("a")
        assertEquals(2, noteTags.size)
        assertTrue(ids.first() !in sync.notifier.shown()["a"].orEmpty())
        runBlocking { sync.mail.actions.markRead(ids.drop(1).toSet(), true) }
        pass(20)
        sync.fetch("a")
        assertTrue(noteTags.isEmpty())
        assertTrue(summaryTags.isEmpty())
    }

    @Test
    fun global_switch_on_announces_nothing() {
        app.imap.answer = { FolderState(1, 2, 1) }
        addAccount("a")
        sync.settings.allNotificationsOff = true
        pass(20)
        app.imap.answer = { FolderState(1, 4, 3) }
        sync.fetch("a")
        assertTrue(noteTags.isEmpty())
        assertTrue(summaryTags.isEmpty())
        assertTrue(unannounced("a").isEmpty())
        assertTrue(sync.settings.notify("a"))
    }

    @Test
    fun accountDeletedTakesEverythingWithIt() {
        fetched("a", 1, 4)
        assertTrue(noteTags.isNotEmpty())
        sync.settings.setNotify("a", false)
        sync.delete("a")
        assertTrue(noteTags.isEmpty())
        assertTrue(summaryTags.isEmpty())
        assertNull(manager.getNotificationChannel("mail:a"))
        assertTrue(sync.settings.notify("a"))
    }

    @Test
    fun imapAndPop3Announce() {
        fetched("i", 1, 3)
        app.pop3.answer = { Pop3Listing.Uidls(listOf("a"), null) }
        addAccount("p", POP3)
        pass(20)
        app.pop3.answer = { Pop3Listing.Uidls(listOf("a", "b", "c"), null) }
        sync.fetch("p")
        val shown = sync.notifier.shown()
        assertEquals(2, shown["i"]?.size)
        assertEquals(2, shown["p"]?.size)
    }

    @Test
    fun gmailAndOutlookAnnounceToo() {
        fetched("i", 1, 3)
        app.imap.answer = { FolderState(1, 2, 1) }
        addAccount("g", GMAIL)
        // Outlook goes over Graph, not over IMAP.
        app.graph.add("inbox", START - 1_000)
        assertEquals(SaveResult.SAVED, runBlocking { sync.saveSignIn("o", OUTLOOK) })
        pass(20)
        app.imap.answer = { FolderState(1, 4, 3) }
        sync.fetch("g")
        app.graph.add("inbox", START - 500)
        app.graph.add("inbox", START - 400)
        sync.fetch("o")
        val shown = sync.notifier.shown()
        assertEquals(2, shown["g"]?.size)
        assertEquals(2, shown["o"]?.size)
        assertEquals(setOf("mails:i", "mails:g", "mails:o"), summaryTags.toSet())
    }
}
