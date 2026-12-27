package com.prudii.mail.compose

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import com.prudii.mail.data.AddResult
import com.prudii.mail.ui.PrudiiTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

internal const val PHONE = "w400dp-h800dp-port"
internal const val SMALL_TABLET = "w700dp-h900dp-port"
internal const val TABLET = "w1000dp-h800dp-land"
internal const val DESKTOP = "w1280dp-h800dp-land"

@OptIn(ExperimentalCoroutinesApi::class, ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
class ComposeScreenTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val host = FakeComposeHost()
    private val dispatcher = UnconfinedTestDispatcher()
    private val closed = mutableListOf<ComposeClosed>()
    private val opened = mutableListOf<String>()
    private lateinit var model: ComposeViewModel
    private var font = 1f

    @Before fun before() = Dispatchers.setMain(dispatcher)
    @After fun after() = Dispatchers.resetMain()

    private fun draw() {
        val shown = model
        compose.activityRule.scenario.onActivity {
            it.setContent {
                val d = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(d.density, font)) {
                    PrudiiTheme { ComposeScreen(shown, { reason -> closed += reason }, onOpenAccount = { opened += it }) }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun show(fontScale: Float = 1f) {
        font = fontScale
        model = ComposeViewModel(host, 1, SavedStateHandle(), saveDelayMillis = 500)
        draw()
    }

    private fun basics() {
        compose.onNodeWithContentDescription("Close").assertIsDisplayed()
        compose.onNodeWithContentDescription("Attach file").assertIsDisplayed()
        compose.onNodeWithContentDescription("Send").assertIsDisplayed()
        compose.onNodeWithContentDescription("More").assertIsDisplayed()
        compose.onNodeWithText("New message").assertIsDisplayed()
        compose.onNodeWithText("ich@example.test").assertIsDisplayed()
        compose.onNodeWithTag("field-TO").assertIsDisplayed()
        compose.onNodeWithTag("field-SUBJECT").assertIsDisplayed()
        compose.onNodeWithTag("field-BODY").assertIsDisplayed()
        compose.onNodeWithText("Cc Bcc").assertIsDisplayed()
    }

    @Test @Config(qualifiers = PHONE) fun phone() { show(); basics() }
    @Test @Config(qualifiers = SMALL_TABLET) fun smallTablet() { show(); basics() }
    @Test @Config(qualifiers = TABLET) fun tablet() { show(); basics() }
    @Test @Config(qualifiers = DESKTOP) fun desktop() { show(); basics() }
    @Test @Config(qualifiers = "$PHONE-night") fun dark() { show(); basics() }
    @Test @Config(qualifiers = PHONE) fun bigFont() { show(fontScale = 2f); basics() }

    @Test @Config(qualifiers = DESKTOP) fun textIsNotWiderThan840() {
        show()
        val width = compose.onNodeWithTag("field-BODY").getUnclippedBoundsInRoot().let { it.right - it.left }
        assertTrue("$width", width <= 840.dp)
    }

    private fun ready(body: String = "Hallo", to: String = "an@example.test", accounts: List<SenderAccount> = listOf(ACCOUNT_A, ACCOUNT_B)): FakeComposeHost =
        FakeComposeHost(blankDraft().copy(to = com.prudii.mail.rules.parseAddresses(to), subject = "Betreff", text = body), accounts)

    private fun showWith(h: FakeComposeHost, fontScale: Float = 1f) {
        font = fontScale
        model = ComposeViewModel(h, 1, SavedStateHandle(), saveDelayMillis = 500)
        draw()
    }

    @Test @Config(qualifiers = PHONE) fun sendButtonSends() {
        val h = ready()
        showWith(h)
        compose.onNodeWithContentDescription("Send").assertIsEnabled().performClick()
        compose.waitForIdle()
        assertEquals(1, h.sent.size)
        assertEquals(listOf(ComposeClosed.SENT), closed)
    }

    @Test @OptIn(ExperimentalTestApi::class) @Config(qualifiers = PHONE) fun ctrlEnterSends() {
        val h = ready()
        showWith(h)
        compose.onNodeWithTag("field-BODY").requestFocus()
        compose.onRoot().performKeyInput {
            keyDown(Key.CtrlLeft)
            keyDown(Key.Enter)
            keyUp(Key.Enter)
            keyUp(Key.CtrlLeft)
        }
        compose.waitForIdle()
        assertEquals(1, h.sent.size)
        assertEquals("Hallo", h.sent.single()!!.draft.text)
    }

    @Test @Config(qualifiers = PHONE) fun blockerNamesTheReasonAndTheDraftStaysOpen() {
        show()
        compose.onNodeWithContentDescription("Send").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Add a recipient first.").assertIsDisplayed()
        compose.onNodeWithContentDescription("Send").assertIsEnabled()
        assertTrue(closed.isEmpty())
    }

    @Test @Config(qualifiers = PHONE) fun badAddressIsNamed() {
        showWith(ready(to = "kaputt"))
        compose.onNodeWithContentDescription("Send").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("“kaputt” is not a valid address.").assertIsDisplayed()
    }

    @Test @Config(qualifiers = PHONE) fun noServerLeadsToTheAccount() {
        showWith(ready(accounts = listOf(ACCOUNT_A.copy(canSend = false))))
        compose.onNodeWithContentDescription("Send").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("This account has no outgoing mail server yet.").assertIsDisplayed()
        compose.onNodeWithText("Open account").performClick()
        assertEquals(listOf("a"), opened)
    }

    @Test @Config(qualifiers = DESKTOP) fun blockerOnTheDesktop() {
        show()
        compose.onNodeWithContentDescription("Send").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Add a recipient first.").assertIsDisplayed()
    }

    @Test @Config(qualifiers = "$PHONE-night") fun blockerInTheDark() {
        showWith(ready(accounts = listOf(ACCOUNT_A.copy(canSend = false))))
        compose.onNodeWithContentDescription("Send").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Open account").assertIsDisplayed()
    }

    @Test @Config(qualifiers = PHONE) fun blockerWithBigFont() {
        showWith(ready(accounts = listOf(ACCOUNT_A.copy(canSend = false))), fontScale = 2f)
        compose.onNodeWithContentDescription("Send").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Open account").assertIsDisplayed()
    }

    @Test @Config(qualifiers = PHONE) fun forgottenAttachmentIsAsked() {
        val h = ready(body = "Im Anhang findest du den Plan.")
        showWith(h)
        compose.onNodeWithContentDescription("Send").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Forgot the attachment?").assertIsDisplayed()
        compose.onNodeWithText("Attach file").assertIsDisplayed()
        assertEquals(0, h.sent.size)
        compose.onNodeWithText("Send without attachment").performClick()
        compose.waitForIdle()
        assertEquals(1, h.sent.size)
    }

    @Test @Config(qualifiers = PHONE) fun theButtonIsOffWhileSending() {
        val h = ready()
        h.sendGate = kotlinx.coroutines.CompletableDeferred()
        showWith(h)
        compose.onNodeWithContentDescription("Send").performClick()
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Send").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Attach file").assertIsNotEnabled()
        h.sendGate!!.complete(Unit)
        compose.waitForIdle()
        assertEquals(listOf(ComposeClosed.SENT), closed)
    }

    @Test @Config(qualifiers = PHONE) fun typingReachesTheDraft() {
        show()
        compose.onNodeWithTag("field-SUBJECT").performTextInput("Hallo")
        compose.mainClock.advanceTimeBy(700)
        model.onStop()
        compose.waitForIdle()
        assertEquals("Hallo", host.stored.value!!.draft.subject)
    }

    @Test @Config(qualifiers = PHONE) fun rotation() {
        show()
        compose.onNodeWithTag("field-BODY").performTextInput("Hallo Welt")
        compose.onNodeWithTag("field-BODY").performTextInputSelection(TextRange(3))
        compose.waitForIdle()
        RuntimeEnvironment.setQualifiers("+w800dp-h400dp-land")
        compose.activityRule.scenario.recreate()
        draw()
        compose.onNodeWithTag("field-BODY").assertIsFocused()
        val ui = model.ui.value as ComposeUi.Editing
        assertEquals("Hallo Welt", ui.form.body.text)
        assertEquals(TextRange(3), ui.form.body.selection)
        assertEquals(ComposeField.BODY, ui.focus)
        compose.onNodeWithTag("field-BODY").assertTextContainsInput("Hallo Welt")
        // The turn stopped the screen: what was typed is stored, in the same draft.
        assertEquals("Hallo Welt", host.stored.value!!.draft.text)
        assertTrue(host.saves.all { it.id == 1L })
    }

    @Test @Config(qualifiers = PHONE) fun discardAsksFirst() {
        show()
        compose.onNodeWithTag("field-SUBJECT").performTextInput("x")
        compose.onNodeWithContentDescription("More").performClick()
        compose.onNodeWithText("Discard draft").performClick()
        compose.onNodeWithText("Discard this draft?").assertIsDisplayed()
        assertEquals(0, host.discarded)
        compose.onNodeWithText("Cancel").performClick()
        assertEquals(0, host.discarded)
        compose.onNodeWithContentDescription("More").performClick()
        compose.onNodeWithText("Discard draft").performClick()
        compose.onNodeWithText("Discard").performClick()
        compose.waitForIdle()
        assertEquals(1, host.discarded)
        assertEquals(listOf(ComposeClosed.DISCARDED), closed)
    }

    @Test @Config(qualifiers = PHONE) fun closeButtonKeepsContent() {
        show()
        compose.onNodeWithTag("field-SUBJECT").performTextInput("Betreff")
        compose.onNodeWithContentDescription("Close").performClick()
        compose.waitForIdle()
        assertEquals(listOf(ComposeClosed.KEPT), closed)
        assertEquals("Betreff", host.stored.value!!.draft.subject)
    }

    @Test @Config(qualifiers = PHONE) fun senderCanBePicked() {
        show()
        compose.onNodeWithText("ich@example.test").performClick()
        compose.onNodeWithText("Arbeit").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("arbeit@example.test").assertIsDisplayed()
    }

    @Test @Config(qualifiers = PHONE) fun fromRowSaysWhichAccountIsChosen() {
        show()
        val node = compose.onNode(androidx.compose.ui.test.hasStateDescription("ich@example.test")).fetchSemanticsNode()
        assertEquals("ich@example.test", node.config[androidx.compose.ui.semantics.SemanticsProperties.StateDescription])
    }

    @Test @Config(qualifiers = PHONE) fun saveFailureIsTold() {
        show()
        host.failSaves = 1
        compose.onNodeWithTag("field-BODY").performTextInput("Wichtig")
        model.onStop()
        compose.waitForIdle()
        compose.onNodeWithText("The draft could not be saved").assertIsDisplayed()
    }

    private fun withFiles(vararg files: com.prudii.mail.data.db.DraftFileEntity) {
        host.stored.value = host.stored.value!!.copy(files = files.toList())
        compose.waitForIdle()
    }

    private val planJpg get() = file(5, "Plan.jpg", "image/jpeg", 1_258_291, originalBytes = 7_130_316, located = true)

    @Test @Config(qualifiers = PHONE) fun attachSheetAsksWhereFromAndSurvivesRotation() {
        show()
        compose.onNodeWithContentDescription("Attach file").performClick()
        compose.onNodeWithText("Photo or video").assertIsDisplayed()
        compose.onNodeWithText("From the gallery").assertIsDisplayed()
        compose.onNodeWithText("From this device or a cloud app").assertIsDisplayed()
        compose.onNodeWithText("All files together 25 MB at most.").assertIsDisplayed()
        RuntimeEnvironment.setQualifiers("+w800dp-h400dp-land")
        compose.activityRule.scenario.recreate()
        draw()
        compose.onNodeWithText("Photo or video").assertIsDisplayed()
        assertTrue(host.addedTo.isEmpty())
    }

    @Test @Config(qualifiers = PHONE) fun shrunkPictureRow() {
        show()
        withFiles(planJpg)
        compose.onNodeWithText("Plan.jpg").assertIsDisplayed()
        compose.onNodeWithText("shrunk \u00b7 6.8 MB \u2192 1.2 MB").assertIsDisplayed()
        compose.onNodeWithText("Location removed").assertIsDisplayed()
        compose.onNodeWithText("Total: 1.2 MB").assertIsDisplayed()
        compose.onNodeWithContentDescription("Remove Plan.jpg").assertIsDisplayed()
        compose.onNodeWithText("Send original").performClick()
        compose.waitForIdle()
        assertEquals(listOf(5L to true), host.originals)
    }

    @Test @Config(qualifiers = PHONE) fun originalChosenCountsTheOriginal() {
        show()
        withFiles(file(5, "Plan.jpg", "image/jpeg", 1_258_291, originalBytes = 7_130_316, located = true, useOriginal = true))
        compose.onNodeWithText("Total: 6.8 MB").assertIsDisplayed()
        compose.onNodeWithText("Location removed").assertIsDisplayed()
    }

    @Test @Config(qualifiers = PHONE) fun videoHintButNeverLocationRemoved() {
        show()
        withFiles(file(6, "Clip.mp4", "video/mp4", 3_000_000))
        compose.onNodeWithText("May contain the place it was taken").assertIsDisplayed()
        compose.onNodeWithText("Location removed").assertDoesNotExist()
    }

    @Test @Config(qualifiers = PHONE) fun sourceGoneOffersRemoveAndRetry() {
        show()
        host.added = AddResult.Unreadable
        model.addFile(android.net.Uri.parse("content://example.test/doc/Plan.pdf"))
        compose.waitForIdle()
        compose.onNodeWithText("Plan.pdf").assertIsDisplayed()
        compose.onNodeWithText("Could not be loaded").assertIsDisplayed()
        host.added = AddResult.Added(1)
        compose.onNodeWithText("Try again").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Plan.pdf").assertDoesNotExist()
        assertEquals(2, host.addedTo.size)
    }

    @Test @Config(qualifiers = PHONE) fun sourceGoneCanBeRemoved() {
        show()
        host.added = AddResult.Unreadable
        model.addFile(android.net.Uri.parse("content://example.test/doc/Plan.pdf"))
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Remove Plan.pdf").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Plan.pdf").assertDoesNotExist()
    }

    @Test @Config(qualifiers = PHONE) fun loadingAndTooLargeRows() {
        show()
        host.gate = kotlinx.coroutines.CompletableDeferred()
        host.added = AddResult.TooLarge
        model.addFile(android.net.Uri.parse("content://example.test/doc/Vertrag.pdf"))
        compose.waitForIdle()
        compose.onNodeWithText("Loading \u2026").assertIsDisplayed()
        host.gate!!.complete(Unit)
        compose.waitForIdle()
        compose.onNodeWithText("File is too large (max. 25 MB)").assertIsDisplayed()
    }

    @Test @Config(qualifiers = PHONE) fun bigFontWithFiles() {
        show(fontScale = 2f)
        withFiles(planJpg)
        compose.onNodeWithText("Plan.jpg").assertExists()
        compose.onNodeWithText("Send original").assertExists()
        compose.onNodeWithText("Total: 1.2 MB").assertExists()
    }

    @Test @Config(qualifiers = "$DESKTOP-night") fun darkDesktopWithFiles() {
        show()
        withFiles(planJpg)
        compose.onNodeWithText("Total: 1.2 MB").assertIsDisplayed()
    }

    private fun androidx.compose.ui.test.SemanticsNodeInteraction.assertTextContainsInput(text: String) =
        assertTrue(fetchSemanticsNode().config.toString().contains(text))

    private fun reply(kind: com.prudii.mail.data.db.DraftKind = com.prudii.mail.data.db.DraftKind.REPLY) =
        FakeComposeHost(blankDraft().copy(kind = kind, originalId = 7, subject = "Re: Termin", quoteText = "Mara schrieb um 14:28:\n> Hallo"))

    private fun quoteChecks() {
        compose.onNodeWithText("Reply").assertIsDisplayed()
        compose.onNodeWithText("Show history").assertIsDisplayed()
        compose.onNodeWithTag("quote").assertDoesNotExist()
        compose.onNodeWithTag("quote-toggle").performClick()
        compose.onNodeWithTag("quote").assertIsDisplayed()
        compose.onNodeWithText("Hide history").assertIsDisplayed()
    }

    @Test @Config(qualifiers = PHONE) fun quotePhone() { showWith(reply()); quoteChecks() }
    @Test @Config(qualifiers = SMALL_TABLET) fun quoteSmallTablet() { showWith(reply()); quoteChecks() }
    @Test @Config(qualifiers = TABLET) fun quoteTablet() { showWith(reply()); quoteChecks() }
    @Test @Config(qualifiers = DESKTOP) fun quoteDesktop() { showWith(reply()); quoteChecks() }
    @Test @Config(qualifiers = "$PHONE-night") fun quoteDark() { showWith(reply()); quoteChecks() }
    @Test @Config(qualifiers = PHONE) fun quoteBigFont() { showWith(reply(), fontScale = 2f); compose.onNodeWithTag("quote-toggle").performClick(); compose.onNodeWithTag("quote").assertIsDisplayed() }

    @Test @Config(qualifiers = PHONE) fun forwardTitle() {
        showWith(reply(com.prudii.mail.data.db.DraftKind.FORWARD))
        compose.onNodeWithText("Forward").assertIsDisplayed()
    }

    @Test @Config(qualifiers = PHONE) fun failedForwardFileCanBeTriedAgain() {
        val h = reply(com.prudii.mail.data.db.DraftKind.FORWARD)
        h.stored.value = h.stored.value!!.copy(
            files = listOf(file(5, "a.pdf", "application/pdf", 0).copy(state = com.prudii.mail.data.db.FileState.FAILED, source = com.prudii.mail.data.db.AttachmentInfo("a.pdf", 10, "2"))),
        )
        showWith(h)
        compose.onNodeWithText("Could not be loaded").assertIsDisplayed()
        compose.onNodeWithText("Try again").performClick()
        compose.waitForIdle()
        assertEquals(listOf(5L), h.retried)
        assertTrue(h.resumed.contains(1L))
    }

    @Test @Config(qualifiers = DESKTOP) fun turningKeepsTextAndCursor() {
        val h = reply()
        showWith(h)
        compose.onNodeWithTag("field-BODY").performTextInput("Danke dir")
        compose.onNodeWithTag("field-BODY").performTextInputSelection(TextRange(5))
        RuntimeEnvironment.setQualifiers("+w800dp-h1280dp-port")
        compose.activityRule.scenario.recreate()
        draw()
        compose.onNodeWithTag("field-BODY").assertTextContains("Danke dir")
        assertEquals(TextRange(5), model.ui.value.let { (it as ComposeUi.Editing).form.body.selection })
    }

    @Test fun signature_block_can_be_removed() {
        host.accountHtml["a"] = "<p>Sig A</p>"
        show()
        compose.onNodeWithTag("signature_block").assertExists()
        compose.onNodeWithTag("signature_remove").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        compose.waitForIdle()
        compose.onNodeWithTag("signature_block").assertDoesNotExist()
        assertEquals("", host.draftHtml)
    }

    // ---- the head, the message and the signature ----

    @Test @Config(qualifiers = PHONE) fun labelsStayWhenFieldsAreFilled() {
        showWith(ready())
        compose.onNodeWithTag("compose_head").assertIsDisplayed()
        for (label in listOf("From", "To", "Subject")) compose.onNodeWithText(label).assertIsDisplayed()
    }

    @Test @Config(qualifiers = PHONE) fun messageHasOnlyAPlaceholder() {
        show()
        compose.onNodeWithText("Write your message").assertIsDisplayed()
        compose.onNodeWithTag("field-BODY").performTextInput("Hallo")
        compose.waitForIdle()
        compose.onNodeWithText("Write your message").assertDoesNotExist()
    }

    @Test @Config(qualifiers = PHONE) fun signatureStandsRightBelowTheText() {
        host.accountHtml["a"] = "<p>Sig A</p>"
        show()
        val body = compose.onNodeWithTag("field-BODY").getUnclippedBoundsInRoot()
        val line = compose.onNodeWithTag("signature_divider").getUnclippedBoundsInRoot()
        assertTrue("${body.bottom - body.top}", body.bottom - body.top <= 100.dp)
        assertTrue("${line.top - body.bottom}", line.top - body.bottom <= 24.dp)
        assertTrue(line.top >= body.bottom)
    }

    @Test @Config(qualifiers = PHONE) fun signatureStandsAboveTheQuote() {
        val h = reply()
        h.accountHtml["a"] = "<p>Sig A</p>"
        showWith(h)
        val line = compose.onNodeWithTag("signature_divider").getUnclippedBoundsInRoot()
        val toggle = compose.onNodeWithTag("quote-toggle").getUnclippedBoundsInRoot()
        assertTrue(line.bottom <= toggle.top)
    }

    @Test @Config(qualifiers = PHONE) fun noDividerWithoutSignature() {
        show()
        compose.onNodeWithTag("signature_divider").assertDoesNotExist()
        compose.onNodeWithTag("signature_block").assertDoesNotExist()
    }

    @Test @Config(qualifiers = PHONE) fun importedDividerIsNotDoubled() {
        host.accountHtml["a"] = "<table data-prudii-divider><tr><td>&nbsp;</td></tr></table><p>Sig A</p>"
        show()
        compose.onNodeWithTag("signature_block").assertExists()
        compose.onNodeWithTag("signature_divider").assertDoesNotExist()
    }

    @Test @Config(qualifiers = PHONE) fun tapBelowPutsTheCursorIntoTheMessage() {
        showWith(ready(body = "Hallo"))
        compose.onNodeWithTag("field-BODY").performTextInputSelection(TextRange(0))
        compose.onNodeWithTag("tap_below").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(TextRange(5), (model.ui.value as ComposeUi.Editing).form.body.selection)
        compose.onNodeWithTag("field-BODY").assertIsFocused()
    }

    @Test fun darkSignatureHasNoWhiteGround() {
        val page = signaturePage("<div style=\"background:#ffffff;color:#000\"><p>Sig A</p></div>", dark = true, ground = 0x1D1D20)
        assertTrue(page, page.contains("background:transparent"))
        assertTrue(page, page.contains("--prudii-ground:#1d1d20"))
        // The white ground of the signature is overridden by the ground of the page.
        assertTrue(page, page.contains("background-color:var(--prudii-ground,#1d1d20)!important"))
        val light = signaturePage("<p>Sig A</p>", dark = false, ground = 0xFFFFFF)
        assertTrue(light, light.contains("background:transparent") && light.contains("color:#000"))
    }
}
