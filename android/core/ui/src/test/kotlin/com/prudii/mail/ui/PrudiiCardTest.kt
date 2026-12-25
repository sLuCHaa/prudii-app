package com.prudii.mail.ui

import android.graphics.RenderNode
import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The card ends 40 px from every side of a picture of 200 px; one dp is one pixel. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w400dp-h800dp-mdpi")
class PrudiiCardTest {
    @get:Rule val compose = createComposeRule()

    private lateinit var scheme: ColorScheme

    private fun draw(mode: DarkMode): PixelMap {
        compose.setContent {
            PrudiiTheme(mode) {
                scheme = MaterialTheme.colorScheme
                Box(Modifier.size(200.dp).testTag("around").background(scheme.background).padding(40.dp)) {
                    PrudiiCard { Box(Modifier.size(120.dp)) }
                }
            }
        }
        return compose.onNodeWithTag("around").captureToImage().toPixelMap()
    }

    private fun assertColor(expected: Color, actual: Color) = assertEquals(expected.toArgb(), actual.toArgb())

    @Test
    fun dark_has_a_line_and_no_shadow() {
        val seen = draw(DarkMode.DARK)
        assertColor(scheme.outlineVariant, seen[40, 100])
        assertColor(scheme.surfaceContainerLow, seen[42, 100])
        assertColor(scheme.background, seen[100, 161])
        assertColor(scheme.background, seen[100, 170])
    }

    @Test
    fun light_has_a_shadow_and_no_line() {
        // Only the hardware renderer draws the platform's shadow; Robolectric takes the software one by default.
        val key = "robolectric.pixelCopyRenderMode"
        val before = System.setProperty(key, "hardware")
        val seen = try {
            draw(DarkMode.LIGHT)
        } finally {
            if (before == null) System.clearProperty(key) else System.setProperty(key, before)
        }
        assertColor(scheme.surfaceContainerLowest, seen[40, 100])
        assertColor(scheme.surfaceContainerLowest, seen[100, 100])
        assertNotEquals(scheme.background.toArgb(), seen[100, 161].toArgb())
        assertNotEquals(scheme.background.toArgb(), seen[100, 164].toArgb())
    }

    /**
     * The card around the text of a long mail. Drawn as a phone does it, on a hardware canvas: only that one refuses
     * bitmaps that are too large (more than 150 MB in Android 16).
     */
    @Test
    @Config(qualifiers = "w1600dp-h800dp-mdpi")
    fun a_very_high_card_can_be_drawn() {
        lateinit var view: View
        compose.setContent {
            view = LocalView.current
            PrudiiTheme(DarkMode.LIGHT) {
                Box(Modifier.size(1600.dp, 400.dp).verticalScroll(rememberScrollState())) {
                    PrudiiCard { Box(Modifier.testTag("content").size(1600.dp, 100_000.dp)) }
                }
            }
        }
        compose.onNodeWithTag("content").assertHeightIsEqualTo(100_000.dp)
        compose.runOnIdle {
            val node = RenderNode("window").apply { setPosition(0, 0, view.width, view.height) }
            try {
                view.draw(node.beginRecording())
            } finally {
                node.endRecording()
            }
        }
    }

    @Test
    fun the_content_is_cut_at_the_corners() {
        compose.setContent {
            PrudiiTheme(DarkMode.DARK) {
                scheme = MaterialTheme.colorScheme
                Box(Modifier.size(200.dp).testTag("around").background(scheme.background).padding(40.dp)) {
                    PrudiiCard { Box(Modifier.size(120.dp).background(Color.Red)) }
                }
            }
        }
        val seen = compose.onNodeWithTag("around").captureToImage().toPixelMap()
        assertColor(scheme.background, seen[41, 41])
        assertColor(Color.Red, seen[100, 100])
    }
}
