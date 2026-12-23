package com.prudii.mail

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.prudii.mail.accounts.AccountsRoute
import com.prudii.mail.accounts.AccountsViewModel
import com.prudii.mail.accounts.SetupRoute
import com.prudii.mail.accounts.SetupViewModel
import com.prudii.mail.inbox.InboxViewModel
import com.prudii.mail.inbox.MailLayout
import com.prudii.mail.proto.diagnosticsFooter
import com.prudii.mail.ui.PrudiiTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Extra of the intent of the "login needed" notification. Holds the account id only. */
const val EXTRA_OPEN_ACCOUNT = "openAccount"

internal fun openAccountIntent(context: Context, accountId: String): PendingIntent {
    val intent = Intent(context, MainActivity::class.java)
        .putExtra(EXTRA_OPEN_ACCOUNT, accountId)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
    return PendingIntent.getActivity(
        context, accountId.hashCode(), intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
}

/** For what changes without telling, such as the battery exemption in split screen. */
private const val REFRESH_MILLIS = 5_000L

class MainActivity : ComponentActivity() {
    private val sync get() = (application as PrudiiApp).sync
    private val screens by viewModels<MainViewModel> {
        viewModelFactory {
            initializer { MainViewModel(createSavedStateHandle(), sync.currentState().accounts.isEmpty()) }
        }
    }
    private val setupFactory by lazy {
        viewModelFactory {
            initializer {
                SetupViewModel(AccountsBridge(sync, onlineStates(applicationContext)), createSavedStateHandle())
            }
        }
    }
    private val accountsFactory by lazy {
        viewModelFactory {
            initializer {
                AccountsViewModel(
                    AccountsBridge(sync, onlineStates(applicationContext)), createSavedStateHandle(), screens.signAgainOf.value,
                )
            }
        }
    }
    private val inbox by viewModels<InboxViewModel> {
        viewModelFactory {
            initializer {
                // Not on the main thread: every state reads the settings and asks the system.
                val scope = CoroutineScope(Dispatchers.Default)
                val bridge = InboxBridge(sync, onlineStates(applicationContext), scope, screens)
                InboxViewModel(sync.mail.repository, sync.mail.actions, bridge, createSavedStateHandle())
                    .apply { addCloseable { scope.cancel() } }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent { PrudiiTheme { Screens() } }
        // Only a fresh start: after a turn of the screen the saved state already knows the screen.
        if (savedInstanceState == null) showAccountsIfAsked(intent)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                while (isActive) {
                    delay(REFRESH_MILLIS)
                    sync.refresh()
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        showAccountsIfAsked(intent)
    }

    /** The notification names an account: "Sign in again" of it. An unknown id leads to the list of accounts. */
    private fun showAccountsIfAsked(intent: Intent?) {
        val id = intent?.getStringExtra(EXTRA_OPEN_ACCOUNT)
        if (id != null) screens.signInAgain(id) else if (intent?.hasExtra(EXTRA_OPEN_ACCOUNT) == true) screens.openAccounts()
    }

    @Composable
    private fun Screens() {
        val accountsOpen by screens.accountsOpen.collectAsStateWithLifecycle()
        val setupOpen by screens.setupOpen.collectAsStateWithLifecycle()
        val places = rememberSaveableStateHolder()
        if (setupOpen) {
            val setup = ViewModelProvider(this, setupFactory)["setup${screens.setupSession}", SetupViewModel::class.java]
            // Without an account there is nothing behind the setup: leaving ends the app.
            val close = { if (sync.currentState().accounts.isEmpty()) finish() else screens.closeSetup() }
            BackHandler(onBack = close)
            SetupRoute(setup, onClose = close, settings = remember { AppDeviceSettings(this@MainActivity) })
        } else if (accountsOpen) {
            val model = ViewModelProvider(this, accountsFactory)["accounts${screens.accountsSession}", AccountsViewModel::class.java]
            AccountsRoute(
                model,
                settings = remember { AppDeviceSettings(this@MainActivity) },
                onAdd = screens::openSetup,
                onClose = screens::closeAccounts,
                onWelcome = {
                    screens.closeAccounts()
                    screens.openSetup()
                },
                footer = remember { diagnosticsFooter { shareLog() } },
            )
        } else {
            // The list is at the same place when the user comes back.
            places.SaveableStateProvider("inbox") { MailLayout(inbox) }
        }
    }

    private suspend fun shareLog(): Boolean = applicationContext.shareCsv(sync.exportLog())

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
