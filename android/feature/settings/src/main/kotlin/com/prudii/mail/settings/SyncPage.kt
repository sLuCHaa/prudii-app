package com.prudii.mail.settings

import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@Composable
fun SyncRoute(model: SettingsViewModel, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val accounts by model.sync.collectAsStateWithLifecycle()
    val shown = accounts ?: return
    SyncPage(shown, System.currentTimeMillis(), onBack, model::fetchAll, modifier)
}

/** Last and next fetch, "Fetch now", and the state of each account. A time that will not happen is not shown. */
@Composable
internal fun SyncPage(
    accounts: List<SyncAccount>,
    now: Long,
    onBack: () -> Unit,
    onFetchAll: () -> Unit,
    modifier: Modifier = Modifier,
) {
    SettingsScaffold(stringResource(R.string.sync_title), onBack, modifier) { SyncContent(accounts, now, onFetchAll) }
}

/** The body of the fetch page; also shown below the notifications. */
@Composable
internal fun ColumnScope.SyncContent(accounts: List<SyncAccount>, now: Long, onFetchAll: () -> Unit) {
    Button(onFetchAll, Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = accounts.none { it.status == SyncStatus.FETCHING }) {
        Text(stringResource(R.string.sync_fetch_all))
    }
    for (account in accounts) AccountSync(account, now)
}

@Composable
private fun AccountSync(account: SyncAccount, now: Long) {
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(20.dp).clip(CircleShape).background(Color(account.color)))
            Text(account.title, style = MaterialTheme.typography.titleMedium)
        }
        val failing = account.status == SyncStatus.FAILING || account.status == SyncStatus.NEEDS_LOGIN
        Text(
            stringResource(
                when (account.status) {
                    SyncStatus.FETCHING -> R.string.sync_fetching
                    SyncStatus.NEEDS_LOGIN -> R.string.sync_needs_login
                    SyncStatus.WAITING_FOR_WIFI -> R.string.sync_waiting_wifi
                    SyncStatus.FAILING -> R.string.sync_failing
                    SyncStatus.MANUAL -> R.string.sync_manual
                    SyncStatus.INSTANT -> R.string.sync_instant
                    SyncStatus.ON_TIME -> R.string.sync_ok
                },
            ),
            style = MaterialTheme.typography.bodyMedium,
            color = if (failing) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
        )
        val last = account.lastRunAt
        Text(
            if (last == null) stringResource(R.string.sync_never) else stringResource(R.string.sync_last, ago(last, now)),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        // Mobile data and Wi-Fi only: no time is shown, because none is true.
        val next = account.nextRunAt?.takeIf { account.status != SyncStatus.WAITING_FOR_WIFI }
        if (next != null) {
            Text(
                stringResource(R.string.sync_next, ago(next, now)),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private fun ago(time: Long, now: Long): String =
    DateUtils.getRelativeTimeSpanString(time, now, DateUtils.MINUTE_IN_MILLIS, DateUtils.FORMAT_ABBREV_RELATIVE).toString()
