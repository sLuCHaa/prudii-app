package com.prudii.mail.inbox

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.testTag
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
import com.prudii.mail.ui.FADE_MILLIS
import com.prudii.mail.ui.LocalAppearance
import com.prudii.mail.ui.LocalMailColors
import com.prudii.mail.ui.LocalReducedMotion
import com.prudii.mail.ui.PrudiiIcons
import com.prudii.mail.ui.PrudiiMotion
import com.prudii.mail.ui.hopsWhenSet
import com.prudii.mail.ui.mailPicture
import com.prudii.mail.ui.mailSender

/** The picture of a row, also while the row is loading. */
internal val RowPicture = 44.dp

internal val RowSide = 8.dp
internal val RowGap = 1.dp

/** Test tag of the mark on the picture of a selected mail. */
internal const val ROW_CHECK = "row-check"

private const val GROUND_MILLIS = 130

/** The space around the rounded ground of a row; the ground behind a swiped row keeps the same. */
internal fun Modifier.aroundRow() = padding(RowSide, RowGap)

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
    // How far the ground has its colour. Not the colour itself: that one changes with the theme, which has its own motion.
    val ground = animateFloatAsState(
        if (selected) 1f else 0f,
        if (LocalReducedMotion.current) tween(FADE_MILLIS) else tween(GROUND_MILLIS, easing = PrudiiMotion.Decelerate),
        label = "ground",
    )
    // Outside of the icon, which is not there before the star is set.
    val star = Modifier.hopsWhenSet(row.starred, row.id)
    val faint = if (selected) scheme.onSurface else LocalMailColors.current.textFaint
    val quiet = if (selected) scheme.onSurface else scheme.onSurfaceVariant
    Box(
        // The rounded ground is at least as high as the density says; large text makes the row taller, never cut off.
        Modifier.fillMaxWidth().aroundRow().heightIn(min = LocalAppearance.current.density.rowDp.dp).clip(MaterialTheme.shapes.medium)
            .drawBehind { if (ground.value > 0f) drawRect(scheme.primaryContainer, alpha = ground.value) }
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
                Modifier.matchParentSize().wrapContentWidth(Alignment.Start).padding(start = 3.dp, top = 18.dp, bottom = 18.dp)
                    .width(3.dp).fillMaxHeight().testTag("unread").background(scheme.primary, RoundedCornerShape(3.dp)),
            )
        }
        Row(Modifier.padding(start = 16.dp, end = 14.dp, top = 11.dp, bottom = 11.dp), Arrangement.spacedBy(13.dp)) {
            // Coming into view does not count as being chosen: then the mark is there from the start.
            val mark = animateFloatAsState(
                if (chosen == true) 1f else 0f,
                if (LocalReducedMotion.current) tween(FADE_MILLIS) else if (chosen == true) PrudiiMotion.bounce() else PrudiiMotion.fast(),
                label = "mark",
            )
            val marked by remember { derivedStateOf { mark.value > 0f } }
            Box {
                Box(Modifier.testTag("row-picture").mailPicture(row.id)) { Avatar(row.fromName, row.fromAddress, RowPicture) }
                if (account != null && chosen != true) {
                    AccountDot(
                        Color(row.accountColor),
                        { lerp(scheme.background, scheme.primaryContainer, ground.value) },
                        // It reaches over the edge of the mark, so it comes back only while that one goes.
                        Modifier.align(Alignment.BottomEnd).graphicsLayer { alpha = (1f - mark.value).coerceIn(0f, 1f) },
                    )
                }
                if (marked) Check(mark)
            }
            Column(Modifier.weight(1f).clearAndSetSemantics {}) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) {
                        OneLine(
                            sender,
                            MaterialTheme.typography.titleSmall.copy(fontWeight = if (row.read) FontWeight.Normal else FontWeight.SemiBold),
                            if (row.read) quiet else scheme.onSurface,
                            Modifier.mailSender(row.id),
                        )
                    }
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
                        MaterialTheme.typography.bodyMedium.copy(fontWeight = if (row.read) FontWeight.Normal else FontWeight.SemiBold),
                        if (row.read) quiet else scheme.onSurface,
                        Modifier.weight(1f),
                    )
                    if (row.hasAttachments) Icon(painterResource(PrudiiIcons.Attachment), null, Modifier.size(16.dp), faint)
                    if (row.starred) {
                        Icon(painterResource(PrudiiIcons.StarFilled), null, star.size(16.dp), LocalMailColors.current.star)
                    }
                }
                if (row.preview.isNotBlank()) OneLine(row.preview, MaterialTheme.typography.bodySmall, faint)
            }
        }
    }
}

/** Over the avatar of a selected mail; [size] goes from 0 to 1, and a little over it on the way. */
@Composable
private fun Check(size: State<Float>) {
    val reduced = LocalReducedMotion.current
    val part = Modifier.graphicsLayer {
        if (reduced) alpha = size.value.coerceIn(0f, 1f)
        else {
            scaleX = size.value.coerceAtLeast(0f)
            scaleY = scaleX
        }
    }
    Box(Modifier.testTag(ROW_CHECK).then(part).size(RowPicture).background(MaterialTheme.colorScheme.primary, CircleShape), Alignment.Center) {
        Icon(painterResource(PrudiiIcons.Selected), null, tint = MaterialTheme.colorScheme.onPrimary)
    }
}

/** The ring in the colour of the row's [ground] sets the dot off from the picture. */
@Composable
private fun AccountDot(color: Color, ground: () -> Color, modifier: Modifier) = Box(
    modifier.offset(2.dp, 2.dp).size(13.dp).testTag("account-dot")
        .drawBehind { drawCircle(ground()) }.padding(2.5.dp).background(color, CircleShape),
)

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
    Text(
        stringResource(word),
        modifier.fillMaxWidth().padding(start = 20.dp, top = 12.dp, end = 16.dp, bottom = 5.dp).semantics { heading() },
        color = LocalMailColors.current.textFaint,
        fontWeight = FontWeight.SemiBold,
        style = MaterialTheme.typography.labelSmall,
    )
}
