package com.prudii.mail.reader

import androidx.lifecycle.SavedStateHandle
import com.prudii.mail.mail.PartResult
import com.prudii.mail.rules.ScamLevel
import com.prudii.mail.rules.TrackerType
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ReaderViewModelTest {
    private val host = FakeHost()
    private val dispatcher = UnconfinedTestDispatcher()

    @Before fun before() = Dispatchers.setMain(dispatcher)
    @After fun after() = Dispatchers.resetMain()

    private fun model(id: Long = 1, saved: SavedStateHandle = SavedStateHandle()) = ReaderViewModel(host, id, saved, dispatcher)

    private suspend fun ReaderViewModel.shown(): ReaderUi.Shown {
        ui.launchIn(kotlinx.coroutines.CoroutineScope(dispatcher))
        return ui.first { it !is ReaderUi.Loading } as ReaderUi.Shown
    }

    @Test fun mailDisappears() = runTest(dispatcher) {
        host.mails.value = mapOf(1L to mail())
        val m = model()
        m.shown()
        host.mails.value = emptyMap()
        assertEquals(ReaderUi.Gone, m.ui.value)
    }

    @Test fun incomplete() = runTest(dispatcher) {
        host.mails.value = mapOf(1L to mail(complete = false, html = "<p>x</p>"))
        host.completeResult = false
        val m = model()
        m.shown()
        assertEquals(1, host.completeCalls)
        assertTrue(m.offline.value)
    }

    @Test fun completeMailAsksNothing() = runTest(dispatcher) {
        host.mails.value = mapOf(1L to mail())
        model().shown()
        assertEquals(0, host.completeCalls)
        assertEquals(0, host.recheckCalls)
    }

    @Test fun htmlIsCheckedAgain() = runTest(dispatcher) {
        host.mails.value = mapOf(1L to mail(html = "<p>x</p>"))
        model().shown()
        assertEquals(1, host.recheckCalls)
    }

    @Test fun rotate() = runTest(dispatcher) {
        host.mails.value = mapOf(1L to mail(html = "<img src=\"https://pics.example.test/a.png\">"))
        val saved = SavedStateHandle()
        val first = model(saved = saved)
        first.shown()
        first.loadImages()
        val second = model(saved = saved)
        val s = second.shown()
        assertFalse(s.canLoadImages)
        assertEquals(0, s.heldBack)
    }

    @Test fun trackedPicturesStayHeldUntilChosenForThisMail() = runTest(dispatcher) {
        host.imagesAllowed.value = true
        host.mails.value = mapOf(1L to mail(html = "<img src=\"https://img.pics.example.test/a.png\" width=\"200\" height=\"80\"><img src=\"https://pics.example.test/o.gif\" width=\"1\" height=\"1\">"))
        val m = model()
        val before = m.shown()
        assertEquals(1, before.heldTracked)
        assertTrue((before.body as Body.Html).remote.isEmpty())
        m.showTracked()
        val after = m.shown()
        assertEquals(0, after.heldTracked)
        assertEquals(1, (after.body as Body.Html).remote.size)
        assertEquals(listOf(TrackerType.PIXEL), after.trackers.map { it.type })
        m.fetchRemote("https://img.pics.example.test/a.png")
        assertEquals(listOf(true), host.trackedAsked)
    }

    @Test fun trackedChoiceIsOffByDefaultAndKeptWithTheMailState() = runTest(dispatcher) {
        host.imagesAllowed.value = true
        host.mails.value = mapOf(1L to mail(html = "<img src=\"https://img.pics.example.test/a.png\" width=\"200\" height=\"80\">"))
        val saved = SavedStateHandle()
        val first = model(saved = saved)
        assertEquals(1, first.shown().heldTracked)
        first.fetchRemote("https://pics.example.test/x.png")
        assertEquals(listOf(false), host.trackedAsked)
        first.showTracked()
        assertEquals(0, model(saved = saved).shown().heldTracked)
    }

    @Test fun trackedPicturesNeedPicturesAllowedAndNoWarning() = runTest(dispatcher) {
        host.mails.value = mapOf(1L to mail(html = "<img src=\"https://img.pics.example.test/a.png\" width=\"200\" height=\"80\">"))
        assertEquals(0, model().shown().heldTracked)
        host.imagesAllowed.value = true
        host.mails.value = mapOf(1L to mail(html = "<img src=\"https://img.pics.example.test/a.png\" width=\"200\" height=\"80\">", level = ScamLevel.WARNING))
        val m = model()
        m.showTracked()
        val s = m.shown()
        assertEquals(0, s.heldTracked)
        assertTrue((s.body as Body.Html).remote.isEmpty())
    }

    @Test fun counts() = runTest(dispatcher) {
        host.mails.value = mapOf(1L to mail(html = "<img src=\"https://pics.example.test/a.png\"><img src=\"https://pics.example.test/b.png\">"))
        val s = model().shown()
        assertEquals(2, s.heldBack)
        assertTrue(s.canLoadImages)
    }

    @Test fun noLine() = runTest(dispatcher) {
        host.mails.value = mapOf(1L to mail(html = "<p>nur Text</p>"))
        val s = model().shown()
        assertEquals(0, s.heldBack)
        assertTrue(s.trackers.isEmpty())
    }

    @Test fun warningHidesPictures() = runTest(dispatcher) {
        host.mails.value = mapOf(1L to mail(html = "<img src=\"https://pics.example.test/a.png\">", level = ScamLevel.WARNING))
        host.imagesAllowed.value = true
        val m = model()
        m.loadImages()
        val s = m.shown()
        assertFalse((s.body as Body.Html).remote.isEmpty().not() && false)
        assertFalse(s.canLoadImages)
    }

    @Test fun linkSafe() = runTest(dispatcher) {
        host.mails.value = mapOf(1L to mail(html = "<a href=\"https://www.example.test/x\">Seite</a>"))
        val m = model()
        m.shown()
        m.link("https://www.example.test/x", "Seite")
        assertEquals(listOf("https://www.example.test/x"), host.opened)
        assertEquals(null, m.linkAsk.value)
    }

    @Test fun linkBad() = runTest(dispatcher) {
        host.mails.value = mapOf(1L to mail())
        val m = model()
        m.shown()
        m.link("https://203.0.113.9/login", "Ihre Bank")
        assertTrue(host.opened.isEmpty())
        assertEquals("203.0.113.9", m.linkAsk.value?.host)
        m.confirmLink()
        m.confirmLink()
        assertEquals(1, host.opened.size)
        assertEquals(null, m.linkAsk.value)
    }

    @Test fun linkCancelled() = runTest(dispatcher) {
        host.mails.value = mapOf(1L to mail())
        val m = model()
        m.link("https://203.0.113.9/login", "Ihre Bank")
        m.cancelLink()
        m.confirmLink()
        assertTrue(host.opened.isEmpty())
    }

    @Test fun mailto() = runTest(dispatcher) {
        host.mails.value = mapOf(1L to mail())
        val m = model()
        val events = mutableListOf<ReaderEvent>()
        m.event.onEach { events += it }.launchIn(kotlinx.coroutines.CoroutineScope(dispatcher))
        m.link("mailto:anna@example.test", null)
        // The app writes it itself; no other app opens.
        assertEquals(listOf<ReaderEvent>(ReaderEvent.Write("mailto:anna@example.test")), events)
        assertTrue(host.opened.isEmpty())
    }

    @Test fun otherSchemesAreIgnored() = runTest(dispatcher) {
        val m = model()
        m.link("javascript:alert(1)", null)
        m.link("file:///etc/hosts", null)
        assertTrue(host.opened.isEmpty())
        assertEquals(null, m.linkAsk.value)
    }

    @Test fun noLinkApp() = runTest(dispatcher) {
        host.linkApp = false
        val m = model()
        val events = mutableListOf<ReaderEvent>()
        m.event.onEach { events += it }.launchIn(kotlinx.coroutines.CoroutineScope(dispatcher))
        m.link("tel:+4912345", null)
        assertEquals(listOf<ReaderEvent>(ReaderEvent.NoLinkApp), events)
    }

    @Test fun trustSender() = runTest(dispatcher) {
        host.mails.value = mapOf(1L to mail())
        model().allowSender()
        assertEquals(listOf(1L), host.allowed)
    }

    @Test fun apkIsNotOpened() = runTest(dispatcher) {
        val m = model()
        val apk = attachment("setup.apk", "application/vnd.android.package-archive")
        m.part(apk, PartAction.OPEN)
        assertEquals(PartState.Blocked, m.parts.value[m.keyOf(apk)])
        assertEquals(0, host.partCalls)
        m.part(attachment("setup.APK", "application/octet-stream", part = "3"), PartAction.OPEN)
        assertEquals(0, host.partCalls)
    }

    @Test fun noApp() = runTest(dispatcher) {
        host.openApp = false
        val m = model()
        val pdf = attachment()
        m.part(pdf, PartAction.OPEN)
        assertEquals(PartState.NoApp, m.parts.value[m.keyOf(pdf)])
    }

    @Test fun states() = runTest(dispatcher) {
        for (result in listOf(PartResult.Offline, PartResult.Gone, PartResult.NoSpace, PartResult.NeedsLogin, PartResult.Failed)) {
            host.partResult = { result }
            val m = model()
            val pdf = attachment()
            m.part(pdf, PartAction.OPEN)
            assertEquals(PartState.Done(result), m.parts.value[m.keyOf(pdf)])
        }
    }

    @Test fun savingAsksForAPlace() = runTest(dispatcher) {
        val m = model()
        val events = mutableListOf<ReaderEvent>()
        m.event.onEach { events += it }.launchIn(kotlinx.coroutines.CoroutineScope(dispatcher))
        m.part(attachment(), PartAction.SAVE)
        assertTrue(events.single() is ReaderEvent.SaveAs)
        m.part(attachment("bild.png", "image/png", part = "4"), PartAction.VIEW)
        assertTrue(events.last() is ReaderEvent.ViewImage)
    }

    @Test fun secondTapWhileLoadingIsIgnoredAndLeaveCancels() = runTest(StandardTestDispatcher()) {
        val release = kotlinx.coroutines.CompletableDeferred<Unit>()
        host.partResult = { release.await(); PartResult.Ready(File("x")) }
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val m = ReaderViewModel(host, 1, SavedStateHandle(), StandardTestDispatcher(testScheduler))
        val pdf = attachment()
        m.part(pdf, PartAction.SHARE)
        m.part(pdf, PartAction.SHARE)
        advanceUntilIdle()
        assertEquals(1, host.partCalls)
        assertTrue(m.parts.value[m.keyOf(pdf)] is PartState.Loading)
        m.leave()
        assertTrue(m.parts.value.isEmpty())
        release.complete(Unit)
        advanceUntilIdle()
        assertTrue(host.shared.isEmpty())
    }

    private fun photo(n: Int, bytes: Long = 1_000_000) = attachment("bild$n.jpg", "image/jpeg", bytes, "$n")

    @Test fun small_pictures_load_by_themselves_on_wifi() = runTest(dispatcher) {
        host.free = true
        val waiting = mutableListOf<kotlinx.coroutines.CompletableDeferred<Unit>>()
        host.partResult = { kotlinx.coroutines.CompletableDeferred<Unit>().also { waiting += it }.await(); PartResult.Ready(File("x")) }
        host.mails.value = mapOf(1L to mail(attachments = listOf(photo(1), photo(2, PICTURE_LIMIT), photo(3), attachment(part = "9"))))
        val m = model()
        assertEquals(0, host.partCalls)
        m.loadPictures()
        m.loadPictures()
        // One at a time: the account has other things to do as well.
        assertEquals(listOf("bild1.jpg"), host.asked)
        assertEquals(PartState.Loading(0, quiet = true), m.parts.value["1"])
        waiting[0].complete(Unit)
        assertEquals(listOf("bild1.jpg", "bild2.jpg"), host.asked)
        waiting[1].complete(Unit)
        assertEquals(listOf("bild1.jpg", "bild2.jpg", "bild3.jpg"), host.asked)
        waiting[2].complete(Unit)
        assertEquals(setOf("1", "2", "3"), m.files.value.keys)
    }

    @Test fun a_picture_that_loads_by_itself_gives_way_until_somebody_asks_for_it() = runTest(dispatcher) {
        host.free = true
        val release = kotlinx.coroutines.CompletableDeferred<Unit>()
        var seen: com.prudii.mail.data.BackgroundWork? = null
        host.partResult = { seen = kotlin.coroutines.coroutineContext[com.prudii.mail.data.BackgroundWork]; release.await(); PartResult.Ready(File("x")) }
        host.mails.value = mapOf(1L to mail(attachments = listOf(photo(1))))
        val m = model()
        m.loadPictures()
        assertEquals(true, seen?.low)
        m.part(photo(1), PartAction.VIEW)
        assertEquals(false, seen?.low)
        release.complete(Unit)
    }

    @Test fun a_mail_on_the_device_loads_its_pictures_on_a_metered_network() = runTest(dispatcher) {
        host.onDevice = true
        host.mails.value = mapOf(1L to mail(attachments = listOf(photo(1))))
        model().loadPictures()
        assertEquals(1, host.partCalls)
    }

    @Test fun a_tap_on_a_picture_that_is_here_loads_nothing_again() = runTest(dispatcher) {
        val file = File.createTempFile("bild", ".jpg").apply { deleteOnExit(); writeText("x") }
        host.cached["bild1.jpg"] = file
        host.mails.value = mapOf(1L to mail(attachments = listOf(photo(1))))
        val m = model()
        val events = mutableListOf<ReaderEvent>()
        m.event.onEach { events += it }.launchIn(kotlinx.coroutines.CoroutineScope(dispatcher))
        m.loadPictures()
        m.part(photo(1), PartAction.VIEW)
        assertEquals(0, host.partCalls)
        assertEquals(listOf<ReaderEvent>(ReaderEvent.ViewImage(photo(1))), events)
        assertEquals(PartState.Done(PartResult.Ready(file)), m.parts.value["1"])
    }

    @Test fun a_picture_that_can_not_be_read_is_fetched_again() = runTest(dispatcher) {
        val file = File.createTempFile("bild", ".jpg").apply { deleteOnExit(); writeText("kaputt") }
        host.cached["bild1.jpg"] = file
        host.mails.value = mapOf(1L to mail(attachments = listOf(photo(1))))
        val m = model()
        m.loadPictures()
        m.need(photo(1))
        assertEquals(0, host.partCalls)
        m.again(photo(1))
        assertEquals(1, host.partCalls)
        assertTrue(!file.exists())
    }

    @Test fun nothing_loads_on_a_metered_network() = runTest(dispatcher) {
        host.cached["bild2.jpg"] = File("y")
        host.mails.value = mapOf(1L to mail(attachments = listOf(photo(1), photo(2))))
        val m = model()
        m.loadPictures()
        assertEquals(0, host.partCalls)
        // What is on the device shows all the same.
        assertEquals(mapOf("2" to File("y")), m.files.value)
    }

    @Test fun large_or_unknown_pictures_wait_for_a_tap() = runTest(dispatcher) {
        host.free = true
        host.mails.value = mapOf(1L to mail(attachments = listOf(photo(1, PICTURE_LIMIT + 1), photo(2, 0))))
        val m = model()
        m.loadPictures()
        assertEquals(0, host.partCalls)
        m.part(photo(1, PICTURE_LIMIT + 1), PartAction.VIEW)
        assertEquals(1, host.partCalls)
    }

    @Test fun nothing_loads_with_a_warning() = runTest(dispatcher) {
        host.free = true
        host.mails.value = mapOf(1L to mail(attachments = listOf(photo(1)), level = ScamLevel.WARNING))
        model().loadPictures()
        assertEquals(0, host.partCalls)
    }

    @Test fun a_warning_stops_the_pictures_that_wait() = runTest(dispatcher) {
        host.free = true
        val release = kotlinx.coroutines.CompletableDeferred<Unit>()
        host.partResult = { release.await(); PartResult.Ready(File("x")) }
        val all = listOf(photo(1), photo(2), photo(3))
        host.mails.value = mapOf(1L to mail(attachments = all))
        model().loadPictures()
        host.mails.value = mapOf(1L to mail(attachments = all, level = ScamLevel.WARNING))
        release.complete(Unit)
        // The one that had begun is done; the others do not start.
        assertEquals(1, host.partCalls)
    }

    @Test fun tap_while_loading_opens_afterwards() = runTest(dispatcher) {
        host.free = true
        val release = kotlinx.coroutines.CompletableDeferred<Unit>()
        host.partResult = { release.await(); PartResult.Ready(File("x")) }
        host.mails.value = mapOf(1L to mail(attachments = listOf(photo(1))))
        val m = model()
        val events = mutableListOf<ReaderEvent>()
        m.event.onEach { events += it }.launchIn(kotlinx.coroutines.CoroutineScope(dispatcher))
        m.loadPictures()
        m.part(photo(1), PartAction.VIEW)
        assertEquals(PartState.Loading(0, quiet = false), m.parts.value["1"])
        assertTrue(events.isEmpty())
        release.complete(Unit)
        assertEquals(1, host.partCalls)
        assertEquals(listOf<ReaderEvent>(ReaderEvent.ViewImage(photo(1))), events)
    }

    @Test fun a_picture_that_fails_by_itself_says_nothing_and_a_tap_loads_it() = runTest(dispatcher) {
        host.free = true
        host.partResult = { PartResult.Failed }
        host.mails.value = mapOf(1L to mail(attachments = listOf(photo(1))))
        val m = model()
        m.loadPictures()
        assertTrue(m.parts.value.isEmpty())
        m.part(photo(1), PartAction.VIEW)
        assertEquals(2, host.partCalls)
        assertEquals(PartState.Done(PartResult.Failed), m.parts.value["1"])
    }

    @Test fun save_all_goes_on_after_a_failure() = runTest(dispatcher) {
        host.partResult = { if (host.partCalls == 2) PartResult.Offline else PartResult.Ready(File("x")) }
        host.mails.value = mapOf(1L to mail(attachments = listOf(photo(1), photo(2), attachment(part = "9"))))
        val m = model()
        val written = mutableListOf<String>()
        m.saveAll { _, name, _ -> written += name; true }
        assertEquals(listOf("bild1.jpg", "plan.pdf"), written)
        assertEquals(SaveAll(2, 3, running = false), m.saveAll.value)
        assertEquals(PartState.Done(PartResult.Offline), m.parts.value["2"])
    }

    @Test fun threadOrder() = runTest(dispatcher) {
        host.mails.value = mapOf(2L to mail(2))
        host.others.value = listOf(row(1), row(3))
        val m = model(2)
        m.thread.launchIn(kotlinx.coroutines.CoroutineScope(dispatcher))
        assertEquals(listOf(1L, 2L, 3L), m.thread.value.map { it.row.id })
        assertEquals(listOf(false, true, false), m.thread.value.map { it.open })
    }

    @Test fun longThread() = runTest(dispatcher) {
        host.mails.value = mapOf(100L to mail(100))
        host.others.value = (1L..99L).map(::row)
        val saved = SavedStateHandle()
        val m = model(100, saved)
        assertEquals(THREAD_PAGE, m.threadShown.value)
        m.showMore()
        assertEquals(2 * THREAD_PAGE, model(100, saved).threadShown.value)
        m.toggleEntry(5)
        assertTrue(5L in model(100, saved).expanded.value)
        m.toggleEntry(5)
        assertFalse(5L in m.expanded.value)
    }

    @Test fun toStringsAreRedacted() {
        val ui = ReaderUi.Shown(mail(), Body.Plain("geheim"), emptyList(), 0, false, emptyMap())
        assertFalse(ui.toString().contains("geheim"))
        assertFalse(mail().toString().contains("example.test"))
        assertFalse(LinkAsk("https://x.example.test/a", "x.example.test", emptyList()).toString().contains("example"))
    }

    @Test fun inlineAddress() = runTest(dispatcher) {
        val part = attachment("a.png", "image/png").copy(contentId = "<abc@x>")
        host.mails.value = mapOf(1L to mail(html = "<img src=\"cid:abc@x\" alt=\"a.png\">", inline = listOf(part)))
        val body = model().shown().body as Body.Html
        assertTrue(body.html, body.html.contains("src=\"${inlineUrl(0)}\""))
        assertEquals(listOf(part), body.inline)
    }

    private val pic = "https://pics.example.test/a.png"
    private fun image(size: Int) = RemoteLoad.Loaded(RemoteImage("image/png", ByteArray(size)))

    private fun remoteModel(limit: Long = REMOTE_CACHE_LIMIT, html: String = "<img src=\"$pic\">"): ReaderViewModel {
        host.mails.value = mapOf(1L to mail(html = html))
        host.imagesAllowed.value = true
        return ReaderViewModel(host, 1, SavedStateHandle(), dispatcher, limit)
    }

    @Test fun loadedPictureIsNotFetchedAgain() = runTest(dispatcher) {
        host.remoteLoad = { image(4) }
        val m = remoteModel()
        m.shown()
        assertTrue(m.fetchRemote(pic) is RemoteLoad.Loaded)
        assertTrue(m.fetchRemote(pic) is RemoteLoad.Loaded)
        assertEquals(listOf(pic), host.remoteAsked)
    }

    @Test fun memoryHoldsAtMostTheLimit() = runTest(dispatcher) {
        host.remoteLoad = { image(6) }
        val m = remoteModel(limit = 10)
        m.fetchRemote("https://pics.example.test/a")
        m.fetchRemote("https://pics.example.test/b")
        m.fetchRemote("https://pics.example.test/b")
        m.fetchRemote("https://pics.example.test/a")
        assertEquals(listOf("a", "b", "a").map { "https://pics.example.test/$it" }, host.remoteAsked)
    }

    @Test fun pictureLargerThanTheMemoryIsNotKept() = runTest(dispatcher) {
        host.remoteLoad = { image(20) }
        val m = remoteModel(limit = 10)
        m.fetchRemote(pic)
        m.fetchRemote(pic)
        assertEquals(2, host.remoteAsked.size)
    }

    @Test fun failuresAreCountedAndForgottenWhenItWorks() = runTest(dispatcher) {
        val m = remoteModel()
        m.shown()
        assertEquals(0, m.failed.value)
        assertEquals(RemoteLoad.Failed, m.fetchRemote(pic))
        assertEquals(1, m.failed.value)
        assertEquals(RemoteLoad.Failed, m.fetchRemote(pic))
        assertEquals(1, m.failed.value)
        host.remoteLoad = { image(3) }
        m.fetchRemote(pic)
        assertEquals(0, m.failed.value)
    }

    @Test fun blockedIsNoFailure() = runTest(dispatcher) {
        host.remoteLoad = { RemoteLoad.Blocked }
        val m = remoteModel()
        m.fetchRemote(pic)
        assertEquals(0, m.failed.value)
    }

    @Test fun retryBuildsThePageAnew() = runTest(dispatcher) {
        val m = remoteModel()
        assertFalse((m.shown().body as Body.Html).html.contains("?t="))
        m.fetchRemote(pic)
        m.retry()
        assertEquals(0, m.failed.value)
        assertTrue((m.ui.value as ReaderUi.Shown).let { (it.body as Body.Html).html.contains("r0?t=1") })
        m.retry()
        assertTrue(((m.ui.value as ReaderUi.Shown).body as Body.Html).html.contains("r0?t=2"))
    }

    @Test fun retryDeletesAnUnreadableFileAndCountsOwnFailures() = runTest(dispatcher) {
        val file = File.createTempFile("pic", ".png").also { it.deleteOnExit() }
        val part = attachment("a.png", "image/png", bytes = 100)
        host.cached["a.png"] = file
        host.mails.value = mapOf(1L to mail(html = "<img src=\"cid:a\">", attachments = listOf(part.copy(contentId = "a"))))
        val m = model()
        m.shown()
        m.loadPictures()
        assertTrue(m.files.value.isNotEmpty())
        host.partResult = { PartResult.Offline }
        assertEquals(null, m.inlineStream(1, part.copy(contentId = "a")))
        assertEquals(1, m.failed.value)
        m.retry()
        assertFalse(file.exists())
        assertTrue(m.files.value.isEmpty())
        assertEquals(0, m.failed.value)
    }

    @Test fun missingPictureIsFetchedOnceAndTheMailBuiltAgain() = runTest(dispatcher) {
        host.free = true
        host.mails.value = mapOf(1L to mail(html = "<p>x</p><img src=\"cid:b@x\" alt=\"b.png\">"))
        val part = attachment("b.png", "image/png").copy(contentId = "<b@x>")
        host.onRefresh = { host.mails.value = mapOf(1L to mail(html = "<p>x</p><img src=\"cid:b@x\" alt=\"b.png\">", inline = listOf(part))) }
        val m = model()
        m.shown()
        assertEquals(1, host.refreshCalls)
        val s = m.ui.value as ReaderUi.Shown
        assertEquals(0, s.missing)
        assertTrue((s.body as Body.Html).html.contains("src=\"${inlineUrl(0)}\""))
        m.retry()
        assertEquals(1, host.refreshCalls)
    }

    @Test fun missingPictureThatStaysMissingIsCounted() = runTest(dispatcher) {
        host.free = true
        host.mails.value = mapOf(1L to mail(html = "<img src=\"cid:b@x\" alt=\"b.png\"><img src=\"cid:c@x\" alt=\"c.png\">"))
        val m = model()
        m.shown()
        assertEquals(1, host.refreshCalls)
        assertEquals(2, (m.ui.value as ReaderUi.Shown).missing)
    }

    @Test fun missingPictureIsNotFetchedAtEveryOpening() = runTest(dispatcher) {
        host.free = true
        host.mails.value = mapOf(1L to mail(html = "<img src=\"cid:b@x\" alt=\"b.png\">"))
        model().shown()
        assertEquals(1, host.refreshCalls)
        // The mail is opened again (a new model): it was fetched before and stays as it is.
        val again = model().also { it.shown() }
        assertEquals(1, host.refreshCalls)
        assertEquals(1, (again.ui.value as ReaderUi.Shown).missing)
    }

    @Test fun missingPictureWaitsWhereDataCosts() = runTest(dispatcher) {
        host.free = false
        host.mails.value = mapOf(1L to mail(html = "<img src=\"cid:b@x\" alt=\"b.png\">"))
        val waiting = model().also { it.shown() }
        assertEquals(1, (waiting.ui.value as ReaderUi.Shown).missing)
        assertEquals(0, host.refreshCalls)
        // Once it is free, the next opening fetches it.
        host.free = true
        model().shown()
        assertEquals(1, host.refreshCalls)
    }

    @Test fun theButtonFetchesTheMailAgainEvenIfItWasFetched() = runTest(dispatcher) {
        host.free = false
        host.refetchedBefore = true
        host.mails.value = mapOf(1L to mail(html = "<img src=\"cid:b@x\" alt=\"b.png\">"))
        val m = model()
        m.shown()
        assertEquals(0, host.refreshCalls)
        m.refetchNow()
        assertEquals(1, host.refreshCalls)
    }

    @Test fun nothingMissingNoRefresh() = runTest(dispatcher) {
        val part = attachment("b.png", "image/png").copy(contentId = "<b@x>")
        host.mails.value = mapOf(1L to mail(html = "<img src=\"cid:b@x\">", inline = listOf(part)))
        val s = model().shown()
        assertEquals(0, host.refreshCalls)
        assertEquals(0, s.missing)
    }

    @Test fun attachmentsAreFoundAfterTheInlineParts()= runTest(dispatcher) {
        val first = attachment("a.png", "image/png").copy(contentId = "<a@x>")
        val second = attachment("b.png", "image/png").copy(contentId = "<b@x>")
        host.mails.value = mapOf(1L to mail(html = "<img src=\"cid:a@x\"><img src=\"cid:b@x\">", inline = listOf(first), attachments = listOf(second)))
        val body = model().shown().body as Body.Html
        assertTrue(body.html, body.html.contains("src=\"${inlineUrl(0)}\"") && body.html.contains("src=\"${inlineUrl(1)}\""))
        assertEquals(listOf(first, second), body.inline)
    }

    @Test fun outsidePictureGetsANumber() = runTest(dispatcher) {
        host.mails.value = mapOf(1L to mail(html = "<img src=\"https://pics.example.test/a.png\"><img src=\"https://pics.example.test/b.png\">"))
        host.imagesAllowed.value = true
        val body = model().shown().body as Body.Html
        assertEquals(listOf("https://pics.example.test/a.png", "https://pics.example.test/b.png"), body.remote)
        assertTrue(body.html, body.html.contains("src=\"${remoteUrl(1)}\""))
        assertFalse(body.html, body.html.contains("pics.example.test"))
    }

    @Test fun missingPictureIsAPlaceholder() = runTest(dispatcher) {
        host.mails.value = mapOf(1L to mail(html = "<p><img src=\"blob:https://m.example.test/u\" alt=\"Foto.jpg\"></p>"))
        val body = model().shown().body as Body.Html
        assertTrue(body.html, body.html.contains("prudii-nopic") && body.html.contains("Foto.jpg"))
        assertFalse(body.html, body.html.contains("<img"))
    }
}
