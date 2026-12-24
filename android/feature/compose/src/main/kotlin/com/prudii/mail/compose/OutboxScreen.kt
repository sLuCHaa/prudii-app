package com.prudii.mail.compose

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Snackbar
import kotlinx.coroutines.launch
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.activity.compose.BackHandler
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.prudii.mail.data.db.OutboxReason
import com.prudii.mail.data.db.OutboxState
import com.prudii.mail.ui.PrudiiCard
import com.prudii.mail.ui.PrudiiIcons
import java.text.DateFormat
import java.util.Date

/** The widest the list gets; on a big screen it stays readable. */
private val PAGE_WIDTH = 720.dp

/** Back, title and the number below it. */
@Composable
internal fun BoxTopBar(title: String, count: String?, onBack: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 6.dp), Arrangement.spacedBy(4.dp), Alignment.CenterVertically) {
        IconButton(onBack) {
            Icon(painterResource(PrudiiIcons.Back), stringResource(R.string.box_back), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
            Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
            if (count != null) Text(count, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        }
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
}

/** The quiet page of an empty list. */
@Composable
internal fun BoxEmpty(text: String, tag: String) {
    Box(Modifier.fillMaxSize().padding(32.dp), Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(painterResource(PrudiiIcons.AllDone), null, Modifier.size(40.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(text, Modifier.testTag(tag), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge)
        }
    }
}

@Composable
internal fun AccountDot(color: Int, account: String, modifier: Modifier = Modifier) {
    Row(modifier, Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
        Box(Modifier.size(10.dp).background(Color(color), CircleShape))
        Text(
            account, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.labelMedium,
        )
    }
}

@Composable
internal fun NoticeHost(notice: OutboxNotice?, hostState: SnackbarHostState, shown: () -> Unit) {
    val text = when (notice) {
        OutboxNotice.BUSY -> stringResource(R.string.box_busy)
        OutboxNotice.FAILED -> stringResource(R.string.box_failed_change)
        null -> null
    }
    val scope = rememberCoroutineScope()
    LaunchedEffect(notice) {
        if (text != null) {
            shown()
            scope.launch { hostState.showSnackbar(text) }
        }
    }
    SnackbarHost(hostState) { Snackbar(it) }
}

/** The mails that wait to go out or need the user, for all accounts. [onEdit] gets the draft that is open again. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun OutboxScreen(
    model: OutboxViewModel,
    onBack: () -> Unit,
    onEdit: (draftId: Long) -> Unit,
    onOpenAccount: (accountId: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val ui by model.ui.collectAsStateWithLifecycle()
    val asking by model.asking.collectAsStateWithLifecycle()
    val notice by model.notice.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(model) { model.opened.collect(onEdit) }
    BackHandler(onBack = onBack)
    val sides = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom)
    Surface(modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(sides)) {
            val rows = (ui as? OutboxUi.Rows)?.rows
            BoxTopBar(stringResource(R.string.outbox_title), rows?.let { pluralStringResource(R.plurals.outbox_count, it.size, it.size) }, onBack)
            Box(Modifier.weight(1f).fillMaxWidth(), Alignment.TopCenter) {
                when (ui) {
                    OutboxUi.Loading -> Unit
                    OutboxUi.Empty -> BoxEmpty(stringResource(R.string.outbox_empty), "outbox-empty")
                    is OutboxUi.Rows -> LazyColumn(
                        Modifier.widthIn(max = PAGE_WIDTH).fillMaxWidth().testTag("outbox-list"),
                        // The shadow of the last card needs the space below it.
                        contentPadding = PaddingValues(start = 12.dp, top = 12.dp, end = 12.dp, bottom = 28.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        items(rows.orEmpty(), { it.id }) { row -> MailCard(row, model, onOpenAccount) }
                    }
                }
                Box(Modifier.align(Alignment.BottomCenter).padding(12.dp)) { NoticeHost(notice, snackbar, model::noticeShown) }
            }
        }
    }
    when (asking?.kind) {
        AskKind.DELETE -> AlertDialog(
            onDismissRequest = model::dismissAsk,
            title = { Text(stringResource(R.string.box_delete_title)) },
            text = { Text(stringResource(R.string.box_delete_text)) },
            confirmButton = { TextButton(model::confirm) { Text(stringResource(R.string.box_delete)) } },
            dismissButton = { TextButton(model::dismissAsk) { Text(stringResource(R.string.box_cancel)) } },
        )
        AskKind.RESEND_UNCERTAIN -> AlertDialog(
            onDismissRequest = model::dismissAsk,
            title = { Text(stringResource(R.string.box_resend_title)) },
            text = { Text(stringResource(R.string.box_resend_warning)) },
            confirmButton = { TextButton(model::confirm) { Text(stringResource(R.string.box_resend)) } },
            dismissButton = { TextButton(model::dismissAsk) { Text(stringResource(R.string.box_cancel)) } },
        )
        null -> Unit
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MailCard(row: OutboxRow, model: OutboxViewModel, onOpenAccount: (String) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val problem = row.state == OutboxState.FAILED
    val doubt = row.state == OutboxState.UNCERTAIN && row.asks
    PrudiiCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
            Row(Modifier.semantics(mergeDescendants = true) {}, Arrangement.spacedBy(12.dp), Alignment.Top) {
                Icon(
                    painterResource(if (problem || doubt) PrudiiIcons.Warning else if (row.state == OutboxState.SENDING) PrudiiIcons.Refresh else PrudiiIcons.Sent),
                    null, Modifier.padding(top = 2.dp),
                    tint = if (problem) scheme.error else if (doubt) scheme.tertiary else scheme.onSurfaceVariant,
                )
                Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) {
                    AccountDot(row.color, row.account)
                    Text(
                        row.subject.ifBlank { stringResource(R.string.box_no_subject) },
                        fontWeight = FontWeight.SemiBold, maxLines = 3, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall,
                    )
                    Text(
                        stringResource(R.string.box_to, row.recipients), color = scheme.onSurfaceVariant, maxLines = 2,
                        overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        row.statusText(), color = if (problem) scheme.error else if (doubt) scheme.tertiary else scheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            val actions = row.actions()
            if (actions.isNotEmpty()) {
                FlowRow(Modifier.fillMaxWidth(), Arrangement.End) {
                    for (action in actions) {
                        TextButton(
                            {
                                when (action) {
                                    OutboxAction.EDIT -> model.edit(row.id)
                                    OutboxAction.DELETE -> model.askDelete(row.id)
                                    OutboxAction.ARRIVED -> model.arrived(row.id)
                                    OutboxAction.RESEND -> model.askResend(row)
                                    OutboxAction.OPEN_ACCOUNT -> onOpenAccount(row.accountId)
                                    OutboxAction.REFILE -> model.refile(row.id)
                                    OutboxAction.HIDE -> model.hide(row.id)
                                }
                            },
                            Modifier.heightIn(min = 48.dp),
                        ) { Text(action.label()) }
                    }
                }
            }
        }
    }
}

@Composable
private fun OutboxAction.label() = stringResource(
    when (this) {
        OutboxAction.EDIT -> R.string.box_edit
        OutboxAction.DELETE -> R.string.box_delete
        OutboxAction.ARRIVED -> R.string.box_arrived
        OutboxAction.RESEND -> R.string.box_resend
        OutboxAction.OPEN_ACCOUNT -> R.string.box_open_account
        OutboxAction.REFILE -> R.string.box_refile
        OutboxAction.HIDE -> R.string.box_hide
    },
)

@Composable
private fun OutboxRow.statusText(): String = when (state) {
    OutboxState.QUEUED ->
        // A time that has passed is not announced: the mail is due and only waits for the next run.
        if (attempts > 0 && notBefore > System.currentTimeMillis()) stringResource(R.string.box_next_try, DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(notBefore)))
        else stringResource(R.string.box_waiting)
    OutboxState.SENDING -> stringResource(R.string.box_sending)
    OutboxState.UNCERTAIN -> if (asks) stringResource(R.string.box_unclear) else stringResource(R.string.box_checking)
    OutboxState.FAILED -> stringResource(R.string.box_failed, stringResource(reason.sentence()))
    OutboxState.SENT -> stringResource(R.string.box_copy_missing)
}

private fun OutboxReason?.sentence(): Int = when (this) {
    OutboxReason.LOGIN -> R.string.box_reason_login
    OutboxReason.NO_SERVER -> R.string.box_reason_no_server
    OutboxReason.RECIPIENT -> R.string.box_reason_recipient
    OutboxReason.TOO_LARGE -> R.string.box_reason_too_large
    OutboxReason.REJECTED, null -> R.string.box_reason_rejected
    OutboxReason.TOO_SLOW -> R.string.box_reason_too_slow
    OutboxReason.NO_ANSWER -> R.string.box_reason_no_answer
    OutboxReason.COPY -> R.string.box_reason_copy
}
