package com.prudii.mail.ui

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SyncMotionTest {
    @get:Rule val compose = createComposeRule()

    private var run by mutableStateOf(SyncRun())
    private val blue = Color(0xFF3B82F6)
    private val running = SyncRun(running = true, asked = true)

    private fun show(reduced: Boolean = false, content: @Composable (SyncLine) -> Unit) {
        compose.setContent {
            PrudiiTheme {
                CompositionLocalProvider(LocalReducedMotion provides reduced) { content(rememberSyncLine(mapOf("a" to run))) }
            }
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
    }

    private fun edge(reduced: Boolean = false) = show(reduced) {
        Column(Modifier.testTag("all").background(Color.White).width(300.dp)) {
            Box(Modifier.padding(vertical = 10.dp).testTag("edge")) { SyncEdge(it, mapOf("a" to blue)) }
        }
    }

    private fun change(to: SyncRun, millis: Long) = change(millis) { run = to }

    private fun change(millis: Long, what: () -> Unit) {
        compose.runOnUiThread(what)
        // Tells Compose before the clock goes on.
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(millis)
    }

    private fun picture(): Bitmap {
        compose.waitForIdle()
        return compose.onNodeWithTag("all").captureToImage().asAndroidBitmap().copy(Bitmap.Config.ARGB_8888, false)
    }

    /** How blue the middle line is, from left to right. */
    private fun Bitmap.blue() = (0 until width).map { x -> getPixel(x, height / 2).let { 255 - android.graphics.Color.red(it) } }

    @Test
    fun theLightRunsAndTheLineKeepsItsHeight() {
        edge()
        val empty = picture()
        assertTrue("nothing at rest", empty.blue().all { it == 0 })
        val height = compose.onNodeWithTag("edge").getBoundsInRoot().height
        change(running, 400)
        val one = picture().blue()
        compose.mainClock.advanceTimeBy(300)
        assertNotEquals("it moves", one, picture().blue())
        assertEquals(height, compose.onNodeWithTag("edge").getBoundsInRoot().height)
    }

    @Test
    fun atTheEndItFillsAndGoes() {
        edge()
        change(running, 500)
        assertTrue("only a part is lit", picture().blue().count { it > 100 } < 200)
        change(SyncRun(ended = 1, last = SyncEnd.OK), 330)
        assertTrue("full", picture().blue().count { it > 100 } > 260)
        compose.mainClock.advanceTimeBy(LINGER_MILLIS + 300)
        assertTrue("gone", picture().blue().all { it == 0 })
    }

    @Test
    fun withoutMovementTheLineStandsStill() {
        edge(reduced = true)
        change(running, 400)
        val one = picture()
        assertTrue(one.blue().count { it > 60 } > 260)
        compose.mainClock.advanceTimeBy(370)
        assertTrue(one.sameAs(picture()))
    }

    @Test
    fun theArrowsTurnAndComeToRest() {
        var turns by mutableStateOf(false)
        show { Box(Modifier.size(40.dp).testTag("all").background(Color.White)) { SyncIcon(turns, null, rest = Color.Black) } }
        val still = picture()
        change(700) { turns = true }
        val one = picture()
        compose.mainClock.advanceTimeBy(160)
        assertFalse(one.sameAs(picture()))
        change(900) { turns = false }
        assertTrue("as before", still.sameAs(picture()))
    }

    @Test
    fun withoutMovementOnlyTheColourOfTheArrowsChanges() {
        var turns by mutableStateOf(false)
        show(reduced = true) { Box(Modifier.size(40.dp).testTag("all").background(Color.White)) { SyncIcon(turns, null, rest = Color.Black) } }
        val still = picture()
        change(300) { turns = true }
        val one = picture()
        assertFalse(still.sameAs(one))
        compose.mainClock.advanceTimeBy(300)
        assertTrue(one.sameAs(picture()))
    }

    @Test
    fun newMailRunsOverTheTitleOnce() {
        show { androidx.compose.material3.Text("Prudii Mail", Modifier.testTag("all").arrivalSweep(it), color = Color.Black) }
        val still = picture()
        change(running, 200)
        change(SyncRun(ended = 1, arrived = 3, last = SyncEnd.OK), 250)
        assertFalse(still.sameAs(picture()))
        compose.mainClock.advanceTimeBy(900)
        assertTrue(still.sameAs(picture()))
    }

    @Test
    fun theChipGoesByItself() {
        show { SyncChip(it, "a", blue, Modifier.testTag("chip")) }
        change(running, 100)
        compose.onNodeWithTag("chip").assertDoesNotExist()
        change(SyncRun(ended = 1, arrived = 3, last = SyncEnd.OK), 300)
        compose.onNodeWithTag("chip").assertExists()
        compose.mainClock.advanceTimeBy(CHIP_MILLIS)
        compose.onNodeWithTag("chip").assertDoesNotExist()
    }

    @Test
    fun theLightGoesThereAndBack() {
        assertEquals(0f, lightAt(0), .001f)
        assertEquals(.5f, lightAt(500), .001f)
        assertEquals(1f, lightAt(1_000), .001f)
        assertEquals(lightAt(300), lightAt(1_700), .001f)
    }

    @Test
    fun theArrowsAlwaysHaveSomeWayToRunOut() {
        for (angle in 0 until 360) {
            val end = restAfter(angle.toFloat())
            assertEquals(0f, end % 180, 0f)
            assertTrue(end - angle in 60f..240f)
        }
    }
}
