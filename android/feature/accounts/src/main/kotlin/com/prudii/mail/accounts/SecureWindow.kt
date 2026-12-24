package com.prudii.mail.accounts

import android.view.Window
import android.view.WindowManager
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import java.util.WeakHashMap

/** How many pages with a password each window shows. While one screen takes the place of another there may be two. */
private val secretPages = WeakHashMap<Window, Int>()

/** While [secret], the window stays out of screenshots and the recent-apps view: until the last such page is gone. */
@Composable
internal fun SecureWindow(secret: Boolean) {
    val window = LocalActivity.current?.window
    DisposableEffect(window, secret) {
        val held = window.takeIf { secret }
        if (held != null) {
            secretPages[held] = (secretPages[held] ?: 0) + 1
            held.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
        onDispose {
            if (held != null) {
                val left = (secretPages[held] ?: 1) - 1
                if (left > 0) secretPages[held] = left
                else {
                    secretPages.remove(held)
                    held.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                }
            }
        }
    }
}
