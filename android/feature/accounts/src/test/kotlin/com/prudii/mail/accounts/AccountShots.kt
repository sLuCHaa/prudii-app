package com.prudii.mail.accounts

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.SavedStateHandle
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.MailSecurity
import com.prudii.mail.data.SyncMode
import com.prudii.mail.mail.pop3.Pop3Keep
import com.prudii.mail.mail.pop3.Pop3Rule
import com.prudii.mail.ui.PrudiiTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.GraphicsMode

/** The account pages as pictures, for the eye; only drawn if PRUDII_SHOTS is set. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AccountShots {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val host = FakeAccountsHost()

    @Before
    fun setUp() {
        assumeTrue(shotsWanted)
        Dispatchers.setMain(UnconfinedTestDispatcher())
        host.list.value = listOf(
            accountUi("imap", "Privat"),
            accountUi("pop", "Verein", AccountKind.POP3, mode = SyncMode.EVERY_15, smtp = ServerDraft("smtp.example.test", 465, MailSecurity.TLS)),
            accountUi("ms", "Outlook", AccountKind.OUTLOOK, needsLogin = true),
            accountUi("bad", "Büro", needsLogin = true),
            accountUi("fail", "Werkstatt", failing = true),
        )
    }

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun shot(
        name: String, id: String, qualifiers: String, scale: Float = 1f, fetch: Boolean = false,
        setup: AccountsViewModel.() -> Unit = {},
    ) {
        RuntimeEnvironment.setQualifiers("+$qualifiers")
        RuntimeEnvironment.setFontScale(scale)
        compose.activityRule.scenario.recreate()
        val model = AccountsViewModel(host, SavedStateHandle())
        model.open(id)
        if (fetch) model.openFetch()
        model.setup()
        compose.activityRule.scenario.onActivity {
            it.setContent { PrudiiTheme { AccountsRoute(model, onClose = {}, onWelcome = {}, onNotifications = {}) } }
        }
        compose.waitForIdle()
        compose.saveShot("accounts", name)
    }

    @Test
    fun pictures() {
        shot("imap-400-light", "imap", "de-w400dp-h900dp-notnight")
        shot("pop-400-dark-2x", "pop", "de-w400dp-h900dp-night", 2f)
        shot("bad-400-light", "bad", "de-w400dp-h900dp-notnight")
        shot("fail-700-rtl", "fail", "ar-w700dp-h1000dp-notnight")
        shot("pop-1280-dark", "pop", "de-w1280dp-h900dp-night")
        shot("pop-fetch-400-light", "pop", "de-w400dp-h900dp-notnight", fetch = true)
        shot("imap-fetch-400-dark-2x", "imap", "de-w400dp-h900dp-night", 2f, fetch = true)
    }

    @Test
    fun subPages() {
        val sizes = listOf(
            Triple("400-light", "de-w400dp-h900dp-notnight", 1f),
            Triple("400-dark-2x", "de-w400dp-h900dp-night", 2f),
            Triple("700-rtl", "ar-w700dp-h1000dp-notnight", 1f),
        )
        for ((tag, size, scale) in sizes) {
            shot("rule-days-$tag", "pop", size, scale) {
                openRule()
                setRule(Pop3Rule(Pop3Keep.AFTER_DAYS, 3))
            }
            shot("servers-pop-$tag", "pop", size, scale) {
                openServers()
                setHost("pop2.example.test")
                setPassword("x".repeat(8))
                host.result = SetupResult.Refused(ServerPart.OUTGOING, null)
                saveServers()
            }
            shot("again-password-$tag", "bad", size, scale) {
                openSignAgain()
                host.result = SetupResult.Refused(ServerPart.INCOMING, null)
                setPassword("x".repeat(8))
                signAgain()
            }
            shot("again-microsoft-$tag", "ms", size, scale) { openSignAgain() }
        }
    }

    @Test
    fun signature() {
        host.signatureHtmls["pop"] = "<p>Verein</p>"
        val html = "<html><body><p><b>Alex Example</b><br>Verein e. V.</p><img src=\"sig_files/a.png\"></body></html>".toByteArray()
        val sizes = listOf(
            Triple("400-light", "de-w400dp-h900dp-notnight", 1f),
            Triple("400-dark-2x", "de-w400dp-h900dp-night", 2f),
            Triple("700-rtl", "ar-w700dp-h1000dp-notnight", 1f),
        )
        for ((tag, size, scale) in sizes) {
            shot("signature-text-$tag", "imap", size, scale) { openSignature(); setSignature("Alex Example\nVerein e. V.") }
            shot("signature-html-$tag", "imap", size, scale) { openSignature(); importSignature(html) }
            shot("signature-error-$tag", "imap", size, scale) { openSignature(); importSignature("  ".toByteArray()) }
        }
    }
}
