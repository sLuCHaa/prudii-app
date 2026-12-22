package com.prudii.mail.inbox

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.prudii.mail.data.MailFilter
import com.prudii.mail.data.db.FolderRole
import com.prudii.mail.ui.LocalMailColors
import com.prudii.mail.ui.PrudiiIcons

/** Says why there is nothing: only a fetched inbox without a filter and without older mails is done. */
@Composable
internal fun InboxEmpty(state: InboxState, onAddAccount: () -> Unit, onFetch: () -> Unit, modifier: Modifier = Modifier) {
    val onlyCounted = state.accounts == 0
    val counted = state.countOnly.map { stringResource(R.string.count_only_named, it) }
    when {
        state.names.isEmpty() -> Message(
            PrudiiIcons.Mail, stringResource(R.string.no_accounts), listOf(stringResource(R.string.no_accounts_text)), modifier,
        ) {
            Button(onAddAccount, Modifier.padding(top = 14.dp)) { Text(stringResource(R.string.add_account)) }
        }
        onlyCounted && state.countOnly.size == 1 -> Message(PrudiiIcons.Mail, null, listOf(stringResource(R.string.count_only)), modifier)
        onlyCounted && state.hasAccounts -> Message(PrudiiIcons.Mail, null, counted, modifier)
        state.filter == MailFilter.UNREAD -> Message(PrudiiIcons.Mail, stringResource(R.string.empty_unread), emptyList(), modifier)
        state.filter == MailFilter.STARRED -> Message(PrudiiIcons.Star, stringResource(R.string.empty_starred), emptyList(), modifier)
        state.filter == MailFilter.ATTACHMENTS ->
            Message(PrudiiIcons.Attachment, stringResource(R.string.empty_attachments), emptyList(), modifier)
        state.older != Older.HIDDEN -> Message(
            PrudiiIcons.Mail, stringResource(R.string.empty_recent), listOf(stringResource(R.string.empty_recent_text)) + counted, modifier,
        )
        state.role == FolderRole.STARRED -> Message(PrudiiIcons.Star, stringResource(R.string.empty_starred), emptyList(), modifier)
        state.syncedAt == null -> Message(PrudiiIcons.Inbox, stringResource(R.string.empty_unfetched), counted, modifier) {
            if (state.online) Button(onFetch, Modifier.padding(top = 14.dp)) { Text(stringResource(R.string.fetch_now)) }
        }
        state.role == FolderRole.INBOX -> Message(
            PrudiiIcons.AllDone, stringResource(R.string.empty_inbox), listOf(stringResource(R.string.empty_inbox_text)) + counted, modifier,
        )
        state.role == FolderRole.TRASH -> Message(PrudiiIcons.Trash, stringResource(R.string.empty_trash), emptyList(), modifier)
        state.role == FolderRole.SPAM -> Message(PrudiiIcons.Spam, stringResource(R.string.empty_spam), emptyList(), modifier)
        else -> Message(PrudiiIcons.Folder, stringResource(R.string.empty_folder), emptyList(), modifier)
    }
}

@Composable
internal fun Message(
    @DrawableRes icon: Int,
    title: String?,
    texts: List<String>,
    modifier: Modifier,
    button: @Composable () -> Unit = {},
) {
    Column(
        modifier.fillMaxWidth().padding(horizontal = 36.dp, vertical = 32.dp),
        Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
        Alignment.CenterHorizontally,
    ) {
        Icon(painterResource(icon), null, Modifier.padding(bottom = 6.dp).size(48.dp), LocalMailColors.current.textFaint)
        if (title != null) Text(title, textAlign = TextAlign.Center, style = MaterialTheme.typography.titleLarge)
        for (text in texts) {
            Text(
                text,
                Modifier.widthIn(max = 300.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = null),
            )
        }
        button()
    }
}

/** A row that is not loaded yet. */
@Composable
internal fun SkeletonRow() {
    val color = MaterialTheme.colorScheme.outlineVariant
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), Arrangement.spacedBy(14.dp)) {
        Box(Modifier.size(40.dp).background(color, CircleShape))
        Column(Modifier.weight(1f).padding(vertical = 5.dp), Arrangement.spacedBy(9.dp)) {
            for (width in listOf(0.45f, 0.8f, 0.65f)) {
                Box(Modifier.fillMaxWidth(width).height(11.dp).background(color, RoundedCornerShape(6.dp)))
            }
        }
    }
}
