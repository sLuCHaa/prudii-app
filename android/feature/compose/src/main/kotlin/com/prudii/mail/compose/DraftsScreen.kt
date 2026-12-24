package com.prudii.mail.compose

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.prudii.mail.ui.PrudiiCard
import com.prudii.mail.ui.PrudiiIcons

/** The drafts that lie on this device, for all accounts, newest first. Tapping opens one. */
@Composable
fun DraftsScreen(model: DraftsViewModel, onBack: () -> Unit, onOpen: (draftId: Long) -> Unit, modifier: Modifier = Modifier) {
    val ui by model.ui.collectAsStateWithLifecycle()
    val asking by model.asking.collectAsStateWithLifecycle()
    val notice by model.notice.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    BackHandler(onBack = onBack)
    val sides = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom)
    Surface(modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(sides)) {
            val rows = (ui as? DraftsUi.Rows)?.rows
            BoxTopBar(stringResource(R.string.drafts_title), rows?.let { pluralStringResource(R.plurals.drafts_count, it.size, it.size) }, onBack)
            Box(Modifier.weight(1f).fillMaxWidth(), Alignment.TopCenter) {
                when (ui) {
                    DraftsUi.Loading -> Unit
                    DraftsUi.Empty -> BoxEmpty(stringResource(R.string.drafts_empty), "drafts-empty")
                    is DraftsUi.Rows -> LazyColumn(
                        Modifier.widthIn(max = 720.dp).fillMaxWidth().testTag("drafts-list"),
                        // The shadow of the last card needs the space below it.
                        contentPadding = PaddingValues(start = 12.dp, top = 12.dp, end = 12.dp, bottom = 28.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        items(rows.orEmpty(), { it.id }) { row -> DraftCard(row, onOpen) { model.askDelete(row.id) } }
                    }
                }
                Box(Modifier.align(Alignment.BottomCenter).padding(12.dp)) { NoticeHost(notice, snackbar, model::noticeShown) }
            }
        }
    }
    if (asking != null) {
        AlertDialog(
            onDismissRequest = model::dismissAsk,
            title = { Text(stringResource(R.string.drafts_delete_title)) },
            text = { Text(stringResource(R.string.drafts_delete_text)) },
            confirmButton = { TextButton(model::confirm) { Text(stringResource(R.string.box_delete)) } },
            dismissButton = { TextButton(model::dismissAsk) { Text(stringResource(R.string.box_cancel)) } },
        )
    }
}

@Composable
private fun DraftCard(row: DraftRow, onOpen: (Long) -> Unit, onDelete: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    PrudiiCard(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(4.dp), Alignment.CenterVertically) {
            Column(
                Modifier.weight(1f).clip(MaterialTheme.shapes.large).clickable(role = Role.Button) { onOpen(row.id) }
                    .heightIn(min = 56.dp).padding(start = 14.dp, top = 10.dp, bottom = 10.dp),
                Arrangement.spacedBy(2.dp),
            ) {
                AccountDot(row.color, row.account)
                Text(
                    row.subject.ifBlank { stringResource(R.string.box_no_subject) },
                    fontWeight = FontWeight.SemiBold, maxLines = 3, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall,
                )
                Text(
                    if (row.recipients.isBlank()) stringResource(R.string.drafts_no_recipient) else stringResource(R.string.box_to, row.recipients),
                    color = scheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium,
                )
            }
            IconButton(onDelete) {
                Icon(painterResource(PrudiiIcons.Trash), stringResource(R.string.drafts_delete), tint = scheme.onSurfaceVariant)
            }
        }
    }
}
