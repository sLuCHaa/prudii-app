package com.prudii.mail.accounts

import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts.StartIntentSenderForResult
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.SyncMode
import com.prudii.mail.ui.PrudiiIcons

private val LIST_WIDTH = 380.dp

/**
 * The accounts: one page after the other below 840 dp; from there the list is on the left and the open account on
 * the right. [onWelcome] is called when the last account is gone.
 */
@Composable
fun AccountsRoute(
    viewModel: AccountsViewModel,
    settings: DeviceSettings,
    onAdd: () -> Unit,
    onClose: () -> Unit,
    onWelcome: () -> Unit,
    modifier: Modifier = Modifier,
    /** Below the device area of the list; the app puts the test log here in the debug build. */
    footer: (@Composable () -> Unit)? = null,
    /** Opens the page "Notifications"; null leaves the entry out. */
    onNotifications: (() -> Unit)? = null,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val accounts by viewModel.accounts.collectAsStateWithLifecycle()
    val device by viewModel.device.collectAsStateWithLifecycle()
    val current by viewModel.current.collectAsStateWithLifecycle()
    BackHandler { if (!viewModel.back()) onClose() }
    val consent = rememberLauncherForActivityResult(StartIntentSenderForResult()) { result ->
        viewModel.onGoogleConsent(result.data)
    }
    // Pages with a password stay out of screenshots and the recent-apps view.
    val secure = state.page == AccountsPage.SIGN_AGAIN || state.page == AccountsPage.SERVERS
    val window = LocalActivity.current?.window
    DisposableEffect(window, secure) {
        if (secure) window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose { if (secure) window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
    }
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
    val list = accounts ?: return Box(modifier.fillMaxSize().background(MaterialTheme.colorScheme.background))
    val listPane: @Composable (Modifier) -> Unit = {
        AccountsList(list, device, state.id, settings, viewModel, onAdd, onClose = onClose, footer = footer, modifier = it)
    }
    val detail: @Composable (Modifier) -> Unit = {
        AccountDetail(state, current, viewModel, wide = isWide(), modifier = it, onNotifications = onNotifications)
    }
    if (isWide()) {
        Row(modifier.fillMaxSize()) {
            listPane(Modifier.width(LIST_WIDTH).fillMaxHeight())
            if (current != null) detail(Modifier.weight(1f).fillMaxHeight()) else EmptyDetail(Modifier.weight(1f))
        }
    } else if (state.page == AccountsPage.LIST || current == null) {
        listPane(modifier)
    } else {
        detail(modifier)
    }
    state.removeAsk?.let { RemoveDialog(it, viewModel) }
}

@Composable
private fun EmptyDetail(modifier: Modifier) {
    Box(modifier.fillMaxHeight().background(MaterialTheme.colorScheme.background), Alignment.Center) {
        Text(stringResource(R.string.account_pick), style = MaterialTheme.typography.bodyLarge)
    }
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

@Composable
private fun AccountsList(
    accounts: List<AccountUi>,
    device: DeviceUi?,
    openId: String?,
    settings: DeviceSettings,
    model: AccountsViewModel,
    onAdd: () -> Unit,
    onClose: () -> Unit,
    footer: (@Composable () -> Unit)?,
    modifier: Modifier,
) {
    SetupScaffold(title = stringResource(R.string.accounts_title), step = null, onBack = onClose, modifier = modifier) {
        for (account in accounts) AccountRow(account, account.id == openId) { model.open(account.id) }
        OutlinedButton(onAdd, Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            Text(stringResource(R.string.add_account))
        }
        if (device != null) DeviceSection(device, settings, model)
        footer?.invoke()
    }
}

@Composable
private fun AccountRow(account: AccountUi, open: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth()
            .background(if (open) colors.secondaryContainer else Color.Transparent, MaterialTheme.shapes.medium)
            .clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 56.dp).padding(horizontal = 8.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ColorDot(account.color, 12.dp)
        Column(Modifier.weight(1f)) {
            Text(account.title, style = MaterialTheme.typography.titleMedium)
            Text(paceText(account), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
            when {
                account.needsLogin -> Text(
                    stringResource(R.string.account_needs_login), style = MaterialTheme.typography.labelLarge, color = colors.error,
                )
                account.failing -> Text(
                    stringResource(R.string.account_failing), style = MaterialTheme.typography.labelLarge, color = colors.error,
                )
                account.fetching -> Text(stringResource(R.string.account_fetching), style = MaterialTheme.typography.labelLarge)
            }
        }
    }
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

@Composable
private fun DeviceSection(device: DeviceUi, settings: DeviceSettings, model: AccountsViewModel) {
    Text(
        stringResource(R.string.device_title),
        Modifier.padding(top = 16.dp).semantics { heading() },
        style = MaterialTheme.typography.titleMedium,
    )
    DeviceRow(stringResource(R.string.device_notifications), device.notificationsAllowed) {
        settings.openNotificationSettings()
    }
    DeviceRow(stringResource(R.string.device_battery), device.unrestricted) { settings.askForBattery() }
    if (device.samsung) {
        DeviceRow(
            stringResource(R.string.device_samsung), device.samsungDone,
            trailing = if (device.samsungDone) null else ({
                TextButton({ model.samsungDone() }, Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.samsung_done))
                }
            }),
        ) { settings.openSleepSettings() }
    }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).toggleable(
            device.keepAlive, role = Role.Switch, onValueChange = model::setKeepAlive,
        ).padding(horizontal = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.device_keep_alive), style = MaterialTheme.typography.titleMedium)
            Text(
                stringResource(R.string.device_keep_alive_text), style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(device.keepAlive, null)
    }
}

/** A tick when it is done, so that the colour is not the only sign. */
@Composable
private fun DeviceRow(title: String, done: Boolean, trailing: (@Composable () -> Unit)? = null, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 56.dp).padding(horizontal = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(
                stringResource(if (done) R.string.device_ok else R.string.device_missing),
                style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant,
            )
        }
        trailing?.invoke()
        if (done) Icon(painterResource(PrudiiIcons.Selected), null, tint = colors.primary)
    }
}
