package com.prudii.mail.inbox

import androidx.activity.ComponentActivity
import androidx.compose.material3.adaptive.Posture
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.SavedStateHandle
import com.prudii.mail.data.MailRepository
import com.prudii.mail.data.db.FolderEntity
import com.prudii.mail.data.db.FolderRole
import com.prudii.mail.data.db.OpReason
import com.prudii.mail.data.db.OpType
import com.prudii.mail.ui.PrudiiTheme
import kotlinx.coroutines.flow.first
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

/** Swiping, selecting and failed actions; pictures for the eye, not for a comparison. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ActionShots(private val size: String, private val mode: String) {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val db = testDatabase()
    private val box = TestMailbox(db)
    private lateinit var model: InboxViewModel
    private lateinit var inbox: FolderEntity
    private lateinit var archive: FolderEntity
    private val ids = mutableListOf<Long>()

    @Before
    fun setUp() {
        assumeTrue(shotsWanted)
        RuntimeEnvironment.setQualifiers("+$size-$mode")
        runBlocking {
            box.account("a", "Privat")
            box.account("b", "Arbeit", color = 0xFF10B981)
            inbox = box.folder("a")
            box.folder("b")
            archive = box.folder("a", role = FolderRole.ARCHIVE, path = "Archive")
            box.folder("a", role = FolderRole.TRASH, path = "Trash")
            ids += box.mail(inbox, "Mittagessen am Donnerstag?", at("2027-01-15T13:51"), "Jonas Weber", text = "Der neue Ramen-Laden am Fluss hat")
            ids += box.mail(inbox, "Vertragsentwurf für die Messe", at("2027-01-15T12:28"), "Mara Klein", attachment = true, starred = true)
            ids += box.mail(inbox, "Fotos vom Samstag", at("2027-01-14T11:30"), "Lena Vogt", read = true, text = "Endlich sortiert. Hier sind")
            ids += box.mail(inbox, "Neue Hallenzeiten", at("2027-01-14T09:30"), "Verein Nord", read = true, text = "Ab Februar gilt")
        }
    }

    @After
    fun tearDown() = db.close()

    private fun shot(name: String, fontScale: Float = 1f, steps: () -> Unit) {
        RuntimeEnvironment.setFontScale(fontScale)
        compose.activityRule.scenario.recreate()
        model = InboxViewModel(MailRepository(db), testActions(db), FakeHost(), SavedStateHandle(), { NOW }, { ZONE })
        compose.setContent { PrudiiTheme { MailLayout(model, Posture()) } }
        compose.waitForIdle()
        steps()
        compose.waitForIdle()
        compose.saveShot("task-13", "$name-${size.filter { it.isDigit() || it == 'h' }}-$mode")
    }

    private fun drag(subject: String, by: Float) =
        compose.onNode(hasContentDescription(subject, substring = true) and hasClickAction()).performTouchInput {
            down(center)
            repeat(10) { moveBy(Offset(by / 10, 0f)) }
        }

    private fun select() = runBlocking { MailRepository(db).rows(ids.take(3).toSet()).first() }.forEach(model::toggle)

    private fun more() = compose.onNodeWithContentDescription("Mehr").performClick()

    @Test fun swipeRight() = shot("wischen-rechts") { drag("Mittagessen", 150f) }

    @Test fun swipeLeft() = shot("wischen-links") { drag("Mittagessen", -150f) }

    /** Side by side the open mail has a ground of its own, in the colour of the ground behind it. */
    @Test fun swipeOpenMail() {
        assumeTrue("w400dp" !in size)
        shot("wischen-offene-mail") {
            model.openMail(ids[0])
            compose.waitForIdle()
            drag("Mittagessen", 150f)
        }
    }

    @Test fun undo() = shot("rueckgaengig") { model.archive(setOf(ids[0])) }

    @Test fun undoLarge() = shot("rueckgaengig-schrift200", 2f) { model.remove(setOf(ids[0]), false) }

    @Test fun selection() = shot("auswahl") { select() }

    @Test fun selectionMenu() = shot("auswahl-menue") {
        select()
        compose.waitForIdle()
        more()
    }

    @Test fun selectionLarge() = shot("auswahl-schrift200", 2f) { select() }

    @Test fun message() = shot("nachricht") { model.openMail(ids[1]) }

    @Test fun messageMenu() = shot("nachricht-menue") {
        model.openMail(ids[1])
        compose.waitForIdle()
        more()
    }

    @Test fun messageLarge() = shot("nachricht-schrift200", 2f) { model.openMail(ids[1]) }

    @Test fun deleting() = shot("endgueltig") { model.remove(setOf(ids[0]), true) }

    private fun failed() = runBlocking {
        box.failedOp("a", ids[0], OpType.MOVE, target = archive)
        box.failedOp("a", ids[2], value = false, reason = OpReason.NOT_FOUND)
    }

    @Test fun banner() = failed().let { shot("fehler-banner") {} }

    @Test fun sheet() = failed().let { shot("fehler-liste") { model.showFailed() } }

    @Test fun sheetLarge() = failed().let { shot("fehler-liste-schrift200", 2f) { model.showFailed() } }

    @Test fun discard() = failed().let {
        shot("fehler-verwerfen") {
            model.showFailed()
            compose.waitForIdle()
            compose.onAllNodes(hasText("Verwerfen"))[0].performClick()
        }
    }

    companion object {
        @JvmStatic
        @Parameters(name = "{0} {1}")
        fun sizes() = InboxShots.sizes()
    }
}
