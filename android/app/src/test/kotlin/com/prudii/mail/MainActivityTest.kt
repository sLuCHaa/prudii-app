package com.prudii.mail

import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.assertIsDisplayed
import androidx.test.core.app.ActivityScenario
import com.prudii.mail.proto.ProtoTestBase
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.robolectric.annotation.Config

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
}
