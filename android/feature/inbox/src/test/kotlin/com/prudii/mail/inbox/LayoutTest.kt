package com.prudii.mail.inbox

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.adaptive.Posture
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.lifecycle.SavedStateHandle
import com.prudii.mail.data.MailRepository
import com.prudii.mail.data.db.FolderEntity
import com.prudii.mail.data.db.FolderRole
import com.prudii.mail.ui.PrudiiTheme
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

internal const val PHONE = "de-w400dp-h800dp-port"
internal const val UPRIGHT = "de-w800dp-h1280dp-port"
internal const val ACROSS = "de-w1280dp-h800dp-land"

/** The whole screen with a real database. */
@RunWith(RobolectricTestRunner::class)
abstract class LayoutTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    internal val db = testDatabase()
    internal val box = TestMailbox(db)
    internal val host = FakeHost()
    internal var posture = Posture()
    internal lateinit var model: InboxViewModel
    private var saved = SavedStateHandle()

    @After
    fun close() = db.close()

    internal fun seed(block: suspend TestMailbox.() -> Unit) = runBlocking { box.block() }

    internal fun show() {
        model = InboxViewModel(MailRepository(db), testActions(db), host, saved, { NOW }, { ZONE })
        draw()
    }

    /** The window gets another size, and Android builds the activity again. */
    internal fun turn(qualifiers: String) {
        RuntimeEnvironment.setQualifiers("+$qualifiers")
        compose.activityRule.scenario.recreate()
        draw()
    }

    /** Android has ended the process; only what was saved is left. */
    internal fun restart() {
        compose.activityRule.scenario.recreate()
        saved = SavedStateHandle(saved.keys().associateWith { saved.get<Any?>(it) })
        show()
    }

    private fun draw() {
        val (shown, folded) = model to posture
        compose.activityRule.scenario.onActivity { it.setContent { PrudiiTheme { MailLayout(shown, folded) } } }
        compose.waitForIdle()
    }

    internal fun back() {
        compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
    }

    internal fun text(text: String) = compose.onNodeWithText(text)
    internal fun button(text: String) = compose.onNode(hasText(text) and hasClickAction())
    internal fun label(label: String) = compose.onNodeWithContentDescription(label)

    /** The title of the list. */
    internal fun title(text: String) = compose.onNode(hasText(text) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
    internal fun mail(subject: String) = compose.onNode(hasContentDescription(subject, substring = true) and hasClickAction() and !hasContentDescription("Einstellungen"))
    internal fun list() = compose.onNode(hasScrollToIndexAction() and SemanticsMatcher.expectValue(SemanticsProperties.TestTag, MAIL_LIST))
    internal fun SemanticsNodeInteraction.tap() = performClick().also { compose.waitForIdle() }
    /** What TalkBack offers for the mail, next to opening it. */
    internal fun spokenActions(subject: String) =
        mail(subject).fetchSemanticsNode().config.getOrNull(SemanticsActions.CustomActions).orEmpty()
    internal fun speak(subject: String, action: String) {
        val found = spokenActions(subject).first { it.label == action }
        compose.runOnUiThread { found.action() }
        compose.waitForIdle()
    }
    internal fun swipe(subject: String, right: Boolean) {
        mail(subject).performTouchInput { if (right) swipeRight() else swipeLeft() }
        compose.waitForIdle()
    }
    internal fun hold(subject: String) {
        mail(subject).performTouchInput { longClick() }
        compose.waitForIdle()
    }
    /** Whether TalkBack calls it a tab. */
    internal fun isTab(label: String) =
        label(label).fetchSemanticsNode().config.getOrNull(SemanticsProperties.Role) == Role.Tab
    internal fun openMenu() = label("Menü").tap()

    internal suspend fun TestMailbox.twoAccounts(): Map<String, FolderEntity> {
        account("a", "Privat")
        account("b", "Arbeit", color = 0xFF10B981)
        return mapOf(
            "a" to folder("a"),
            "a-sent" to folder("a", role = FolderRole.SENT, path = "Sent"),
            "b" to folder("b"),
            // As the server lists them, not in the order of the menu.
            "b-own" to folder("b", role = FolderRole.CUSTOM, path = "Messe 2027", onServer = 0),
            "b-trash" to folder("b", role = FolderRole.TRASH, path = "Trash", onServer = 0),
            "b-spam" to folder("b", role = FolderRole.SPAM, path = "Junk", onServer = 0),
            "b-archive" to folder("b", role = FolderRole.ARCHIVE, path = "Archive"),
            "b-drafts" to folder("b", role = FolderRole.DRAFTS, path = "Drafts"),
            "b-sent" to folder("b", role = FolderRole.SENT, path = "Sent"),
        )
    }
}
