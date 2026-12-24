package com.prudii.mail.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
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
        val seen = draw(DarkMode.LIGHT)
        assertColor(scheme.surfaceContainerLowest, seen[40, 100])
        assertColor(scheme.surfaceContainerLowest, seen[100, 100])
        assertNotEquals(scheme.background.toArgb(), seen[100, 161].toArgb())
        assertNotEquals(scheme.background.toArgb(), seen[100, 170].toArgb())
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
