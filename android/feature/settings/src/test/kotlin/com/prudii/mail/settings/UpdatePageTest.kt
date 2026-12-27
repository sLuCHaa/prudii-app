package com.prudii.mail.settings

import android.content.Intent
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
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import com.prudii.mail.ui.PrudiiTheme
import com.prudii.mail.ui.SettingsPane
import com.prudii.mail.data.SwipeAction
import com.prudii.mail.ui.DarkMode
import com.prudii.mail.ui.Accent
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

private open class SettingsHostStub : SettingsHost {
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

private class FakeUpdater : UpdateHost {
    override val versionName = "0.1.0"
    override val checkDaily = MutableStateFlow(true)
    override val state = MutableStateFlow<UpdateUi>(UpdateUi.Idle)
    var checks = 0
    var updates = 0
    override fun setCheckDaily(on: Boolean) { checkDaily.value = on }
    override fun check() { checks++ }
    override fun update() { updates++ }
    override fun settle() {}
}

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h800dp-port")
class UpdatePageTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private fun show(
        state: UpdateUi, daily: Boolean = true, onDaily: (Boolean) -> Unit = {}, onCheck: () -> Unit = {}, onUpdate: () -> Unit = {},
        lastCheck: Long? = null, onCancel: () -> Unit = {},
    ) = rule.setContent {
        PrudiiTheme { UpdatePage(state, daily, "0.1.0", {}, onDaily = onDaily, onCheck = onCheck, onUpdate = onUpdate, lastCheck = lastCheck, onCancel = onCancel) }
    }

    @Test
    fun versionSwitchAndCheckButton() {
        var checks = 0
        var daily: Boolean? = null
        show(UpdateUi.Idle, onDaily = { daily = it }, onCheck = { checks++ })
        rule.onNodeWithText("0.1.0").assertIsDisplayed()
        rule.onNodeWithText("Installed version").assertIsDisplayed()
        rule.onNodeWithText("Check for updates").performClick()
        assertEquals(false, daily)
        rule.onNodeWithText("Check now").performClick()
        assertEquals(1, checks)
    }

    @Test
    fun updateOnlyAfterTapOnTheButton() {
        var updates = 0
        show(UpdateUi.Available("0.2.0", "Fixes"), onUpdate = { updates++ })
        rule.onNodeWithText("Version 0.2.0 is available").assertIsDisplayed()
        assertEquals(0, updates)
        rule.onNodeWithText("Update").performClick()
        assertEquals(1, updates)
    }

    @Test
    fun availableShowsNotesAndSizeOnTheButton() {
        var updates = 0
        show(UpdateUi.Available("0.2.0", "- One\n* Two\n\n• Three\nFour\nFive\nSix", 11_534_336L), onUpdate = { updates++ }, lastCheck = System.currentTimeMillis())
        rule.onNodeWithText("What’s new in this version").assertIsDisplayed()
        for (line in listOf("One", "Two", "Three", "Four", "Five")) rule.onNodeWithText(line).assertIsDisplayed()
        // Five lines at most.
        rule.onNodeWithText("Six").assertDoesNotExist()
        rule.onNodeWithText("Last checked:", substring = true).assertIsDisplayed()
        rule.onNodeWithText("Update · ", substring = true).performClick()
        assertEquals(1, updates)
    }

    @Test
    fun noteLinesDropMarksAndBlankLines() {
        assertEquals(listOf("A", "B", "C"), noteLines("- A\n\n * B \n• C"))
        assertEquals(5, noteLines("1\n2\n3\n4\n5\n6\n7").size)
        assertEquals(emptyList<String>(), noteLines("  \n"))
    }

    @Test
    fun downloadShowsProgressAndCancels() {
        var cancels = 0
        show(UpdateUi.Downloading(5_000_000, 10_000_000, "0.2.0"), onCancel = { cancels++ })
        rule.onNodeWithText("Version 0.2.0 is downloading").assertIsDisplayed()
        rule.onNodeWithText("50 %").assertIsDisplayed()
        rule.onNodeWithText("Prudii closes briefly").assertIsDisplayed()
        rule.onNodeWithText("Cancel").performClick()
        assertEquals(1, cancels)
    }

    @Test
    fun failedCheckHasItsOwnNoteWithRetry() {
        var checks = 0
        show(UpdateUi.CheckFailed, onCheck = { checks++ }, lastCheck = System.currentTimeMillis())
        rule.onNodeWithText("The check did not work").assertIsDisplayed()
        rule.onNodeWithText("Last checked:", substring = true).assertIsDisplayed()
        rule.onNodeWithText("Prudii was up to date then.").assertIsDisplayed()
        rule.onNodeWithText("Search again").performClick()
        assertEquals(1, checks)
    }

    @Test
    fun stoppedUpdateDoesNotClaimTheAppWasCurrent() {
        show(UpdateUi.Failed(UpdateFailure.NETWORK), lastCheck = System.currentTimeMillis())
        rule.onNodeWithText("Prudii was up to date then.").assertDoesNotExist()
    }

    @Test
    fun failedUpdateShowsAutoBlockerSteps() {
        show(UpdateUi.Blocked(autoBlocker = true))
        rule.onNodeWithText("The update was not installed", substring = true).assertIsDisplayed()
        rule.onNodeWithText("Settings → Security and privacy → Auto Blocker", substring = true).assertIsDisplayed()
        rule.onNodeWithText("does not block installs", substring = true).assertIsDisplayed()
    }

    @Test
    fun pageIsOnlyOfferedWithAnUpdater() {
        val without = SettingsViewModel(object : SettingsHostStub() {})
        assertTrue(!without.updatesAvailable)
        val with = SettingsViewModel(object : SettingsHostStub() { override val updater: UpdateHost? = FakeUpdater() })
        assertTrue(with.updatesAvailable)
    }

    @Test
    fun layoutAt400And700And1280dp() {
        val screens = listOf(
            UpdateUi.Idle, UpdateUi.Checking, UpdateUi.UpToDate, UpdateUi.CheckFailed, UpdateUi.Available("0.2.0", "Fixes and more fixes\nA second line", 11_000_000), UpdateUi.Available("0.2.0", ""),
            UpdateUi.Downloading(5, 10, "0.2.0"), UpdateUi.Downloading(5, -1), UpdateUi.Installing,
            UpdateUi.Action(Intent("x")), UpdateUi.Blocked(true), UpdateUi.Failed(UpdateFailure.SPACE), UpdateUi.Failed(UpdateFailure.CERTIFICATE),
        )
        for (size in listOf("w400dp-h800dp-port", "w700dp-h1000dp-port", "w1280dp-h800dp-land")) {
            for (ui in screens) {
                RuntimeEnvironment.setQualifiers("+$size")
                rule.activityRule.scenario.recreate()
                rule.activityRule.scenario.onActivity {
                    it.setContent { PrudiiTheme { UpdatePage(ui, true, "0.1.0", {}, lastCheck = 1_700_000_000_000L) } }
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

    /** Found on a device earlier: dark theme with black text. The page must follow the theme. */
    @Test
    fun darkTextFollowsTheTheme() {
        RuntimeEnvironment.setQualifiers("+night")
        rule.activityRule.scenario.recreate()
        var content = Color.Unspecified
        var onBackground = Color.Unspecified
        rule.activityRule.scenario.onActivity {
            it.setContent {
                PrudiiTheme {
                    onBackground = MaterialTheme.colorScheme.onBackground
                    SettingsPane("Updates", {}, "Back") { content = LocalContentColor.current }
                }
            }
        }
        rule.waitForIdle()
        assertEquals(onBackground, content)
    }
}
