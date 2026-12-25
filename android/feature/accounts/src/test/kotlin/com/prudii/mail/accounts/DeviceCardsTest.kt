package com.prudii.mail.accounts

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.prudii.mail.ui.PrudiiTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

internal class NoSettings : DeviceSettings {
    var battery = 0
    var notifications = 0
    var sleep = 0

    override fun askForBattery() = true.also { battery++ }

    override fun openSleepSettings() = true.also { sleep++ }

    override fun openNotificationSettings() = true.also { notifications++ }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "de-w400dp-h800dp-port")
class DeviceCardsTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val host = FakeAccountsHost()
    private val settings = NoSettings()

    private fun show() {
        compose.setContent {
            PrudiiTheme { Column(Modifier.verticalScroll(rememberScrollState())) { DeviceCards(host, settings) } }
        }
        compose.waitForIdle()
    }

    private fun row(text: String) = compose.onNode(hasText(text) and hasClickAction())

    @Test
    fun everyRowOpensItsPageOfAndroid() {
        host.deviceState.value = host.deviceState.value.copy(
            notificationsAllowed = false, unrestricted = false, samsung = true, samsungDone = false,
        )
        show()
        row("Benachrichtigungen").performScrollTo().performClick()
        assertEquals(1, settings.notifications)
        row("Akku").performScrollTo().performClick()
        assertEquals(1, settings.battery)
        row("Samsung-Standby-Liste").performScrollTo().performClick()
        assertEquals(1, settings.sleep)
    }

    @Test
    fun samsungIsDoneByTheButton() {
        host.deviceState.value = host.deviceState.value.copy(samsung = true, samsungDone = false)
        show()
        row("Erledigt").performScrollTo().performClick()
        assertEquals(1, host.samsungDoneCalls)
        // Done: the button is gone.
        compose.onAllNodes(hasText("Erledigt") and hasClickAction()).assertCountEquals(0)
    }

    @Test
    fun samsungRowOnlyOnSamsung() {
        show()
        compose.onAllNodes(hasText("Samsung", substring = true)).assertCountEquals(0)
    }

    @Test
    fun keepAliveSwitch() {
        show()
        compose.onNode(hasText("Dauer-Anzeige", substring = true)).performScrollTo().assertIsOff().performClick()
        assertEquals(listOf(true), host.keepAlives)
        host.deviceState.value = host.deviceState.value.copy(keepAlive = true)
        compose.waitForIdle()
        compose.onNode(hasText("Dauer-Anzeige", substring = true)).assertIsOn()
    }

    @Test
    fun readsAgainWhenTheUserComesBack() {
        show()
        // The first resume of the test activity reads the device once.
        assertEquals(true, host.refreshes >= 1)
    }
}
