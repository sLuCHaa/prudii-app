package com.prudii.mail

import android.app.Notification
import android.app.NotificationManager
import android.service.notification.StatusBarNotification
import com.prudii.mail.data.MAX_CHECKS
import com.prudii.mail.data.OutboxItem
import com.prudii.mail.data.db.OutboxEntity
import com.prudii.mail.data.db.OutboxState
import com.prudii.mail.rules.Recipient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import androidx.test.core.app.ApplicationProvider

/**
 * Runs on a plain application: the test app starts an `AppSync` of its own, whose notifier takes away every `outbox:` note
 * it finds when it has nothing open. That raced with the notes posted here and made `onceEach` and `onlyWhenTheAppIsNotOpen` fail now and then.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
class OutboxNotifierTest {
    private val app: android.content.Context get() = ApplicationProvider.getApplicationContext()
    private lateinit var notifier: OutboxNotifier
    private val now = 10_000_000L
    private val manager get() = app.getSystemService(NotificationManager::class.java)

    @Before
    fun setUp() {
        notifier = OutboxNotifier(app, AppSettings(app)) { if (it == "a") "Work" else "Other" }
    }

    private val notes: List<StatusBarNotification>
        get() = manager.activeNotifications.filter { it.tag?.startsWith("outbox:") == true }

    private fun item(id: Long, state: OutboxState, account: String = "a", checks: Int = 0, changedAt: Long = 1_000L) = OutboxItem(
        OutboxEntity(
            id = id, accountId = account, draftId = id, messageId = "<m$id@example.test>", source = "$id.eml", state = state, owner = null,
            handedOver = state == OutboxState.UNCERTAIN, attempts = 0, checks = checks, notBefore = 0, reason = null, remoteId = null,
            remoteReady = false, filed = false, queuedAt = 0, changedAt = changedAt,
        ),
        listOf(Recipient("secret@example.test")), "Geheimer Betreff", 10,
    )

    private fun text(n: StatusBarNotification, key: String) = n.notification.extras.getCharSequence(key)?.toString().orEmpty()

    private fun everything(n: StatusBarNotification): String {
        val x = n.notification.extras
        val parts = listOf(Notification.EXTRA_TITLE, Notification.EXTRA_TEXT, Notification.EXTRA_BIG_TEXT, Notification.EXTRA_SUB_TEXT)
            .map { text(n, it) }
        val public = n.notification.publicVersion?.extras
        return (parts + listOfNotNull(public?.getCharSequence(Notification.EXTRA_TITLE)?.toString(), public?.getCharSequence(Notification.EXTRA_TEXT)?.toString()) +
            x.keySet().toString()).joinToString("|")
    }

    @Test
    fun onceEach() {
        val failed = item(1, OutboxState.FAILED)
        val asks = item(2, OutboxState.UNCERTAIN, checks = MAX_CHECKS)
        notifier.update(listOf(failed, asks), now, appOpen = false)

        val note = notes.single()
        assertEquals(4, note.id)
        assertEquals("outbox:a", note.tag)
        assertEquals("1 mail was not sent", text(note, Notification.EXTRA_TITLE))
        assertTrue(text(note, Notification.EXTRA_BIG_TEXT), text(note, Notification.EXTRA_BIG_TEXT).contains("It is not clear whether 1 mail arrived"))
        assertEquals("Work", text(note, Notification.EXTRA_TEXT))

        // The user swipes it away; the next run tells nothing new, so nothing comes back.
        manager.cancel("outbox:a", 4)
        notifier.update(listOf(failed, asks), now + 1_000, appOpen = false)
        assertTrue(notes.isEmpty())

        // A new mail in trouble is told.
        notifier.update(listOf(failed, asks, item(3, OutboxState.FAILED)), now + 2_000, appOpen = false)
        assertEquals("2 mails were not sent", text(notes.single(), Notification.EXTRA_TITLE))

        // Another state of the same mail is new again (sent again and failed again).
        manager.cancel("outbox:a", 4)
        notifier.update(listOf(failed.copy(mail = failed.mail.copy(changedAt = 5_000L)), asks, item(3, OutboxState.FAILED)), now + 3_000, appOpen = false)
        assertEquals(1, notes.size)
    }

    @Test
    fun unclearAloneAndGoneWhenDone() {
        notifier.update(listOf(item(2, OutboxState.UNCERTAIN, checks = MAX_CHECKS)), now, appOpen = false)
        assertEquals("It is not clear whether 1 mail arrived", text(notes.single(), Notification.EXTRA_TITLE))

        // Nothing open any more: the note goes, and so does what it remembers.
        notifier.update(emptyList(), now + 1_000, appOpen = false)
        assertTrue(notes.isEmpty())
        notifier.update(listOf(item(2, OutboxState.UNCERTAIN, checks = MAX_CHECKS)), now + 2_000, appOpen = false)
        assertEquals(1, notes.size)
    }

    @Test
    fun notAskedYetIsNotTold() {
        // UNCERTAIN, still being looked for: not an item for the user yet.
        notifier.update(listOf(item(2, OutboxState.UNCERTAIN, checks = 0, changedAt = now), item(3, OutboxState.QUEUED), item(4, OutboxState.SENT)), now, appOpen = false)
        assertTrue(notes.isEmpty())
    }

    @Test
    fun onlyWhenTheAppIsNotOpen() {
        notifier.update(listOf(item(1, OutboxState.FAILED)), now, appOpen = true)
        assertTrue(notes.isEmpty())
        notifier.update(listOf(item(1, OutboxState.FAILED)), now + 1_000, appOpen = false)
        assertEquals(1, notes.size)
    }

    @Test
    fun opensTheOutbox() {
        notifier.update(listOf(item(1, OutboxState.FAILED)), now, appOpen = false)
        val intent = shadowOfIntent(notes.single().notification)
        assertNotNull(intent)
        assertEquals("a", intent!!.getStringExtra(EXTRA_OPEN_OUTBOX))
        assertEquals(MainActivity::class.java.name, intent.component?.className)
    }

    @Test
    fun noDetails() {
        notifier.update(listOf(item(1, OutboxState.FAILED), item(2, OutboxState.UNCERTAIN, checks = MAX_CHECKS)), now, appOpen = false)
        val all = everything(notes.single())
        assertFalse(all, all.contains("secret@example.test"))
        assertFalse(all, all.contains("Geheimer Betreff"))
        assertFalse(all, all.contains("m1@example.test"))
        // The lock screen sees no account name either.
        assertFalse(notes.single().notification.publicVersion?.extras?.getCharSequence(Notification.EXTRA_TEXT)?.contains("Work") == true)
    }

    @Test
    fun noAddressInPlaceOfAName() {
        // No name was given and the title falls back to the login: the note must not carry it.
        for (given in listOf("anna@example.test", "", "  ")) {
            val bare = OutboxNotifier(app, AppSettings(app)) { given }
            bare.update(listOf(item(1, OutboxState.FAILED)), now, appOpen = false)
            val all = everything(notes.single())
            assertFalse(all, all.contains("anna"))
            assertFalse(all, all.contains("@"))
            assertEquals("1 mail was not sent", text(notes.single(), Notification.EXTRA_TITLE))
            bare.forget("a")
        }
    }

    @Test
    fun forgetRemovesNoteAndMemory() {
        notifier.update(listOf(item(1, OutboxState.FAILED)), now, appOpen = false)
        notifier.forget("a")
        assertTrue(notes.isEmpty())
        notifier.update(listOf(item(1, OutboxState.FAILED)), now, appOpen = false)
        assertEquals(1, notes.size)
    }

    private fun shadowOfIntent(n: Notification) =
        org.robolectric.Shadows.shadowOf(n.contentIntent).savedIntent
}
