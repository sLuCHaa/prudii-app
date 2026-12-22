package com.prudii.mail.inbox

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.SavedStateHandle
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.MailRepository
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

    private fun shot(name: String, fontScale: Float = 1f) {
        RuntimeEnvironment.setFontScale(fontScale)
        compose.activityRule.scenario.recreate()
        val model = InboxViewModel(MailRepository(db), testActions(db), host, SavedStateHandle(), { NOW }, { ZONE })
        compose.setContent { PrudiiTheme { InboxScreen(model, {}) {} } }
        compose.waitForIdle()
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

    @Test fun empty() {
        runBlocking {
            box.account("a", "Privat")
            box.folder("a", onServer = 0)
            box.account("o", "Verein", AccountKind.OUTLOOK)
        }
        host.change { it.copy(countOnly = setOf("o")) }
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
