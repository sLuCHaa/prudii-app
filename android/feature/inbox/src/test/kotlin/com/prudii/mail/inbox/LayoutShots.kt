package com.prudii.mail.inbox

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.adaptive.Posture
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.SavedStateHandle
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.MailRepository
import com.prudii.mail.data.MailScope
import com.prudii.mail.data.db.FolderRole
import com.prudii.mail.ui.PrudiiTheme
import com.prudii.mail.ui.SyncEnd
import com.prudii.mail.ui.SyncRun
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

private const val LETTER = """Hallo Alex,

im Anhang ist der Entwurf, über den wir am Montag gesprochen haben. Die Standgebühr ist jetzt auf zwei Raten verteilt, wie du es wolltest.

Bitte sieh dir besonders Abschnitt 4 an. Dort geht es um den Aufbau am Vorabend.

Wenn alles passt, schicke ich die Unterlagen am Freitag los.

Viele Grüße
Mara"""

/** Folders, list and mail together; pictures for the eye, not for a comparison. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LayoutShots(private val size: String, private val mode: String) {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val db = testDatabase()
    private val box = TestMailbox(db)
    private val host = FakeHost()
    private lateinit var model: InboxViewModel
    private var letter = 0L

    @Before
    fun setUp() {
        assumeTrue(shotsWanted)
        RuntimeEnvironment.setQualifiers("+$size-$mode")
    }

    @After
    fun tearDown() = db.close()

    private fun shot(name: String, fontScale: Float = 1f, steps: () -> Unit = {}) {
        RuntimeEnvironment.setFontScale(fontScale)
        compose.activityRule.scenario.recreate()
        model = InboxViewModel(MailRepository(db), testActions(db), host, SavedStateHandle(), { NOW }, { ZONE })
        compose.setContent { PrudiiTheme { MailLayout(model, Posture()) } }
        compose.waitForIdle()
        steps()
        compose.waitForIdle()
        compose.saveShot("task-12", "$name-${size.filter { it.isDigit() || it == 'h' }}-$mode")
    }

    private fun menu() = compose.onNodeWithContentDescription("Menü").performClick()

    private fun mailbox(vararg accounts: String = arrayOf("a", "b", "c")) = runBlocking {
        val names = mapOf("a" to "Privat", "b" to "Arbeit", "c" to "Verein")
        val colors = mapOf("a" to 0xFF3B82F6, "b" to 0xFF10B981, "c" to 0xFF8B5CF6)
        for (id in accounts) {
            box.account(id, names.getValue(id), color = colors.getValue(id))
            val inbox = box.folder(id)
            val roles = listOf(FolderRole.SENT, FolderRole.DRAFTS, FolderRole.ARCHIVE, FolderRole.TRASH)
            for (role in roles) box.folder(id, role = role, path = role.name, onServer = 0)
            val spam = box.folder(id, role = FolderRole.SPAM, path = "Junk")
            box.mail(spam, "Gewonnen", from = "Lotto", read = false)
            box.mail(inbox, "Mittagessen am Donnerstag?", at("2027-01-15T13:51"), "Jonas Weber", text = "Der neue Ramen-Laden am Fluss hat")
            box.mail(inbox, "Fotos vom Samstag", at("2027-01-14T11:30"), "Lena Vogt", read = true, text = "Endlich sortiert. Hier sind")
            if (id != "a") continue
            val own = box.folder(id, role = FolderRole.CUSTOM, path = "Messe 2027")
            box.folder(id, role = FolderRole.CUSTOM, path = "Rechnungen")
            box.mail(own, "Standplan", from = "Mara Klein")
            letter = box.mail(
                inbox, "Vertragsentwurf für die Messe", at("2027-01-15T14:28"), "Mara Klein",
                attachment = true, text = LETTER, to = "Alex Winter <alex@example.org>, Sam Carstens <sam@example.org>",
            )
        }
    }

    /** The fetch from the start to the end: the line under the title and the rows of the accounts. */
    @Test fun fetching() = mailbox().let {
        shot("abruf-0-ruhe") {
            if (compose.onAllNodesWithContentDescription("Menü").fetchSemanticsNodes().isNotEmpty()) menu()
            compose.waitForIdle()
            compose.mainClock.autoAdvance = false
            fun save(step: String, millis: Long, runs: Map<String, SyncRun>) {
                host.change { it.copy(runs = runs, fetching = runs.filterValues(SyncRun::running).keys, failing = runs.filterValues { it.last == SyncEnd.TROUBLE }.keys) }
                repeat(5) { compose.waitForIdle(); Thread.sleep(20) }
                compose.mainClock.advanceTimeBy(millis)
                compose.saveShot("task-12", "abruf-$step-${size.filter { it.isDigit() || it == 'h' }}-$mode")
            }
            val on = SyncRun(running = true, asked = true)
            save("1-laeuft", 700, mapOf("a" to on, "b" to on, "c" to on))
            save("2-laeuft", 400, mapOf("a" to on, "b" to on, "c" to on))
            val new = SyncRun(ended = 1, arrived = 3, last = SyncEnd.OK)
            save("3-fuellt", 110, mapOf("a" to new, "b" to on, "c" to on))
            save("4-eins-fertig", 220, mapOf("a" to new, "b" to on, "c" to on))
            save("5-fertig-fehler", 320, mapOf("a" to new, "b" to SyncRun(ended = 1, last = SyncEnd.OK), "c" to SyncRun(ended = 1, last = SyncEnd.TROUBLE)))
            compose.mainClock.advanceTimeBy(3_000)
            compose.mainClock.autoAdvance = true
        }
    }

    @Test fun nothingOpen() = mailbox().let { shot("liste") }

    @Test fun mail() = mailbox().let { shot("mail") { model.openMail(letter) } }

    @Test fun mailLarge() = mailbox().let { shot("mail-schrift200", 2f) { model.openMail(letter) } }

    @Test fun mailGone() = mailbox().let {
        shot("mail-weg") {
            model.openMail(letter)
            compose.waitForIdle()
            runBlocking { box.remove(letter) }
        }
    }

    @Test fun menuOfAll() = mailbox().let { shot("ordner-alle") { menu() } }

    @Test fun menuLarge() = mailbox().let { shot("ordner-schrift200", 2f) { menu() } }

    @Test fun menuOfOne() = mailbox().let {
        shot("ordner-konto") {
            model.choose("a")
            menu()
        }
    }

    @Test fun menuOfTheOnlyAccount() = mailbox("a").let { shot("ordner-ein-konto") { menu() } }

    /** From the first touch to the end of arranging, one picture after the other. */
    private fun arranging(name: String, fontScale: Float = 1f, entry: String = "Alle Archiv", rows: Float = -1.6f) = shot("$name-fertig", fontScale) {
        fun save(step: String) = compose.saveShot("task-12", "$name-$step-${size.filter { it.isDigit() || it == 'h' }}-$mode")
        menu()
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        val held = if (entry == "Konto") compose.onNode(hasText("Verein") and hasClickAction()) else compose.onNodeWithContentDescription(entry)
        val height = held.fetchSemanticsNode().size.height
        held.performTouchInput { down(center) }
        compose.mainClock.advanceTimeBy(500)
        save("1-gehoben")
        compose.mainClock.advanceTimeBy(600)
        compose.onRoot().performTouchInput { repeat(10) { moveBy(Offset(0f, height * rows / 10)) } }
        compose.mainClock.advanceTimeBy(96)
        save("2-gezogen")
        compose.mainClock.advanceTimeBy(800)
        save("3-nachbarn")
        compose.onRoot().performTouchInput { up() }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        save("4-abgelegt")
        compose.onNodeWithText("Fertig").performClick()
    }

    @Test fun menuArranged() = mailbox().let { arranging("anordnen") }

    @Test fun menuArrangedLarge() = mailbox().let { arranging("anordnen-schrift200", 2f) }

    @Test fun menuArrangedAccounts() = mailbox().let { arranging("anordnen-konten", entry = "Konto") }

    @Test fun menuWithStates() {
        mailbox()
        runBlocking { box.account("o", "Outlook-Konto", AccountKind.POP3, color = 0xFFF59E0B) }
        host.change { it.copy(localOnly = setOf("o"), fetching = setOf("a"), needsLogin = mapOf("b" to null)) }
        shot("ordner-zustaende") { menu() }
    }

    @Test fun emptyTrash() = mailbox().let {
        shot("papierkorb-leer") { model.open(MailScope.AllOf(FolderRole.TRASH)) }
    }

    /** The button for a new mail: with its word at the top of the list, as an icon further down. */
    @Test fun composeButton() {
        // It sets its own sizes, so it runs once for light and once for dark.
        assumeTrue(size == sizes().first()[0])
        mailbox("a")
        runBlocking {
            val inbox = db.folderDao().folders("a").first { it.role == FolderRole.INBOX }
            repeat(25) { box.mail(inbox, "Protokoll Nummer $it", at("2027-01-13T10:00") - it * 3_600_000L, "Jonas Weber", read = true) }
        }
        model = InboxViewModel(MailRepository(db), testActions(db), host, SavedStateHandle(), { NOW }, { ZONE })
        for (width in listOf("w400dp-h800dp-port", "w700dp-h900dp-port", "w800dp-h1280dp-port", "w1280dp-h800dp-land")) {
            for (language in listOf("de", "ru", "zh")) for (scale in listOf(1f, 2f)) {
                RuntimeEnvironment.setQualifiers("+$language-$width-$mode")
                RuntimeEnvironment.setFontScale(scale)
                compose.activityRule.scenario.recreate()
                compose.activityRule.scenario.onActivity {
                    it.setContent { PrudiiTheme { MailLayout(model, Posture(), onCompose = {}) } }
                }
                compose.waitForIdle()
                // The new activity brings the list back where the last picture left it.
                compose.onNodeWithTag(MAIL_LIST).performScrollToIndex(0)
                compose.waitForIdle()
                val name = "$language-${width.substringBefore('-')}-schrift${(scale * 100).toInt()}-$mode"
                compose.saveShot("compose-button", "$name-oben")
                compose.onNodeWithTag(MAIL_LIST).performScrollToIndex(12)
                compose.waitForIdle()
                compose.saveShot("compose-button", "$name-unten")
            }
        }
    }

    companion object {
        @JvmStatic
        @Parameters(name = "{0} {1}")
        fun sizes() = InboxShots.sizes()
    }
}
