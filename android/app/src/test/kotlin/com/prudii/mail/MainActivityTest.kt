package com.prudii.mail

import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.assertIsDisplayed
import androidx.test.core.app.ActivityScenario
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.test.performClick
import androidx.core.content.FileProvider
import org.junit.Assume.assumeTrue
import org.robolectric.Shadows.shadowOf
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.SavedStateHandle
import com.prudii.mail.proto.ProtoTestBase
import com.prudii.mail.proto.diagnosticsFooter
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.w3c.dom.Element
import org.junit.Rule
import org.junit.Test
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import androidx.compose.ui.test.onNodeWithTag
import androidx.lifecycle.ViewModelProvider

/** The first screen decides between the setup and the mail list. */
class MainActivityTest : ProtoTestBase() {
    @get:Rule
    val compose = createEmptyComposeRule()

    @Test
    @Config(qualifiers = "de")
    fun firstStart() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            compose.waitForIdle()
            compose.onNodeWithText("Willkommen bei Prudii Mail").assertIsDisplayed()
            scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            compose.waitForIdle()
            scenario.onActivity { assertEquals(true, it.isFinishing) }
        }
    }

    @Test
    @Config(qualifiers = "de")
    fun withAnAccountTheListComes() {
        addAccount("a")
        ActivityScenario.launch(MainActivity::class.java).use {
            compose.waitForIdle()
            compose.onNodeWithText("Willkommen bei Prudii Mail").assertDoesNotExist()
        }
    }

    private fun notification(id: String) =
        Intent(app, MainActivity::class.java).putExtra(EXTRA_OPEN_ACCOUNT, id)

    private fun signInAgainTitle() = compose.onAllNodesWithText("Neu anmelden")

    @Test
    @Config(qualifiers = "de")
    fun theNotificationOpensSignInAgainAndBackReturnsToTheList() {
        addAccount("a")
        ActivityScenario.launch<MainActivity>(notification("a")).use { scenario ->
            compose.waitForIdle()
            signInAgainTitle()[0].assertIsDisplayed()
            scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            compose.waitForIdle()
            assertEquals(0, signInAgainTitle().fetchSemanticsNodes().size)
            compose.onNodeWithText("Konten").assertDoesNotExist()
            scenario.onActivity { assertEquals(false, it.isFinishing) }
        }
    }

    @Test
    @Config(qualifiers = "de")
    fun anUnknownAccountLeadsToTheList() {
        addAccount("a")
        ActivityScenario.launch<MainActivity>(notification("gone")).use {
            compose.waitForIdle()
            compose.onNodeWithText("Konten").assertIsDisplayed()
            assertEquals(0, signInAgainTitle().fetchSemanticsNodes().size)
        }
    }

    @Test
    @Config(qualifiers = "de")
    fun rotationKeepsPage() {
        addAccount("a")
        ActivityScenario.launch<MainActivity>(notification("a")).use { scenario ->
            compose.waitForIdle()
            scenario.recreate()
            compose.waitForIdle()
            signInAgainTitle()[0].assertIsDisplayed()
        }
        // The process was gone: the saved state alone brings the screen back.
        val saved = SavedStateHandle()
        MainViewModel(saved).signInAgain("a")
        val again = MainViewModel(saved)
        assertEquals(true to "a", again.accountsOpen.value to again.signAgainOf.value)
    }

    /** The stack is the same in both widths: a turn loses neither the page nor the way back. */
    @Test
    @Config(qualifiers = "w400dp-h800dp")
    fun anOpenPageStaysWhenTheWidthChanges() {
        addAccount("a")
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            compose.waitForIdle()
            fun width(qualifiers: String) {
                RuntimeEnvironment.setQualifiers(qualifiers)
                scenario.recreate()
                compose.waitForIdle()
            }
            scenario.onActivity {
                val screens = ViewModelProvider(it)[MainViewModel::class.java]
                screens.openSettings()
                screens.openFromHome(Screen.Settings("storage"))
                screens.openSettings("import")
            }
            compose.waitForIdle()
            compose.onNodeWithTag(OVERVIEW_PANE).assertDoesNotExist()
            width("w1280dp-h800dp")
            compose.onNodeWithTag(OVERVIEW_PANE).assertIsDisplayed()
            compose.onNodeWithText("Choose backup file").assertIsDisplayed()
            width("w400dp-h800dp")
            compose.onNodeWithTag(OVERVIEW_PANE).assertDoesNotExist()
            compose.onNodeWithText("Choose backup file").assertIsDisplayed()
            scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            compose.waitForIdle()
            compose.onNodeWithText("Storage and import").assertIsDisplayed()
        }
    }

    @Test
    fun diagnosticsOnlyInDebug() {
        assertNull(diagnosticsFooter(false) { true })
        assertNotNull(diagnosticsFooter(true) { true })
        // The unit tests run the debug build; the release build has the switch off (build.gradle.kts).
        assertTrue(BuildConfig.DIAGNOSTICS)
    }

    @Test
    @Config(qualifiers = "de")
    fun theLogIsSharedThroughTheProvider() {
        // FileProvider compares paths with a slash and so refuses every file on Windows.
        assumeTrue(File.separatorChar == '/')
        addAccount("a")
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            compose.waitForIdle()
            // The log button sits on the notifications page of the settings.
            scenario.onActivity { ViewModelProvider(it)[MainViewModel::class.java].openSettings("notifications") }
            compose.waitForIdle()
            compose.onNodeWithText("Protokoll teilen").performScrollTo().performClick()
            compose.waitForIdle()
            val chooser = shadowOf(app).nextStartedActivity!!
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
    fun noGermanLeft() {
        val root = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(File("src/main/res/values/strings.xml")).documentElement
        val names = (0 until root.childNodes.length).map(root.childNodes::item).filterIsInstance<Element>()
            .map { it.getAttribute("name") }.toSet()
        assertEquals(setOf("app_name", "log_text", "log_share", "log_failed", "open_failed"), names)
    }
}
