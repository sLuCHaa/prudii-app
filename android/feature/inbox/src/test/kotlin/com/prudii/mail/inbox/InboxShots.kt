package com.prudii.mail.inbox

import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.lifecycle.SavedStateHandle
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.MailRepository
import com.prudii.mail.data.db.FolderRole
import com.prudii.mail.ui.PrudiiTheme
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.ParameterizedRobolectricTestRunner.Parameters
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.GraphicsMode

/** Pictures for the eye, not for a comparison. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class InboxShots(private val size: String, private val mode: String) {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val db = testDatabase()
    private val box = TestMailbox(db)
    private val host = FakeHost()

    @Before
    fun setUp() {
        assumeTrue(shotsWanted)
        RuntimeEnvironment.setQualifiers("+$size-$mode")
    }

    @After
    fun tearDown() = db.close()

    /** [prepare] runs before the picture; the clock stands still then, so that a running light can be seen. */
    private fun shot(name: String, fontScale: Float = 1f, prepare: (() -> Unit)? = null) {
        RuntimeEnvironment.setFontScale(fontScale)
        compose.activityRule.scenario.recreate()
        val model = InboxViewModel(MailRepository(db), testActions(db), host, SavedStateHandle(), { NOW }, { ZONE })
        compose.setContent { PrudiiTheme { InboxScreen(model, {}) {} } }
        compose.waitForIdle()
        prepare?.invoke()
        compose.saveShot("task-11", "$name-${size.filter { it.isDigit() || it == 'h' }}-$mode")
    }

    private fun mailbox(vararg synced: String = arrayOf("a", "b", "c")) = runBlocking {
        box.account("a", "Privat", color = 0xFF3B82F6)
        box.account("b", "Arbeit", color = 0xFF10B981)
        box.account("c", "Verein", color = 0xFF8B5CF6)
        val folders = listOf("a", "b", "c").associateWith { box.folder(it, if (it in synced) SYNCED else null) }
        suspend fun mail(
            id: String, from: String, subject: String, at: String, text: String,
            read: Boolean = true, attachment: Boolean = false, starred: Boolean = false,
        ) = box.mail(folders.getValue(id), subject, at(at), from, read, starred, attachment, text)
        mail("b", "Mara Klein", "Vertragsentwurf für die Messe", "2027-01-15T14:28", "Hallo Alex, im Anhang ist der Entwurf, über den wir", false, true)
        mail("a", "Jonas Weber", "Mittagessen am Donnerstag?", "2027-01-15T13:51", "Der neue Ramen-Laden am Fluss hat endlich offen", false)
        mail("a", "Nordwind Reisen", "Deine Buchungsbestätigung", "2027-01-15T12:20", "Lissabon, 14. bis 18. März. Deine Sitzplätze sind")
        mail("a", "Lena Vogt", "Fotos vom Samstag", "2027-01-15T11:30", "Endlich sortiert. Hier sind die besten zwanzig", true, true, true)
        mail("c", "Sam Carstens", "Hallenzeiten im Januar", "2027-01-14T18:00", "Dienstags bleibt es bei 19 Uhr, donnerstags", false)
        mail("a", "Paketzentrum", "Deine Sendung wartet", "2027-01-14T09:00", "Bitte bestätige deine Anschrift innerhalb von")
        mail("a", "Stadtwerke Musterstadt", "Deine Jahresabrechnung", "2027-01-12T09:00", "Guten Tag, deine Abrechnung ist da")
        mail("c", "Ida Sommer", "Kursplan", "2026-11-02T09:00", "Anbei der Plan für das Frühjahr")
    }

    @Test fun upToDate() = mailbox().let { shot("aktuell") }

    @Test fun largeText() = mailbox().let {
        host.change { it.copy(needsLogin = mapOf("b" to at("2027-01-15T09:15"))) }
        shot("schrift200", 2f)
    }

    @Test fun loading() = mailbox().let {
        host.change { it.copy(fetching = setOf("a", "b", "c")) }
        shot("laedt")
    }

    @Test fun offline() = mailbox().let {
        host.change { it.copy(online = false) }
        shot("offline")
    }

    @Test fun login() = mailbox().let {
        host.change { it.copy(needsLogin = mapOf("b" to at("2027-01-15T09:15"))) }
        shot("anmeldung")
    }

    @Test fun paused() = mailbox().let {
        host.change { it.copy(pause = at("2027-01-15T02:10")..at("2027-01-15T07:45")) }
        shot("angehalten")
    }

    @Test fun firstFetch() {
        runBlocking { box.account("w", "Werkstatt", color = 0xFFF59E0B) }
        host.change { it.copy(fetching = setOf("w")) }
        shot("erster-abruf")
    }

    private fun fetch(
        id: String, phase: FetchPhase, done: Int, folders: Int, mails: Int, name: String? = null,
        role: FolderRole = FolderRole.CUSTOM, loaded: Int? = null, total: Int? = null,
    ) = FirstFetch(id, phase, done, folders, mails, name?.let { CurrentFolder(it, role, loaded, total) }, pop3 = false)

    /** Two accounts in their first fetch, as the design shows them. */
    private fun card(name: String, vararg fetches: FirstFetch, open: Boolean = false, before: List<FirstFetch>? = null, fontScale: Float = 1f) {
        runBlocking {
            box.account("m", "Microsoft", color = 0xFF2F74BC)
            box.account("g", "Google", color = 0xFF12857A)
            val folders = listOf("m", "g").map { box.folder(it) }
            box.mail(folders[0], "Fotos vom Wochenende", at("2027-01-15T14:32"), "Lena Vogt", text = "Ich habe die schönsten ausgesucht")
            box.mail(folders[0], "Protokoll vom Dienstag", at("2027-01-15T11:48"), "Tim Aydin", true, text = "Anbei die Punkte, die noch offen sind")
            box.mail(folders[1], "Bestellung bestätigt", at("2027-01-15T10:20"), "Blumen Krause", true, text = "Wir liefern am Donnerstag")
        }
        host.change { it.copy(fetching = fetches.filter { one -> one.phase == FetchPhase.RUNNING }.map { one -> one.accountId }.toSet()) }
        // The light only runs if the clock is stopped before it starts.
        host.firstFetches.value = before ?: fetches.map { if (it.phase == FetchPhase.RUNNING) it.copy(phase = FetchPhase.WAITING) else it }
        shot("karte-$name", fontScale) {
            if (open) compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.Expand)).performClick()
            compose.waitForIdle()
            compose.mainClock.autoAdvance = false
            host.firstFetches.value = fetches.toList()
            compose.mainClock.advanceTimeBy(1_400)
        }
    }

    private val microsoft = fetch("m", FetchPhase.RUNNING, 3, 11, 658, "Archiv", FolderRole.ARCHIVE)
    private val microsoftDone = fetch("m", FetchPhase.DONE, 11, 11, 1204)
    private val google = fetch("g", FetchPhase.RUNNING, 0, 8, 650, "INBOX", FolderRole.INBOX, 650, 1180)
    private val googleWaits = fetch("g", FetchPhase.WAITING, 0, 8, 0)
    private val googleFailed = fetch("g", FetchPhase.FAILED, 3, 8, 1479, "Arbeit", loaded = 150, total = 392)

    @Test fun cardSearching() = card("sucht", fetch("m", FetchPhase.SEARCHING, 0, 0, 0), fetch("g", FetchPhase.WAITING, 0, 0, 0))

    @Test fun cardRunning() = card("laeuft", microsoft, googleWaits)

    @Test fun cardRunningOpen() = card("laeuft-offen", microsoft, googleWaits, open = true)

    @Test fun cardSecond() = card("zweites", microsoftDone, google)

    @Test fun cardSecondOpen() = card("zweites-offen", microsoftDone, google, open = true)

    @Test fun cardFailed() = card("fehler", microsoftDone, googleFailed)

    @Test fun cardFailedOpen() = card("fehler-offen", microsoftDone, googleFailed, open = true)

    @Test fun cardDone() = card("fertig", microsoftDone, fetch("g", FetchPhase.DONE, 8, 8, 2318), before = listOf(microsoftDone, google))

    @Test fun cardManyFolders() = card("60-ordner", fetch("m", FetchPhase.RUNNING, 24, 60, 8412, "Rechnungen", loaded = 40, total = 120), googleWaits)

    @Test fun cardLargeText() = card("schrift200", microsoft, googleWaits, fontScale = 2f)

    @Test fun cardLargeTextOpen() = card("schrift200-offen", microsoftDone, google, open = true, fontScale = 2f)

    @Test fun empty() {
        runBlocking {
            box.account("a", "Privat")
            box.folder("a", onServer = 0)
            box.account("o", "Verein", AccountKind.POP3)
        }
        host.change { it.copy(localOnly = setOf("o")) }
        shot("leer")
    }

    @Test fun onlyOlder() {
        runBlocking {
            box.account("a", "Privat")
            box.folder("a", onServer = 12)
        }
        shot("nur-aeltere")
    }

    @Test fun noAccounts() = shot("keine-konten")

    companion object {
        @JvmStatic
        @Parameters(name = "{0} {1}")
        fun sizes() = listOf("de-w400dp-h800dp-port", "de-w800dp-h1280dp-port", "de-w1280dp-h800dp-land")
            .flatMap { size -> listOf("notnight", "night").map { arrayOf(size, it) } }
    }
}
