package com.prudii.mail.reader

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import java.text.DateFormat
import java.util.Date

/**
 * The other mails of the conversation, oldest first. Only an open entry shows its text; the open mail itself is the page above,
 * so its entry is only a line. The newest [shown] entries show, the rest wait behind "Show more".
 */
@Composable
internal fun ThreadList(
    entries: List<ThreadEntry>,
    shown: Int,
    expanded: Set<Long>,
    text: (Long) -> kotlinx.coroutines.flow.Flow<String?>,
    onToggle: (Long) -> Unit,
    onMore: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (entries.size <= 1) return
    val hidden = (entries.size - shown).coerceAtLeast(0)
    val visible = entries.drop(hidden)
    Column(modifier.fillMaxWidth().testTag("thread")) {
        HorizontalDivider()
        Text(stringResource(R.string.reader_thread_title), Modifier.padding(vertical = 8.dp).semantics { heading() }, style = MaterialTheme.typography.titleSmall)
        if (hidden > 0) TextButton(onMore, Modifier.testTag("threadMore")) { Text(stringResource(R.string.reader_thread_more)) }
        for (entry in visible) {
            val id = entry.row.id
            val open = id in expanded
            val who = entry.row.fromName.ifBlank { entry.row.fromAddress }
            val label = stringResource(if (open) R.string.reader_thread_close else R.string.reader_thread_open, who)
            Column(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(onClickLabel = label, role = Role.Button) { onToggle(id) }
                    .semantics(mergeDescendants = true) {}.padding(vertical = 6.dp).testTag("entry$id"),
            ) {
                Text(who, style = MaterialTheme.typography.titleSmall)
                Text(DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(entry.row.receivedAt)), style = MaterialTheme.typography.bodySmall)
                if (!open) Text(entry.row.preview, maxLines = 2, style = MaterialTheme.typography.bodyMedium)
            }
            if (open) {
                val body by text(id).collectAsState(null)
                body?.let { PlainText(it, Modifier.padding(bottom = 8.dp)) }
            }
            HorizontalDivider()
        }
    }
}
