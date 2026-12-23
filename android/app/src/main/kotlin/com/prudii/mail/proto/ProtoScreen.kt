package com.prudii.mail.proto

import com.prudii.mail.account.*
import com.prudii.mail.*
import android.Manifest
import android.os.Build
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardColors
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.prudii.mail.R
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.IdleSupport
import com.prudii.mail.data.SyncMode
import com.prudii.mail.mail.net.ConnectionTrouble
import com.prudii.mail.sync.SamsungBattery
import com.prudii.mail.sync.SlowReason
import java.io.IOException
import java.text.DateFormat
import java.util.Date
import java.util.UUID
import kotlinx.coroutines.launch

private val TWO_PANES_FROM = 840.dp
private val PANE_MAX = 640.dp

/** What the user can do on the screen. */
class ProtoActions(
    val saveAccount: suspend (id: String, ServerSettings, password: String) -> SaveResult,
    val deleteAccount: (String) -> Unit,
    val setMode: (String, SyncMode) -> Unit,
    val fetch: (String) -> Unit,
    val setKeepAlive: (Boolean) -> Unit,
    val allowBattery: () -> Unit,
    val openSleepSettings: () -> Unit,
    val sleepSettingsDone: () -> Unit,
    val allowNotifications: () -> Unit,
    val shareLog: () -> Unit,
    val signIn: SignInActions,
    val allowImap: (id: String) -> Unit,
)

@Composable
fun ProtoRoute(sync: AppSync) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val messages = remember { SnackbarHostState() }
    val state by remember(sync) { sync.states }.collectAsState(remember(sync) { sync.currentState() })

    fun tell(@StringRes message: Int) {
        scope.launch { messages.showSnackbar(resources.getString(message)) }
    }

    fun orTell(opened: Boolean) {
        if (!opened) tell(R.string.open_failed)
    }

    val activity = LocalActivity.current
    val actions = ProtoActions(
        saveAccount = sync::save,
        deleteAccount = sync::delete,
        setMode = { id, mode ->
            sync.setMode(id, mode)
            // "Sofort" for Outlook needs the IMAP right; asking costs nothing if it is there.
            if (mode == SyncMode.INSTANT && activity != null) {
                scope.launch { sync.askForImapIfMissing(id, activity) }
            }
        },
        fetch = sync::fetch,
        setKeepAlive = sync::setKeepAlive,
        allowBattery = { orTell(context.askForBattery()) },
        openSleepSettings = { orTell(context.openSleepSettings()) },
        sleepSettingsDone = sync::samsungStepDone,
        allowNotifications = notificationRequest(sync::refresh) {
            orTell(context.openNotificationSettings())
        },
        signIn = SignInActions(
            googleAvailable = sync::googleAvailable,
            googleChooser = sync::googleChooser,
            googleAuthorize = sync::googleAuthorize,
            googleGrant = sync::googleGrant,
            microsoftSignIn = { hint ->
                sync.microsoftSignIn(checkNotNull(activity) { "no activity" }, hint)
            },
            save = sync::saveSignIn,
        ),
        allowImap = { id -> activity?.let { scope.launch { sync.askForImap(id, it) } } },
        shareLog = {
            scope.launch {
                try {
                    orTell(context.shareCsv(sync.exportLog()))
                } catch (_: IOException) {
                    tell(R.string.log_failed)
                }
            }
        },
    )
    ProtoScreen(state, actions, messages)
}

/** Android only shows its dialog a few times; after that, [openSettings] is the only way. */
@Composable
private fun notificationRequest(onAnswer: () -> Unit, openSettings: () -> Unit): () -> Unit {
    val activity = LocalActivity.current
    fun mayExplain() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
        activity?.shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS) == true

    var couldExplain by rememberSaveable { mutableStateOf(false) }
    val request = rememberLauncherForActivityResult(RequestPermission()) { granted ->
        if (!granted && !couldExplain && !mayExplain()) openSettings()
        onAnswer()
    }
    return {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            couldExplain = mayExplain()
            request.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
}

@Composable
fun ProtoScreen(state: AppState, actions: ProtoActions, messages: SnackbarHostState) {
    // Kept above the layout, so that a rotation between one and two panes does not lose it.
    var form by rememberSaveable(stateSaver = AccountForm.Saver) { mutableStateOf(null) }
    var deleting by rememberSaveable { mutableStateOf<String?>(null) }

    val accounts: @Composable (Modifier) -> Unit = { modifier ->
        AccountsPane(
            state, actions, modifier,
            onAdd = { form = AccountForm(UUID.randomUUID().toString()) },
            onEdit = { form = AccountForm(it) },
            onDelete = { deleting = it.id },
        )
    }
    val formPane: @Composable (AccountForm, Modifier) -> Unit = { open, modifier ->
        // Another account must not take over the progress and the result of this one.
        key(open.id) {
            AccountFormPane(
                form = open,
                saved = state.accounts.find { it.account.id == open.id }?.account,
                onChange = { form = it },
                onSave = { server, password -> actions.saveAccount(open.id, server, password) },
                signIn = actions.signIn,
                // A late answer must not close the form of another account.
                onClose = { if (form?.id == open.id) form = null },
                modifier = modifier,
            )
        }
    }

    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing, // with the keyboard
        snackbarHost = { SnackbarHost(messages) },
    ) { insets ->
        BoxWithConstraints(
            Modifier.fillMaxSize().padding(insets).consumeWindowInsets(insets),
            contentAlignment = Alignment.TopCenter,
        ) {
            val open = form
            if (maxWidth >= TWO_PANES_FROM) {
                Row(Modifier.fillMaxSize()) {
                    Pane(Modifier.weight(1f)) { accounts(Modifier) }
                    Pane(Modifier.weight(1f)) {
                        if (open == null) SetupPane(state, actions) else formPane(open, Modifier)
                    }
                }
            } else {
                Pane(Modifier.widthIn(max = PANE_MAX)) {
                    if (open == null) {
                        accounts(Modifier)
                        SetupPane(state, actions)
                    } else {
                        formPane(open, Modifier)
                    }
                }
            }
        }
    }

    state.accounts.find { it.account.id == deleting }?.let { account ->
        DeleteDialog(
            name = account.account.server.user,
            onDelete = {
                actions.deleteAccount(account.account.id)
                if (form?.id == account.account.id) form = null
                deleting = null
            },
            onCancel = { deleting = null },
        )
    }
}

@Composable
private fun Pane(modifier: Modifier, content: @Composable ColumnScope.() -> Unit) = Column(
    modifier.fillMaxHeight().verticalScroll(rememberScrollState()).padding(16.dp),
    verticalArrangement = Arrangement.spacedBy(16.dp),
    content = content,
)

@Composable
private fun AccountsPane(
    state: AppState,
    actions: ProtoActions,
    modifier: Modifier,
    onAdd: () -> Unit,
    onEdit: (MailAccount) -> Unit,
    onDelete: (MailAccount) -> Unit,
) = Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
    Text(
        stringResource(R.string.screen_title),
        Modifier.semantics { heading() },
        style = MaterialTheme.typography.headlineSmall,
    )
    Heading(stringResource(R.string.accounts_title))
    if (state.accounts.isEmpty()) Hint(stringResource(R.string.accounts_empty))
    for (account in state.accounts) {
        AccountCard(account, actions, { onEdit(account.account) }, { onDelete(account.account) })
    }
    OutlinedButton(onAdd) { Text(stringResource(R.string.account_add)) }
}

@Composable
private fun AccountCard(
    state: AccountState,
    actions: ProtoActions,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) = Section {
    val account = state.account
    val name = account.server.user
    Column {
        Text(name, style = MaterialTheme.typography.titleMedium)
        Hint(stringResource(R.string.account_server, account.server.kind.name, account.server.host))
    }
    Column {
        Text(stringResource(R.string.account_mode))
        ModeChips(account, name) { actions.setMode(account.id, it) }
        if (account.server.kind == AccountKind.POP3) Hint(stringResource(R.string.pop3_no_instant))
    }
    if (state.slower == SlowReason.NEEDS_BATTERY_ACCESS) {
        val instant = account.mode == SyncMode.INSTANT
        Text(
            stringResource(if (instant) R.string.slower_battery_instant else R.string.slower_battery_5),
        )
        Button(actions.allowBattery) { Text(stringResource(R.string.battery_allow)) }
    }
    val outlookNoBell = account.server.kind == AccountKind.OUTLOOK &&
        account.mode == SyncMode.INSTANT && account.idle == IdleSupport.NO
    if (outlookNoBell) {
        Text(stringResource(R.string.slower_outlook_imap))
        Button({ actions.allowImap(account.id) }) { Text(stringResource(R.string.imap_allow)) }
    } else if (state.slower == SlowReason.NO_IDLE) {
        Text(stringResource(R.string.slower_no_idle))
    }
    FetchStatus(state)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (state.needsLogin && account.server.kind.signsIn()) {
            Button(onEdit) { Text(stringResource(R.string.login_again)) }
        }
        val fetchLabel = stringResource(R.string.fetch_now_label, name)
        val editLabel = stringResource(R.string.edit_label, name)
        val deleteLabel = stringResource(R.string.delete_label, name)
        Button(
            { actions.fetch(account.id) },
            Modifier.semantics { contentDescription = fetchLabel },
            enabled = !state.fetching,
        ) { Text(stringResource(R.string.fetch_now)) }
        TextButton(onEdit, Modifier.semantics { contentDescription = editLabel }) {
            Text(stringResource(R.string.edit))
        }
        TextButton(onDelete, Modifier.semantics { contentDescription = deleteLabel }) {
            Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error)
        }
    }
}

@Composable
private fun ModeChips(account: MailAccount, name: String, onSelect: (SyncMode) -> Unit) =
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (mode in SyncMode.entries) {
            val text = modeName(mode)
            val label = stringResource(R.string.mode_label, text, name)
            FilterChip(
                selected = mode == account.mode,
                onClick = { onSelect(mode) },
                label = { Text(text) },
                modifier = Modifier.semantics { contentDescription = label },
                enabled = mode != SyncMode.INSTANT || account.server.kind != AccountKind.POP3,
            )
        }
    }

@Composable
private fun modeName(mode: SyncMode) = when (mode) {
    SyncMode.INSTANT -> stringResource(R.string.mode_instant)
    SyncMode.EVERY_5 -> stringResource(R.string.mode_minutes, 5)
    SyncMode.EVERY_15 -> stringResource(R.string.mode_minutes, 15)
    SyncMode.EVERY_30 -> stringResource(R.string.mode_minutes, 30)
    SyncMode.EVERY_60 -> stringResource(R.string.mode_minutes, 60)
    SyncMode.MANUAL -> stringResource(R.string.mode_manual)
}

@Composable
private fun FetchStatus(state: AccountState) = Column {
    val lastRunAt = state.account.lastRunAt
    if (lastRunAt != null) {
        val format = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM)
        Hint(stringResource(R.string.last_run, format.format(Date(lastRunAt))))
    } else if (state.outcome == null) {
        // With an outcome, only a new mode has cleared the time.
        Hint(stringResource(R.string.last_run_never))
    }
    val outcome = state.outcome
    val status = when {
        state.fetching -> stringResource(R.string.fetching)
        // After a restart of the app, when the reason is not known any more.
        state.needsLogin && (outcome == null || state.account.server.kind.signsIn()) ->
            stringResource(R.string.login_needed)
        state.needsLogin && outcome != FetchOutcome.PasswordMissing -> stringResource(R.string.outcome_login)
        outcome != null -> outcomeText(outcome)
        else -> return@Column
    }
    val bad = !state.fetching && outcome !is FetchOutcome.Ok
    Text(
        status,
        Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        color = if (bad) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
    )
}

@Composable
private fun outcomeText(outcome: FetchOutcome) = when (outcome) {
    is FetchOutcome.Ok -> when (outcome.newMails) {
        0 -> stringResource(R.string.outcome_ok_none)
        else -> pluralStringResource(R.plurals.outcome_ok, outcome.newMails, outcome.newMails)
    }
    FetchOutcome.LoginRejected -> stringResource(R.string.outcome_login)
    FetchOutcome.PasswordMissing -> stringResource(R.string.outcome_password)
    FetchOutcome.PasswordUnavailable -> stringResource(R.string.outcome_password_unavailable)
    FetchOutcome.Waiting -> stringResource(R.string.outcome_waiting)
    FetchOutcome.TimedOut -> stringResource(R.string.outcome_timeout)
    is FetchOutcome.Failed -> stringResource(
        when (outcome.trouble) {
            ConnectionTrouble.NO_ENCRYPTION -> R.string.outcome_no_encryption
            ConnectionTrouble.INSECURE -> R.string.outcome_insecure
            ConnectionTrouble.HOST_NOT_FOUND, ConnectionTrouble.UNREACHABLE -> R.string.outcome_unreachable
            ConnectionTrouble.SERVER -> R.string.outcome_server
        },
    )
}

@Composable
private fun SetupPane(state: AppState, actions: ProtoActions) =
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Heading(stringResource(R.string.setup_title))
        Hint(stringResource(R.string.setup_each_device))
        if (state.paused || state.samsungStep) SleepCard(state.paused, actions)
        if (!state.notificationsAllowed) {
            Section {
                Text(stringResource(R.string.notifications_text))
                Button(actions.allowNotifications) { Text(stringResource(R.string.notifications_allow)) }
            }
        }
        Section {
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .toggleable(state.keepAlive, role = Role.Switch, onValueChange = actions.setKeepAlive),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.keep_alive))
                    Hint(stringResource(R.string.keep_alive_text))
                }
                Switch(state.keepAlive, onCheckedChange = null)
            }
        }
        Section {
            Text(stringResource(R.string.log_text))
            OutlinedButton(actions.shareLog) { Text(stringResource(R.string.log_share)) }
        }
    }

/** Prudii cannot read the list, so this only asks and claims nothing. */
@Composable
private fun SleepCard(paused: Boolean, actions: ProtoActions) {
    val samsung = remember { SamsungBattery.isSamsung() }
    Section(
        CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.tertiaryContainer,
            contentColor = MaterialTheme.colorScheme.onSurface,
        ),
    ) {
        if (paused) {
            Text(
                stringResource(R.string.paused_title),
                color = MaterialTheme.colorScheme.onTertiaryContainer,
                style = MaterialTheme.typography.titleMedium,
            )
            Text(stringResource(R.string.paused_text))
        }
        if (samsung) {
            Text(stringResource(R.string.samsung_step))
            Text(stringResource(R.string.samsung_path))
        }
        Button(actions.openSleepSettings) {
            Text(stringResource(if (samsung) R.string.samsung_open else R.string.app_info_open))
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Text(stringResource(R.string.samsung_question))
            TextButton(actions.sleepSettingsDone) { Text(stringResource(R.string.samsung_done)) }
        }
    }
}

@Composable
private fun DeleteDialog(name: String, onDelete: () -> Unit, onCancel: () -> Unit) = AlertDialog(
    onDismissRequest = onCancel,
    title = { Text(stringResource(R.string.delete_title)) },
    text = { Text(stringResource(R.string.delete_text, name)) },
    confirmButton = { TextButton(onDelete) { Text(stringResource(R.string.delete)) } },
    dismissButton = { TextButton(onCancel) { Text(stringResource(R.string.cancel)) } },
)

@Composable
private fun Section(
    colors: CardColors = CardDefaults.cardColors(),
    content: @Composable ColumnScope.() -> Unit,
) = Card(Modifier.fillMaxWidth(), colors = colors) {
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
}

@Composable
internal fun Heading(text: String) =
    Text(text, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)

@Composable
internal fun Hint(text: String) = Text(
    text,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
    style = MaterialTheme.typography.bodyMedium,
)

private fun AccountKind.signsIn() = this == AccountKind.GMAIL || this == AccountKind.OUTLOOK
