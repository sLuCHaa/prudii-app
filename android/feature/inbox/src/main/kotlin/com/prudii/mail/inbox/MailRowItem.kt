package com.prudii.mail.inbox

import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.prudii.mail.data.MailRow
import com.prudii.mail.ui.Avatar
import androidx.compose.foundation.layout.heightIn
import com.prudii.mail.ui.LocalAppearance
import com.prudii.mail.ui.LocalMailColors
import com.prudii.mail.ui.PrudiiIcons

/** [account] is null if there is only one, then the row does not name it. [open]: shown next to the list. [chosen] is null while nothing is selected. */
@Composable
internal fun MailRowItem(
    row: MailRow,
    time: String,
    account: String?,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)?,
    open: Boolean,
    chosen: Boolean?,
    actions: List<CustomAccessibilityAction>,
) {
    val selected = chosen ?: open
    val sender = row.fromName.ifBlank { row.fromAddress }.ifBlank { stringResource(R.string.no_sender) }
    val subject = row.subject.ifBlank { stringResource(R.string.no_subject) }
    val spoken = listOfNotNull(
        sender,
        if (row.read) null else stringResource(R.string.row_unread),
        subject,
        time,
        if (row.hasAttachments) stringResource(R.string.row_attachment) else null,
        if (row.starred) stringResource(R.string.row_starred) else null,
        account?.let { stringResource(R.string.row_account, it) },
    ).joinToString(", ")
    val scheme = MaterialTheme.colorScheme
    val faint = if (selected) scheme.onSurface else LocalMailColors.current.textFaint
    val quiet = if (selected) scheme.onSurface else scheme.onSurfaceVariant
    Box(
        // At least as high as the density says; large text makes the row taller, never cut off.
        Modifier.fillMaxWidth().heightIn(min = LocalAppearance.current.density.rowDp.dp)
            .background(if (selected) scheme.primaryContainer else Color.Transparent)
            .combinedClickable(onLongClickLabel = stringResource(R.string.select), onLongClick = onLongClick, onClick = onClick)
            .semantics {
                contentDescription = spoken
                if (selected || chosen != null) this.selected = selected
                if (actions.isNotEmpty()) customActions = actions
            },
        contentAlignment = Alignment.CenterStart,
    ) {
        if (!row.read) {
            Box(
                Modifier.matchParentSize().wrapContentWidth(Alignment.Start).padding(vertical = 12.dp).width(4.dp).fillMaxHeight()
                    .background(scheme.primary, RoundedCornerShape(topEnd = 4.dp, bottomEnd = 4.dp)),
            )
        }
        Row(
            Modifier.padding(horizontal = 16.dp, vertical = 10.dp).clearAndSetSemantics {},
            Arrangement.spacedBy(14.dp),
        ) {
            if (chosen == true) Check() else Avatar(row.fromName, row.fromAddress)
            Column(Modifier.weight(1f)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OneLine(
                        sender,
                        MaterialTheme.typography.titleSmall.copy(fontWeight = if (row.read) FontWeight.Medium else FontWeight.Bold),
                        if (row.read) quiet else scheme.onSurface,
                        Modifier.weight(1f),
                    )
                    if (account != null) Box(Modifier.size(8.dp).background(Color(row.accountColor), CircleShape))
                    Text(
                        time,
                        color = if (row.read) faint else scheme.onPrimaryContainer,
                        fontWeight = if (row.read) null else FontWeight.SemiBold,
                        maxLines = 1,
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    OneLine(
                        subject,
                        MaterialTheme.typography.bodyMedium.copy(fontWeight = if (row.read) FontWeight.Normal else FontWeight.Medium),
                        if (row.read) quiet else scheme.onSurface,
                        Modifier.weight(1f),
                    )
                    if (row.hasAttachments) Icon(painterResource(PrudiiIcons.Attachment), null, Modifier.size(16.dp), faint)
                    if (row.starred) {
                        Icon(painterResource(PrudiiIcons.StarFilled), null, Modifier.size(16.dp), LocalMailColors.current.star)
                    }
                }
                if (row.preview.isNotBlank()) OneLine(row.preview, MaterialTheme.typography.bodySmall, faint)
            }
        }
    }
}

/** In place of the avatar of a selected mail. */
@Composable
private fun Check() = Box(Modifier.size(40.dp).background(MaterialTheme.colorScheme.primary, CircleShape), Alignment.Center) {
    Icon(painterResource(PrudiiIcons.Selected), null, tint = MaterialTheme.colorScheme.onPrimary)
}

@Composable
private fun OneLine(text: String, style: TextStyle, color: Color, modifier: Modifier = Modifier) =
    Text(text, modifier, color = color, style = style, maxLines = 1, overflow = TextOverflow.Ellipsis)

@Composable
internal fun GroupHeading(group: DateGroup, modifier: Modifier = Modifier) {
    val word = when (group) {
        DateGroup.TODAY -> R.string.group_today
        DateGroup.YESTERDAY -> R.string.group_yesterday
        DateGroup.LAST_WEEK -> R.string.group_last_week
        DateGroup.OLDER -> R.string.group_older
    }
    Row(
        modifier.fillMaxWidth().padding(start = 16.dp, top = 8.dp, end = 16.dp, bottom = 4.dp),
        Arrangement.spacedBy(10.dp),
        Alignment.CenterVertically,
    ) {
        Text(
            stringResource(word),
            Modifier.semantics { heading() },
            color = LocalMailColors.current.textFaint,
            fontWeight = FontWeight.SemiBold,
            style = MaterialTheme.typography.labelSmall,
        )
        HorizontalDivider(Modifier.weight(1f), color = MaterialTheme.colorScheme.outlineVariant)
    }
}
