package com.prudii.mail.inbox

import android.text.format.Formatter
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.prudii.mail.data.MailText
import com.prudii.mail.data.db.AttachmentInfo
import com.prudii.mail.ui.Avatar
import com.prudii.mail.ui.LocalMailColors
import com.prudii.mail.ui.PrudiiIcons
import com.prudii.mail.ui.hopsWhenSet
import com.prudii.mail.ui.mailPicture
import com.prudii.mail.ui.mailSender

private const val CHUNK = 3_000

/** Marks the mail for tests, as the list next to it scrolls too. */
internal const val MAIL_TEXT = "mail"

/** The mail that was opened last. */
sealed interface OpenMail {
    val id: Long

    data class Loading(override val id: Long) : OpenMail
    data class Shown(override val id: Long, val mail: MailText) : OpenMail

    /** Deleted or moved, here or on another device. */
    data class Gone(override val id: Long) : OpenMail
}

/** The mail as plain text. [onBack] is null next to the list, where there is nothing to go back to. */
@Composable
internal fun MailTextScreen(
    open: OpenMail?,
    time: MailTime?,
    onBack: (() -> Unit)?,
    modifier: Modifier = Modifier,
    onStar: ((MailText) -> Unit)? = null,
    actions: (@Composable RowScope.(MailText) -> Unit)? = null,
) = Surface(modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
    Column(Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))) {
        val mail = (open as? OpenMail.Shown)?.mail
        if (onBack != null || (mail != null && actions != null)) {
            Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                if (onBack != null) IconButton(onBack) {
                    Icon(painterResource(PrudiiIcons.Back), stringResource(R.string.back), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Spacer(Modifier.weight(1f))
                if (mail != null && actions != null) actions(mail)
            }
        }
        when (open) {
            null -> Message(
                PrudiiIcons.Mail, stringResource(R.string.nothing_open), listOf(stringResource(R.string.nothing_open_text)), Modifier.weight(1f),
            )
            is OpenMail.Gone -> Message(
                PrudiiIcons.Mail, stringResource(R.string.mail_gone), emptyList(),
                Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
            )
            is OpenMail.Loading, is OpenMail.Shown -> key(open.id) {
                val list = rememberSaveable(saver = LazyListState.Saver) { LazyListState() }
                if (mail != null && time != null) Content(mail, time, list, wide = onBack == null, onStar)
            }
        }
    }
}

@Composable
private fun Content(mail: MailText, time: MailTime, list: LazyListState, wide: Boolean, onStar: ((MailText) -> Unit)?) {
    val chunks = remember(mail.text) { chunks(mail.text) }
    val side = if (wide) 28.dp else 20.dp
    val line = Modifier.widthIn(max = 700.dp).fillMaxWidth()
    LazyColumn(
        Modifier.fillMaxSize().testTag(MAIL_TEXT),
        list,
        PaddingValues(
            side, if (wide) 28.dp else 4.dp, side, 24.dp + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding(),
        ),
    ) {
        item("head", "head") { Head(mail, time, onStar, line.padding(bottom = 18.dp)) }
        items(chunks.size, contentType = { "text" }) { SelectionContainer(line) { Text(chunks[it], style = MaterialTheme.typography.bodyLarge) } }
        items(mail.attachments, contentType = { "attachment" }) { Attachment(it, line.padding(top = 12.dp)) }
        item("later", "later") {
            Text(
                stringResource(R.string.mail_later),
                line.padding(top = 16.dp),
                color = LocalMailColors.current.textFaint,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
private fun Head(mail: MailText, time: MailTime, onStar: ((MailText) -> Unit)?, modifier: Modifier) = Column(modifier, Arrangement.spacedBy(16.dp)) {
    val row = mail.row
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    Text(
        row.subject.ifBlank { stringResource(R.string.no_subject) },
        Modifier.semantics { heading() },
        style = MaterialTheme.typography.headlineSmall,
    )
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.mailPicture(row.id)) { Avatar(row.fromName, row.fromAddress, 44.dp) }
        Column(Modifier.weight(1f)) {
            Text(
                row.fromName.ifBlank { row.fromAddress }.ifBlank { stringResource(R.string.no_sender) },
                Modifier.mailSender(row.id),
                fontWeight = FontWeight.Bold,
                style = MaterialTheme.typography.titleMedium,
            )
            if (mail.recipients.isNotBlank()) Text(
                stringResource(R.string.mail_to, mail.recipients),
                color = quiet,
                maxLines = 6,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(time.moment(row.receivedAt), Modifier.padding(top = 2.dp), color = quiet, style = MaterialTheme.typography.bodySmall)
            if (onStar != null) IconButton({ onStar(mail) }, Modifier.offset(x = 12.dp)) {
                Icon(
                    painterResource(if (row.starred) PrudiiIcons.StarFilled else PrudiiIcons.Star),
                    stringResource(starWord(row.starred)),
                    Modifier.hopsWhenSet(row.starred, row.id),
                    tint = if (row.starred) LocalMailColors.current.star else quiet,
                )
            }
        }
    }
}

@Composable
private fun Attachment(attachment: AttachmentInfo, modifier: Modifier) = Row(
    modifier.border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(14.dp)).padding(horizontal = 14.dp, vertical = 11.dp),
    Arrangement.spacedBy(12.dp),
    Alignment.CenterVertically,
) {
    Icon(painterResource(PrudiiIcons.Attachment), null, tint = MaterialTheme.colorScheme.primary)
    Column(Modifier.weight(1f)) {
        Text(attachment.name.ifBlank { stringResource(R.string.attachment_unnamed) }, style = MaterialTheme.typography.titleSmall)
        if (attachment.bytes > 0) Text(
            Formatter.formatShortFileSize(LocalContext.current, attachment.bytes),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.labelSmall,
        )
    }
}

/** Parts of whole lines, small enough to lay out one by one. Only a line that is longer than a part is cut. */
internal fun chunks(text: String): List<String> {
    if (text.isBlank()) return emptyList()
    val parts = mutableListOf<String>()
    val part = StringBuilder()
    fun finish() {
        parts += part.toString()
        part.clear()
    }
    var started = false
    for (line in text.lineSequence()) {
        if (started && part.length + line.length >= CHUNK) {
            finish()
            started = false
        }
        var from = 0
        while (line.length - from > CHUNK) {
            // At a space if there is one in the second half, and never inside a character.
            val space = (from + CHUNK - 1 downTo from + CHUNK / 2 + 1).firstOrNull { line[it] == ' ' }
            var end = if (space != null) space + 1 else from + CHUNK
            if (line[end - 1].isHighSurrogate()) end--
            parts += line.substring(from, end)
            from = end
        }
        if (started) part.append('\n')
        part.append(line, from, line.length)
        started = true
    }
    if (started) finish()
    return parts
}
