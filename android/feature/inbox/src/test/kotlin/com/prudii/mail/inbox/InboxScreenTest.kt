package com.prudii.mail.inbox

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.MailRepository
import com.prudii.mail.data.MailScope
import com.prudii.mail.data.OlderResult
import com.prudii.mail.data.db.FolderEntity
import com.prudii.mail.data.db.FolderRole
import com.prudii.mail.ui.Appearance
import com.prudii.mail.ui.ClockMode
import com.prudii.mail.ui.PrudiiTheme
import com.prudii.mail.ui.SyncEnd
import com.prudii.mail.ui.SyncRun
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@Config(qualifiers = "de-w400dp-h800dp")
class PhoneInboxScreenTest : InboxScreenTest()

@Config(qualifiers = "de-w700dp-h900dp")
class SmallTabletInboxScreenTest : InboxScreenTest()

@Config(qualifiers = "de-w1280dp-h800dp-land")
class TabletInboxScreenTest : InboxScreenTest()

@Config(qualifiers = "de-w400dp-h800dp")
class LargeFontInboxScreenTest : InboxScreenTest(fontScale = 2f)

@RunWith(RobolectricTestRunner::class)
abstract class InboxScreenTest(private val fontScale: Float = 1f) {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val db = testDatabase()
    private val box = TestMailbox(db)
    private val host = FakeHost()
    private val opened = mutableListOf<Long>()
    private var now = NOW
    private lateinit var model: InboxViewModel

    @After
    fun close() = db.close()

    private fun seed(block: suspend TestMailbox.() -> Unit) = runBlocking { box.block() }

    private fun show(appearance: Appearance = Appearance(), setContent: (@Composable () -> Unit) -> Unit = compose::setContent) {
        model = InboxViewModel(MailRepository(db), testActions(db), host, SavedStateHandle(), { now }, { ZONE })
        setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                PrudiiTheme(appearance = appearance) { InboxScreen(model, navigation = {}, onOpen = { opened += it }) }
            }
        }
        compose.waitForIdle()
    }

    private fun text(text: String) = compose.onNodeWithText(text)
    private fun button(text: String) = compose.onNode(hasText(text) and hasClickAction())

    /** With large text, the banner scrolls with the list. */
    private fun bannerButton(text: String) = button(text).also { if (fontScale > 1) it.performScrollTo() }
    private fun label(label: String) = compose.onNodeWithContentDescription(label)
    private fun list() = compose.onNode(hasScrollToIndexAction())
    private fun inList(text: String): SemanticsNodeInteraction {
        list().performScrollToNode(hasText(text))
        return text(text).assertIsDisplayed()
    }

    private suspend fun TestMailbox.arbeit(syncedAt: Long? = SYNCED, onServer: Int? = null): FolderEntity {
        account("a", "Arbeit")
        return folder("a", syncedAt, onServer = onServer)
    }

    @Test
    fun upToDate() {
        seed {
            val folder = arbeit()
            mail(folder, "Vertragsentwurf", at("2027-01-15T14:28"))
            mail(folder, "Hallenzeiten", at("2027-01-14T10:00"))
            mail(folder, "Jahresabrechnung", at("2027-01-12T10:00"))
            mail(folder, "Kursplan", at("2026-12-01T10:00"))
        }
        show()
        text("Posteingang").assertIsDisplayed()
        text("Alle Konten · 14:32 synchronisiert").assertIsDisplayed()
        button("Alle").assertIsSelected()
        for (group in listOf("Heute", "Gestern", "Letzte Woche", "Älter")) inList(group)
        label("Jetzt abrufen").performClick()
        assertEquals(listOf("fetchAll"), host.calls)
    }

    @Test
    fun row_grows_with_large_font_in_compact() {
        seed { mail(arbeit(), "Vertragsentwurf", at("2027-01-15T14:28")) }
        show(Appearance(density = com.prudii.mail.ui.Density.COMPACT))
        val height = compose.onNode(hasContentDescription("Vertragsentwurf", substring = true)).fetchSemanticsNode().size.height
        with(compose.density) {
            // Never lower than the density says; with large text the content makes it taller than even the widest density.
            assertTrue(height >= 74.dp.toPx())
            if (fontScale > 1f) assertTrue(height > 94.dp.toPx())
        }
    }

    @Test
    fun density_sets_the_lowest_row() {
        seed { mail(arbeit(), "Vertragsentwurf", at("2027-01-15T14:28")) }
        show(Appearance(density = com.prudii.mail.ui.Density.SPACIOUS))
        val height = compose.onNode(hasContentDescription("Vertragsentwurf", substring = true)).fetchSemanticsNode().size.height
        with(compose.density) { assertTrue(height >= 94.dp.toPx()) }
    }

    @Test
    fun clock_mode_sets_12_or_24_hours() {
        seed { mail(arbeit(), "Vertragsentwurf", at("2027-01-15T14:28")) }
        show(Appearance(clock = ClockMode.H12))
        compose.onNode(hasContentDescription("2:28", substring = true)).assertExists()
    }

    @Test
    fun clock_mode_24_hours() {
        seed { mail(arbeit(), "Vertragsentwurf", at("2027-01-15T14:28")) }
        show(Appearance(clock = ClockMode.H24))
        compose.onNode(hasContentDescription("14:28", substring = true)).assertExists()
    }

    @Test
    fun title_is_all_inboxes() {
        seed {
            mail(arbeit(), "Vertragsentwurf")
            account("b", "Privat")
            folder("b")
        }
        show()
        text("Alle Posteingänge").assertIsDisplayed()
        text("Posteingang").assertDoesNotExist()
        compose.onNode(hasText("2 Konten", substring = true)).assertIsDisplayed()
    }

    @Test
    fun loading() {
        seed { mail(arbeit(), "Vertragsentwurf") }
        host.change { it.copy(fetching = setOf("a")) }
        show()
        text("Synchronisiere…").assertIsDisplayed()
        list().performScrollToNode(hasContentDescription("Vertragsentwurf", substring = true))
    }

    @Test
    fun newMailIsToldAfterTheFetch() {
        seed { mail(arbeit(), "Vertragsentwurf") }
        show()
        host.change { it.copy(fetching = setOf("a"), runs = mapOf("a" to SyncRun(running = true))) }
        compose.waitForIdle()
        text("3 neue Mails").assertDoesNotExist()
        host.change { it.copy(fetching = emptySet(), runs = mapOf("a" to SyncRun(ended = 1, arrived = 3, last = SyncEnd.OK))) }
        compose.waitForIdle()
        text("3 neue Mails").assertIsDisplayed()
        compose.mainClock.advanceTimeBy(2_500)
        text("3 neue Mails").assertDoesNotExist()
    }

    @Test
    fun offline() {
        seed { mail(arbeit(), "Vertragsentwurf") }
        host.change { it.copy(online = false) }
        show()
        text("Offline · Stand 14:32").assertIsDisplayed()
        text("Keine Internetverbindung").assertIsDisplayed()
        text("Du kannst gespeicherte Mails weiter lesen.").assertExists()
        bannerButton("Erneut versuchen").performClick()
        assertEquals(listOf("fetchAll"), host.calls)
    }

    @Test
    fun loginExpired() {
        seed {
            arbeit(syncedAt = at("2027-01-15T09:00"))
            for (id in listOf("b", "c")) {
                account(id, id)
                folder(id)
            }
        }
        host.change { it.copy(needsLogin = mapOf("a" to at("2027-01-15T09:15"))) }
        show()
        text("2 von 3 Konten aktuell · 14:32").assertIsDisplayed()
        text("Arbeit: Anmeldung abgelaufen").assertIsDisplayed()
        text("Seit 09:15 kommen aus diesem Konto keine neuen Mails.").assertExists()
        bannerButton("Neu anmelden").performClick()
        assertEquals(listOf("signInAgain a"), host.calls)
        button("Später").performClick()
        text("Arbeit: Anmeldung abgelaufen").assertDoesNotExist()
        text("2 von 3 Konten aktuell · 14:32").assertIsDisplayed()
    }

    @Test
    fun loginExpiredAtAnUnknownTime() {
        seed { arbeit() }
        host.change { it.copy(needsLogin = mapOf("a" to null)) }
        show()
        text("Aus diesem Konto kommen keine neuen Mails.").assertExists()
    }

    @Test
    fun firstFetch() {
        seed {
            account("w", "Werkstatt")
        }
        host.change { it.copy(fetching = setOf("w")) }
        show()
        text("Werkstatt wird geladen …").assertIsDisplayed()
        text("Die letzten 90 Tage werden geladen").assertIsDisplayed()
        text("Alles erledigt").assertDoesNotExist()
        text("Noch keine Konten").assertDoesNotExist()
        button("Ältere Mails laden").assertDoesNotExist()
    }

    @Test
    fun paused() {
        seed { arbeit() }
        host.change { it.copy(pause = at("2027-01-15T02:10")..at("2027-01-15T07:45")) }
        show()
        text("Dein Gerät hat Prudii angehalten").assertIsDisplayed()
        text("Zwischen 02:10 und 07:45 gab es keinen Abruf. Eine Einstellung verhindert das.").assertExists()
        bannerButton("Beheben").performClick()
        assertEquals(listOf("fixPause"), host.calls)
        button("Ausblenden").performClick()
        text("Dein Gerät hat Prudii angehalten").assertDoesNotExist()
    }

    @Test
    fun failedActions() {
        seed {
            val folder = arbeit()
            repeat(2) { failedOp("a", mail(folder, "x$it")) }
        }
        show()
        text("2 Aktionen haben nicht geklappt").assertIsDisplayed()
    }

    @Test
    fun empty() {
        seed { arbeit(onServer = 0) }
        show()
        inList("Alles erledigt")
        inList("Keine neuen Nachrichten im Posteingang")
        button("Ältere Mails laden").assertDoesNotExist()
    }

    @Test
    fun onlyOlderMailsIsNotEmpty() {
        lateinit var folder: FolderEntity
        seed { folder = arbeit(onServer = 1) }
        show()
        inList("Keine Mails aus den letzten 90 Tagen")
        text("Alles erledigt").assertDoesNotExist()
        host.older = CompletableDeferred()
        inList("Ältere Mails laden").performClick()
        inList("Ältere Mails werden geladen …")
        seed { mail(folder, "Von früher", at("2026-08-01T10:00")) }
        host.older.complete(OlderResult.LOADED)
        compose.waitForIdle()
        list().performScrollToNode(hasContentDescription("Von früher", substring = true))
        text("Keine Mails aus den letzten 90 Tagen").assertDoesNotExist()
        text("Ältere Mails laden").assertDoesNotExist()
    }

    @Test
    fun aFolderWithOnlyOlderMailsIsNotEmpty() {
        lateinit var folder: FolderEntity
        seed {
            account("a", "Arbeit")
            folder = folder("a", role = FolderRole.CUSTOM, path = "Projekt", onServer = 3)
        }
        show()
        compose.runOnIdle { model.open(MailScope.Folder(folder.id)) }
        inList("Keine Mails aus den letzten 90 Tagen")
        text("Dieser Ordner ist leer").assertDoesNotExist()
        host.older = CompletableDeferred(OlderResult.NONE_LEFT)
        inList("Ältere Mails laden").performClick()
        inList("Dieser Ordner ist leer")
        text("Ältere Mails laden").assertDoesNotExist()
    }

    @Test
    fun olderMailsThatFailedCanBeTriedAgain() {
        seed { mail(arbeit(), "Vertragsentwurf") }
        host.older = CompletableDeferred(OlderResult.FAILED)
        show()
        inList("Ältere Mails laden").performClick()
        inList("Das hat nicht geklappt. Versuch es später noch einmal.")
        inList("Ältere Mails laden").performClick()
        assertEquals(listOf("loadOlder", "loadOlder"), host.calls)
    }

    @Test
    fun neverFetchedIsNotDone() {
        seed { arbeit(syncedAt = null) }
        host.change { it.copy(online = false) }
        show()
        text("Offline").assertIsDisplayed()
        inList("Noch nicht abgerufen")
        text("Alles erledigt").assertDoesNotExist()
    }

    @Test
    fun neverFetchedOffersToFetch() {
        seed { arbeit(syncedAt = null) }
        show()
        compose.onAllNodesWithText("Noch nicht abgerufen").assertCountEquals(2)
        text("Arbeit wird geladen …").assertDoesNotExist()
        button("Jetzt abrufen").performScrollTo().performClick()
        assertEquals(listOf("fetchAll"), host.calls)
    }

    @Test
    fun noAccounts() {
        show()
        text("Noch keine Konten").assertIsDisplayed()
        button("Konto hinzufügen").performScrollTo().performClick()
        assertEquals(listOf("openAccounts"), host.calls)
        label("Jetzt abrufen").assertDoesNotExist()
        button("Alle").assertDoesNotExist()
    }

    @Test
    fun outlookAndPop3AreListedLikeImap() {
        seed {
            account("a", "Arbeit")
            account("o", "Verein", AccountKind.OUTLOOK)
            account("p", "Privat", AccountKind.POP3)
            for (id in listOf("a", "o", "p")) mail(folder(id), "Betreff $id")
        }
        host.change { it.copy(localOnly = setOf("p")) }
        show()
        compose.onNode(hasText("3 Konten", substring = true)).assertIsDisplayed()
        for (id in listOf("a", "o", "p")) {
            list().performScrollToNode(hasContentDescription("Betreff $id", substring = true))
            compose.onNode(hasContentDescription("Betreff $id", substring = true)).assertIsDisplayed()
        }
    }

    @Test
    fun olderForAllKinds() {
        seed {
            account("o", "Verein", AccountKind.OUTLOOK)
            folder("o", onServer = 5)
        }
        show()
        inList("Ältere Mails laden")
    }

    @Test
    fun olderForPop3WithOlder() {
        seed {
            account("p", "Privat", AccountKind.POP3)
            mail(folder("p", onServer = 5), "Neu")
        }
        host.change { it.copy(localOnly = setOf("p")) }
        show()
        inList("Ältere Mails laden")
    }

    @Test
    fun noOlderWithoutARest() {
        seed {
            account("o", "Verein", AccountKind.OUTLOOK)
            mail(folder("o", onServer = 1), "Neu")
        }
        show()
        button("Ältere Mails laden").assertDoesNotExist()
    }

    @Test
    fun emptyFilterIsNotDone() {
        seed { mail(arbeit(), "Gelesen", read = true) }
        show()
        button("Ungelesen").performScrollTo().performClick()
        inList("Keine ungelesenen Nachrichten")
        text("Alles erledigt").assertDoesNotExist()
        button("Markiert").performScrollTo().performClick()
        inList("Keine markierten Nachrichten")
        button("Anhänge").performScrollTo().performClick()
        inList("Keine Nachrichten mit Anhang")
        button("Alle").performScrollTo().performClick()
        label("Mara Klein, Gelesen, 14:44").assertIsDisplayed()
    }

    @Test
    fun loadOlder() {
        seed { mail(arbeit(), "Vertragsentwurf") }
        show()
        host.change { it.copy(online = false) }
        inList("Ältere Mails laden").performClick()
        inList("Für ältere Mails brauchst du eine Internetverbindung.")
        inList("Ältere Mails laden")
        assertTrue(host.calls.isEmpty())

        host.change { it.copy(online = true) }
        host.older = CompletableDeferred()
        inList("Ältere Mails laden").performClick()
        inList("Ältere Mails werden geladen …")
        host.older.complete(OlderResult.NONE_LEFT)
        compose.waitForIdle()
        text("Ältere Mails laden").assertDoesNotExist()
        text("Ältere Mails werden geladen …").assertDoesNotExist()
        assertEquals(listOf("loadOlder"), host.calls)
    }

    @Test
    fun rowIsSpoken() {
        seed {
            val folder = arbeit()
            mail(folder, "Vertragsentwurf", at("2027-01-15T14:28"), starred = true, attachment = true)
            mail(folder, "", at("2027-01-14T10:00"), from = "Sam Carstens", read = true)
        }
        show()
        list().performScrollToNode(hasContentDescription("Sam Carstens, (Kein Betreff), Gestern"))
        val row = "Mara Klein, ungelesen, Vertragsentwurf, 14:28, mit Anhang, markiert"
        list().performScrollToNode(hasContentDescription(row))
        label(row).assertHeightIsAtLeast(48.dp).performClick()
        assertEquals(1, opened.size)
    }

    @Test
    fun rowNamesTheAccountIfThereAreSeveral() {
        seed {
            val folder = arbeit()
            account("b", "Privat")
            folder("b")
            mail(folder, "Vertragsentwurf", at("2027-01-15T14:28"), read = true)
        }
        show()
        list().performScrollToNode(hasContentDescription("Mara Klein, Vertragsentwurf, 14:28, Konto Arbeit"))
    }

    @Test
    fun newMailKeepsThePlace() {
        val ids = mutableListOf<Long>()
        lateinit var folder: FolderEntity
        seed {
            folder = arbeit()
            repeat(200) { ids += mail(folder, "Mail $it") }
        }
        show()
        list().performScrollToIndex(60)
        compose.waitForIdle()
        list().performScrollToIndex(120)
        compose.waitForIdle()
        val place = hasContentDescription("Mail 120,", substring = true)
        list().performScrollToNode(place)
        val before = compose.onNode(place).getUnclippedBoundsInRoot()

        seed {
            mail(folder, "Ganz neu", at("2027-01-15T14:45"))
            markRead(ids[120])
        }
        // Read is what came last, so the new mail is in the list as well.
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasContentDescription("Mara Klein, Mail 120,", substring = true)).fetchSemanticsNodes().isNotEmpty()
        }
        compose.waitForIdle()
        assertEquals(before, compose.onNode(place).getUnclippedBoundsInRoot())

        list().performScrollToIndex(0)
        list().performScrollToNode(hasContentDescription("Ganz neu", substring = true))
    }

    @Test
    fun thePlaceSurvivesANewStart() {
        seed {
            val folder = arbeit()
            repeat(200) { mail(folder, "Mail $it") }
        }
        host.change { it.copy(online = false) }
        val restoration = StateRestorationTester(compose)
        show(setContent = restoration::setContent)
        val place = hasContentDescription("Mail 60,", substring = true)
        list().performScrollToIndex(60)
        compose.waitForIdle()
        list().performScrollToNode(place)
        val before = compose.onNode(place).getUnclippedBoundsInRoot()
        restoration.emulateSavedInstanceStateRestore()
        compose.waitForIdle()
        assertEquals(before, compose.onNode(place).getUnclippedBoundsInRoot())
    }

    @Test
    fun atTheTopNewMailIsSeen() {
        lateinit var folder: FolderEntity
        seed {
            folder = arbeit()
            repeat(50) { mail(folder, "Mail $it", at("2027-01-14T12:00") - it * 60_000) }
        }
        show()
        seed { mail(folder, "Ganz neu", at("2027-01-15T14:45")) }
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasContentDescription("Ganz neu", substring = true)).fetchSemanticsNodes().isNotEmpty()
        }
        text("Heute").assertIsDisplayed()
    }

    @Test
    fun groupsRollOverAtMidnight() {
        seed { mail(arbeit(), "Vertragsentwurf", at("2027-01-15T14:28")) }
        show()
        inList("Heute")
        now = at("2027-01-16T08:00")
        compose.runOnIdle { model.resumed() }
        compose.waitForIdle()
        inList("Gestern")
        text("Heute").assertDoesNotExist()
        text("Alle Konten · 14:32 synchronisiert").assertDoesNotExist()
    }

    @Test
    fun pullingFetches() {
        seed { mail(arbeit(), "Vertragsentwurf") }
        show()
        list().performTouchInput { swipeDown() }
        compose.waitForIdle()
        assertEquals(listOf("fetchAll"), host.calls)
    }

    private var round by mutableIntStateOf(0)

    /** Shows the list with a stopped clock: the rows come from the database, and nothing of their way has passed. */
    private fun showFrozen() {
        model = InboxViewModel(MailRepository(db), testActions(db), host, SavedStateHandle(), { now }, { ZONE })
        compose.mainClock.autoAdvance = false
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                // A new round builds the whole screen again around the same model, as a turn of the device does.
                key(round) { PrudiiTheme { InboxScreen(model, navigation = {}, onOpen = {}) } }
            }
        }
    }

    private fun frames(count: Int) = repeat(count) {
        shadowOf(Looper.getMainLooper()).idle()
        compose.mainClock.advanceTimeByFrame()
    }

    private fun waitFor(subject: String) {
        val row = hasContentDescription(subject, substring = true)
        repeat(500) {
            if (compose.onAllNodes(row).fetchSemanticsNodes().isNotEmpty()) return
            frames(1)
            Thread.sleep(10)
        }
        throw AssertionError("$subject never came")
    }

    private fun top(subject: String) = compose.onNode(hasContentDescription(subject, substring = true)).fetchSemanticsNode().boundsInRoot.top

    private fun settle() {
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
    }

    @Test
    fun entry_animation_runs_once() {
        seed {
            val folder = arbeit()
            repeat(12) { mail(folder, "Mail $it", at("2027-01-14T12:00") - it * 60_000) }
        }
        showFrozen()
        waitFor("Mail 0,")
        waitFor("Mail 3,")
        frames(2)
        val first = top("Mail 0,")
        val last = top("Mail 3,")
        settle()
        val rest = top("Mail 0,")
        val restLast = top("Mail 3,")
        assertTrue("the first row comes up from below: $first, $rest", first > rest + 2)
        assertTrue("the later ones start later and lie lower still: $last", last - restLast > first - rest - 1)

        // Built again around the same model, the screen holds still: nothing comes in the second time.
        compose.mainClock.autoAdvance = false
        round++
        frames(2)
        assertEquals(rest, top("Mail 0,"), .5f)
        assertEquals(restLast, top("Mail 3,"), .5f)
        settle()
        assertEquals(rest, top("Mail 0,"), .5f)
    }

    @Test
    fun new_mail_does_not_fade_whole_list() {
        lateinit var folder: FolderEntity
        seed {
            folder = arbeit()
            repeat(4) { mail(folder, "Mail $it", at("2027-01-14T12:00") - it * 60_000) }
        }
        show()
        val before = (0..3).map { top("Mail $it,") }
        compose.mainClock.autoAdvance = false
        seed { mail(folder, "Ganz neu", at("2027-01-15T14:45")) }
        waitFor("Ganz neu")
        frames(1)
        val shift = top("Mail 0,") - before[0]
        assertTrue("the others are pushed down by the new row", shift > 0)
        for (it in 1..3) assertEquals("Mail $it moves as one with the rest", before[it] + shift, top("Mail $it,"), .5f)
        // The same list goes on; no other one fades out behind it.
        assertEquals(0, compose.onAllNodesWithTag(LEAVING_LIST, useUnmergedTree = true).fetchSemanticsNodes().size)
        assertEquals(0, compose.onAllNodesWithTag(LEAVING_BAR, useUnmergedTree = true).fetchSemanticsNodes().size)
        settle()
        assertEquals(0, compose.onAllNodesWithTag(LEAVING_LIST, useUnmergedTree = true).fetchSemanticsNodes().size)
    }
}
