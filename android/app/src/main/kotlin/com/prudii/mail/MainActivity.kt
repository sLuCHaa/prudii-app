package com.prudii.mail

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.prudii.mail.proto.ProtoRoute
import com.prudii.mail.proto.PrudiiTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** For what changes without telling, such as the battery exemption in split screen. */
private const val REFRESH_MILLIS = 5_000L

class MainActivity : ComponentActivity() {
    private val sync get() = (application as PrudiiApp).sync

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent { PrudiiTheme { ProtoRoute(sync) } }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                while (isActive) {
                    delay(REFRESH_MILLIS)
                    sync.refresh()
                }
            }
        }
    }

    // Not onStart: the battery dialog only pauses the activity.
    override fun onResume() {
        super.onResume()
        sync.returnedToApp()
    }

    override fun onPause() {
        sync.leftApp()
        super.onPause()
    }
}
