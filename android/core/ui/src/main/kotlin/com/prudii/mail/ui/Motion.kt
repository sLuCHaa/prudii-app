package com.prudii.mail.ui

import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.spring
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext

/** The springs and curves of the app, in one place so that screens move alike. */
object PrudiiMotion {
    /** [threshold]: how near the end counts as there. Places and sizes in pixels need one, or the spring ends far too late. */
    fun <T> room(threshold: T? = null) = spring(dampingRatio = 0.9f, stiffness = 850f, visibilityThreshold = threshold) // large surfaces
    fun <T> fast(threshold: T? = null) = spring(dampingRatio = 0.9f, stiffness = 1600f, visibilityThreshold = threshold) // back, small parts
    fun <T> bounce(threshold: T? = null) = spring(dampingRatio = 0.6f, stiffness = 1350f, visibilityThreshold = threshold) // confirmation

    val Standard = CubicBezierEasing(.4f, 0f, .2f, 1f)
    val Decelerate = CubicBezierEasing(.05f, .7f, .1f, 1f)
    val Accelerate = CubicBezierEasing(.3f, 0f, .8f, .15f)
    val Out = CubicBezierEasing(.215f, .61f, .355f, 1f)
}

/**
 * True when the person has switched animations off (animator duration scale 0): then nothing may move or change
 * size over time. Provided by [PrudiiTheme].
 */
val LocalReducedMotion: ProvidableCompositionLocal<Boolean> = staticCompositionLocalOf { false }

/** Follows the setting while the app is open: it is changed outside the app, without a restart of the activity. */
@Composable
internal fun rememberReducedMotion(): Boolean {
    val resolver = LocalContext.current.contentResolver
    fun read() = Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
    var reduced by remember(resolver) { mutableStateOf(read()) }
    DisposableEffect(resolver) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                reduced = read()
            }
        }
        resolver.registerContentObserver(Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE), false, observer)
        reduced = read() // it may have changed before the observer was there
        onDispose { resolver.unregisterContentObserver(observer) }
    }
    return reduced
}
