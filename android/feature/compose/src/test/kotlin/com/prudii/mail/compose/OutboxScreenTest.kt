package com.prudii.mail.compose

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.semantics.getOrNull
import com.prudii.mail.data.db.OutboxReason
import com.prudii.mail.data.db.OutboxState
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
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class OutboxScreenTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val dispatcher = UnconfinedTestDispatcher()
    private val edited = mutableListOf<Long>()
    private val accounts = mutableListOf<String>()
    private var backs = 0

    @Before fun before() = Dispatchers.setMain(dispatcher)
    @After fun after() = Dispatchers.resetMain()

    private fun show(host: FakeOutboxHost, font: Float = 1f): OutboxViewModel {
        val model = OutboxViewModel(host)
        compose.activityRule.scenario.onActivity {
            it.setContent {
                val d = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(d.density, font)) {
                    PrudiiTheme { OutboxScreen(model, { backs++ }, { id -> edited += id }, { id -> accounts += id }) }
                }
            }
        }
        compose.waitForIdle()
        return model
    }

    private fun has(text: String) = compose.onNodeWithText(text, substring = true).assertIsDisplayed()
    private fun buttons(vararg names: String) {
        val all = listOf("Edit", "Delete", "It arrived", "Send again", "Open account", "File again", "Hide")
        for (name in all) {
            val found = compose.onAllNodesWithText(name).fetchSemanticsNodes().size
            assertEquals(name, if (name in names) 1 else 0, found)
        }
    }

    @Test @Config(qualifiers = PHONE) fun everyState() {
        // One row at a time, so that the buttons belong to it.
        val cases = listOf(
            Triple(mailRow(1, OutboxState.QUEUED), "Waiting for a connection", arrayOf("Edit", "Delete")),
            Triple(mailRow(1, OutboxState.QUEUED, attempts = 2, notBefore = System.currentTimeMillis() + 3_600_000), "Next try", arrayOf("Edit", "Delete")),
            // The time has passed: no past time is shown.
            Triple(mailRow(1, OutboxState.QUEUED, attempts = 2, notBefore = 0), "Waiting for a connection", arrayOf("Edit", "Delete")),
            Triple(mailRow(1, OutboxState.QUEUED, handedOver = true), "Waiting for a connection", arrayOf("Delete")),
            Triple(mailRow(1, OutboxState.SENDING), "Sending …", emptyArray()),
            Triple(mailRow(1, OutboxState.UNCERTAIN), "Checking …", emptyArray()),
            Triple(
                mailRow(1, OutboxState.UNCERTAIN, asks = true),
                "Unclear whether it arrived. The connection broke while sending.", arrayOf("It arrived", "Send again", "Delete"),
            ),
            Triple(mailRow(1, OutboxState.FAILED, OutboxReason.RECIPIENT), "Sending failed. The server does not know this address.", arrayOf("Delete", "Edit")),
            Triple(mailRow(1, OutboxState.FAILED, OutboxReason.LOGIN), "Sending failed. The sign-in was refused.", arrayOf("Delete", "Edit", "Send again", "Open account")),
            Triple(mailRow(1, OutboxState.FAILED, OutboxReason.NO_SERVER), "Sending failed.", arrayOf("Delete", "Edit", "Send again", "Open account")),
            Triple(mailRow(1, OutboxState.FAILED, OutboxReason.TOO_SLOW), "Sending failed.", arrayOf("Delete", "Edit", "Send again")),
            Triple(mailRow(1, OutboxState.FAILED, OutboxReason.NO_ANSWER), "Sending failed.", arrayOf("Delete", "Edit", "Send again")),
            Triple(mailRow(1, OutboxState.FAILED, OutboxReason.TOO_LARGE), "Sending failed. The mail is too large", arrayOf("Delete", "Edit")),
            Triple(mailRow(1, OutboxState.FAILED, OutboxReason.REJECTED), "Sending failed. The server refused", arrayOf("Delete", "Edit")),
            Triple(
                mailRow(1, OutboxState.SENT, OutboxReason.COPY), "Sent. The copy in “Sent” is missing.", arrayOf("File again", "Hide"),
            ),
        )
        for ((row, text, names) in cases) {
            val host = FakeOutboxHost(listOf(row))
            val activity = compose.activityRule.scenario
            activity.recreate()
            show(host)
            has(text)
            buttons(*names)
        }
    }

    @Test @Config(qualifiers = PHONE) fun everyReasonHasItsOwnSentence() {
        val sentences = mutableSetOf<String>()
        for (reason in OutboxReason.entries) {
            compose.activityRule.scenario.recreate()
            show(FakeOutboxHost(listOf(mailRow(1, OutboxState.FAILED, reason))))
            val text = compose.onAllNodesWithText("Sending failed.", substring = true).fetchSemanticsNodes()
                .single().config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.Text)!!.joinToString("") { it.text }
            assertTrue(text, text.length > "Sending failed. ".length)
            sentences += text
        }
        assertEquals(8, sentences.size)
    }

    @Test @Config(qualifiers = PHONE) fun resendAfterDoubtWarnsFirst() {
        val host = FakeOutboxHost(listOf(mailRow(1, OutboxState.UNCERTAIN, asks = true)))
        show(host)
        compose.onNodeWithText("Send again").performClick()
        has("If the mail arrives twice, it had already arrived.")
        assertTrue(host.calls.isEmpty())
        compose.onAllNodesWithText("Send again")[1].performClick()
        assertEquals(listOf("resend:1"), host.calls)
    }

    @Test @Config(qualifiers = PHONE) fun deleteAsks() {
        val host = FakeOutboxHost(listOf(mailRow(1, OutboxState.QUEUED)))
        show(host)
        compose.onNodeWithText("Delete").performClick()
        has("Delete this mail?")
        assertTrue(host.calls.isEmpty())
        compose.onNodeWithText("Cancel").performClick()
        assertTrue(host.calls.isEmpty())
        compose.onNodeWithText("Delete").performClick()
        compose.onAllNodesWithText("Delete")[1].performClick()
        assertEquals(listOf("discard:1"), host.calls)
    }

    @Test @Config(qualifiers = PHONE) fun editFailed() {
        val host = FakeOutboxHost(listOf(mailRow(1, OutboxState.FAILED, OutboxReason.RECIPIENT)))
        show(host)
        compose.onNodeWithText("Edit").performClick()
        compose.waitForIdle()
        assertEquals(listOf(77L), edited)
        assertTrue(host.mails.value.isEmpty())
    }

    @Test @Config(qualifiers = PHONE) fun raceWithWorker() {
        val host = FakeOutboxHost(listOf(mailRow(1, OutboxState.QUEUED)))
        host.editAnswer = null
        show(host)
        compose.onNodeWithText("Edit").performClick()
        compose.waitForIdle()
        has("Already being sent")
        assertTrue(edited.isEmpty())
        assertEquals(1, host.mails.value.size)
    }

    @Test @Config(qualifiers = PHONE) fun actionsOfTheCopy() {
        val host = FakeOutboxHost(listOf(mailRow(1, OutboxState.SENT, OutboxReason.COPY), mailRow(2, OutboxState.SENT, OutboxReason.COPY)))
        show(host)
        compose.onAllNodesWithText("File again")[0].performClick()
        compose.onAllNodesWithText("Hide")[1].performClick()
        assertEquals(listOf("refile:1", "hide:2"), host.calls)
    }

    @Test @Config(qualifiers = PHONE) fun openAccountAndArrived() {
        val host = FakeOutboxHost(listOf(mailRow(1, OutboxState.FAILED, OutboxReason.LOGIN)))
        show(host)
        compose.onNodeWithText("Open account").performClick()
        assertEquals(listOf("a"), accounts)
        val other = FakeOutboxHost(listOf(mailRow(2, OutboxState.UNCERTAIN, asks = true)))
        compose.activityRule.scenario.recreate()
        show(other)
        compose.onNodeWithText("It arrived").performClick()
        assertEquals(listOf("arrived:2"), other.calls)
    }

    @Test @Config(qualifiers = PHONE) fun hiddenWhenEmpty() {
        val host = FakeOutboxHost(listOf(mailRow(1, OutboxState.QUEUED)))
        show(host)
        has("Betreff 1")
        host.mails.value = emptyList()
        compose.waitForIdle()
        has("Nothing is waiting to be sent.")
    }

    private fun basics() {
        compose.onNodeWithContentDescription("Back").assertIsDisplayed()
        has("Outbox")
        has("Betreff 1")
        has("Waiting for a connection")
        compose.onAllNodesWithText("Delete")[0].assertIsDisplayed()
    }

    private fun rows() = FakeOutboxHost(listOf(mailRow(1, OutboxState.QUEUED), mailRow(2, OutboxState.FAILED, OutboxReason.LOGIN)))

    @Test @Config(qualifiers = PHONE) fun phone() { show(rows()); basics() }
    @Test @Config(qualifiers = SMALL_TABLET) fun smallTablet() { show(rows()); basics() }
    @Test @Config(qualifiers = TABLET) fun tablet() { show(rows()); basics() }
    @Test @Config(qualifiers = DESKTOP) fun desktop() { show(rows()); basics() }
    @Test @Config(qualifiers = "$PHONE-night") fun dark() { show(rows()); basics() }
    @Test @Config(qualifiers = PHONE) fun bigFont() { show(rows(), font = 2f); basics() }
}
