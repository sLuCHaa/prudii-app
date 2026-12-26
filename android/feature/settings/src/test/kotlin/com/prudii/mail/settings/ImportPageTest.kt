package com.prudii.mail.settings

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.SwipeAction
import com.prudii.mail.data.backup.BackupException
import com.prudii.mail.data.backup.ImportAccount
import com.prudii.mail.data.backup.ImportPreview
import com.prudii.mail.data.backup.ImportProgress
import com.prudii.mail.data.backup.ImportResult
import com.prudii.mail.data.backup.ImportSelection
import com.prudii.mail.data.backup.Note
import com.prudii.mail.data.backup.ServerLine
import com.prudii.mail.data.backup.SignaturePlan
import com.prudii.mail.data.backup.SignatureTarget
import com.prudii.mail.data.backup.Skipped
import com.prudii.mail.ui.DarkMode
import com.prudii.mail.ui.Accent
import com.prudii.mail.ui.PrudiiTheme
import com.prudii.mail.ui.SettingsPane
import java.io.ByteArrayInputStream
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.xml.parsers.DocumentBuilderFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.w3c.dom.Element

private val PREVIEW = ImportPreview(
    createdAt = "2026-01-05T10:00:00Z",
    accounts = listOf(
        ImportAccount("a", "anna@example.org", "Anna", AccountKind.IMAP, false, 0, false, emptySet(),
            ServerLine("IMAP", "imap.example.org", 993), ServerLine("SMTP", "smtp.example.org", 587)),
        ImportAccount("b", "post@example.org", "Post", AccountKind.POP3, false, 12, false, setOf(Note.POP3_DELETE_OFF)),
        ImportAccount("c", "me@gmail.com", "Gmail", AccountKind.GMAIL, true, 0, false, emptySet()),
        ImportAccount("d", "old@example.org", "Alt", AccountKind.IMAP, false, 0, true, emptySet()),
    ),
    signaturesFound = true, hasCredentials = true, skipped = setOf(Skipped.MAILS, Skipped.DRAFTS, Skipped.CALENDAR),
)

private class FakeImporter : ImportHost {
    override val progress = MutableStateFlow<ImportProgress?>(null)
    var failWith: BackupException? = null
    var applies = 0
    var cancels = 0
    var result = ImportResult(listOf("n1", "n2"), listOf("n2"), emptyList(), 3)
    var applyFails = false
    var plan = SignaturePlan(
        listOf(SignatureTarget("p1", "Anna", "anna@example.org", false), SignatureTarget("p2", "Post", "post@example.org", true)),
        listOf("old@example.org"),
    )
    var signed: Set<String>? = null

    override suspend fun read(file: File, passphrase: CharArray?): ImportPreview {
        assertTrue("the copy exists while it is read", file.exists())
        failWith?.let { throw it }
        if (passphrase == null || !passphrase.concatToString().startsWith("richtig")) {
            throw BackupException(BackupException.Kind.WRONG_PASSPHRASE)
        }
        return PREVIEW
    }

    override suspend fun apply(selection: ImportSelection): ImportResult {
        applies++
        if (applyFails) throw IllegalStateException("boom")
        return result
    }

    override suspend fun signaturePlan() = plan
    override suspend fun applySignatures(accountIds: Set<String>): Int { signed = accountIds; return accountIds.size }
    override fun cancel() { cancels++ }
    override fun signIn(accountId: String) {}
}

private class FakeHost(override val importer: ImportHost?) : SettingsHost {
    override val accounts: Flow<List<SettingsAccount>> = flowOf(emptyList())
    override val notificationsAllowed: Flow<Boolean> = flowOf(true)
    override val lockScreenDetails: Flow<Boolean> = flowOf(false)
    override val syncAccounts: Flow<List<SyncAccount>> = flowOf(emptyList())
    override val preferences: Flow<Preferences> = flowOf(Preferences())
    override fun setDarkMode(mode: DarkMode) {}
    override fun setAccent(accent: Accent) {}
    override fun setSwipe(right: Boolean, action: SwipeAction) {}
    override fun setStripTracking(on: Boolean) {}
    override fun setHideStarred(on: Boolean) {}
    override fun setRemoteImages(accountId: String, on: Boolean) {}
    override suspend fun storageUse() = StorageUse(0, 0, 0)
    override suspend fun clearAttachments() {}
    override fun setNotify(accountId: String, on: Boolean) {}
    override fun setLockScreenDetails(on: Boolean) {}
    override fun fetchAll() {}
    override fun openChannel(accountId: String) {}
    override fun askForNotifications() {}
}

@OptIn(ExperimentalTestApi::class, ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h800dp-port")
class ImportPageTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    @get:Rule
    val tmp = TemporaryFolder()

    private val importer = FakeImporter()

    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun show(ui: ImportUi) = rule.setContent {
        PrudiiTheme { ImportPage(ui, null, emptyMap(), {}, {}, {}, {}, {}, {}) }
    }

    private fun model() = SettingsViewModel(FakeHost(importer))

    private fun until(what: String, check: () -> Boolean) {
        val end = System.currentTimeMillis() + 5_000
        while (!check() && System.currentTimeMillis() < end) {
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            Thread.sleep(10)
        }
        assertTrue(what, check())
    }

    private fun choose(model: SettingsViewModel, cache: File) = model.chooseBackup(cache) { ByteArrayInputStream(byteArrayOf(1, 2, 3)) }

    @Test
    fun showsWrongPassphraseMessage() {
        val model = model()
        choose(model, File(tmp.root, "import.zip"))
        until("asks for the passphrase") { model.import.value is ImportUi.Password }
        // The first ask has no error: nothing was typed yet.
        assertEquals(ImportUi.Password(wrong = false), model.import.value)
        model.submitPassphrase("falsch".toCharArray())
        until("wrong") { model.import.value == ImportUi.Password(wrong = true) }
        show(model.import.value)
        rule.onNodeWithText("The passphrase is wrong. Try again.").assertIsDisplayed()
        model.submitPassphrase("richtig-1".toCharArray())
        until("preview") { model.import.value is ImportUi.Preview }
    }

    @Test
    fun newerBackupShowsMessageAndChangesNothing() {
        importer.failWith = BackupException(BackupException.Kind.NEWER)
        val model = model()
        val cache = File(tmp.root, "import.zip")
        choose(model, cache)
        until("failed") { model.import.value is ImportUi.Failed }
        assertEquals(ImportUi.Failed(BackupException.Kind.NEWER), model.import.value)
        assertEquals(0, importer.applies)
        assertFalse(cache.exists())
        show(model.import.value)
        rule.onNodeWithText("This backup comes from a newer version of Prudii.", substring = true).assertIsDisplayed()
        rule.onNodeWithText("Nothing was changed.", substring = true).assertIsDisplayed()
    }

    @Test
    fun cacheFileIsDeleted() {
        // After success.
        val cache = File(tmp.root, "import.zip")
        val ok = model()
        choose(ok, cache)
        until("password") { ok.import.value is ImportUi.Password }
        assertTrue(cache.exists())
        ok.submitPassphrase("richtig".toCharArray())
        until("preview") { ok.import.value is ImportUi.Preview }
        assertTrue("the copy stays for the import", cache.exists())
        ok.applyImport(ImportSelection(setOf("a"), false))
        until("done") { ok.import.value is ImportUi.Done }
        assertFalse(cache.exists())

        // After an error while applying.
        importer.applyFails = true
        val bad = model()
        choose(bad, cache)
        until("password") { bad.import.value is ImportUi.Password }
        bad.submitPassphrase("richtig".toCharArray())
        until("preview") { bad.import.value is ImportUi.Preview }
        bad.applyImport(ImportSelection(setOf("a"), false))
        until("failed") { bad.import.value is ImportUi.Failed }
        assertFalse(cache.exists())

        // After backing out.
        importer.applyFails = false
        val out = model()
        choose(out, cache)
        until("password") { out.import.value is ImportUi.Password }
        assertTrue(cache.exists())
        val cancelsBefore = importer.cancels
        out.cancelImport()
        assertFalse(cache.exists())
        assertEquals(ImportUi.Start, out.import.value)
        assertTrue(importer.cancels > cancelsBefore)
    }

    @Test
    fun previewShowsWhatIsTakenAndWhatNot() {
        show(ImportUi.Preview(PREVIEW))
        rule.onNodeWithText("Anna").assertIsDisplayed()
        rule.onNodeWithText("Already on this phone").assertIsDisplayed()
        rule.onNodeWithText("IMAP: imap.\u200Bexample.\u200Borg:\u200B993", substring = true).assertIsDisplayed()
        rule.onNodeWithText("SMTP: smtp.\u200Bexample.\u200Borg:\u200B587", substring = true).assertIsDisplayed()
        rule.onNodeWithText("Sign-in needed after the import", substring = true).performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("Take over POP3 mails").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("Not taken over").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("Mails of IMAP accounts, Drafts, Calendar").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun doneOffersSignInPerAccount() {
        var signedIn: String? = null
        rule.setContent {
            PrudiiTheme {
                ImportPage(ImportUi.Done(importer.result), null, mapOf("n2" to "Gmail"), {}, {}, {}, { signedIn = it }, {}, {})
            }
        }
        rule.onNodeWithText("Gmail").assertIsDisplayed()
        rule.onNodeWithText("Sign in now").performClick()
        assertEquals("n2", signedIn)
    }

    @Test
    fun signaturesOnlyAsksBeforeReplacing() {
        val model = model()
        choose(model, File(tmp.root, "import.zip"))
        until("password") { model.import.value is ImportUi.Password }
        model.submitPassphrase("richtig".toCharArray())
        until("preview") { model.import.value is ImportUi.Preview }
        model.chooseSignatures()
        until("plan") { model.import.value is ImportUi.Signatures }
        assertEquals(0, importer.applies)
        var applied: Set<String>? = null
        val shown = model.import.value
        rule.setContent {
            PrudiiTheme { ImportPage(shown, null, emptyMap(), {}, {}, {}, {}, {}, {}, onApplySignatures = { applied = it }) }
        }
        rule.onNodeWithText("Anna").assertIsDisplayed()
        rule.onNodeWithText("Has a signature: tick to replace it").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("No account on this phone for: old@example.org").performScrollTo().assertIsDisplayed()
        // The account with a signature is not ticked by itself.
        rule.onNodeWithText("Take over signatures").performScrollTo().performClick()
        assertEquals(setOf("p1"), applied)
        model.applySignatures(setOf("p1"))
        until("done") { model.import.value is ImportUi.SignaturesDone }
        assertEquals(ImportUi.SignaturesDone(1), model.import.value)
        assertEquals(setOf("p1"), importer.signed)
        assertEquals(0, importer.applies)
    }

    @Test
    fun layoutAt400And700And1280dp() {
        val screens = listOf(
            ImportUi.Start, ImportUi.Password(true), ImportUi.Preview(PREVIEW), ImportUi.Applying,
            ImportUi.Done(importer.result), ImportUi.Failed(BackupException.Kind.DAMAGED),
            ImportUi.Signatures(importer.plan), ImportUi.SignaturesDone(2),
        )
        for (size in listOf("w400dp-h800dp-port", "w700dp-h1000dp-port", "w1280dp-h800dp-land")) {
            for (ui in screens) {
                RuntimeEnvironment.setQualifiers("+$size")
                rule.activityRule.scenario.recreate()
                rule.activityRule.scenario.onActivity {
                    it.setContent { PrudiiTheme { ImportPage(ui, ImportProgress(2, 5), mapOf("n2" to "Gmail"), {}, {}, {}, {}, {}, {}) } }
                }
                rule.waitForIdle()
                val root = rule.onRoot().getUnclippedBoundsInRoot()
                val targets = rule.onAllNodes(hasClickAction())
                val count = targets.fetchSemanticsNodes().size
                for (i in 0 until count) {
                    val box = targets[i].getUnclippedBoundsInRoot()
                    assertTrue("$size $ui target $i is ${box.height} high", box.height >= 48.dp)
                    assertTrue("$size $ui target $i is ${box.width} wide", box.width >= 48.dp)
                    assertTrue("$size $ui target $i inside", box.left >= root.left && box.right <= root.right)
                }
            }
        }
    }

    @Test
    fun backDuringImportAsksFirst() {
        val gate = kotlinx.coroutines.CompletableDeferred<ImportResult>()
        val slow = object : ImportHost by importer {
            override suspend fun apply(selection: ImportSelection): ImportResult = gate.await()
        }
        val model = SettingsViewModel(FakeHost(slow))
        var left = 0
        choose(model, File(tmp.root, "import.zip"))
        until("password") { model.import.value is ImportUi.Password }
        model.submitPassphrase("richtig".toCharArray())
        until("preview") { model.import.value is ImportUi.Preview }
        model.applyImport(ImportSelection(setOf("a"), false))
        until("applying") { model.import.value == ImportUi.Applying }
        rule.setContent { PrudiiTheme { ImportRoute(model, onBack = { left++ }) } }
        rule.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
        rule.onNodeWithText("Stop the import?").assertIsDisplayed()
        assertEquals(0, left)
        rule.onNodeWithText("Go on").performClick()
        assertEquals(0, left)
        assertEquals(ImportUi.Applying, model.import.value)
        rule.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
        rule.onNodeWithText("Stop").performClick()
        assertEquals(1, left)
    }

    @Test
    fun darkText() {
        RuntimeEnvironment.setQualifiers("+night")
        rule.activityRule.scenario.recreate()
        var content = Color.Unspecified
        var onBackground = Color.Unspecified
        rule.activityRule.scenario.onActivity {
            it.setContent {
                PrudiiTheme {
                    onBackground = MaterialTheme.colorScheme.onBackground
                    SettingsPane("Titel", {}, "Back") { content = LocalContentColor.current }
                }
            }
        }
        rule.waitForIdle()
        assertEquals(onBackground, content)
    }

    @Test
    fun stringsInAllSevenLanguages() {
        val keys = Regex("name=\"(import_[a-z_0-9]+|settings_import_text)\"")
        fun names(folder: String): Set<String> =
            keys.findAll(File("src/main/res/$folder/strings.xml").readText()).map { it.groupValues[1] }.toSet()
        val english = names("values")
        assertTrue(english.size > 40)
        for (language in listOf("de", "es", "fr", "pt", "ru", "zh")) {
            assertEquals(language, english, names("values-$language"))
            val root = DocumentBuilderFactory.newInstance().newDocumentBuilder()
                .parse(File("src/main/res/values-$language/strings.xml")).documentElement
            val nodes = root.getElementsByTagName("string")
            for (i in 0 until nodes.length) {
                val node = nodes.item(i) as Element
                if (node.getAttribute("name").startsWith("import_")) {
                    assertTrue("$language ${node.getAttribute("name")}", node.textContent.isNotBlank())
                }
            }
        }
    }

    /** The user backs out while the file is still being copied, and picks one again. */
    @Test
    fun copyThatWasBackedOutOfDoesNotStay() {
        val model = model()
        val cache = File(tmp.root, "import.zip")
        val opened = CountDownLatch(1)
        val go = CountDownLatch(1)
        model.chooseBackup(cache) { opened.countDown(); go.await(5, TimeUnit.SECONDS); ByteArrayInputStream(byteArrayOf(9)) }
        assertTrue(opened.await(5, TimeUnit.SECONDS))
        model.cancelImport()
        choose(model, cache)
        Thread.sleep(300) // time in which the second copy must not start
        go.countDown()
        until("the second file is asked for") { model.import.value is ImportUi.Password }
        Thread.sleep(300)
        assertEquals(3L, cache.length())
        model.cancelImport()
        assertFalse(cache.exists())
    }

    @Test
    fun leftOverCopyIsSwept() {
        val context = RuntimeEnvironment.getApplication()
        val file = File(context.cacheDir, IMPORT_CACHE_NAME).apply { writeText("x") }
        clearImportCache(context)
        assertFalse(file.exists())
    }
}
