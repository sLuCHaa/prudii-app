package com.prudii.mail.ui

import android.content.ContentResolver
import android.content.Context
import android.provider.Settings
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** What [PrudiiTheme] tells the screens about movement and corners. */
@RunWith(RobolectricTestRunner::class)
class MotionTest {
    @get:Rule val compose = createComposeRule()

    private val resolver: ContentResolver = ApplicationProvider.getApplicationContext<Context>().contentResolver

    private fun scale(value: Float) {
        Settings.Global.putFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, value)
        // The settings provider of a device does this by itself.
        resolver.notifyChange(Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE), null)
    }

    @Test
    fun reduced_motion_follows_system_scale() {
        scale(0f)
        var reduced: Boolean? = null
        compose.setContent { PrudiiTheme { reduced = LocalReducedMotion.current } }
        compose.runOnIdle { assertEquals(true, reduced) }

        compose.runOnUiThread { scale(1f) }
        compose.runOnIdle { assertEquals(false, reduced) }

        compose.runOnUiThread { scale(0f) }
        compose.runOnIdle { assertEquals(true, reduced) }
    }

    @Test
    fun motion_is_not_reduced_when_the_scale_is_missing() {
        var reduced: Boolean? = null
        compose.setContent { PrudiiTheme { reduced = LocalReducedMotion.current } }
        compose.runOnIdle { assertEquals(false, reduced) }
    }

    @Test
    fun the_four_shapes() {
        var shapes: Shapes? = null
        compose.setContent { PrudiiTheme { shapes = MaterialTheme.shapes } }
        compose.runOnIdle {
            val s = shapes!!
            assertEquals(RoundedCornerShape(12.dp), s.small)
            assertEquals(RoundedCornerShape(16.dp), s.medium)
            assertEquals(RoundedCornerShape(20.dp), s.large)
            assertEquals(RoundedCornerShape(28.dp), s.extraLarge)
            assertEquals(Shapes().extraSmall, s.extraSmall)
        }
    }
}
