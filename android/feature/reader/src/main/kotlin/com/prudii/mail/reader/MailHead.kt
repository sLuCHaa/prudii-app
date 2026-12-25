package com.prudii.mail.reader

import android.content.Context
import android.text.format.DateUtils
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.prudii.mail.rules.ScamLevel
import com.prudii.mail.ui.Avatar
import com.prudii.mail.ui.ClockMode
import com.prudii.mail.ui.FADE_MILLIS
import com.prudii.mail.ui.LocalAppearance
import com.prudii.mail.ui.LocalMailColors
import com.prudii.mail.ui.LocalReducedMotion
import com.prudii.mail.ui.PrudiiIcons
import com.prudii.mail.ui.PrudiiMotion
import com.prudii.mail.ui.mailPicture
import com.prudii.mail.ui.mailSender
import java.time.Instant
import java.time.ZoneId
import java.util.Formatter
import java.util.Locale

/** The time of a mail from today, the day of an older one; [full] is everything, as in the details. */
internal fun mailDate(
    context: Context, at: Long, clock: ClockMode, full: Boolean = false, now: Long = System.currentTimeMillis(), zone: ZoneId = ZoneId.systemDefault(),
): String {
    fun day(time: Long) = Instant.ofEpochMilli(time).atZone(zone).toLocalDate()
    val hours = when (clock) {
        ClockMode.SYSTEM -> 0
        ClockMode.H12 -> DateUtils.FORMAT_12HOUR
        ClockMode.H24 -> DateUtils.FORMAT_24HOUR
    }
    val flags = when {
        full -> DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_YEAR or DateUtils.FORMAT_SHOW_TIME
        day(at) == day(now) -> DateUtils.FORMAT_SHOW_TIME
        else -> DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH
    }
    return DateUtils.formatDateRange(context, Formatter(Locale.getDefault()), at, at, flags or hours, zone.id).toString()
}

/** "to me and 2 more". Null: the mail names nobody. */
@Composable
private fun audience(mail: ReaderMail): String? = when {
    mail.toMe && mail.moreRecipients > 0 -> stringResource(R.string.reader_to_me_more, mail.moreRecipients)
    mail.toMe -> stringResource(R.string.reader_to_me)
    mail.firstRecipient.isBlank() -> null
    mail.moreRecipients > 0 -> stringResource(R.string.reader_to_one_more, mail.firstRecipient, mail.moreRecipients)
    else -> stringResource(R.string.reader_to_one, mail.firstRecipient)
}

/** Who wrote to whom, in one line; a tap opens the addresses and the full date. */
@Composable
internal fun MailHead(mail: ReaderMail, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val clock = LocalAppearance.current.clock
    val reduced = LocalReducedMotion.current
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    val small = MaterialTheme.typography.bodySmall
    var open by rememberSaveable(mail.id) { mutableStateOf(false) }
    Column(modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium)
                .clickable(
                    onClickLabel = stringResource(if (open) R.string.reader_details_hide else R.string.reader_details_show),
                    role = Role.Button,
                ) { open = !open }
                .heightIn(min = 56.dp).padding(vertical = 8.dp).testTag("head"),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.mailPicture(mail.id)) { Avatar(mail.fromName, mail.fromAddress) }
            Column(Modifier.weight(1f)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    // Only the text itself is shared with the list, so it must not be as wide as its place.
                    Box(Modifier.weight(1f)) {
                        Text(
                            mail.fromName.ifBlank { mail.fromAddress }, Modifier.mailSender(mail.id),
                            maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium,
                        )
                    }
                    Text(
                        remember(mail.receivedAt, clock) { mailDate(context, mail.receivedAt, clock) }, Modifier.padding(top = 3.dp),
                        color = LocalMailColors.current.textFaint, maxLines = 1, style = MaterialTheme.typography.labelSmall,
                    )
                }
                // A name is easily made up. With a warning the address is there without a tap, and never cut.
                if (mail.scamLevel != ScamLevel.NONE && mail.fromName.isNotBlank()) Text(mail.fromAddress, style = small)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    audience(mail)?.let {
                        Text(it, Modifier.weight(1f, fill = false), color = quiet, maxLines = 1, overflow = TextOverflow.Ellipsis, style = small)
                    }
                    val turn = animateFloatAsState(if (open) 180f else 0f, if (reduced) snap() else PrudiiMotion.fast(), label = "caret")
                    Icon(painterResource(PrudiiIcons.CaretDown), null, Modifier.size(16.dp).graphicsLayer { rotationZ = turn.value }, quiet)
                }
            }
        }
        AnimatedVisibility(
            open,
            enter = if (reduced) fadeIn(tween(FADE_MILLIS)) else fadeIn(PrudiiMotion.fast()) + expandVertically(PrudiiMotion.fast(IntSize(1, 1))),
            exit = if (reduced) fadeOut(tween(FADE_MILLIS)) else fadeOut(PrudiiMotion.fast()) + shrinkVertically(PrudiiMotion.fast(IntSize(1, 1))),
        ) {
            Column(
                Modifier.padding(top = 6.dp).fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceContainerLow, MaterialTheme.shapes.medium)
                    .padding(horizontal = 14.dp, vertical = 12.dp).testTag("details"),
                Arrangement.spacedBy(2.dp),
            ) {
                Text(stringResource(R.string.reader_from, mail.fromAddress), color = quiet, style = small)
                if (mail.recipients.isNotBlank()) Text(stringResource(R.string.reader_to, mail.recipients), color = quiet, style = small)
                Text(remember(mail.receivedAt, clock) { mailDate(context, mail.receivedAt, clock, full = true) }, color = quiet, style = small)
            }
        }
    }
}
