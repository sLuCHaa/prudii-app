package com.prudii.mail.inbox

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.prudii.mail.data.MailFilter
import com.prudii.mail.data.db.FolderRole
import com.prudii.mail.ui.PrudiiIcons

@Composable
internal fun InboxTopBar(
    state: InboxState,
    time: MailTime,
    onFetch: () -> Unit,
    navigation: @Composable () -> Unit,
    onSearch: (() -> Unit)? = null,
) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        navigation()
        Column(Modifier.weight(1f).padding(start = 4.dp, top = 6.dp, bottom = 6.dp)) {
            Text(
                if (state.allInboxes) stringResource(R.string.all_inboxes) else state.role.word() ?: state.title,
                Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleLarge,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (state.hasAccounts) Text(
                state.status(time),
                Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.labelSmall,
            )
        }
        if (onSearch != null) IconButton(onSearch) { Icon(painterResource(PrudiiIcons.Search), stringResource(R.string.search)) }
        if (state.hasAccounts) {
            IconButton(onFetch) {
                Icon(
                    painterResource(PrudiiIcons.Refresh),
                    stringResource(R.string.fetch_now),
                    tint = with(MaterialTheme.colorScheme) { if (state.syncing.isEmpty()) onSurfaceVariant else primary },
                )
            }
        }
    }
}

/** How fresh the list is. Only names a time if there is one. */
@Composable
private fun InboxState.status(time: MailTime): String {
    val where = accountName ?: stringResource(R.string.all_accounts)
    val at = syncedAt?.let(time::moment)
    return when {
        !online -> if (at == null) stringResource(R.string.sync_offline_never) else stringResource(R.string.sync_offline, at)
        firstFetch != null -> stringResource(R.string.sync_first, firstFetch)
        syncing.isNotEmpty() -> stringResource(R.string.sync_running)
        at == null -> if (accounts > 0) stringResource(R.string.empty_unfetched) else where
        upToDate < accounts -> pluralStringResource(R.plurals.sync_partly, accounts, upToDate, accounts, at)
        allInboxes -> pluralStringResource(R.plurals.sync_all, accounts, accounts, syncedAt?.let(time::ago).orEmpty())
        else -> stringResource(R.string.sync_done, where, at)
    }
}

/** Null for a folder that only has the name the user gave it. */
@Composable
internal fun FolderRole.word(): String? = when (this) {
    FolderRole.INBOX -> R.string.folder_inbox
    FolderRole.SENT -> R.string.folder_sent
    FolderRole.DRAFTS -> R.string.folder_drafts
    FolderRole.ARCHIVE -> R.string.folder_archive
    FolderRole.SPAM -> R.string.folder_spam
    FolderRole.TRASH -> R.string.folder_trash
    FolderRole.ALL -> R.string.folder_all
    FolderRole.STARRED -> R.string.folder_starred
    FolderRole.IMPORTANT -> R.string.folder_important
    FolderRole.CUSTOM -> null
}?.let { stringResource(it) }

/** One segment for each account that is being fetched. Keeps its height, so that the list does not jump. */
@Composable
internal fun SyncEdge(colors: List<Color>) {
    if (colors.isEmpty()) return Spacer(Modifier.height(3.dp))
    val position by rememberInfiniteTransition(label = "sync").animateFloat(
        0f, 1f, infiniteRepeatable(tween(1_400, easing = LinearEasing)), label = "position",
    )
    val toLeft = LocalLayoutDirection.current == LayoutDirection.Rtl
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), Arrangement.spacedBy(4.dp)) {
        for (color in colors) {
            Spacer(
                Modifier.weight(1f).height(3.dp).clip(RoundedCornerShape(3.dp))
                    .background(color.copy(alpha = 0.3f))
                    .drawBehind {
                        val part = size.width * 0.4f
                        val at = -part + position * (size.width + part)
                        drawRect(color, Offset(if (toLeft) size.width - at - part else at, 0f), Size(part, size.height))
                    },
            )
        }
    }
}

@Composable
internal fun FilterChips(selected: MailFilter, onSelect: (MailFilter) -> Unit) {
    // Material's chip does not grow with the text.
    val height = with(LocalDensity.current) { 18.sp.toDp() } + 14.dp
    val mark = rememberMovingMark(selected)
    Row(
        // The chips have a taller place than they look, for the finger.
        Modifier.horizontalScroll(rememberScrollState())
            .markGround(mark, MaterialTheme.colorScheme.secondaryContainer, MaterialTheme.shapes.small, maxOf(FilterChipDefaults.Height, height))
            .padding(horizontal = 16.dp),
        Arrangement.spacedBy(8.dp),
    ) {
        for (filter in MailFilter.entries) {
            FilterChip(
                selected = filter == selected,
                onClick = { onSelect(filter) },
                modifier = Modifier.markPlace(mark, filter == selected).heightIn(min = height),
                label = { Text(stringResource(filter.word), style = MaterialTheme.typography.labelMedium) },
                shape = MaterialTheme.shapes.small,
                colors = FilterChipDefaults.filterChipColors(
                    labelColor = MaterialTheme.colorScheme.onSurfaceVariant, selectedContainerColor = Color.Transparent,
                ),
                border = FilterChipDefaults.filterChipBorder(
                    enabled = true, selected = filter == selected, borderColor = MaterialTheme.colorScheme.outlineVariant,
                ),
            )
        }
    }
}

private val MailFilter.word
    get() = when (this) {
        MailFilter.ALL -> R.string.filter_all
        MailFilter.UNREAD -> R.string.filter_unread
        MailFilter.STARRED -> R.string.filter_starred
        MailFilter.ATTACHMENTS -> R.string.filter_attachments
    }
