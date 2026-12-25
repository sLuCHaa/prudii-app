package com.prudii.mail.accounts

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts.StartIntentSenderForResult
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.SyncMode

/**
 * One account, page after page; the model was opened for it. [onGone] is called when that account is not there any more.
 * [onWelcome] is called when the last account is gone. Without [arrow] the page that "back" leaves from has no arrow, because
 * it stands beside the overview.
 */
@Composable
fun AccountsRoute(
    viewModel: AccountsViewModel,
    onClose: () -> Unit,
    onWelcome: () -> Unit,
    modifier: Modifier = Modifier,
    /** Opens the page "Notifications"; null leaves the entry out. */
    onNotifications: () -> Unit = {},
    onGone: () -> Unit = onClose,
    arrow: Boolean = true,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val accounts by viewModel.accounts.collectAsStateWithLifecycle()
    val current by viewModel.current.collectAsStateWithLifecycle()
    // The arrow on the pages and the system's back do the same: a page opened straight from outside leaves the screen.
    val back = { if (!viewModel.back()) onClose() }
    BackHandler(onBack = back)
    val consent = rememberLauncherForActivityResult(StartIntentSenderForResult()) { result ->
        viewModel.onGoogleConsent(result.data)
    }
    // Pages with a password stay out of screenshots and the recent-apps view.
    val secure = state.page == AccountsPage.SIGN_AGAIN || state.page == AccountsPage.SERVERS
    SecureWindow(secure)
    // Google wants its consent screen opened, once.
    state.consent?.let { pending ->
        LaunchedEffect(pending) {
            consent.launch(IntentSenderRequest.Builder(pending).build())
            viewModel.consentLaunched()
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.refreshDevice() }
    LaunchedEffect(state.noAccounts) {
        if (state.noAccounts) {
            viewModel.welcomeShown()
            onWelcome()
        }
    }
    LaunchedEffect(state.gone) { if (state.gone) onGone() }
    val list = accounts
    val arrowBack = back.takeIf { arrow || !viewModel.leavesFrom(state.page) }
    if (list == null || state.gone || state.page == AccountsPage.LIST || current == null) {
        // Every way in names an account: nothing to show while it is read or after it is gone.
        Box(modifier.fillMaxSize().background(MaterialTheme.colorScheme.background))
    } else {
        AccountDetail(state, current, viewModel, wide = isWide(), onBack = arrowBack, modifier = modifier, onNotifications = onNotifications)
    }
    state.removeAsk?.let { RemoveDialog(it, viewModel) }
}

internal fun AccountKind.label() = when (this) {
    AccountKind.IMAP -> "IMAP"
    AccountKind.POP3 -> "POP3"
    AccountKind.GMAIL -> "Gmail"
    AccountKind.OUTLOOK -> "Outlook"
}

@Composable
internal fun ColorDot(color: Int, size: Dp) {
    Box(Modifier.size(size).clip(CircleShape).background(Color(color)))
}

/** What the user chose, or what really happens if that is slower. */
@Composable
internal fun paceText(account: AccountUi): String {
    val minutes = account.minutesNow
    if (minutes != null && account.slower != null) return pluralStringResource(R.plurals.fetch_now, minutes, minutes)
    return when (account.mode) {
        SyncMode.INSTANT -> stringResource(R.string.fetch_instant)
        SyncMode.MANUAL -> stringResource(R.string.fetch_manual)
        SyncMode.EVERY_5 -> pluralStringResource(R.plurals.account_every, 5, 5)
        SyncMode.EVERY_15 -> pluralStringResource(R.plurals.account_every, 15, 15)
        SyncMode.EVERY_30 -> pluralStringResource(R.plurals.account_every, 30, 30)
        SyncMode.EVERY_60 -> pluralStringResource(R.plurals.account_every, 60, 60)
    }
}
