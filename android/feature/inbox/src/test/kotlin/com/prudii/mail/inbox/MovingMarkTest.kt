package com.prudii.mail.inbox

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import com.prudii.mail.ui.PrudiiTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The coloured ground of the chosen entry moves to the entry chosen next, and never goes out on the way. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "$PHONE-mdpi")
class MovingMarkTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private var chosen by mutableIntStateOf(0)
    private lateinit var mark: MovingMark

    private fun show() {
        compose.setContent {
            PrudiiTheme {
                mark = rememberMovingMark(chosen)
                Column(Modifier.fillMaxWidth().markGround(mark, Color.Red, RoundedCornerShape(8.dp))) {
                    repeat(4) { Box(Modifier.fillMaxWidth().height(50.dp).markPlace(mark, chosen == it)) }
                }
            }
        }
        compose.waitForIdle()
        draw()
    }

    /** Nothing draws by itself in a test; the view is drawn as the screen would. */
    private fun draw() = compose.activityRule.scenario.onActivity {
        val view = it.window.decorView
        view.draw(Canvas(Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)))
    }

    private fun frames(count: Int, each: (Int) -> Unit = {}) = repeat(count) {
        shadowOf(Looper.getMainLooper()).idle()
        compose.mainClock.advanceTimeByFrame()
        draw()
        each(it)
    }

    private fun choose(entry: Int) = compose.runOnUiThread { chosen = entry }

    @Test
    fun the_mark_moves_to_the_next_entry_and_does_not_go_out() {
        show()
        assertEquals("it lies on the first entry", Rect(0f, 0f, 400f, 50f), mark.seen)
        compose.mainClock.autoAdvance = false
        choose(2)
        val way = mutableListOf<Rect?>()
        frames(40) { way += mark.seen }
        assertTrue("it is drawn in every frame: $way", way.all { it != null })
        assertTrue("it is seen between the two: $way", way.any { it!!.top > 5f && it.top < 95f })
        assertEquals("and lies on the third in the end", 100f, way.last()!!.top, .5f)
        assertEquals(150f, way.last()!!.bottom, .5f)
        assertTrue("it goes the same way down: $way", way.zipWithNext().all { (a, b) -> b!!.top >= a!!.top - .5f })
    }

    @Test
    fun a_second_choice_on_the_way_goes_on_from_where_it_is() {
        show()
        compose.mainClock.autoAdvance = false
        choose(3)
        frames(8)
        val middle = mark.seen!!
        assertTrue("on its way: $middle", middle.top > 5f && middle.top < 145f)
        choose(0)
        val back = mutableListOf<Rect?>()
        frames(40) { back += mark.seen }
        assertTrue("never out", back.all { it != null })
        assertTrue("it goes on from where it was, not from the first place: ${back.first()}", back.first()!!.top > middle.top - 40f)
        assertEquals(0f, back.last()!!.top, .5f)
    }

    @Test
    fun a_reduced_mark_lies_on_the_next_entry_at_once() {
        Settings.Global.putFloat(compose.activity.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        show()
        compose.mainClock.autoAdvance = false
        choose(2)
        frames(2)
        assertEquals(100f, mark.seen!!.top, .5f)
        assertNotNull(mark.seen)
    }

    @Test
    fun without_a_chosen_entry_nothing_is_drawn() {
        show()
        compose.mainClock.autoAdvance = false
        choose(7)
        frames(5)
        assertNull(mark.seen)
    }
}
