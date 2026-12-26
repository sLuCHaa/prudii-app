package com.prudii.mail.inbox

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.prudii.mail.data.FailedOp
import com.prudii.mail.data.db.FolderRole
import com.prudii.mail.data.db.OpReason
import com.prudii.mail.data.db.OpType
import com.prudii.mail.ui.LocalMailColors

/** Lists what the server did not do. Closes itself when nothing is left. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FailedActionsSheet(model: InboxViewModel) {
    val known by model.failed.collectAsStateWithLifecycle()
    val failed = known ?: return
    val local by model.localOnly.collectAsStateWithLifecycle()
    if (failed.isEmpty()) {
        LaunchedEffect(Unit) { model.closeOverlay() }
        return
    }
    var discarding by rememberSaveable { mutableStateOf<Long?>(null) }
    ModalBottomSheet(
        model::closeOverlay,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        containerColor = dialogColor(),
        contentColor = MaterialTheme.colorScheme.onSurface,
        tonalElevation = 0.dp,
        dragHandle = {
            Box(Modifier.padding(vertical = 12.dp).size(32.dp, 4.dp).background(LocalMailColors.current.textFaint, RoundedCornerShape(2.dp)))
        },
    ) {
        Text(
            stringResource(R.string.failed_title),
            Modifier.padding(horizontal = 20.dp, vertical = 8.dp).semantics { heading() },
            style = MaterialTheme.typography.titleLarge,
        )
        LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
            itemsIndexed(failed, key = { _, op -> op.id }) { index, op ->
                if (index > 0) HorizontalDivider(Modifier.padding(horizontal = 20.dp), color = MaterialTheme.colorScheme.outlineVariant)
                FailedAction(op, op.accountId in local, onRetry = { model.retry(op.id) }, onDiscard = { discarding = op.id })
            }
        }
    }
    failed.find { it.id == discarding }?.let { op ->
        AlertDialog(
            onDismissRequest = { discarding = null },
            title = { Text(stringResource(R.string.discard_title), style = MaterialTheme.typography.titleLarge) },
            text = { Text(op.afterwards(op.accountId in local), style = MaterialTheme.typography.bodyMedium) },
            dismissButton = { TextButton({ discarding = null }) { Text(stringResource(R.string.cancel)) } },
            confirmButton = {
                TextButton({
                    discarding = null
                    model.discard(op.id)
                }) { Text(stringResource(R.string.failed_discard)) }
            },
            containerColor = dialogColor(),
        )
    }
}

@Composable
private fun FailedAction(op: FailedOp, local: Boolean, onRetry: () -> Unit, onDiscard: () -> Unit) =
    Column(Modifier.fillMaxWidth().padding(start = 20.dp, top = 12.dp, end = 20.dp, bottom = 4.dp), Arrangement.spacedBy(2.dp)) {
        val quiet = MaterialTheme.colorScheme.onSurfaceVariant
        val subject = when {
            op.type == OpType.EMPTY_TRASH -> stringResource(R.string.empty_trash_action)
            !op.mailExists -> stringResource(R.string.mail_gone)
            else -> op.subject.ifBlank { stringResource(R.string.no_subject) }
        }
        Text(subject, style = MaterialTheme.typography.titleSmall)
        Line(op.accountName, quiet)
        Line(stringResource(R.string.failed_planned, op.planned()), MaterialTheme.colorScheme.onSurface)
        Line(
            stringResource(
                when (op.reason) {
                    OpReason.REFUSED -> if (local) R.string.failed_refused_local else R.string.failed_refused
                    OpReason.NOT_FOUND -> if (local) R.string.failed_not_found_local else R.string.failed_not_found
                },
            ),
            quiet,
        )
        FlowRow(Modifier.align(Alignment.End)) {
            TextButton(onDiscard) { Text(stringResource(R.string.failed_discard)) }
            if (op.mailExists) TextButton(onRetry) { Text(stringResource(R.string.failed_retry)) }
        }
    }

@Composable
private fun Line(text: String, color: Color) = Text(text, color = color, style = MaterialTheme.typography.bodySmall)

@Composable
private fun FailedOp.planned(): String = when (type) {
    OpType.READ -> stringResource(readWord(read = value == false))
    OpType.STAR -> stringResource(starWord(starred = value == false))
    OpType.DELETE -> stringResource(R.string.delete_forever)
    OpType.EMPTY_TRASH -> stringResource(R.string.empty_trash_action)
    OpType.MOVE -> when (targetRole) {
        FolderRole.ARCHIVE, FolderRole.ALL -> stringResource(R.string.archive)
        FolderRole.TRASH -> stringResource(R.string.plan_trash)
        null -> stringResource(R.string.plan_move)
        else -> stringResource(R.string.plan_folder, targetRole!!.word() ?: targetName.orEmpty())
    }
}

/** What holds once the action is discarded: the mail as the server last showed it. */
@Composable
private fun FailedOp.afterwards(local: Boolean): String {
    if (!mailExists) return stringResource(R.string.after_gone)
    return when (type) {
        OpType.READ -> stringResource(if (serverValue == true) R.string.after_read else R.string.after_unread)
        OpType.STAR -> stringResource(if (serverValue == true) R.string.after_star else R.string.after_no_star)
        OpType.MOVE, OpType.DELETE, OpType.EMPTY_TRASH -> {
            val place = if (sourceRole == FolderRole.INBOX) stringResource(R.string.after_inbox)
            else stringResource(R.string.after_folder, sourceRole?.word() ?: sourceName.orEmpty())
            if (reason == OpReason.NOT_FOUND && !local) stringResource(R.string.after_unsure, place) else place
        }
    }
}
