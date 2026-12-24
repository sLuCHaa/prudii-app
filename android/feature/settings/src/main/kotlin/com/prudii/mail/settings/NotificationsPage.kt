package com.prudii.mail.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.prudii.mail.ui.PrudiiIcons

/** Page "Notifications": a switch for each account, the choice for the lock screen, the way to Android's channels. */
@Composable
fun NotificationsRoute(model: SettingsViewModel, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val state by model.state.collectAsStateWithLifecycle()
    val sync by model.sync.collectAsStateWithLifecycle()
    val shown = state ?: return
    val prefs by model.preferences.collectAsStateWithLifecycle()
    NotificationsPage(
        shown, onBack,
        allOff = prefs.allNotificationsOff, onAllOff = model::setAllNotificationsOff,
        onNotify = model::setNotify, onLockScreen = model::setLockScreenDetails,
        onOpenChannel = model::openChannel, onAllow = model::askForNotifications, modifier = modifier,
        title = stringResource(R.string.page_notifications),
        extra = {
            sync?.let {
                SectionTitle(stringResource(R.string.sync_title))
                SyncContent(it, System.currentTimeMillis(), model::fetchAll)
            }
        },
    )
}

@Composable
internal fun NotificationsPage(
    state: SettingsState,
    onBack: () -> Unit,
    onNotify: (String, Boolean) -> Unit,
    onLockScreen: (Boolean) -> Unit,
    onOpenChannel: (String) -> Unit,
    onAllow: () -> Unit,
    modifier: Modifier = Modifier,
    title: String = stringResource(R.string.notif_title),
    allOff: Boolean? = null,
    onAllOff: (Boolean) -> Unit = {},
    extra: @Composable ColumnScope.() -> Unit = {},
) {
    Column(modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).safeDrawingPadding()) {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onBack, Modifier.size(48.dp)) { Icon(painterResource(PrudiiIcons.Back), stringResource(R.string.settings_back)) }
            Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
        }
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)
                .widthIn(max = 640.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (!state.notificationsAllowed) {
                Surface(color = MaterialTheme.colorScheme.errorContainer, shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.notif_permission_missing), color = MaterialTheme.colorScheme.onErrorContainer)
                        Button(onAllow, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.notif_allow)) }
                    }
                }
            }
            // The one switch above all accounts; null: this page is shown without it.
            if (allOff != null) {
                SwitchRow(stringResource(R.string.notif_all_off), stringResource(R.string.notif_all_off_text), allOff, onAllOff)
            }
            for (account in state.accounts) {
                AccountSwitch(account, onNotify, onOpenChannel, enabled = allOff != true)
            }
            Text(
                stringResource(R.string.notif_lock_title), Modifier.padding(top = 12.dp).semantics { heading() },
                style = MaterialTheme.typography.titleMedium,
            )
            Column(Modifier.selectableGroup()) {
                LockChoice(R.string.notif_lock_hidden, selected = !state.lockScreenDetails) { onLockScreen(false) }
                LockChoice(R.string.notif_lock_shown, selected = state.lockScreenDetails) { onLockScreen(true) }
            }
            extra()
        }
    }
}

@Composable
private fun AccountSwitch(account: SettingsAccount, onNotify: (String, Boolean) -> Unit, onOpenChannel: (String) -> Unit, enabled: Boolean) {
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 56.dp)
                .toggleable(account.notify, enabled = enabled, role = Role.Switch, onValueChange = { onNotify(account.id, it) })
                .padding(vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(20.dp).clip(CircleShape).background(Color(account.color)))
            Column(Modifier.weight(1f)) {
                Text(account.title, style = MaterialTheme.typography.titleMedium)
                Text(account.address, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Switch(account.notify, onCheckedChange = null, enabled = enabled)
        }
        if (account.channelBlocked) {
            Text(stringResource(R.string.notif_blocked), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        }
        OutlinedButton({ onOpenChannel(account.id) }, Modifier.heightIn(min = 48.dp)) {
            Text(stringResource(R.string.notif_open_channel))
        }
    }
}

@Composable
private fun LockChoice(text: Int, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(selected, role = Role.RadioButton, onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected, onClick = null)
        Text(stringResource(text), Modifier.padding(start = 12.dp))
    }
}
