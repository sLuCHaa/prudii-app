package com.prudii.mail.mail.imap

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.icegreen.greenmail.util.GreenMail
import com.icegreen.greenmail.util.ServerSetup
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.MailStore
import com.prudii.mail.data.SyncResult
import com.prudii.mail.data.db.AccountEntity
import com.prudii.mail.data.db.AppDatabase
import jakarta.mail.Flags
import jakarta.mail.Message
import jakarta.mail.Session
import jakarta.mail.internet.InternetAddress
import jakarta.mail.internet.MimeMessage
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Date
import java.util.Properties
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

private const val CLOCK = 1_800_000_000_000L
private val TODAY = LocalDate.ofInstant(Instant.ofEpochMilli(CLOCK), ZoneOffset.UTC)

/**
 * GreenMail brings its own certificate, and this test runs in Robolectric's class loader, where [TestTls] may have made
 * another one for the same JVM. The server is on localhost and made by the test, so it is trusted as it is.
 */
private val trustingSockets: javax.net.ssl.SSLSocketFactory = javax.net.ssl.SSLContext.getInstance("TLS").apply {
    init(
        null,
        arrayOf<javax.net.ssl.TrustManager>(
            object : javax.net.ssl.X509TrustManager {
                override fun checkClientTrusted(chain: Array<java.security.cert.X509Certificate>, authType: String) = Unit
                override fun checkServerTrusted(chain: Array<java.security.cert.X509Certificate>, authType: String) = Unit
                override fun getAcceptedIssuers(): Array<java.security.cert.X509Certificate> = emptyArray()
            },
        ),
        null,
    )
}.socketFactory

/** The whole way: ImapSyncer, the real SessionMailbox over TLS, and GreenMail as the server. */
@RunWith(RobolectricTestRunner::class)
class ImapSyncerGreenMailTest {
    private lateinit var db: AppDatabase
    private lateinit var server: GreenMail
    private lateinit var store: MailStore
    private lateinit var syncer: ImapSyncer
    private var now = CLOCK
    private var trouble: Any? = null

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase("greenmail-syncer.db")
        db = Room.databaseBuilder(context, AppDatabase::class.java, "greenmail-syncer.db").allowMainThreadQueries().build()
        runBlocking { db.accountDao().insertAccount(AccountEntity("a", AccountKind.IMAP, "a", 0, 0)) }
        server = GreenMail(ServerSetup(0, "localhost", ServerSetup.PROTOCOL_IMAPS)).also { it.start() }
        server.setUser("user@example.org", "user", "secret")
        val config = ImapConfig("localhost", server.imaps.port, "user", ImapAuth.Password("secret"))
        val client = AngusImapClient(trustingSockets, ImapTimeouts()) { System.nanoTime() / 1_000_000 }
        store = MailStore(db)
        syncer = ImapSyncer(client, ImapConfigLookup { config }, store, db, { now }, { trouble = it })
    }

    @After
    fun tearDown() {
        server.stop()
        db.close()
    }

    /** [arrived] is the server's INTERNALDATE, [header] the Date header of the mail itself. */
    private fun deliver(subject: String, arrived: LocalDate, header: Date? = null, read: Boolean = false): Long {
        val message = MimeMessage(Session.getInstance(Properties())).apply {
            setFrom(InternetAddress("sender@example.org"))
            setRecipient(Message.RecipientType.TO, InternetAddress("user@example.org"))
            setSubject(subject)
            setText("text of $subject")
            sentDate = header ?: Date.from(arrived.atTime(12, 0).toInstant(ZoneOffset.UTC))
            saveChanges()
        }
        val user = server.userManager.getUser("user")
        val inbox = server.managers.imapHostManager.getInbox(user)
        val flags = Flags().apply { if (read) add(Flags.Flag.SEEN) }
        return inbox.appendMessage(message, flags, Date.from(arrived.atTime(12, 0).toInstant(ZoneOffset.UTC)))
    }

    private fun sync(): SyncResult = runBlocking { syncer.sync("a").also { if (it is SyncResult.Ok) store.announced(store.unannounced("a")) } }.also {
        if (it == SyncResult.Failed) org.junit.Assert.fail("the sync failed, trouble: $trouble")
    }

    private fun stored() = runBlocking {
        val inbox = db.folderDao().folders("a").first { it.path == "INBOX" }
        db.mailDao().inRange(inbox.id, 0, Long.MAX_VALUE)
    }

    private fun subjects() = stored().map { it.subject }.sorted()

    @Test
    fun firstFetchThenNewAndChangedMails() {
        deliver("one", TODAY.minusDays(3))
        deliver("two", TODAY.minusDays(2), read = true)
        assertEquals(SyncResult.Ok(0), sync())
        assertEquals(listOf("one", "two"), subjects())

        deliver("three", TODAY)
        deliver("four", TODAY, read = true)
        assertEquals("only the unread one is new", SyncResult.Ok(1), sync())
        assertEquals(listOf("four", "one", "three", "two"), subjects())
        assertEquals(listOf("four", "two"), stored().filter { it.read }.map { it.subject }.sorted())

        // A flag set on the server by someone else shows up in the next run.
        val one = stored().first { it.subject == "one" }
        runBlocking {
            AngusImapClient(trustingSockets, ImapTimeouts()) { System.nanoTime() / 1_000_000 }
                .mailbox(ImapConfig("localhost", server.imaps.port, "user", ImapAuth.Password("secret"))) {
                    open("INBOX", writable = true)
                    setFlag(one.remoteId!!.toLong(), MailFlag.SEEN, true)
                }
        }
        assertEquals(SyncResult.Ok(0), sync())
        assertTrue(stored().first { it.subject == "one" }.read)
    }

    @Test
    fun day90IsInsideDay91IsOut() {
        deliver("day89", TODAY.minusDays(89))
        deliver("day90", TODAY.minusDays(90))
        deliver("day91", TODAY.minusDays(91))
        assertEquals(SyncResult.Ok(0), sync())
        assertEquals(listOf("day89", "day90"), subjects())
    }

    @Test
    fun theWindowFollowsTheServerDateNotTheDateHeader() {
        val ancient = Date.from(TODAY.minusDays(400).atTime(12, 0).toInstant(ZoneOffset.UTC))
        val recent = Date.from(TODAY.minusDays(1).atTime(12, 0).toInstant(ZoneOffset.UTC))
        // Arrived long ago, but claims to be from yesterday: outside the window.
        deliver("old-arrival", TODAY.minusDays(120), header = recent)
        // Arrived on day 90, claims to be very old: inside, and it shows the date it claims.
        deliver("late-arrival", TODAY.minusDays(90), header = ancient)
        assertEquals(SyncResult.Ok(0), sync())
        assertEquals(listOf("late-arrival"), subjects())
        assertEquals(ancient.time, stored().single().receivedAt)
    }
}
