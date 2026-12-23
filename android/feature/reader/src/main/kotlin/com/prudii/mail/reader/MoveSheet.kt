package com.prudii.mail.reader

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.prudii.mail.data.FolderRow
import com.prudii.mail.ui.PrudiiIcons

/** Folders of one account, without the one the mail lies in. [sameAccount] false: the selection spans two accounts. */
@Composable
fun MoveSheet(
    folders: List<FolderRow>,
    currentFolder: Long?,
    sameAccount: Boolean,
    onPick: (Long) -> Unit,
    onClose: () -> Unit,
) {
    val choices = folders.filter { it.id != currentFolder }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(stringResource(R.string.reader_move_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()).testTag("moveSheet")) {
                if (!sameAccount) Text(stringResource(R.string.reader_move_two_accounts), Modifier.testTag("twoAccounts"))
                else if (choices.isEmpty()) Text(stringResource(R.string.reader_move_none))
                else for (folder in choices) {
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { onPick(folder.id) }.padding(vertical = 4.dp).testTag("folder${folder.id}"),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(painterResource(PrudiiIcons.Folder), null, Modifier.padding(end = 12.dp))
                        Text(folder.name)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClose) { Text(stringResource(R.string.reader_close)) } },
    )
}
