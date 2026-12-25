package com.prudii.mail.settings

import android.text.format.DateUtils
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.prudii.mail.ui.AccountCircle
import com.prudii.mail.ui.PrudiiIcons
import com.prudii.mail.ui.RowCard
import com.prudii.mail.ui.SectionLabel
import com.prudii.mail.ui.SyncChip
import com.prudii.mail.ui.rememberSyncLine
import com.prudii.mail.ui.syncTrace

/**
 * Fetching: "Fetch now" at the heading (off while one account is being fetched), and a line for each account with its state,
 * the last and the next fetch. A time that will not happen is not shown. A line opens the fetch choice of its account.
 */
@Composable
internal fun ColumnScope.SyncSection(accounts: List<SyncAccount>, now: Long, onFetchAll: () -> Unit, onOpen: (String) -> Unit) {
    val busy = accounts.any { it.status == SyncStatus.FETCHING }
    val sync = rememberSyncLine(accounts.associate { it.id to it.run })
    SectionLabel(stringResource(R.string.sync_title), trailing = {
        TextButton(onFetchAll, Modifier.heightIn(min = 48.dp), enabled = !busy) { Text(stringResource(R.string.sync_fetch_all)) }
    })
    RowCard {
        for (account in accounts) {
            row(
                account.title, accountText(account, now), leading = { AccountCircle(account.title, account.color, 40.dp) },
                textColor = if (account.status == SyncStatus.FAILING || account.status == SyncStatus.NEEDS_LOGIN) MaterialTheme.colorScheme.error else null,
                // Starts under the name, as the lines of the card do.
                modifier = Modifier.syncTrace(sync, account.id, Color(account.color), 70.dp, 16.dp),
                trailing = {
                    SyncChip(sync, account.id, Color(account.color))
                    Icon(painterResource(PrudiiIcons.Open), null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.outline)
                },
            ) { onOpen(account.id) }
        }
    }
}

@Composable
private fun accountText(account: SyncAccount, now: Long): String {
    val status = stringResource(
        when (account.status) {
            SyncStatus.FETCHING -> R.string.sync_fetching
            SyncStatus.NEEDS_LOGIN -> R.string.sync_needs_login
            SyncStatus.WAITING_FOR_WIFI -> R.string.sync_waiting_wifi
            SyncStatus.FAILING -> R.string.sync_failing
            SyncStatus.MANUAL -> R.string.sync_manual
            SyncStatus.INSTANT -> R.string.sync_instant
            SyncStatus.ON_TIME -> R.string.sync_ok
        },
    )
    val last = account.lastRunAt
    val lastText = if (last == null) stringResource(R.string.sync_never) else stringResource(R.string.sync_last, ago(last, now))
    // Mobile data and Wi-Fi only: no time is shown, because none is true.
    val next = account.nextRunAt?.takeIf { account.status != SyncStatus.WAITING_FOR_WIFI }
    return listOfNotNull(status, lastText, next?.let { stringResource(R.string.sync_next, ago(it, now)) }).joinToString("\n")
}

private fun ago(time: Long, now: Long): String =
    DateUtils.getRelativeTimeSpanString(time, now, DateUtils.MINUTE_IN_MILLIS, DateUtils.FORMAT_ABBREV_RELATIVE).toString()
