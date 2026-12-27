package com.prudii.mail.settings

import android.text.format.Formatter
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.prudii.mail.ui.AccountCircle
import com.prudii.mail.ui.PrudiiIcons
import com.prudii.mail.ui.RowCard
import com.prudii.mail.ui.RowCardScope
import com.prudii.mail.ui.SectionLabel
import com.prudii.mail.ui.SettingsPane

/** What is open beside the overview. */
sealed interface HomeChoice {
    /** A key of [SettingsPages], also of a page below one that has a row. */
    data class Page(val page: String) : HomeChoice
    data class Account(val id: String) : HomeChoice
}

/** The key of the row that stands for [page]; null: none does. */
internal fun rowOf(page: String?): String? = when (val key = SettingsPages.canonical(page)) {
    SettingsPages.IMPORT, SettingsPages.EXPORT -> SettingsPages.STORAGE
    SettingsPages.LICENSE, SettingsPages.LICENSES -> SettingsPages.ABOUT
    else -> key
}

/** Where the overview leads. */
class HomeActions(
    val onOpen: (page: String) -> Unit,
    val onOpenAccount: (accountId: String) -> Unit,
    val onSignIn: (accountId: String) -> Unit,
    val onAdd: () -> Unit,
    val onBack: () -> Unit,
) {
    fun withBack(onBack: () -> Unit) = HomeActions(onOpen, onOpenAccount, onSignIn, onAdd, onBack)
}

/** The overview of the settings. [selected]: it stands beside the page, which is this one. Null: it has the screen alone. */
@Composable
fun SettingsHomeRoute(model: SettingsViewModel, actions: HomeActions, modifier: Modifier = Modifier, beside: Boolean = false, selected: HomeChoice? = null) {
    val state by model.state.collectAsStateWithLifecycle()
    val sync by model.sync.collectAsStateWithLifecycle()
    val prefs by model.preferences.collectAsStateWithLifecycle()
    val storage by model.storage.collectAsStateWithLifecycle()
    var updateAvailable = false
    val update = model.updater?.let { host ->
        val now by host.state.collectAsStateWithLifecycle()
        updateAvailable = now is UpdateUi.Available
        updateSummary(LocalResources.current, host.versionName, now)
    }
    val sidebar by model.sidebar.collectAsStateWithLifecycle()
    LaunchedEffect(model) { model.measureStorage() }
    val known = state
    if (known == null) Box(modifier.fillMaxSize().background(MaterialTheme.colorScheme.background))
    else SettingsHome(known, sync.orEmpty(), prefs, storage, update, actions, modifier, beside, selected, sidebar?.changed == true, updateAvailable)
}

/** [update] is what the row "Updates" says; null leaves it out. */
@Composable
internal fun SettingsHome(
    state: SettingsState,
    sync: List<SyncAccount>,
    prefs: Preferences,
    storage: StorageUse?,
    update: String?,
    actions: HomeActions,
    modifier: Modifier = Modifier,
    beside: Boolean = false,
    selected: HomeChoice? = null,
    sidebarChanged: Boolean = false,
    /** The row "Updates" says that a version waits, in the accent colour. */
    updateAvailable: Boolean = false,
) {
    val texts = LocalResources.current
    val context = LocalContext.current
    val row = (selected as? HomeChoice.Page)?.let { rowOf(it.page) }
    SettingsPane(stringResource(R.string.settings_title), actions.onBack, stringResource(R.string.settings_back), modifier) {
        SectionLabel(stringResource(R.string.import_accounts), first = true)
        Accounts(state.accounts, sync, actions, beside, (selected as? HomeChoice.Account)?.id)
        SectionLabel(stringResource(R.string.home_mail))
        RowCard {
            page(SettingsPages.INBOX, row, R.string.inbox_title, inboxSummary(texts, prefs), PrudiiIcons.Inbox, actions.onOpen)
            page(SettingsPages.READING, row, R.string.page_reading, readingSummary(texts, prefs, state.accounts), PrudiiIcons.Reading, actions.onOpen)
            page(SettingsPages.WRITING, row, R.string.page_writing, writingSummary(texts, prefs), PrudiiIcons.Writing, actions.onOpen)
        }
        SectionLabel(stringResource(R.string.home_app))
        RowCard {
            page(SettingsPages.APPEARANCE, row, R.string.display_title, lookSummary(texts, prefs), PrudiiIcons.Look, actions.onOpen)
            page(SettingsPages.SIDEBAR, row, R.string.sidebar_title, sidebarSummary(texts, sidebarChanged), PrudiiIcons.Sidebar, actions.onOpen)
            page(
                SettingsPages.NOTIFICATIONS, row, R.string.page_notifications, notificationsSummary(texts, state, prefs),
                PrudiiIcons.Notifications, actions.onOpen, alarm = !state.notificationsAllowed,
            )
            page(
                SettingsPages.STORAGE, row, R.string.page_storage,
                remember(storage, texts, context) { storageSummary(texts, storage) { Formatter.formatShortFileSize(context, it) } }, PrudiiIcons.Storage, actions.onOpen,
            )
            if (update != null) page(SettingsPages.UPDATES, row, R.string.update_title, update, PrudiiIcons.Refresh, actions.onOpen, accent = updateAvailable)
            page(SettingsPages.ABOUT, row, R.string.about_title, aboutSummary(), PrudiiIcons.Info, actions.onOpen)
        }
    }
}

@Composable
private fun RowCardScope.page(
    key: String, selected: String?, title: Int, text: String?, icon: Int, onOpen: (String) -> Unit, alarm: Boolean = false, accent: Boolean = false,
) = row(
    stringResource(title), text, icon,
    textColor = if (alarm) MaterialTheme.colorScheme.error else if (accent) MaterialTheme.colorScheme.primary else null, selected = key == selected,
) { onOpen(key) }

/** From this font size on, a name does not fit below a circle: the accounts are rows. */
private const val LARGE_FONT = 1.3f

/** A name that needs it makes its tile wider, up to here. */
private val TileMax = 84.dp

/** The accounts and "Add"; below them a row for each account that needs the user. */
@Composable
private fun Accounts(accounts: List<SettingsAccount>, sync: List<SyncAccount>, actions: HomeActions, beside: Boolean, selected: String?) {
    val status = sync.associate { it.id to it.status }
    fun problem(id: String) = status[id] == SyncStatus.NEEDS_LOGIN || status[id] == SyncStatus.FAILING
    val rows = LocalDensity.current.fontScale >= LARGE_FONT
    RowCard {
        if (rows) {
            for (account in accounts) row(
                account.title, leading = { AccountCircle(account.title, account.color, 40.dp, problem(account.id)) },
                selected = account.id == selected,
            ) { actions.onOpenAccount(account.id) }
            row(stringResource(R.string.home_add), leading = { AddCircle(40.dp) }, trailing = {}, onClick = actions.onAdd)
        } else {
            val edge = if (beside) 3.dp else 8.dp
            Row(
                Modifier.horizontalScroll(rememberScrollState()).padding(start = edge, end = edge, top = 14.dp, bottom = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(if (beside) 0.dp else 2.dp),
            ) {
                val circle = if (beside) 44.dp else 48.dp
                val width = if (beside) 60.dp else 76.dp
                for (account in accounts) Tile(account.title, Modifier.widthIn(width, TileMax), account.id == selected, { actions.onOpenAccount(account.id) }) {
                    AccountCircle(account.title, account.color, circle, problem(account.id), account.id == selected)
                }
                Tile(stringResource(R.string.home_add), Modifier.widthIn(min = width), false, actions.onAdd) { AddCircle(circle) }
            }
        }
        for (account in accounts) {
            if (status[account.id] == SyncStatus.NEEDS_LOGIN) Problem(account.title, stringResource(R.string.sync_needs_login), stringResource(R.string.home_sign_in)) { actions.onSignIn(account.id) }
            else if (status[account.id] == SyncStatus.FAILING) Problem(account.title, stringResource(R.string.sync_failing), null) { actions.onOpenAccount(account.id) }
        }
    }
}

/** What is wrong with an account, and what a tap does about it; without [action] it only opens the account. */
@Composable
private fun RowCardScope.Problem(name: String, text: String, action: String?, onClick: () -> Unit) = row(
    name, text, textColor = MaterialTheme.colorScheme.error,
    trailing = if (action == null) null else ({
        Text(action, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
    }),
    onClick = onClick,
)

@Composable
private fun Tile(name: String, modifier: Modifier, selected: Boolean, onClick: () -> Unit, circle: @Composable () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Column(
        modifier.clip(MaterialTheme.shapes.medium)
            .clickable(role = Role.Button, onClick = onClick)
            .then(if (selected) Modifier.semantics { this.selected = true } else Modifier)
            // Room for the ring around the circle.
            .padding(horizontal = 2.dp, vertical = 5.dp),
        verticalArrangement = Arrangement.spacedBy(7.dp), horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        circle()
        Text(
            name, color = if (selected) scheme.onSurface else scheme.onSurfaceVariant, textAlign = TextAlign.Center,
            style = MaterialTheme.typography.labelMedium.copy(fontSize = 12.5.sp, lineHeight = 16.sp),
            fontWeight = if (selected) FontWeight.Bold else null,
            // Two lines only where there is a space to break at: a long word or an address is cut at the end instead.
            maxLines = if (name.trim().any(Char::isWhitespace)) 2 else 1, overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun AddCircle(size: Dp) {
    val ink = MaterialTheme.colorScheme.onSurface
    Box(Modifier.size(size).background(ink.copy(alpha = .07f), CircleShape), Alignment.Center) {
        Icon(painterResource(PrudiiIcons.Add), null, Modifier.size(size / 2), tint = ink)
    }
}
