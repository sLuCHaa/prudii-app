package com.prudii.mail.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.prudii.mail.data.db.AppDatabase
import com.prudii.mail.data.db.FolderRole
import com.prudii.mail.data.db.MailBodyEntity
import com.prudii.mail.data.db.MailEntity
import com.prudii.mail.data.db.openTestDb
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ScamStoreTest {
    private val day = 24L * 3600 * 1000
    private val now = 100 * day
    private lateinit var db: AppDatabase
    private lateinit var store: ScamStore
    private lateinit var inbox: Map<String, Long>
    private var sent = 0L

    @Before fun setUp() = runBlocking {
        db = openTestDb("scam.db")
        val prefs = ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("app-settings-test", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        store = ScamStore(db, prefs, { now })
        db.account("a")
        val ms = MailStore(db)
        inbox = mapOf("a" to ms.folder(db, "a").id)
        sent = ms.folder(db, "a", "Sent", FolderRole.SENT).id
    }

    @After fun tearDown() { db.close() }

    private suspend fun put(
        folder: Long, from: String, at: Long = now - 30 * day, name: String = "x", html: String? = null, headers: Map<String, String> = emptyMap(),
        recipients: String = "", level: String? = null, uid: String = "${System.nanoTime()}",
    ): Long {
        val id = db.mailDao().insertMail(
            MailEntity(
                accountId = "a", folderId = folder, remoteId = uid, messageId = null, gmailId = null, subject = "s", fromName = name,
                fromAddress = from, recipients = recipients, receivedAt = at, preview = "", read = false, starred = false, attachments = emptyList(),
                headers = headers, scamLevel = level,
            ),
        )
        db.mailDao().insertBody(MailBodyEntity(id, "s", from, "", html))
        return id
    }

    private suspend fun level(id: Long) = db.mailDao().byId(id)!!.scamLevel

    @Test fun contextFromMails() = runBlocking {
        val inboxId = inbox.getValue("a")
        put(sent, "me@studio-halde.example", recipients = "Kunde <kunde@kundenfirma.example>, partner@partner.example")
        repeat(3) { put(inboxId, "n$it@halde-shop.example") }
        repeat(2) { put(inboxId, "info@lieferant.example") }
        put(inboxId, "single@einzel.example")
        val c = store.context()
        assertTrue("halde-shop.example" in c.knownDomains)
        assertTrue("info@lieferant.example" in c.knownAddresses)
        assertFalse("single@einzel.example" in c.knownAddresses)
        assertFalse("einzel.example" in c.knownDomains)
        assertTrue("kunde@kundenfirma.example" in c.knownAddresses)
        assertTrue("partner@partner.example" in c.knownAddresses)
        assertTrue("studio-halde.example" in c.ownDomains)
    }

    @Test fun ownAddressesCountWithoutSentMails() = runBlocking {
        store.ownAddresses = { listOf("Me@Studio-Halde.example") }
        val c = store.context()
        assertTrue("studio-halde.example" in c.ownDomains)
        assertTrue("studio-halde.example" in c.knownDomains)
        assertTrue("me@studio-halde.example" in c.knownAddresses)
    }

    @Test fun flaggedMailsDoNotMakeKnown() = runBlocking {
        val inboxId = inbox.getValue("a")
        repeat(3) { put(inboxId, "n$it@halde-shop.example", level = "warning") }
        repeat(3) { put(inboxId, "m$it@fresh.example", at = now - day) }
        val c = store.context()
        assertFalse("halde-shop.example" in c.knownDomains)
        assertFalse("fresh.example" in c.knownDomains)
    }

    @Test fun checksOnlyInbox() = runBlocking {
        val inboxId = inbox.getValue("a")
        val spam = MailStore(db).folder(db, "a", "Spam", FolderRole.SPAM).id
        val a = put(inboxId, "a@x.example")
        val b = put(spam, "b@x.example")
        val c = put(sent, "me@x.example")
        assertEquals(1, store.checkPending("a"))
        assertNotNull(level(a))
        assertNull(level(b))
        assertNull(level(c))
    }

    @Test fun onlyOnce() = runBlocking {
        put(inbox.getValue("a"), "a@x.example")
        assertEquals(1, store.checkPending("a"))
        assertEquals(0, store.checkPending("a"))
    }

    @Test fun newestFirstAndLimit() = runBlocking {
        val inboxId = inbox.getValue("a")
        val old = put(inboxId, "a@x.example", at = 1)
        val new = put(inboxId, "b@x.example", at = 2)
        assertEquals(1, store.checkPending("a", limit = 1))
        assertNotNull(level(new))
        assertNull(level(old))
    }

    @Test fun linkMismatchRaisesTheLevel() = runBlocking {
        val id = put(inbox.getValue("a"), "a@x.example", html = """<a href="https://evil.example/x">www.shop.example</a>""")
        store.checkPending("a")
        val mail = db.mailDao().byId(id)!!
        assertTrue(mail.scamLevel == "caution" || mail.scamLevel == "warning")
        assertTrue(mail.scamReasons.contains("link_mismatch"))
    }

    @Test fun htmlArrivingLateIsCheckedOnRecheck() = runBlocking {
        // Checked once (without links); the html is stored afterwards.
        val id = put(inbox.getValue("a"), "a@x.example", level = "safe", html = """<a href="https://evil.example/x">www.shop.example</a>""")
        assertFalse(db.mailDao().byId(id)!!.scamReasons.contains("link_mismatch"))
        store.recheck(id)
        assertTrue(db.mailDao().byId(id)!!.scamReasons.contains("link_mismatch"))
    }

    @Test fun bulkMailKeepsItsLinks() = runBlocking {
        val id = put(
            inbox.getValue("a"), "a@x.example", html = """<a href="https://evil.example/x">www.shop.example</a>""",
            headers = mapOf("list-unsubscribe" to "<mailto:u@x.example>"),
        )
        store.checkPending("a")
        assertFalse(db.mailDao().byId(id)!!.scamReasons.contains("link_mismatch"))
    }

    @Test fun allowSenderChecksAgainAndCaseDoesNotMatter() = runBlocking {
        val inboxId = inbox.getValue("a")
        val html = """<a href="https://evil.example/x">www.shop.example</a>"""
        val one = put(inboxId, "Boss@X.example", html = html)
        val two = put(inboxId, "boss@x.example", html = html)
        val other = put(inboxId, "else@x.example", html = html)
        store.checkPending("a")
        assertTrue(db.mailDao().byId(one)!!.scamReasons.contains("link_mismatch"))
        store.allowSender(one)
        for (id in listOf(one, two)) {
            val mail = db.mailDao().byId(id)!!
            assertEquals("none", mail.scamLevel)
            assertFalse(mail.scamReasons.contains("link_mismatch"))
        }
        assertTrue(db.mailDao().byId(other)!!.scamReasons.contains("link_mismatch"))
    }

    @Test fun oldMailWithoutHeaders() = runBlocking {
        val id = put(inbox.getValue("a"), "a@x.example", headers = emptyMap())
        db.mailDao().byId(id)!!.let { assertFalse(it.complete.not() && it.headers.isNotEmpty()) }
        assertEquals(1, store.checkPending("a"))
        assertFalse(db.mailDao().byId(id)!!.scamReasons.contains("auth_fail"))
    }

    @Test fun failureIsQuiet() = runBlocking {
        val bad = put(inbox.getValue("a"), "a@x.example", html = "<a href=\"https://evil.example/x\">www.shop.example</a>")
        val good = put(inbox.getValue("a"), "b@x.example")
        val broken = ScamStore(db, ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("app-settings-test", Context.MODE_PRIVATE), { now }) { id ->
            if (id == bad) error("boom")
        }
        broken.checkPending("a")
        assertNull(level(bad))
        assertNotNull(level(good))
    }

    @Test fun toStringHidesData() {
        assertFalse(store.toString().contains("example"))
    }
}
