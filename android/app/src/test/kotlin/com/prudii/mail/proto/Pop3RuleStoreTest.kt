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

class Pop3RuleStoreTest : ProtoTestBase() {
    private val stored: Pop3Rule get() = account("p").account.server.pop3Rule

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
}
