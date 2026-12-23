package com.prudii.mail.data

import android.os.Looper
import com.prudii.mail.data.db.AppDatabase
import com.prudii.mail.data.db.FolderRole
import com.prudii.mail.data.db.MailEntity
import com.prudii.mail.data.db.openTestDb
import androidx.room.withTransaction
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class RecipientSuggestionsTest {
    private lateinit var db: AppDatabase
    private val folders = HashMap<FolderRole, Long>()
    private var uid = 0
    private val threads = mutableListOf<Thread>()
    private lateinit var suggestions: RecipientSuggestions

    @Before fun setUp() = runBlocking {
        db = openTestDb("recipients.db")
        db.account("a")
        val store = MailStore(db)
        for (role in listOf(FolderRole.INBOX, FolderRole.SENT, FolderRole.SPAM, FolderRole.TRASH, FolderRole.DRAFTS)) {
            folders[role] = store.folder(db, "a", role.name, role).id
        }
        suggestions = RecipientSuggestions(db.mailDao(), { threads += Thread.currentThread(); listOf("Mario@Example.test") })
    }

    @After fun tearDown() { db.close() }

    private suspend fun put(role: FolderRole, from: String = "", name: String = "", to: String = "", at: Long = 1, level: String? = null) {
        db.mailDao().insertMail(
            MailEntity(
                accountId = "a", folderId = folders.getValue(role), remoteId = "${uid++}", messageId = null, gmailId = null, subject = "s",
                fromName = name, fromAddress = from, recipients = to, receivedAt = at, preview = "", read = true, starred = false,
                attachments = emptyList(), scamLevel = level,
            ),
        )
    }

    private suspend fun typed(text: String) = suggestions.suggest(text).map { it.address }

    @Test fun ranking() = runBlocking {
        repeat(3) { put(FolderRole.INBOX, "mara@example.test", "Mara Klein", at = 10L + it) }
        put(FolderRole.INBOX, "marlen@example.test", "Marlen Böhm", at = 90)
        repeat(5) { put(FolderRole.INBOX, "kai@example.test", "Kai Marten", at = 50L + it) }
        repeat(5) { put(FolderRole.INBOX, "mats@example.test", "Mats", at = 20L + it) }
        repeat(2) { put(FolderRole.INBOX, "maja@example.test", "Maja", at = 99) }
        repeat(2) { put(FolderRole.SENT, from = "me@example.test", to = "mara@example.test, other@example.test", at = 5) }
        put(FolderRole.SENT, from = "me@example.test", to = "marlen@example.test", at = 6)
        // Not offered: spam, trash, drafts, flagged as fraud, own address.
        put(FolderRole.SPAM, "marco@example.test", "Marco")
        put(FolderRole.TRASH, "marta@example.test", "Marta")
        put(FolderRole.DRAFTS, "marit@example.test", "Marit")
        put(FolderRole.INBOX, "marek@example.test", "Marek", level = "warning")
        put(FolderRole.INBOX, "mario@example.test", "Mario")
        assertEquals(
            listOf("mara@example.test", "marlen@example.test", "kai@example.test", "mats@example.test", "maja@example.test"),
            typed("ma"),
        )
        val first = suggestions.suggest("ma").first()
        assertEquals("Mara Klein", first.name)
    }

    @Test fun matchesTheStartOfNameParts() = runBlocking {
        put(FolderRole.INBOX, "mara@example.test", "Mara Klein")
        put(FolderRole.INBOX, "bob@example.test", "Bob")
        assertEquals(listOf("mara@example.test"), typed("kl"))
        assertEquals(listOf("mara@example.test"), typed("KLEIN"))
        assertEquals(listOf("mara@example.test"), typed("mara kl"))
        assertEquals(emptyList<String>(), typed("ara"))
        assertEquals(emptyList<String>(), typed("lein"))
        assertEquals(emptyList<String>(), typed("   "))
        assertEquals(listOf("bob@example.test"), typed("bob@ex"))
    }

    @Test fun addressesOfSentMailsAreOfferedWithoutName() = runBlocking {
        put(FolderRole.SENT, from = "me@example.test", to = "Zoe@Example.test")
        assertEquals(listOf("Zoe@Example.test"), typed("zo"))
    }

    @Test fun wildcardsAreOrdinaryCharacters() = runBlocking {
        put(FolderRole.INBOX, "a_b@example.test", "")
        put(FolderRole.INBOX, "axb@example.test", "")
        put(FolderRole.INBOX, "100%@example.test", "")
        put(FolderRole.INBOX, "1000@example.test", "")
        put(FolderRole.INBOX, "back\\slash@example.test", "")
        assertEquals(listOf("a_b@example.test"), typed("a_"))
        assertEquals(listOf("100%@example.test"), typed("100%"))
        assertEquals(emptyList<String>(), typed("%"))
        assertEquals(emptyList<String>(), typed("_"))
        assertEquals(listOf("back\\slash@example.test"), typed("back\\"))
    }

    @Test fun writtenToCountsForAnyNumberOfNameMatches() = runBlocking {
        for (i in 1..30) repeat(40 - i) { put(FolderRole.INBOX, "p$i@example.test", "Klein $i", at = 10) }
        put(FolderRole.INBOX, "p31@example.test", "Klein 31", at = 10)
        put(FolderRole.SENT, from = "me@example.test", to = "p31@example.test", at = 5)
        assertEquals("p31@example.test", typed("klein").first())
    }

    @Test fun fast() = runBlocking {
        db.withTransaction {
            for (i in 0 until 40_000) put(FolderRole.INBOX, "p${i % 3000}@example.test", "Person ${i % 3000} Mueller", at = i.toLong())
            for (i in 0 until 10_000) put(FolderRole.SENT, from = "me@example.test", to = "p${i % 3000}@example.test, q$i@example.test", at = i.toLong())
        }
        suggestions.suggest("p12")
        var found = suggestions.suggest("p12")
        var millis = Long.MAX_VALUE
        repeat(3) {
            val start = System.nanoTime()
            found = suggestions.suggest("p12")
            millis = minOf(millis, (System.nanoTime() - start) / 1_000_000)
        }
        assertEquals(8, found.size)
        assertTrue("took $millis ms", millis < 300)
        val main = Looper.getMainLooper().thread
        assertTrue(threads.isNotEmpty())
        assertTrue(threads.none { it === main })
        assertNotEquals(Thread.currentThread(), threads.last())
    }
}
