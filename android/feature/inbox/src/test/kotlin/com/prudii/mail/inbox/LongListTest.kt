package com.prudii.mail.inbox

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.MailRepository
import com.prudii.mail.data.db.FolderRole
import com.prudii.mail.ui.PrudiiTheme
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.ParameterizedRobolectricTestRunner.Parameters
import org.robolectric.RuntimeEnvironment

/** A long mixed list of IMAP, Outlook and POP3 mails: at every width and in both modes, nothing is cut off. */
@RunWith(ParameterizedRobolectricTestRunner::class)
class LongListTest(private val size: String, private val mode: String) {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val db = testDatabase()
    private val box = TestMailbox(db)
    private val host = FakeHost()

    @Before
    fun setUp() {
        RuntimeEnvironment.setQualifiers("+$size-$mode")
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun longList() {
        val subjects = mutableListOf<String>()
        runBlocking {
            val kinds = mapOf("a" to AccountKind.IMAP, "o" to AccountKind.OUTLOOK, "p" to AccountKind.POP3)
            for ((id, kind) in kinds) {
                box.account(id, "Konto $id mit einem ziemlich langen Namen", kind)
                // More on the server than here: older mail can be loaded for every kind.
                val inbox = box.folder(id, onServer = 500, role = FolderRole.INBOX)
                repeat(12) {
                    val subject = "Betreff $id$it der Mail mit einer wirklich sehr langen Betreffzeile, die umbrechen muss"
                    subjects += subject
                    box.mail(inbox, subject, at("2027-01-15T10:00") - (subjects.size * 3_600_000L), text = "Vorschau ".repeat(30))
                }
            }
        }
        host.change { it.copy(localOnly = setOf("p")) }
        val model = InboxViewModel(MailRepository(db), testActions(db), host, SavedStateHandle(), { NOW }, { ZONE })
        compose.setContent { PrudiiTheme { InboxScreen(model, navigation = {}, onOpen = {}) } }
        compose.waitForIdle()
        val width = compose.onRoot().getUnclippedBoundsInRoot().right
        val list = compose.onNode(hasScrollToIndexAction())
        for (subject in subjects) {
            list.performScrollToNode(hasContentDescription(subject, substring = true))
            val row = compose.onNode(hasContentDescription(subject, substring = true) and hasClickAction())
            row.assertIsDisplayed()
            val bounds = row.getUnclippedBoundsInRoot()
            assertTrue("$subject starts inside", bounds.left >= 0.dp)
            assertTrue("$subject ends inside: ${bounds.right} of $width", bounds.right <= width)
        }
        list.performScrollToNode(hasText("Ältere Mails laden"))
        compose.onNodeWithText("Ältere Mails laden").assertIsDisplayed()
    }

    companion object {
        @JvmStatic
        @Parameters(name = "{0} {1}")
        fun sizes() = listOf("de-w400dp-h800dp-port", "de-w700dp-h900dp-port", "de-w1280dp-h800dp-land")
            .flatMap { size -> listOf("notnight", "night").map { arrayOf(size, it) } }
    }
}
