package com.prudii.mail.ui

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FolderTicksTest {
    @get:Rule val compose = createComposeRule()

    private data class Its(val done: Int, val count: Int, val part: Float?, val phase: TickPhase = TickPhase.RUNNING)

    private val blue = Color(0xFF0000FF)
    private var its by mutableStateOf(Its(0, 1, null))

    private fun show(start: Its, reduced: Boolean = false) {
        its = start
        compose.setContent {
            PrudiiTheme(DarkMode.LIGHT) {
                CompositionLocalProvider(LocalReducedMotion provides reduced) {
                    Box(Modifier.testTag("all").background(Color.White).width(300.dp).padding(vertical = 4.dp)) {
                        FolderTicks(its.done, its.count, its.part, its.phase, blue)
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
    }

    private fun change(to: Its, millis: Long) {
        compose.runOnUiThread { its = to }
        // Tells Compose before the clock goes on.
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(millis)
    }

    private fun picture(): Bitmap {
        compose.waitForIdle()
        return compose.onNodeWithTag("all").captureToImage().asAndroidBitmap().copy(Bitmap.Config.ARGB_8888, false)
    }

    /** How many dots of the middle line are like that. */
    private fun dots(like: (Int) -> Boolean) = picture().run { (0 until width).count { like(getPixel(it, height / 2)) } }
    private fun full() = dots { it == 0xFF0000FF.toInt() }
    private fun red() = dots { android.graphics.Color.red(it) > 150 && android.graphics.Color.green(it) < 90 }

    /** How many frames write to a state, as each frame of a loop does. */
    private fun busyFrames(frames: Int = 20): Int {
        var written = false
        val handle = Snapshot.registerGlobalWriteObserver { written = true }
        try {
            return (0 until frames).count {
                written = false
                compose.runOnUiThread { Snapshot.sendApplyNotifications() }
                compose.mainClock.advanceTimeByFrame()
                written
            }
        } finally {
            handle.dispose()
        }
    }

    @Test
    fun ticksAsLongAsThereIsRoom() {
        assertEquals((300f - 20) / 11, tickWidth(300f, 11, 2f, 4f)!!, .001f)
        assertNull(tickWidth(300f, 200, 2f, 4f))
        assertNull(tickWidth(300f, 0, 2f, 4f))
    }

    @Test
    fun noFoldersIsAnEmptyBar() {
        show(Its(0, 0, null))
        assertEquals(0, full())
    }

    @Test
    fun finishedFoldersAreFull() {
        show(Its(2, 4, null, TickPhase.STILL))
        assertTrue("half of the line: ${full()}", full() in 144..150)
    }

    @Test
    fun manyFoldersAreOneBar() {
        show(Its(100, 200, null, TickPhase.STILL))
        assertTrue("half of the line: ${full()}", full() in 148..151)
    }

    @Test
    fun aFailedFolderIsRed() {
        show(Its(1, 4, null, TickPhase.FAILED))
        assertTrue("one tick: ${red()}", red() in 70..75)
        change(Its(100, 200, null, TickPhase.FAILED), 50)
        assertTrue("seen in the bar too: ${red()}", red() in 3..5)
    }

    @Test
    fun theFillGrowsAndNeverRunsBack() {
        show(Its(0, 1, .2f))
        assertTrue("stands there at once: ${full()}", full() in 57..61)
        change(Its(0, 1, .6f), 60)
        assertTrue("on its way: ${full()}", full() in 65..176)
        compose.mainClock.advanceTimeBy(250)
        assertTrue("there: ${full()}", full() in 177..181)
        change(Its(0, 1, .3f), 300)
        assertTrue("not back: ${full()}", full() in 177..181)
    }

    @Test
    fun theNextFolderStartsEmptyAtOnce() {
        show(Its(0, 2, .9f))
        assertTrue("${full()}", full() in 131..137)
        change(Its(1, 2, 0f), 16)
        assertTrue("one tick and nothing of the next: ${full()}", full() in 146..149)
    }

    @Test
    fun theLightRunsOnlyWhileNothingIsKnown() {
        show(Its(1, 3, null, TickPhase.STILL))
        assertEquals("rests", 0, busyFrames())
        change(Its(1, 3, null), 50)
        assertTrue("runs", busyFrames() > 15)
        change(Its(1, 3, null, TickPhase.STILL), 50)
        assertEquals("rests", 0, busyFrames())
        change(Its(1, 3, .5f), 400)
        assertEquals("the part is known", 0, busyFrames())
    }

    @Test
    fun withoutMovementTheTickStandsStill() {
        show(Its(1, 3, null), reduced = true)
        val one = picture()
        assertEquals(0, busyFrames())
        assertTrue(one.sameAs(picture()))
        change(Its(1, 3, .5f), 32)
        assertTrue("half a tick more at once: ${full()}", full() in 144..150)
    }
}
