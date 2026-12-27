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
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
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
import java.time.Duration
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
        host.firstFetches.value = listOf(FirstFetch("w", FetchPhase.SEARCHING, 0, 0, 0, null, pop3 = false))
        show()
        text("Werkstatt wird geladen …").assertIsDisplayed()
        text("sucht Ordner").assertIsDisplayed()
        text("Alles erledigt").assertDoesNotExist()
        text("Noch keine Konten").assertDoesNotExist()
        button("Ältere Mails laden").assertDoesNotExist()
    }

    private fun fetch(
        id: String, phase: FetchPhase, done: Int = 0, folders: Int = 0, mails: Int = 0, folder: CurrentFolder? = null, pop3: Boolean = false,
    ) = FirstFetch(id, phase, done, folders, mails, folder, pop3)

    /** The inbox of the accounts "a" (Arbeit) and "b" (Privat) with these first fetches. */
    private fun showCard(vararg fetches: FirstFetch) {
        seed {
            mail(arbeit(), "Vertragsentwurf")
            account("b", "Privat")
            folder("b")
        }
        host.firstFetches.value = fetches.toList()
        show()
    }

    private fun change(vararg fetches: FirstFetch) {
        host.firstFetches.value = fetches.toList()
        compose.waitForIdle()
    }

    private val archive = CurrentFolder("Archiv", FolderRole.ARCHIVE, null, null)
    private fun part(text: String) = compose.onNode(hasText(text, substring = true))
    private fun head(action: SemanticsPropertyKey<*>) = compose.onNode(SemanticsMatcher.keyIsDefined(action))
    private fun unfold() = head(SemanticsActions.Expand).performClick()
    private fun news() = compose.onNodeWithTag(FETCH_NEWS, useUnmergedTree = true).fetchSemanticsNode().config
        .getOrNull(SemanticsProperties.ContentDescription)?.single()

    @Test
    fun cardSearching() {
        showCard(fetch("a", FetchPhase.SEARCHING), fetch("b", FetchPhase.WAITING))
        head(SemanticsActions.Expand).assert(hasText("Arbeit")).assert(hasText("sucht Ordner"))
        part("geladen").assertDoesNotExist()
        part("Prudii lädt nur die letzten 90 Tage.").assertExists()
    }

    @Test
    fun cardRunning() {
        showCard(fetch("a", FetchPhase.RUNNING, 3, 11, 1658, archive), fetch("b", FetchPhase.WAITING, 0, 8))
        val head = head(SemanticsActions.Expand)
        for (its in listOf("Arbeit", "Ordner 4 von 11", "1.658 Mails geladen", "Danach: Privat")) head.assert(hasText(its))
        // Nobody waits: the folder stands there instead.
        change(fetch("a", FetchPhase.RUNNING, 3, 11, 1658, archive), fetch("b", FetchPhase.DONE, 8, 8, 5))
        head.assert(hasText("Archiv"))
        part("Danach").assertDoesNotExist()
        part("%").assertDoesNotExist()
    }

    @Test
    fun cardWaiting() {
        showCard(fetch("a", FetchPhase.WAITING, 3, 11, 658))
        head(SemanticsActions.Expand).assert(hasText("wartet"))
        part("Ordner 4").assertDoesNotExist()
    }

    @Test
    fun cardFailed() {
        showCard(fetch("a", FetchPhase.DONE, 11, 11, 1204), fetch("b", FetchPhase.FAILED, 3, 8, 150))
        head(SemanticsActions.Expand).assert(hasText("Privat unterbrochen")).assert(hasText("Antippen und erneut versuchen."))
        part("Keine Verbindung").assertDoesNotExist()
        unfold()
        text("Die geladenen Mails bleiben da.").assertExists()
        button("Erneut versuchen").performScrollTo().assertHeightIsAtLeast(48.dp).performClick()
        assertEquals(listOf("fetch b"), host.calls)
    }

    @Test
    fun cardDone() {
        showCard(fetch("a", FetchPhase.RUNNING, 10, 11, 1200, archive))
        change(fetch("a", FetchPhase.DONE, 11, 11, 1204))
        head(SemanticsActions.Expand).assert(hasText("1.204 Mails geladen"))
        part("Das sind die letzten 90 Tage.").assertExists()
        compose.mainClock.advanceTimeBy(1_000)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(CARD_LINGER_MILLIS + 1_000))
        compose.waitForIdle()
        part("Das sind die letzten 90 Tage.").assertDoesNotExist()
    }

    @Test
    fun cardUnfoldsAndFolds() {
        val posteingang = CurrentFolder("INBOX", FolderRole.INBOX, 650, 1180)
        showCard(fetch("a", FetchPhase.DONE, 11, 11, 1204), fetch("b", FetchPhase.RUNNING, 0, 8, 650, posteingang))
        unfold()
        head(SemanticsActions.Collapse).assert(hasText("Erster Abruf"))
        text("fertig").assertExists()
        text("1.204 Mails geladen aus 11 Ordnern").assertExists()
        part("Gerade: Posteingang, 650 von 1.180").assertExists()
        part("%").assertDoesNotExist()
        head(SemanticsActions.Collapse).performClick()
        part("Gerade:").assertDoesNotExist()
        head(SemanticsActions.Expand).assert(hasText("Ordner 1 von 8"))
    }

    @Test
    fun cardOfPop3HasNoFolders() {
        showCard(fetch("a", FetchPhase.RUNNING, mails = 120, pop3 = true))
        head(SemanticsActions.Expand).assert(hasText("120 Mails geladen")).assert(!hasText("Ordner", substring = true))
        part("Prudii lädt nur die neuesten Mails.").assertExists()
        part("90 Tage").assertDoesNotExist()
    }

    @Test
    fun cardIsInTheListWithLargeText() {
        showCard(fetch("a", FetchPhase.RUNNING, 3, 11, 658, archive))
        val inList = hasAnyAncestor(hasScrollToIndexAction())
        head(SemanticsActions.Expand).assert(if (fontScale > 1) inList else !inList)
    }

    @Test
    @Config(qualifiers = "de-w800dp-h400dp-land")
    fun cardIsInTheListOnALowScreen() {
        showCard(fetch("a", FetchPhase.RUNNING, 3, 11, 658, archive))
        head(SemanticsActions.Expand).assert(hasAnyAncestor(hasScrollToIndexAction()))
    }

    @Test
    fun cardSaysItselfThatThereIsNoConnection() {
        host.change { it.copy(online = false) }
        showCard(fetch("a", FetchPhase.FAILED, 3, 11, 658))
        text("Keine Internetverbindung").assertDoesNotExist()
        head(SemanticsActions.Expand).assert(hasText("Keine Verbindung. Antippen und erneut versuchen."))
    }

    @Test
    fun cardSpeaksOnlyWhenItStopsOrIsDone() {
        showCard(fetch("a", FetchPhase.RUNNING, 3, 11, 658, archive))
        assertNull(news())
        change(fetch("a", FetchPhase.RUNNING, 3, 11, 700, archive))
        assertNull(news())
        change(fetch("a", FetchPhase.FAILED, 3, 11, 700))
        assertEquals("Arbeit unterbrochen", news())
        change(fetch("a", FetchPhase.DONE, 11, 11, 1204))
        assertEquals("1.204 Mails geladen", news())
        // Mail that still comes in is not told again.
        change(fetch("a", FetchPhase.DONE, 11, 11, 1205))
        assertEquals("1.204 Mails geladen", news())
    }

    @Test
    fun bannerOpensUpdates() {
        seed { arbeit() }
        host.change { it.copy(update = UpdateOffer("0.2.0", "Signatur pro Konto")) }
        show()
        text("Version 0.2.0 ist verfügbar").assertIsDisplayed()
        text("Neu: Signatur pro Konto").assertExists()
        bannerButton("Ansehen").performClick()
        assertEquals(listOf("openUpdates"), host.calls)
        bannerButton("Später").performClick()
        text("Version 0.2.0 ist verfügbar").assertDoesNotExist()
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
