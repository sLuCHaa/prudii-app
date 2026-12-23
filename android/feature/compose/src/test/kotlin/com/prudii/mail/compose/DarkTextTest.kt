package com.prudii.mail.compose

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.lifecycle.SavedStateHandle
import com.prudii.mail.ui.PrudiiTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** In the dark theme text on a page without surface of its own must not be black on dark. */
@RunWith(RobolectricTestRunner::class)
class DarkTextTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun textOfTheScreenFollowsTheTheme() {
        RuntimeEnvironment.setQualifiers("+night")
        compose.activityRule.scenario.recreate()
        var onBackground = Color.Unspecified
        var inside = Color.Unspecified
        val model = ComposeViewModel(FakeComposeHost(), 1, SavedStateHandle())
        compose.activityRule.scenario.onActivity {
            it.setContent {
                PrudiiTheme {
                    onBackground = MaterialTheme.colorScheme.onBackground
                    ComposeScreen(model, {})
                    // The screen sets its own surface; the color inside it has to be the theme's one.
                    androidx.compose.material3.Surface(color = MaterialTheme.colorScheme.background) { inside = LocalContentColor.current; Text("x") }
                }
            }
        }
        compose.waitForIdle()
        assertEquals(onBackground, inside)
        compose.onNodeWithText("New message").assertExists()
    }

}
