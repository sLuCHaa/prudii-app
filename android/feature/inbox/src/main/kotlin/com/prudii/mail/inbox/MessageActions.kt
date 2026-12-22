package com.prudii.mail.inbox

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.prudii.mail.data.MailText
import com.prudii.mail.ui.PrudiiIcons

/** The end of the title line of an open mail. */
@Composable
internal fun MessageActions(mail: MailText, model: InboxViewModel) {
    val row = mail.row
    if (row.canArchive) BarButton(PrudiiIcons.Archive, stringResource(R.string.archive)) { model.archive(setOf(row.id)) }
    BarButton(PrudiiIcons.Trash, stringResource(removeWord(row.inTrash))) { model.remove(setOf(row.id), row.inTrash) }
    MoreMenu(
        listOf(
            MenuEntry(PrudiiIcons.Mail, stringResource(readWord(row.read))) { model.markRead(listOf(row), !row.read) },
            MenuEntry(PrudiiIcons.Star, stringResource(starWord(row.starred))) { model.star(listOf(row), !row.starred) },
        ),
    )
}

/** Asked before mails in the trash are deleted. */
@Composable
internal fun DeleteQuestion(count: Int, onDelete: () -> Unit, onCancel: () -> Unit) = AlertDialog(
    onDismissRequest = onCancel,
    icon = { Icon(painterResource(PrudiiIcons.Trash), null, Modifier.size(28.dp), MaterialTheme.colorScheme.error) },
    title = { Text(stringResource(R.string.delete_title), style = MaterialTheme.typography.titleLarge) },
    text = {
        Text(
            if (count == 1) stringResource(R.string.delete_text) else pluralStringResource(R.plurals.delete_text_many, count, count),
            style = MaterialTheme.typography.bodyMedium,
        )
    },
    dismissButton = { TextButton(onCancel) { Text(stringResource(R.string.cancel)) } },
    confirmButton = {
        Button(
            onDelete,
            colors = ButtonDefaults.buttonColors(MaterialTheme.colorScheme.error, MaterialTheme.colorScheme.onError),
        ) { Text(stringResource(R.string.delete_forever)) }
    },
    containerColor = dialogColor(),
)

@Composable
internal fun dialogColor() = with(MaterialTheme.colorScheme) {
    if (isSystemInDarkTheme()) surfaceContainer else background
}
