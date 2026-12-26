package com.prudii.mail.settings

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.prudii.mail.ui.WholeWords
import com.prudii.mail.ui.AccountCircle
import com.prudii.mail.ui.DangerButton
import com.prudii.mail.ui.LocalReducedMotion
import com.prudii.mail.ui.NoteCard
import com.prudii.mail.ui.NoteKind
import com.prudii.mail.ui.PrudiiIcons
import com.prudii.mail.ui.RowCard
import com.prudii.mail.ui.SectionLabel
import com.prudii.mail.ui.SettingsPane

/**
 * Page "Notifications and fetching": the permission, one switch above all accounts and one for each, what the lock screen shows,
 * the fetch state of each account, the card "Fetching and battery" and, from [device] and [footer], what the app adds (the settings of this device and the log
 * of the test version).
 */
@Composable
fun NotificationsRoute(
    model: SettingsViewModel,
    onBack: (() -> Unit)?,
    modifier: Modifier = Modifier,
    onOpenFetch: (String) -> Unit = {},
    device: @Composable () -> Unit = {},
    footer: (@Composable () -> Unit)? = null,
) {
    val state by model.state.collectAsStateWithLifecycle()
    val sync by model.sync.collectAsStateWithLifecycle()
    val shown = state ?: return
    val prefs by model.preferences.collectAsStateWithLifecycle()
    val battery by model.battery.collectAsStateWithLifecycle()
    NotificationsPage(
        shown, onBack,
        allOff = prefs.allNotificationsOff, onAllOff = model::setAllNotificationsOff,
        onNotify = model::setNotify, onLockScreen = model::setLockScreenDetails,
        onOpenChannel = model::openChannel, onAllow = model::askForNotifications, modifier = modifier,
        sync = sync, now = System.currentTimeMillis(), onFetchAll = model::fetchAll, onOpenFetch = onOpenFetch,
        battery = battery, onBattery = model::setBattery, device = device, footer = footer,
    )
}

@Composable
internal fun NotificationsPage(
    state: SettingsState,
    onBack: (() -> Unit)?,
    onNotify: (String, Boolean) -> Unit,
    onLockScreen: (Boolean) -> Unit,
    onOpenChannel: (String) -> Unit,
    onAllow: () -> Unit,
    modifier: Modifier = Modifier,
    allOff: Boolean? = null,
    onAllOff: (Boolean) -> Unit = {},
    sync: List<SyncAccount>? = null,
    now: Long = 0L,
    onFetchAll: () -> Unit = {},
    onOpenFetch: (String) -> Unit = {},
    battery: BatteryChoices = BatteryChoices(),
    onBattery: (BatteryChoices) -> Unit = {},
    device: @Composable () -> Unit = {},
    footer: (@Composable () -> Unit)? = null,
) {
    SettingsPane(stringResource(R.string.page_notifications), onBack, stringResource(R.string.settings_back), modifier) {
        if (!state.notificationsAllowed) {
            NoteCard(
                NoteKind.BAD, PrudiiIcons.Warning, null, stringResource(R.string.notif_permission_missing),
                action = { DangerButton(stringResource(R.string.notif_allow), onAllow, solid = true) },
            )
            Spacer(Modifier.height(12.dp))
        }
        // The one switch above all accounts; null: this page is shown without it.
        if (allOff != null) {
            RowCard {
                switchRow(stringResource(R.string.notif_all_off), stringResource(R.string.notif_all_off_text), allOff, icon = PrudiiIcons.Notifications, onChange = onAllOff)
            }
            Spacer(Modifier.height(12.dp))
        }
        if (state.accounts.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                for (account in state.accounts) {
                    RowCard {
                        switchRow(
                            account.title, account.address, account.notify, enabled = allOff != true,
                            leading = { AccountCircle(account.title, account.color, 40.dp, problem = account.channelBlocked) },
                        ) { onNotify(account.id, it) }
                        if (account.channelBlocked) {
                            block {
                                Text(stringResource(R.string.notif_blocked), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        row(
                            stringResource(R.string.notif_open_channel),
                            trailing = {
                                Icon(painterResource(PrudiiIcons.OpenOutside), null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.outline)
                            },
                        ) { onOpenChannel(account.id) }
                    }
                }
            }
        }
        SectionLabel(stringResource(R.string.notif_lock_title))
        RowCard { block { LockTiles(state.lockScreenDetails, onLockScreen) } }
        if (!sync.isNullOrEmpty()) SyncSection(sync, now, onFetchAll, onOpenFetch)
        if (state.accounts.isNotEmpty()) BatterySection(battery, onBattery)
        device()
        footer?.invoke()
    }
}

/** The two choices for the lock screen, each a small picture of it. */
@Composable
private fun LockTiles(details: Boolean, onSelect: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Lock(false, !details, Modifier.weight(1f)) { onSelect(false) }
        Lock(true, details, Modifier.weight(1f)) { onSelect(true) }
    }
}

@Composable
private fun Lock(shown: Boolean, on: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val reduced = LocalReducedMotion.current
    val ring by animateFloatAsState(if (on) 1f else 0f, tween(if (reduced) 80 else 130), label = "lock ring")
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier.clip(shape).selectable(on, role = Role.RadioButton, onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Canvas(
            Modifier.fillMaxWidth().height(110.dp).clip(shape)
                .border(if (on) 2.5.dp else 1.dp, if (on) scheme.primary.copy(alpha = ring) else scheme.outlineVariant, shape),
        ) { lockScreen(shown, scheme.primary) }
        Text(
            stringResource(if (shown) R.string.notif_lock_shown else R.string.notif_lock_hidden), Modifier.padding(horizontal = 6.dp),
            textAlign = TextAlign.Center, color = if (on) scheme.onSurface else scheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.5.sp),
            fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
            autoSize = WholeWords(13.5.sp),
        )
    }
}

/**
 * A lock screen on a 100 by 110 grid: the clock, and one notification that either says only "new mail" (bars of one length) or
 * names the sender and the subject. The grounds are fixed, not from the theme: it is a picture of another screen.
 */
private fun DrawScope.lockScreen(shown: Boolean, accent: Color) {
    scale(size.width / 100f, size.height / 110f, Offset.Zero) {
        drawRect(Color(0xFF1B1B22), size = Size(100f, 110f))
        drawRoundRect(Color(0xFFF4F4F5), Offset(30f, 12f), Size(40f, 12f), CornerRadius(6f))
        drawRoundRect(Color(0xFF71717A), Offset(38f, 29f), Size(24f, 4f), CornerRadius(2f))
        drawRoundRect(Color(0xFF34343D), Offset(8f, 48f), Size(84f, 40f), CornerRadius(10f))
        drawCircle(accent, 6f, Offset(21f, 62f))
        drawRoundRect(Color(0xFFF4F4F5), Offset(33f, 56f), Size(if (shown) 36f else 30f, 4.5f), CornerRadius(2.25f))
        if (shown) drawRoundRect(Color(0xFFA1A1AA), Offset(33f, 66f), Size(52f, 4f), CornerRadius(2f))
    }
}
