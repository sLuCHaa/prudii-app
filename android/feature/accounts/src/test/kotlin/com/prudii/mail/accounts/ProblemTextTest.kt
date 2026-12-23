package com.prudii.mail.accounts

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.ProviderPresets
import com.prudii.mail.mail.auth.GoogleTrouble
import com.prudii.mail.mail.auth.MicrosoftTrouble
import com.prudii.mail.mail.check.CheckResult
import com.prudii.mail.mail.check.ServerReply
import com.prudii.mail.mail.net.ConnectionTrouble
import com.prudii.mail.ui.PrudiiTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "de")
class ProblemTextTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private fun string(id: Int) = RuntimeEnvironment.getApplication().getString(id)

    private fun preset(id: String) = ProviderPresets.byId(id)

    private fun of(result: SetupResult, presetId: String? = null, kind: AccountKind = AccountKind.IMAP) =
        result.problem(presetId?.let(::preset), kind)

    private fun of(problem: SetupProblem) = problem.problem(null, AccountKind.IMAP)

    /** One entry per kind; the name says which. */
    private fun all(): Map<String, Problem?> = buildMap {
        put("offline", of(SetupResult.Offline))
        put("refused", of(SetupResult.Refused(ServerPart.INCOMING, null)))
        put("exists", of(SetupResult.AlreadyThere(AccountKind.IMAP)))
        put("nomailbox", of(SetupResult.NoMailbox))
        put("other", of(SetupResult.OtherAccount))
        put("notsaved", of(SetupResult.NotSaved))
        val results = listOf(
            "login" to CheckResult.LoginRefused(null), "locked" to CheckResult.Locked,
            "later" to CheckResult.TryLater, "uidl" to CheckResult.NoUidl,
        )
        for ((name, result) in results) put("trouble-$name", of(SetupResult.Trouble(ServerPart.INCOMING, result)))
        for (trouble in ConnectionTrouble.entries) {
            put("conn-$trouble", of(SetupResult.Trouble(ServerPart.INCOMING, CheckResult.Failed(trouble))))
        }
        for (trouble in GoogleTrouble.entries) put("google-$trouble", of(SetupProblem.Google(trouble, 7)))
        put("google-again", of(SetupProblem.GoogleAskedAgain))
        for (trouble in MicrosoftTrouble.entries) put("microsoft-$trouble", of(SetupProblem.Microsoft(trouble, "7")))
    }

    @Test
    fun everyProblemHasAText() {
        val problems = all().mapValues { checkNotNull(it.value) { it.key } }
        for ((name, problem) in problems) {
            assertTrue(name, string(problem.title).isNotBlank())
            assertTrue(name, string(problem.text).isNotBlank())
        }
        // Offline is one fact for all three ways in; every other kind has its own words (a refused login is the same as the check's).
        val offline = setOf("offline", "google-OFFLINE", "microsoft-OFFLINE")
        val pairs = problems.filterKeys { it !in offline && it != "refused" }.map { string(it.value.title) to string(it.value.text) }
        assertEquals(pairs.toSet().size, pairs.size)
        assertEquals(1, offline.map { problems.getValue(it).let { p -> p.title to p.text } }.toSet().size)
        // A number only where the owner needs it to report the case.
        for ((name, problem) in problems) {
            val numbered = name == "google-OTHER" || name == "microsoft-REFUSED"
            assertEquals(name, numbered, problem.number != null)
        }
        assertEquals("7", problems.getValue("google-OTHER").number)
        assertNull(SetupResult.Done.problem(null, AccountKind.IMAP))
    }

    @Test
    fun replyVerbatim() {
        val reply = ServerReply.of("Authentication failed see https://evil.example.test/x")
        val problem = checkNotNull(of(SetupResult.Refused(ServerPart.INCOMING, reply)))
        assertEquals("Authentication failed see https://evil.example.test/x", problem.reply)
        compose.setContent { PrudiiTheme { ProblemBanner(problem) } }
        val shown = compose.onNodeWithText(
            "Antwort des Servers: Authentication failed see https://evil.example.test/x",
        )
        shown.assertExists()
        // Plain text: nothing to tap.
        compose.onNode(hasText("evil.example.test", substring = true) and hasClickAction()).assertDoesNotExist()
    }

    @Test
    fun hintsPerProvider() {
        for (id in listOf("fastmail", "apple")) {
            val problem = checkNotNull(of(SetupResult.Refused(ServerPart.INCOMING, null), id))
            assertEquals(id, R.string.problem_hint_app_password, problem.hint?.res)
            assertEquals(id, preset(id)!!.appPasswordUrl, problem.link?.url)
        }
        for (id in listOf("gmx", "webde")) {
            val refused = SetupResult.Trouble(ServerPart.INCOMING, CheckResult.LoginRefused(null))
            val problem = checkNotNull(of(refused, id, AccountKind.POP3))
            assertEquals(id, R.string.problem_hint_pop3, problem.hint?.res)
            assertEquals(id, preset(id)!!.name, problem.hint?.arg)
            assertEquals(id, preset(id)!!.pop3EnableUrl, problem.link?.url)
            // With IMAP, the POP3 switch is not the reason.
            assertNull(id, of(refused, id, AccountKind.IMAP)?.hint)
        }
        assertNull(of(SetupResult.Offline, "fastmail")?.hint)
        assertNull(of(SetupResult.Refused(ServerPart.INCOMING, null), "custom")?.hint)
    }

    @Test
    fun adminConsent() {
        val problem = of(SetupProblem.Microsoft(MicrosoftTrouble.ADMIN_CONSENT, "AADSTS65001"))
        assertEquals(
            "Dein Unternehmen muss Prudii erst freigeben. Bitte wende dich an den Administrator.",
            string(problem.text),
        )
        assertNull(problem.number)
    }

    @Test
    fun outgoingFailureSaysSo() {
        val problem = checkNotNull(of(SetupResult.Trouble(ServerPart.OUTGOING, CheckResult.Failed(ConnectionTrouble.UNREACHABLE))))
        assertEquals(R.string.problem_smtp, problem.hint?.res)
        assertNotNull(problem.field)
    }
}
