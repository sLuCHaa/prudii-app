package com.prudii.mail.proto

import com.prudii.mail.account.*
import com.prudii.mail.*
import com.prudii.mail.account.FetchOutcome
import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Bundle
import android.os.Parcel
import android.provider.Settings
import android.view.WindowManager
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import com.prudii.mail.MainActivity
import com.prudii.mail.inbox.R as InboxR
import com.prudii.mail.data.IdleSupport
import com.prudii.mail.data.SyncMode
import com.prudii.mail.mail.auth.MicrosoftLogin
import com.prudii.mail.mail.auth.MicrosoftTrouble
import com.prudii.mail.mail.imap.ImapAuth
import com.prudii.mail.mail.imap.ImapLoginException
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBuild

private const val NEEDS_BATTERY = "Zurzeit alle 15 Minuten. Für 5 Minuten Akku freigeben."
private const val POP3_SENTENCE = "POP3 kann neue Mails nicht sofort melden. " +
    "Schneller geht es, wenn du das Konto als IMAP einrichtest."
private const val SAMSUNG_STEP = "Trage Prudii bei ‚Nie in den Standby‘ ein."
private const val PAUSED = "Dein Gerät hat Prudii angehalten"

class ProtoScreenTest : ProtoTestBase() {
    @get:Rule
    val compose = createEmptyComposeRule()

    private lateinit var scenario: ActivityScenario<MainActivity>

    private fun launch() {
        launchList()
        openAccounts()
    }

    /** At the end of the drawer. */
    private fun openAccounts() {
        label(app.getString(InboxR.string.menu)).performClick()
        button(app.getString(InboxR.string.open_accounts)).performClick()
        compose.waitForIdle()
    }

    /** The app starts with the mail list. */
    private fun launchList() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        compose.waitForIdle()
    }

    @After
    fun close() {
        if (::scenario.isInitialized) scenario.close()
    }

    private fun text(text: String) = compose.onNodeWithText(text)
    private fun label(label: String) = compose.onNodeWithContentDescription(label)
    private fun button(text: String) = compose.onNode(hasText(text) and hasClickAction())
    private fun field(label: String) = compose.onNode(hasText(label) and hasSetTextAction())
    private fun SemanticsNodeInteraction.tap() = performScrollTo().performClick()

    private fun nextIntent(): Intent? = shadowOf(app).nextStartedActivity

    private fun returnToApp() {
        scenario.moveToState(Lifecycle.State.STARTED)
        scenario.moveToState(Lifecycle.State.RESUMED)
        compose.waitForIdle()
    }

    private fun secure(): Boolean {
        compose.waitForIdle()
        var flags = 0
        scenario.onActivity { flags = it.window.attributes.flags }
        return flags and WindowManager.LayoutParams.FLAG_SECURE != 0
    }

    /** Android refuses to start what is not installed, once this is set. */
    private fun onlyKnownActivities() = shadowOf(app).checkActivities(true)

    private fun install(intent: Intent) {
        val component = ComponentName(intent.`package` ?: "com.android.settings", "Target")
        val packages = shadowOf(app.packageManager)
        packages.addActivityIfNotPresent(component)
        val filter = IntentFilter(intent.action).apply {
            addCategory(Intent.CATEGORY_DEFAULT)
            intent.scheme?.let(::addDataScheme)
        }
        packages.addIntentFilterForActivity(component, filter)
    }

    @Test
    fun theListLeadsToTheAccountsAndBack() {
        addAccount("a")
        launchList()
        label("15 Min., Konto anna").assertDoesNotExist()
        openAccounts()
        label("15 Min., Konto anna").assertExists()
        scenario.recreate()
        label("15 Min., Konto anna").assertExists()
        scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        label(app.getString(InboxR.string.menu)).assertIsDisplayed()
        button(app.getString(InboxR.string.open_accounts)).assertIsNotDisplayed()
    }

    @Test
    fun changingTheModeDoesNotDenyTheLastFetch() {
        launch()
        addAccount("a")
        label("15 Min., Konto anna").assertIsSelected()
        label("30 Min., Konto anna").tap()
        text("Abruf hat geklappt: keine neuen Mails").assertExists()
        text("Noch nicht abgerufen").assertDoesNotExist()
    }

    @Test
    fun fiveMinutesAskForTheBatteryAndArePlannedOnReturn() {
        addAccount("a")
        launch()
        label("5 Min., Konto anna").tap()
        text(NEEDS_BATTERY).performScrollTo().assertIsDisplayed()
        assertTrue(alarmTimes.isEmpty())
        button("Akku freigeben").tap()

        val intent = nextIntent()!!
        assertEquals(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, intent.action)
        assertEquals(Uri.parse("package:${app.packageName}"), intent.data)

        exempt(true)
        returnToApp()
        text(NEEDS_BATTERY).assertDoesNotExist()
        assertEquals(1, alarmTimes.size)

        exempt(false)
        returnToApp()
        text(NEEDS_BATTERY).assertExists()
        assertTrue(alarmTimes.isEmpty())
    }

    @Test
    fun instantAlsoAsksForTheBattery() {
        addAccount("a")
        launch()
        label("Sofort, Konto anna").tap()

        label("Sofort, Konto anna").assertIsSelected()
        text("Zurzeit alle 15 Minuten. Für „Sofort“ Akku freigeben.").assertExists()
    }

    @Test
    fun pop3CannotBeInstant() {
        addAccount("p", POP3)
        launch()

        label("Sofort, Konto bert").assertIsNotEnabled()
        label("5 Min., Konto bert").assertIsEnabled()
        text(POP3_SENTENCE).assertExists()
    }

    @Test
    fun samsungStepOpensTheListAndOnlyAsks() {
        ShadowBuild.setManufacturer("samsung")
        addAccount("a")
        launch()
        text(SAMSUNG_STEP).assertDoesNotExist()
        exempt(true)
        returnToApp()
        text(SAMSUNG_STEP).assertExists()
        text("Erledigt?").assertExists()
        button("Liste öffnen").tap()

        val intent = nextIntent()!!
        assertEquals("com.samsung.android.sm.ACTION_OPEN_CHECKABLE_LISTACTIVITY", intent.action)
        assertEquals("com.samsung.android.lool", intent.`package`)
        assertEquals(2, intent.getIntExtra("activity_type", 0))

        button("Ja, erledigt").tap()
        text(SAMSUNG_STEP).assertDoesNotExist()
    }

    @Test
    fun withoutTheSamsungListTheAppInfoOpens() {
        ShadowBuild.setManufacturer("samsung")
        exempt(true)
        onlyKnownActivities()
        install(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:x")))
        addAccount("a")
        launch()
        nextIntent()
        button("Liste öffnen").tap()

        val intent = nextIntent()!!
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, intent.action)
        assertEquals(Uri.parse("package:${app.packageName}"), intent.data)
        text("Von Hand: Einstellungen → Akku → Limits für Nutzung im Hintergrund").assertExists()
    }

    @Test
    fun nothingToOpenIsNoCrash() {
        ShadowBuild.setManufacturer("samsung")
        exempt(true)
        onlyKnownActivities()
        addAccount("a")
        launch()
        button("Liste öffnen").tap()

        text("Das ließ sich auf diesem Gerät nicht öffnen.").assertExists()
    }

    @Test
    fun otherManufacturersHaveNoSamsungStep() {
        ShadowBuild.setManufacturer("Google")
        exempt(true)
        addAccount("a")
        launch()

        text(SAMSUNG_STEP).assertDoesNotExist()
        button("Liste öffnen").assertDoesNotExist()
    }

    @Test
    fun aPauseIsShownWithTheSameButton() {
        ShadowBuild.setManufacturer("samsung")
        exempt(true)
        addAccount("a")
        sync.samsungStepDone()
        pass(61)
        launch()
        text(PAUSED).assertExists()
        button("Liste öffnen").tap()
        assertEquals("com.samsung.android.lool", nextIntent()!!.`package`)
        button("Ja, erledigt").tap()

        text(PAUSED).assertDoesNotExist()
    }

    @Test
    fun fetchNowShowsTheResult() {
        addAccount("a")
        sync.setMode("a", SyncMode.MANUAL)
        app.imap.answer = { throw ImapLoginException() }
        launch()
        label("Jetzt abrufen, Konto anna").tap()

        assertEquals(2, app.imap.configs.size)
        compose.onNode(hasText("Der Server hat die Anmeldung abgelehnt.", substring = true)).assertExists()
    }

    @Test
    fun aPauseFromBeforeTheStartAsksForTheLogin() {
        app.imap.answer = { throw ImapLoginException() }
        addAccount("a")
        app.onCreate()
        launch()

        text("Melde dich neu an. Bis dahin ruft Prudii dieses Konto nicht ab.").assertExists()
        compose.onNode(hasText("Der Server hat die Anmeldung abgelehnt.", substring = true))
            .assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-land")
    fun theFormOfAnotherAccountStartsFresh() {
        addAccount("a")
        addAccount("b", IMAP.copy(user = "bea"))
        launch()
        label("Konto anna bearbeiten").tap()
        FakeAndroidKeyStore.broken = true
        field("Passwort").performTextInput("neu")
        button("Speichern").tap()
        val notSaved = hasText("Das Konto wurde nicht gespeichert", substring = true)
        compose.onNode(notSaved).assertExists()

        label("Konto bea bearbeiten").tap()
        field("Benutzername").assertTextContains("bea")
        compose.onNode(notSaved).assertDoesNotExist()
    }

    @Test
    fun keepAliveIsASwitch() {
        launch()
        text(
            "Nur nötig, wenn Abrufe ausbleiben. Wirkt nur bei Konten, die öfter als alle 15 Minuten " +
                "abgerufen werden. Zeigt dauerhaft eine Benachrichtigung. " +
                "Den Akku musst du trotzdem freigeben.",
        ).assertExists()
        compose.onNode(hasText("Dauerhaft aktiv halten") and hasClickAction()).tap()

        assertTrue(sync.core.settings.keepAlive)
    }

    @Test
    fun anAccountIsAddedThroughTheForm() {
        launch()
        assertFalse(secure())
        button("Konto hinzufügen").tap()
        assertTrue("no screenshots of the form", secure())
        button("Speichern").tap()
        text("Gib den Server an, zum Beispiel imap.example.org.").assertExists()
        text("Gib den Benutzernamen ein.").assertExists()
        text("Gib das Passwort ein.").assertExists()

        field("Server").performTextInput("imap.test")
        field("Benutzername").performTextInput("anna")
        field("Passwort").performTextInput(PASSWORD)
        val shown = field("Passwort").fetchSemanticsNode().config
        assertTrue(SemanticsProperties.Password in shown)
        assertFalse(PASSWORD in shown[SemanticsProperties.EditableText].text)
        button("Speichern").tap()

        assertFalse(secure())
        assertEquals(IMAP, sync.currentState().accounts.single().account.server)
        assertEquals(ImapAuth.Password(PASSWORD), app.imap.configs.single().auth)
        text("anna").assertExists()
    }

    @Test
    fun editingNeverShowsTheStoredPassword() {
        addAccount("a")
        launch()
        label("Konto anna bearbeiten").tap()
        field("Server").assertTextContains("imap.test")
        val shown = field("Passwort").fetchSemanticsNode().config
        assertEquals("", shown[SemanticsProperties.EditableText].text)

        field("Server").performTextReplacement("other.test")
        button("Speichern").tap()
        text("Server oder Benutzername sind neu. Gib das Passwort noch einmal ein.").assertExists()
        assertEquals("imap.test", account("a").account.server.host)
    }

    @Test
    fun rotationKeepsTheFormButNotThePassword() {
        launch()
        button("Konto hinzufügen").tap()
        field("Server").performTextInput("imap.test")
        field("Benutzername").performTextInput("anna")
        field("Passwort").performTextInput(PASSWORD)

        val state = Bundle()
        scenario.onActivity { it.callSaveState(state) }
        val parcel = Parcel.obtain().apply { writeBundle(state) }
        val bytes = parcel.marshall()
        for (charset in listOf(Charsets.UTF_8, Charsets.UTF_16LE)) {
            assertFalse(PASSWORD in String(bytes, charset))
        }
        assertFalse(PASSWORD in deepText(state))
        assertTrue("the check must see other fields", "imap.test" in deepText(state))

        scenario.recreate()
        field("Server").assertTextContains("imap.test")
        text("Gib das Passwort noch einmal ein.").assertExists()
        assertTrue(secure())
        button("Speichern").tap()
        assertTrue(sync.currentState().accounts.isEmpty())
    }

    @Test
    fun anAccountIsDeletedAfterAskingOnce() {
        addAccount("a")
        launch()
        label("Konto anna löschen").tap()
        assertEquals(1, sync.currentState().accounts.size)
        compose.onNode(hasText("Löschen") and hasClickAction() and hasAnyAncestor(isDialog())).performClick()

        assertTrue(sync.currentState().accounts.isEmpty())
        text("Noch kein Konto. Richte eins ein, um den Abruf zu testen.").assertExists()
    }

    @Test
    @Config(sdk = [33])
    fun notificationsAreAskedForButNotNeeded() {
        addAccount("a")
        launch()
        button("Benachrichtigungen erlauben").tap()
        assertEquals(
            listOf(Manifest.permission.POST_NOTIFICATIONS),
            nextIntent()!!.getStringArrayExtra("android.content.pm.extra.REQUEST_PERMISSIONS_NAMES")!!.toList(),
        )
        assertEquals(FetchOutcome.Ok(0), account("a").outcome)

        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        returnToApp()
        button("Benachrichtigungen erlauben").assertDoesNotExist()
    }

    @Test
    @Config(sdk = [32])
    fun olderAndroidNeedsNoNotificationPermission() {
        launch()

        button("Benachrichtigungen erlauben").assertDoesNotExist()
    }

    @Test
    fun theLogIsSharedThroughTheProvider() {
        // FileProvider compares paths with a slash and so refuses every file on Windows.
        assumeTrue(File.separatorChar == '/')
        addAccount("a")
        launch()
        button("Protokoll teilen").tap()

        val chooser = nextIntent()!!
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        @Suppress("DEPRECATION")
        val send = chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
        @Suppress("DEPRECATION")
        val uri = send.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)!!
        assertEquals("${app.packageName}.export", uri.authority)
        val csv = app.contentResolver.openInputStream(uri)!!.reader().readText()
        assertTrue(csv, "IMAP" in csv && "imap.test" !in csv && "anna" !in csv)

        val other = File(app.filesDir, "x").apply { writeText("x") }
        val refused = runCatching { FileProvider.getUriForFile(app, "${app.packageName}.export", other) }
        assertTrue("only the export folder is shared", refused.isFailure)
    }

    @Test
    fun theChosenAppMayOnlyReadTheLog() {
        val uri = Uri.parse("content://export/log.csv")
        val send = csvIntent(uri)

        assertEquals(Intent.ACTION_SEND, send.action)
        assertEquals("text/csv", send.type)
        assertEquals(uri, send.clipData!!.getItemAt(0).uri)
        val access = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION
        assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, send.flags and access)
    }

    @Test
    fun narrowScreensPutTheSetupBelowTheAccounts() {
        for (size in listOf("w400dp-h800dp-port", "w700dp-h1000dp-port", "w800dp-h360dp-land")) {
            RuntimeEnvironment.setQualifiers(size)
            launch()
            val setup = text("Dieses Gerät").getUnclippedBoundsInRoot()
            val accounts = text("Konten").getUnclippedBoundsInRoot()
            assertTrue(size, setup.top > accounts.bottom)
            button("Konto hinzufügen").tap()
            text("Konten").assertDoesNotExist()
            button("Speichern").performScrollTo().assertIsDisplayed()
            scenario.close()
        }
    }

    @Test
    fun wideScreensShowTwoPanes() {
        for (size in listOf("w1280dp-h800dp-land", "w900dp-h400dp-land")) {
            RuntimeEnvironment.setQualifiers(size)
            launch()
            val setup = text("Dieses Gerät").getUnclippedBoundsInRoot()
            val accounts = text("Konten").getUnclippedBoundsInRoot()
            assertTrue(size, setup.left > accounts.right)
            button("Konto hinzufügen").tap()
            text("Konten").assertIsDisplayed()
            button("Speichern").performScrollTo().assertIsDisplayed()
            scenario.close()
        }
    }

    @Test
    fun touchTargetsAreLargeEnough() {
        addAccount("a")
        launch()
        for (label in listOf("Sofort, Konto anna", "Konto anna löschen", "Jetzt abrufen, Konto anna")) {
            val node = label(label).performScrollTo().fetchSemanticsNode()
            val height = with(node.layoutInfo.density) { node.touchBoundsInRoot.height.toDp() }
            assertTrue("$label $height", height >= 48.dp)
        }
        compose.onNode(hasText("Dauerhaft aktiv halten") and hasClickAction()).assertHeightIsAtLeast(48.dp)
    }

    private fun openSignInForm(kind: String) {
        launch()
        button("Konto hinzufügen").tap()
        button(kind).tap()
    }

    @Test
    fun aCancelledSignInLeavesTheFormUsable() {
        app.microsoft.signIn = microsoftTrouble(MicrosoftTrouble.CANCELLED)
        openSignInForm("Outlook")
        button("Mit Microsoft anmelden").tap()
        compose.waitForIdle()

        assertTrue(sync.currentState().accounts.isEmpty())
        button("Mit Microsoft anmelden").assertIsEnabled()
        compose.onNode(hasText("Microsoft hat die Anmeldung abgelehnt", substring = true)).assertDoesNotExist()
        assertEquals(1, app.microsoft.signIns)

        // The activity is rebuilt: kind and account id are kept, no field is shown.
        scenario.recreate()
        compose.waitForIdle()
        button("Mit Microsoft anmelden").assertIsEnabled()
        field("Server").assertDoesNotExist()

        app.microsoft.signIn = { MicrosoftLogin("login-1", OUTLOOK_USER) }
        button("Mit Microsoft anmelden").tap()
        compose.waitForIdle()
        assertEquals(OUTLOOK, sync.currentState().accounts.single().account.server)
    }

    @Test
    fun aRefusedSignInNamesTheNumber() {
        app.microsoft.signIn = microsoftTrouble(MicrosoftTrouble.REFUSED)
        openSignInForm("Outlook")
        button("Mit Microsoft anmelden").tap()
        compose.waitForIdle()

        text("Microsoft hat die Anmeldung abgelehnt (Fehler 7).").assertExists()
        assertTrue(sync.currentState().accounts.isEmpty())
    }

    @Test
    fun withoutPlayServicesTheFormExplainsTheAppPassword() {
        app.google.available = false
        openSignInForm("Gmail")

        text("Dieses Gerät hat keine Google-Dienste. Nimm IMAP mit einem App-Passwort.").assertExists()
        button("Mit Google anmelden").assertDoesNotExist()
    }

    @Test
    fun anOutlookAccountWithoutTheBellOffersToAllowImap() {
        addSignedIn("o", OUTLOOK)
        sync.setMode("o", SyncMode.INSTANT)
        runBlocking { sync.setIdle("o", IdleSupport.NO) }
        launch()

        text("Zurzeit alle 2 Minuten. Schneller geht es, wenn IMAP in Outlook eingeschaltet ist.")
            .assertExists()
        button("IMAP erlauben").tap()
        compose.waitForIdle()
        assertEquals(1, app.microsoft.imapAsks)
        assertEquals(IdleSupport.UNKNOWN, account("o").account.idle)
    }

    @Test
    fun anAccountThatNeedsALoginOffersToSignInAgain() {
        app.microsoft.graph = microsoftTrouble(MicrosoftTrouble.NEEDS_LOGIN)
        addSignedIn("o", OUTLOOK)
        launch()

        button("Neu anmelden").assertExists()
    }

    private fun addSignedIn(id: String, server: ServerSettings) =
        assertEquals(SaveResult.SAVED, runBlocking { sync.saveSignIn(id, server) })
}

private fun MainActivity.callSaveState(state: Bundle) =
    androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
        .callActivityOnSaveInstanceState(this, state)

/** Robolectric does not marshal everything, so look into the bundles as well. */
private fun deepText(value: Any?): String = when (value) {
    is Bundle -> value.keySet().joinToString {
        @Suppress("DEPRECATION")
        it + "=" + deepText(value.get(it))
    }
    is Iterable<*> -> value.joinToString { deepText(it) }
    is Array<*> -> value.joinToString { deepText(it) }
    else -> value.toString()
}
