package com.prudii.mail.accounts

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import com.prudii.mail.ui.PrudiiTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** Found on a device: in the dark theme the setup pages wrote black text on the dark background. */
@RunWith(RobolectricTestRunner::class)
class DarkTextTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun textOnAPageWithoutSurfaceFollowsTheTheme() {
        RuntimeEnvironment.setQualifiers("+night")
        compose.activityRule.scenario.recreate()
        var content = Color.Unspecified
        var onBackground = Color.Unspecified
        compose.activityRule.scenario.onActivity {
            it.setContent {
                PrudiiTheme {
                    onBackground = MaterialTheme.colorScheme.onBackground
                    SetupScaffold(title = "Titel", step = null, onBack = null) {
                        content = LocalContentColor.current
                        Text("Text")
                    }
                }
            }
        }
        compose.waitForIdle()
        assertEquals(onBackground, content)
    }
}
