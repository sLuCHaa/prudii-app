package com.prudii.mail.accounts

import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.prudii.mail.ui.PrudiiIcons
import com.prudii.mail.ui.RowCard
import com.prudii.mail.ui.SectionLabel

/**
 * "This device": what Android allows for the app (notifications, battery, on Samsung the list of apps that never sleep) and the
 * permanent notification. It reads again every time the user comes back from a page of Android. Put it into a settings page.
 */
@Composable
fun DeviceCards(host: AccountsHost, settings: DeviceSettings) {
    val device by host.device.collectAsStateWithLifecycle<DeviceUi?>(remember(host) { host.deviceNow() })
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { host.refreshDevice() }
    device?.let { DeviceRows(it, settings, host::setKeepAlive, host::samsungStepDone) }
}

@Composable
internal fun DeviceRows(device: DeviceUi, settings: DeviceSettings, onKeepAlive: (Boolean) -> Unit, onSamsungDone: () -> Unit) {
    SectionLabel(stringResource(R.string.device_title))
    RowCard {
        row(
            stringResource(R.string.device_notifications), stateText(device.notificationsAllowed), PrudiiIcons.Notifications,
            trailing = if (device.notificationsAllowed) ({ Done() }) else null,
        ) { settings.openNotificationSettings() }
        row(
            stringResource(R.string.device_battery), stateText(device.unrestricted), PrudiiIcons.Battery,
            trailing = if (device.unrestricted) ({ Done() }) else null,
        ) { settings.askForBattery() }
        if (device.samsung) {
            row(
                stringResource(R.string.device_samsung), stateText(device.samsungDone), PrudiiIcons.Phone,
                trailing = if (device.samsungDone) ({ Done() }) else ({
                    TextButton(onSamsungDone, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.samsung_done)) }
                }),
            ) { settings.openSleepSettings() }
        }
        switchRow(
            stringResource(R.string.device_keep_alive), stringResource(R.string.device_keep_alive_text), device.keepAlive,
            icon = PrudiiIcons.Refresh, onChange = onKeepAlive,
        )
    }
}

@Composable
private fun stateText(done: Boolean) = stringResource(if (done) R.string.device_ok else R.string.device_missing)

/** A tick when it is done, so that the colour is not the only sign. */
@Composable
private fun Done() {
    Icon(painterResource(PrudiiIcons.Selected), null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
}
