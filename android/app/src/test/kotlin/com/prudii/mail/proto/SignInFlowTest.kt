package com.prudii.mail.proto

import com.prudii.mail.account.*
import com.prudii.mail.*
import android.app.Activity
import android.app.PendingIntent
import android.accounts.AccountManager
import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.app.ActivityOptionsCompat
import androidx.test.core.app.ActivityScenario
import com.prudii.mail.data.AccountKind
import com.prudii.mail.mail.auth.GoogleAuthException
import com.prudii.mail.mail.auth.GoogleGrant
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.robolectric.Shadows.shadowOf

/** Plays the part of the system: answers what the form launches, or leaves it open. */
internal class FakeRegistry : ActivityResultRegistry() {
    val inputs = mutableListOf<Any?>()
    var lastCode = 0

    /** Null leaves the dialog open. */
    var reply: (input: Any?) -> Pair<Int, Intent?>? = { null }

    override fun <I, O> onLaunch(
        requestCode: Int,
        contract: ActivityResultContract<I, O>,
        input: I,
        options: ActivityOptionsCompat?,
    ) {
        inputs += input
        lastCode = requestCode
        reply(input)?.let { (code, data) -> dispatchResult(requestCode, code, data) }
    }
}

/** The account form of the test app, with the registry of the test. */
internal object FlowHost {
    val registry = FakeRegistry()
    var closed = 0
}

class SignInHost : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val owner = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = FlowHost.registry
        }
        val sync = (application as TestPrudiiApp).sync
        val actions = SignInActions(
            googleAvailable = sync::googleAvailable,
            googleChooser = sync::googleChooser,
            googleAuthorize = sync::googleAuthorize,
            googleGrant = sync::googleGrant,
            microsoftSignIn = { hint -> sync.microsoftSignIn(this, hint) },
            save = sync::saveSignIn,
        )
        setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                var form by rememberSaveable(stateSaver = AccountForm.Saver) {
                    mutableStateOf<AccountForm?>(AccountForm("form-1"))
                }
                val open = form
                if (open == null) {
                    Text("zu")
                } else {
                    AccountFormPane(
                        form = open,
                        saved = null,
                        onChange = { form = it },
                        onSave = { _, _ -> SaveResult.FAILED },
                        signIn = actions,
                        onClose = {
                            FlowHost.closed++
                            form = null
                        },
                    )
                }
            }
        }
    }
}

class SignInFlowTest : ProtoTestBase() {
    @get:Rule
    val compose = createEmptyComposeRule()

    private lateinit var scenario: ActivityScenario<SignInHost>

    @Before
    fun open() {
        FlowHost.registry.reply = { null }
        FlowHost.registry.inputs.clear()
        FlowHost.closed = 0
        shadowOf(app.packageManager).addActivityIfNotPresent(ComponentName(app, SignInHost::class.java))
        scenario = ActivityScenario.launch(SignInHost::class.java)
        compose.onNodeWithText("Gmail").performClick()
    }

    @After
    fun close() = scenario.close()

    private fun signInButton() = compose.onNodeWithText("Mit Google anmelden")

    private fun chosen(email: String) = Intent().putExtra(AccountManager.KEY_ACCOUNT_NAME, email)

    private fun consentIntent(): PendingIntent =
        PendingIntent.getActivity(app, 0, Intent(), PendingIntent.FLAG_IMMUTABLE)

    private fun errorShown(text: String) = compose.onNode(hasText(text, substring = true))

    private fun nothingSaved() = assertTrue(sync.currentState().accounts.isEmpty())

    @Test
    fun aCancelledChooserChangesNothing() {
        FlowHost.registry.reply = { Activity.RESULT_CANCELED to null }
        signInButton().performClick()
        compose.waitForIdle()

        assertEquals(1, FlowHost.registry.inputs.size)
        assertTrue(app.google.authorized.isEmpty())
        nothingSaved()
        signInButton().assertIsEnabled()
        errorShown("Google hat die Anmeldung abgelehnt").assertDoesNotExist()
    }

    @Test
    fun aTokenFromTheChooserSavesTheGmailAccount() {
        FlowHost.registry.reply = { Activity.RESULT_OK to chosen(GMAIL_USER) }
        signInButton().performClick()
        compose.waitForIdle()

        assertEquals(listOf(GMAIL_USER), app.google.authorized.distinct())
        val saved = sync.currentState().accounts.single().account
        assertEquals("form-1", saved.id)
        assertEquals(GMAIL, saved.server)
        assertEquals(1, FlowHost.closed)
    }

    @Test
    fun anAcceptedConsentSavesTheAccount() {
        var asked = 0
        app.google.authorize = {
            if (asked++ == 0) GoogleGrant.Consent(consentIntent()) else GoogleGrant.Token(FAKE_TOKEN)
        }
        FlowHost.registry.reply = { input ->
            if (input is Intent) Activity.RESULT_OK to chosen(GMAIL_USER) else Activity.RESULT_OK to Intent()
        }
        signInButton().performClick()
        compose.waitForIdle()

        assertEquals(2, FlowHost.registry.inputs.size)
        assertEquals(GMAIL, sync.currentState().accounts.single().account.server)
        assertEquals(1, FlowHost.closed)
    }

    @Test
    fun aCancelledConsentShowsNoErrorAndSavesNothing() {
        app.google.authorize = { GoogleGrant.Consent(consentIntent()) }
        app.google.grant = { throw GoogleAuthException(16) }
        FlowHost.registry.reply = { input ->
            if (input is Intent) Activity.RESULT_OK to chosen(GMAIL_USER) else Activity.RESULT_CANCELED to null
        }
        signInButton().performClick()
        compose.waitForIdle()

        nothingSaved()
        errorShown("Google hat die Anmeldung abgelehnt").assertDoesNotExist()
        signInButton().assertIsEnabled()
        assertEquals(0, FlowHost.closed)
    }

    @Test
    fun aRefusalNamesTheNumber() {
        app.google.authorize = { throw GoogleAuthException(10) }
        FlowHost.registry.reply = { Activity.RESULT_OK to chosen(GMAIL_USER) }
        signInButton().performClick()
        compose.waitForIdle()

        errorShown("Google hat die Anmeldung abgelehnt (Fehler 10).").assertExists()
        nothingSaved()
        signInButton().assertIsEnabled()
    }

    @Test
    fun aRealErrorInTheConsentResultNamesTheNumberEvenWithoutResultOk() {
        app.google.authorize = { GoogleGrant.Consent(consentIntent()) }
        app.google.grant = { throw GoogleAuthException(8) }
        FlowHost.registry.reply = { input ->
            if (input is Intent) Activity.RESULT_OK to chosen(GMAIL_USER) else Activity.RESULT_CANCELED to Intent()
        }
        signInButton().performClick()
        compose.waitForIdle()

        errorShown("Fehler 8").assertExists()
        nothingSaved()
    }

    @Test
    fun theFormAndTheConsentSurviveARecreation() {
        app.google.authorize = { GoogleGrant.Consent(consentIntent()) }
        FlowHost.registry.reply = { input ->
            if (input is Intent) Activity.RESULT_OK to chosen(GMAIL_USER) else null
        }
        signInButton().performClick()
        compose.waitForIdle()
        assertEquals("the consent dialog is open", 2, FlowHost.registry.inputs.size)
        nothingSaved()

        scenario.recreate()
        compose.waitForIdle()
        // Gmail stays chosen: no host field, and the sign-in button is still there.
        signInButton().assertExists()

        FlowHost.registry.dispatchResult(FlowHost.registry.lastCode, Activity.RESULT_OK, Intent())
        compose.waitForIdle()

        val saved = sync.currentState().accounts.single().account
        assertEquals("form-1", saved.id)
        assertEquals(AccountKind.GMAIL, saved.server.kind)
        assertEquals(GMAIL_USER, saved.server.user)
    }
}
