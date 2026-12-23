package com.prudii.mail.proto

import com.prudii.mail.*
import com.prudii.mail.account.*
import androidx.compose.runtime.saveable.SaverScope
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ActivityScenario
import com.prudii.mail.MainActivity
import com.prudii.mail.data.AccountKind
import com.prudii.mail.inbox.R as InboxR
import com.prudii.mail.mail.pop3.Pop3Keep
import com.prudii.mail.mail.pop3.Pop3Rule
import com.prudii.mail.data.MailSecurity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.robolectric.RuntimeEnvironment

private const val WARNING = "allen anderen Geräten: Handy, Tablet, PC und Webmail"
private const val SOONER = "Gilt auch für bereits abgerufene Mails"
private const val DAYS_ERROR = "Gib eine Zahl von 1 bis 365 ein."
private const val KEEP = "Auf dem Server lassen"
private const val AFTER_FETCH = "Nach dem Abruf vom Server löschen"
private const val WITH_LOCAL = "Endgültig gelöschte Mails auch auf dem Server löschen"

class Pop3RulePaneTest : ProtoTestBase() {
    @get:Rule
    val compose = createEmptyComposeRule()

    private lateinit var scenario: ActivityScenario<MainActivity>

    private fun launch() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        compose.waitForIdle()
        label(app.getString(InboxR.string.menu)).performClick()
        button(app.getString(InboxR.string.open_accounts)).performClick()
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
    private fun switch() = compose.onNode(hasText(WITH_LOCAL) and isToggleable())
    private fun SemanticsNodeInteraction.tap() = performScrollTo().performClick()
    private fun warning() = compose.onNode(hasText(WARNING, substring = true))
    private fun daysChip() = compose.onNode(hasText("vom Server löschen", substring = true) and !hasText("Abruf", substring = true) and hasClickAction())

    private val stored: Pop3Rule get() = account("p").account.server.pop3Rule

    private fun openPop3Form() {
        addAccount("p", POP3)
        launch()
        label("Konto bert bearbeiten").tap()
    }

    @Test
    fun offByDefault() {
        openPop3Form()
        button(KEEP).assertIsSelected()
        switch().assertIsOff()
        warning().assertDoesNotExist()
        scenario.close()

        // A new account starts the same way.
        launch()
        button("Konto hinzufügen").tap()
        button("POP3").tap()
        button(KEEP).assertIsSelected()
        switch().assertIsOff()
        warning().assertDoesNotExist()
    }

    @Test
    fun oldAccountDataReadsAsTheDefault() {
        addAccount("p", POP3.copy(pop3Rule = Pop3Rule(Pop3Keep.AFTER_FETCH, 30, true)))
        val prefs = app.getSharedPreferences("proto-accounts", android.content.Context.MODE_PRIVATE)
        val old = prefs.getString("accounts", null)!!.replace(Regex(",\"pop3(Keep|Days|WithLocal)\":[^,}]+"), "")
        assertTrue("pop3" !in old)
        prefs.edit().putString("accounts", old).commit()

        assertEquals(Pop3Rule(), MailAccountStore(app).find("p")!!.server.pop3Rule)
    }

    @Test
    fun warningAppears() {
        openPop3Form()
        warning().assertDoesNotExist()
        button(AFTER_FETCH).tap()
        warning().assertExists()
        assertEquals("not saved yet", Pop3Rule(), stored)
        button(KEEP).tap()
        warning().assertDoesNotExist()
        daysChip().tap()
        warning().assertExists()
        button(KEEP).tap()
        warning().assertDoesNotExist()
        switch().tap()
        warning().assertExists()
        assertEquals("not saved yet", Pop3Rule(), stored)

        val read = warning().fetchSemanticsNode().config
        assertEquals(LiveRegionMode.Polite, read[SemanticsProperties.LiveRegion])
        val spoken = read[SemanticsProperties.Text].joinToString(" ") { it.text }
        assertTrue(spoken, "einzige Kopie liegt dann auf diesem Gerät" in spoken)
        assertTrue(spoken, spoken.startsWith("Achtung"))
        switch().tap()
        warning().assertDoesNotExist()
    }

    @Test
    fun daysField() {
        openPop3Form()
        daysChip().tap()
        for (bad in listOf("", "0", "366", "x")) {
            field("Tage nach dem Abruf").performTextReplacement(bad)
            text(DAYS_ERROR).assertExists()
            button("Speichern").assertIsNotEnabled()
        }
        for (good in listOf("1", "365")) {
            field("Tage nach dem Abruf").performTextReplacement(good)
            text(DAYS_ERROR).assertDoesNotExist()
            button("Speichern").assertIsEnabled()
        }
        button("Speichern").tap()
        assertEquals(Pop3Rule(Pop3Keep.AFTER_DAYS, 365, false), stored)
    }

    @Test
    fun cancelKeepsRule() {
        openPop3Form()
        button(AFTER_FETCH).tap()
        switch().tap()
        button("Abbrechen").tap()
        assertEquals(Pop3Rule(), stored)

        label("Konto bert bearbeiten").tap()
        button(KEEP).assertIsSelected()
        switch().assertIsOff()
    }

    @Test
    fun theRuleIsSavedWithoutAPassword() {
        openPop3Form()
        button(AFTER_FETCH).tap()
        button("Speichern").tap()
        assertEquals(Pop3Rule(Pop3Keep.AFTER_FETCH), stored)
        assertEquals(PASSWORD, app.pop3.configs.last().password)
    }

    @Test
    fun otherEditsKeepTheStoredRule() {
        val rule = Pop3Rule(Pop3Keep.AFTER_DAYS, 30, true)
        addAccount("p", POP3.copy(pop3Rule = rule))
        launch()
        label("Konto bert bearbeiten").tap()
        button("Speichern").tap() // nothing typed at all
        assertEquals(rule, stored)

        label("Konto bert bearbeiten").tap()
        field("Passwort").performTextInput("neu")
        button("Speichern").tap()
        assertEquals(rule, stored)
        assertEquals("neu", app.pop3.configs.last().password)

        label("Konto bert bearbeiten").tap()
        field("Port").performTextReplacement("1995")
        field("Passwort").performTextInput("noch-neu")
        button("Speichern").tap()
        assertEquals(1995, account("p").account.server.port)
        assertEquals(rule, stored)
    }

    @Test
    fun theFormCarriesTheRuleThrough() {
        val rule = Pop3Rule(Pop3Keep.AFTER_DAYS, 30, true)
        val account = MailAccount("p", POP3.copy(pop3Rule = rule), "")
        val form = AccountForm(account)
        assertEquals(account.server, form.server())
        assertEquals(rule, form.copy(host = "pop.other.test").server()?.pop3Rule)
        assertEquals(rule, AccountForm.Saver.let { saver ->
            val saved = with(saver) { SaverScope { true }.save(form) }!!
            saver.restore(saved)!!.server()?.pop3Rule
        })
    }

    @Test
    fun ruleSavedAlone() {
        addAccount("p", POP3)
        val db = sync.mail.db.pop3MailDao()
        assertEquals(listOf("a"), runBlocking { db.forAccount("p") }.map { it.uidl })
        val logins = app.pop3.configs.size
        val before = account("p")

        assertEquals(SaveResult.SAVED, save("p", POP3.copy(pop3Rule = Pop3Rule(Pop3Keep.AFTER_FETCH)), password = ""))

        assertEquals("UIDLs are kept: no forgetServer", listOf("a"), runBlocking { db.forAccount("p") }.map { it.uidl })
        assertEquals("no new login", logins, app.pop3.configs.size)
        assertEquals(before.account.lastRunAt, account("p").account.lastRunAt)
        assertEquals(before.account.idle, account("p").account.idle)
        assertEquals(Pop3Rule(Pop3Keep.AFTER_FETCH), stored)
    }

    @Test
    fun aNewServerForgetsTheUidlsAndNothingElseDoes() {
        addAccount("p", POP3)
        val db = sync.mail.db.pop3MailDao()
        assertEquals(SaveResult.PASSWORD_NEEDED, save("p", POP3.copy(host = "pop.other.test"), password = ""))
        assertEquals("nothing saved: UIDLs stay", listOf("a" to false), runBlocking { db.forAccount("p") }.map { it.uidl to it.matched })

        assertEquals(SaveResult.SAVED, save("p", POP3.copy(host = "pop.other.test"), password = "neu"))
        assertEquals("pop.other.test", account("p").account.server.host)
        // The fetch after the save found the mail again by its content: the numbers were forgotten before.
        assertEquals(listOf(true), runBlocking { db.forAccount("p") }.map { it.matched })
    }

    @Test
    fun soonerHint() {
        openPop3Form()
        compose.onNode(hasText(SOONER, substring = true)).assertDoesNotExist()
        button(AFTER_FETCH).tap()
        compose.onNode(hasText(SOONER, substring = true)).assertExists()
        button(KEEP).tap()
        compose.onNode(hasText(SOONER, substring = true)).assertDoesNotExist()
        // A rule that is no stricter than the stored one has no hint.
        button(AFTER_FETCH).tap()
        button("Speichern").tap()
        label("Konto bert bearbeiten").tap()
        button(AFTER_FETCH).assertIsSelected()
        compose.onNode(hasText(SOONER, substring = true)).assertDoesNotExist()
        button(KEEP).tap()
        compose.onNode(hasText(SOONER, substring = true)).assertDoesNotExist()
    }

    @Test
    fun noRuleForOtherKinds() {
        addAccount("i", IMAP)
        launch()
        label("Konto anna bearbeiten").tap()
        text("Mails auf dem Server").assertDoesNotExist()
        assertNull(AccountForm(MailAccount("i", IMAP, "")).server()?.pop3Rule?.takeIf { it != Pop3Rule() })
        assertEquals(AccountKind.IMAP, account("i").account.server.kind)
    }

    @Test
    fun theWarningIsReadableOnEveryScreen() {
        for (size in listOf("w400dp-h800dp-port", "w700dp-h1000dp-port", "w1280dp-h800dp-land")) {
            for (scale in listOf(1f, 2f)) {
                RuntimeEnvironment.setQualifiers(size)
                RuntimeEnvironment.setFontScale(scale)
                if (::scenario.isInitialized) scenario.close()
                if (scale == 1f && size.startsWith("w400")) addAccount("p", POP3)
                launch()
                label("Konto bert bearbeiten").tap()
                button(AFTER_FETCH).tap()
                val box = warning().performScrollTo()
                box.assertIsDisplayed()
                val bounds = box.getUnclippedBoundsInRoot()
                val root = compose.onRoot().getUnclippedBoundsInRoot()
                assertTrue("$size $scale $bounds", bounds.left >= root.left && bounds.right <= root.right)
                val text = box.fetchSemanticsNode().config[SemanticsProperties.Text].joinToString { it.text }
                for (part in listOf("Handy, Tablet, PC und Webmail", "einzige Kopie")) assertTrue("$size $scale", part in text)
            }
        }
    }
}
