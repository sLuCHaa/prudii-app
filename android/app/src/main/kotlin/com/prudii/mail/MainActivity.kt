package com.prudii.mail

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.prudii.mail.inbox.InboxViewModel
import com.prudii.mail.inbox.MailLayout
import com.prudii.mail.proto.ProtoRoute
import com.prudii.mail.ui.PrudiiTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** For what changes without telling, such as the battery exemption in split screen. */
private const val REFRESH_MILLIS = 5_000L

class MainActivity : ComponentActivity() {
    private val sync get() = (application as PrudiiApp).sync
    private val screens by viewModels<MainViewModel> {
        viewModelFactory { initializer { MainViewModel(createSavedStateHandle()) } }
    }
    private val inbox by viewModels<InboxViewModel> {
        viewModelFactory {
            initializer {
                // Not on the main thread: every state reads the settings and asks the system.
                val scope = CoroutineScope(Dispatchers.Default)
                val bridge = InboxBridge(sync, onlineStates(applicationContext), scope, screens::openAccounts)
                InboxViewModel(sync.mail.repository, sync.mail.actions, bridge, createSavedStateHandle())
                    .apply { addCloseable { scope.cancel() } }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent { PrudiiTheme { Screens() } }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                while (isActive) {
                    delay(REFRESH_MILLIS)
                    sync.refresh()
                }
            }
        }
    }

    @Composable
    private fun Screens() {
        val accountsOpen by screens.accountsOpen.collectAsStateWithLifecycle()
        val places = rememberSaveableStateHolder()
        if (accountsOpen) {
            BackHandler(onBack = screens::closeAccounts)
            ProtoRoute(sync)
        } else {
            // The list is at the same place when the user comes back.
            places.SaveableStateProvider("inbox") { MailLayout(inbox) }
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
