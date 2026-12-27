package com.prudii.mail

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.prudii.mail.accounts.AccountsRoute
import com.prudii.mail.accounts.AccountEntry
import com.prudii.mail.accounts.AccountsViewModel
import com.prudii.mail.accounts.DeviceCards
import com.prudii.mail.accounts.SetupRoute
import com.prudii.mail.settings.HomeActions
import com.prudii.mail.settings.SettingsHomeRoute
import com.prudii.mail.settings.SettingsPages
import com.prudii.mail.settings.SettingsRoute
import com.prudii.mail.settings.SettingsViewModel
import com.prudii.mail.accounts.SetupViewModel
import com.prudii.mail.inbox.InboxViewModel
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import com.prudii.mail.data.MailScope
import com.prudii.mail.data.db.FolderRole
import com.prudii.mail.compose.ComposeClosed
import com.prudii.mail.compose.ComposeScreen
import com.prudii.mail.compose.ComposeViewModel
import com.prudii.mail.reader.ReaderActions
import com.prudii.mail.reader.ReaderScreen
import com.prudii.mail.reader.ReaderUi
import com.prudii.mail.reader.ReaderViewModel
import kotlinx.coroutines.flow.first
import com.prudii.mail.inbox.MailLayout
import com.prudii.mail.inbox.MessageBar
import com.prudii.mail.inbox.MovingBar
import com.prudii.mail.ui.PrudiiIcons
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.platform.LocalConfiguration
import com.prudii.mail.compose.ComposeUi
import com.prudii.mail.data.db.DraftKind
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.stringResource
import com.prudii.mail.inbox.SearchViewModel
import com.prudii.mail.proto.diagnosticsFooter
import com.prudii.mail.ui.DarkMode
import com.prudii.mail.ui.Appearance
import com.prudii.mail.ui.PrudiiTheme
import com.prudii.mail.ui.WIDE_DP
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Extra of the intent of the "login needed" notification. Holds the account id only. */
const val EXTRA_OPEN_ACCOUNT = "openAccount"

internal fun openAccountIntent(context: Context, accountId: String): PendingIntent {
    val intent = Intent(context, MainActivity::class.java)
        .putExtra(EXTRA_OPEN_ACCOUNT, accountId)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
    return PendingIntent.getActivity(
        context, accountId.hashCode(), intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
}

/** Extra of the intent of a mail notification: the id of the mail to open (Long). */
const val EXTRA_OPEN_MAIL = "openMail"

/** Extra of the intent of the summary: the inbox of this account opens. */
const val EXTRA_OPEN_INBOX_OF = "openInboxOf"

internal fun openMailIntent(context: Context, mailId: Long): PendingIntent {
    val intent = Intent(context, MainActivity::class.java)
        .setData(android.net.Uri.parse("prudii://mail/$mailId"))
        .putExtra(EXTRA_OPEN_MAIL, mailId)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
    return PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
}

internal fun openInboxIntent(context: Context, accountId: String): PendingIntent {
    val intent = Intent(context, MainActivity::class.java)
        .setData(android.net.Uri.parse("prudii://inbox/$accountId"))
        .putExtra(EXTRA_OPEN_INBOX_OF, accountId)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
    return PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
}

/**
 * Extra of the intent of the "unsent mails" notification: the id of the account whose outbox is meant. The outbox screen
 * (Task 17) reads it; until then the activity only removes it and shows the mail list.
 */
const val EXTRA_OPEN_OUTBOX = "openOutbox"

/** The note about a new version asks for the page "Updates"; the update module puts the same word into its intent. */
const val EXTRA_OPEN_UPDATES = "openUpdates"

internal fun openOutboxIntent(context: Context, accountId: String): PendingIntent {
    val intent = Intent(context, MainActivity::class.java)
        .setData(android.net.Uri.parse("prudii://outbox/$accountId"))
        .putExtra(EXTRA_OPEN_OUTBOX, accountId)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
    return PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
}

/** For what changes without telling, such as the battery exemption in split screen. */
private const val REFRESH_MILLIS = 5_000L
private const val NO_MAIL = -1L

class MainActivity : ComponentActivity() {
    private val sync get() = (application as PrudiiApp).sync
    private val screens by viewModels<MainViewModel> {
        viewModelFactory {
            initializer { MainViewModel(createSavedStateHandle(), sync.currentState().accounts.isEmpty()) }
        }
    }
    private val setupFactory by lazy {
        viewModelFactory {
            initializer {
                SetupViewModel(AccountsBridge(sync, onlineStates(applicationContext)), createSavedStateHandle())
            }
        }
    }
    private fun accountsModel(screen: Screen.Accounts, key: String): AccountsViewModel {
        val factory = viewModelFactory {
            initializer {
                AccountsViewModel(AccountsBridge(sync, onlineStates(applicationContext)), createSavedStateHandle(), screen.id, screen.entry)
            }
        }
        return ViewModelProvider(this, factory)[key, AccountsViewModel::class.java]
    }
    private val deviceHost by lazy { AccountsBridge(sync, onlineStates(applicationContext)) }
    private val deviceSettings by lazy { AppDeviceSettings(this) }
    private val diagnostics by lazy { diagnosticsFooter { shareLog() } }
    private fun settingsModel() = ViewModelProvider(this, settingsFactory)["settings", SettingsViewModel::class.java]
    private val boxFactory by lazy {
        viewModelFactory {
            initializer { com.prudii.mail.compose.OutboxViewModel(sync.boxes) }
            initializer { com.prudii.mail.compose.DraftsViewModel(sync.boxes) }
        }
    }
    private val settingsFactory by lazy {
        viewModelFactory { initializer { SettingsViewModel(SettingsBridge(applicationContext, sync, screens::signInAgain)) } }
    }
    private val search by viewModels<SearchViewModel> {
        viewModelFactory { initializer { SearchViewModel(sync.mail.repository, SearchBridge(sync.settings), createSavedStateHandle()) } }
    }
    private val inbox by viewModels<InboxViewModel> {
        viewModelFactory {
            initializer {
                // Not on the main thread: every state reads the settings and asks the system.
                val scope = CoroutineScope(Dispatchers.Default)
                val bridge = InboxBridge(sync, onlineStates(applicationContext), scope, screens, updateOffers(applicationContext)) { laterUpdate(applicationContext) }
                InboxViewModel(sync.mail.repository, sync.mail.actions, bridge, createSavedStateHandle())
                    .apply { addCloseable { scope.cancel() } }
            }
        }
    }

    /** Set by a start without a saved state, used up by the first [onStart]: then the lock of "return" does not hold. */
    private var coldStart = false

    override fun onCreate(savedInstanceState: Bundle?) {
        coldStart = savedInstanceState == null
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent {
            // A change in the settings reaches the theme at once; the open mail and the screen stay as they are.
            val settings = sync.settings
            val changes by settings.changes.collectAsState()
            val darkMode = remember(changes) { settings.darkMode }
            val accent = remember(changes) { settings.accent }
            val appearance = remember(changes) { Appearance(settings.density, settings.clock, settings.mailTextSize) }
            PrudiiTheme(darkMode, accent, appearance) {
                Box(Modifier.fillMaxSize()) {
                    var sendBar by remember { mutableIntStateOf(0) }
                    Screens { sendBar }
                    SendBar({ sendBar = it }, Modifier.align(Alignment.BottomCenter).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal)).padding(16.dp))
                }
            }
        }
        // Only a fresh start: after a turn of the screen the saved state already knows the screen.
        if (savedInstanceState == null) route(intent)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                while (isActive) {
                    delay(REFRESH_MILLIS)
                    sync.refresh()
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        route(intent)
    }

    /** Writing intents of other apps come first and are never read for our own extras; those of our notifications follow. */
    private fun route(intent: Intent?) {
        if (isWriteIntent(intent)) return writeIfAsked(intent)
        try {
            showAccountsIfAsked(intent)
            showMailIfAsked(intent)
            showOutboxIfAsked(intent)
            showUpdatesIfAsked(intent)
        } catch (_: RuntimeException) {
            // An unreadable extra opens nothing.
        }
    }

    private val composeIntents by lazy { ComposeIntents(applicationContext, sync, composeHost) }

    /**
     * Another app asks to write: one draft opens, never sent by itself. Without an account the setup opens. The intent is marked
     * once used, so a turn of the screen or a return from the recent apps makes no second draft.
     */
    private fun writeIfAsked(intent: Intent?) {
        if (intent == null || !isWriteIntent(intent)) return
        screens.openIncoming {
            when (val handled = composeIntents.handle(intent)) {
                is Handled.Opened -> {
                    tell(handled.notes)
                    lifecycleScope.launch { tell(handled.later.await()) }
                    handled.draftId
                }
                Handled.NoAccount -> {
                    screens.openSetup()
                    null
                }
                Handled.Skipped -> null
            }
        }
    }

    private fun tell(notes: Set<Note>) {
        val texts = buildList {
            if (Note.FILE_REFUSED in notes) add(R.string.share_file_refused)
            if (Note.FILE_FAILED in notes) add(R.string.share_file_failed)
            if (Note.FILE_TOO_LARGE in notes) add(R.string.share_file_large)
            if (Note.NO_SPACE in notes) add(R.string.share_no_space)
            if (Note.TEXT_CUT in notes) add(R.string.share_text_cut)
            if (Note.RECIPIENTS_CUT in notes) add(R.string.share_recipients_cut)
        }
        texts.forEach { Toast.makeText(applicationContext, it, Toast.LENGTH_LONG).show() }
    }

    /**
     * A mail notification names a mail (or the summary an account). The list opens above what is shown, back leads
     * there. The extra goes once it is used, so a turn of the screen or a new start of the activity cannot open it again.
     */
    private fun showMailIfAsked(intent: Intent?) {
        val id = intent?.getLongExtra(EXTRA_OPEN_MAIL, NO_MAIL)?.takeIf { it != NO_MAIL }
        val account = intent?.getStringExtra(EXTRA_OPEN_INBOX_OF)
        if (id == null && account == null) return
        intent.removeExtra(EXTRA_OPEN_MAIL)
        intent.removeExtra(EXTRA_OPEN_INBOX_OF)
        screens.showInbox()
        lifecycleScope.launch {
            val repository = sync.mail.repository
            if (id != null) {
                if (repository.mail(id).first() != null) inbox.openMail(id)
                else {
                    inbox.openInbox()
                    Toast.makeText(this@MainActivity, R.string.mail_gone, Toast.LENGTH_LONG).show()
                }
            } else if (account != null) {
                inbox.closeMail()
                val folder = repository.folders().first().firstOrNull { it.accountId == account && it.role == FolderRole.INBOX }
                if (folder != null) inbox.open(MailScope.Folder(folder.id)) else inbox.openInbox()
            }
        }
    }

    /** The outbox notification opens the outbox page, for all accounts. The extra goes once used. */
    private fun showOutboxIfAsked(intent: Intent?) {
        if (intent?.hasExtra(EXTRA_OPEN_OUTBOX) != true) return
        intent.removeExtra(EXTRA_OPEN_OUTBOX)
        screens.openOutbox()
    }

    /** The note about a new version opens the page "Updates". The extra goes once used. */
    private fun showUpdatesIfAsked(intent: Intent?) {
        if (intent?.hasExtra(EXTRA_OPEN_UPDATES) != true) return
        intent.removeExtra(EXTRA_OPEN_UPDATES)
        screens.openUpdates()
    }

    /** The notification names an account: "Sign in again" of it. An unknown id leads to the list of accounts. */
    private fun showAccountsIfAsked(intent: Intent?) {
        val id = intent?.getStringExtra(EXTRA_OPEN_ACCOUNT)
        if (id != null && sync.currentState().accounts.any { it.account.id == id }) screens.signInAgain(id) else if (intent?.hasExtra(EXTRA_OPEN_ACCOUNT) == true) screens.openAccounts()
    }

    @Composable
    private fun Screens(sendBar: () -> Int) {
        val places = rememberSaveableStateHolder()
        val stack by screens.navigation.stack.collectAsStateWithLifecycle()
        // The list above a screen the user came from (a mail was opened from outside): back leads there.
        BackHandler(enabled = stack.size > 1 && stack.last() == Screen.Inbox) { screens.back() }
        // The key of the writing screen whose mail was sent last: that one flies off.
        var sentKey by remember { mutableStateOf<String?>(null) }
        val wide = LocalConfiguration.current.screenWidthDp >= WIDE_DP
        // A page of the settings that lies below another one keeps its place; once it is closed, that is forgotten.
        val open = remember { arrayOf(emptySet<String>()) }
        LaunchedEffect(stack) {
            val now = stack.filterIsInstance<Screen.Settings>().map(::settingsKey).toSet()
            (open[0] - now).forEach(places::removeState)
            open[0] = now
        }
        ScreenChange(remember(stack, wide) { placeOf(stack, wide) }, { sentKey }) { place ->
            Shown(place, places, sendBar, onSent = { sentKey = place.key })
        }
    }

    /**
     * The top of the [stack]. Every page of the settings, every setup and every opened draft is a place of its own. On a [wide]
     * screen all pages of the settings on top are one place, which stays the same while they change.
     */
    private fun placeOf(stack: List<Screen>, wide: Boolean): Place {
        val run = if (wide) runStart(stack) else null
        if (run != null) return Place(Screen.Settings(null), run + 1, SETTINGS_PANES)
        val screen = stack.last()
        val key = when (screen) {
            is Screen.Compose -> screens.composeKey(screen.draftId)
            is Screen.Settings, is Screen.Accounts -> settingsKey(screen)
            Screen.Setup -> "setup${screens.setupSession}"
            Screen.Outbox -> "outbox"
            Screen.Drafts -> "drafts"
            Screen.Inbox, Screen.Search -> "inbox"
        }
        return Place(screen, stack.size, key, fromButton = screen is Screen.Compose && screen.draftId == screens.composeFromButton)
    }

    private fun settingsKey(screen: Screen) = when (screen) {
        is Screen.Accounts -> screens.accountsKey(screen)
        else -> "settings:" + (screen as Screen.Settings).page.orEmpty()
    }

    /** Runs [move], then ends what the pages did that it took away: a typed password, a backup that was read. */
    private fun leavePages(move: () -> Unit) {
        fun open() = screens.navigation.stack.value.map { it to if (it is Screen.Accounts) screens.accountsKey(it) else null }
        val before = open()
        move()
        val now = open().toSet()
        for ((screen, key) in before.filter { it !in now }) {
            if (key != null && screen is Screen.Accounts) accountsModel(screen, key).leave()
            if (screen == Screen.Settings(SettingsPages.IMPORT)) settingsModel().leaveImport()
        }
    }

    /** What was chosen in the overview opens; the account that is open already goes back to its first page. */
    private fun choose(screen: Screen) = leavePages {
        if (!screens.openFromHome(screen) && screen is Screen.Accounts) accountsModel(screen, screens.accountsKey(screen)).toStart()
    }

    private val homeActions by lazy {
        HomeActions(
            onOpen = { choose(Screen.Settings(it)) },
            onOpenAccount = { choose(Screen.Accounts(it, AccountEntry.ACCOUNT)) },
            onSignIn = { choose(Screen.Accounts(it, AccountEntry.SIGN_IN)) },
            onAdd = screens::openSetup,
            onBack = { leavePages(screens::closeSettings) },
        )
    }

    /** The overview with the page beside it. On its way out it keeps the pages it had. */
    @Composable
    private fun Panes() {
        val stack by screens.navigation.stack.collectAsStateWithLifecycle()
        val held = remember { arrayOf(emptyList<Screen>()) }
        runStart(stack)?.let { held[0] = stack.drop(it) }
        val run = held[0]
        if (run.isEmpty()) return
        BackHandler { screens.backBesideHome() }
        SettingsPanes(
            run, ::settingsKey,
            overview = { SettingsHomeRoute(settingsModel(), homeActions, beside = true, selected = it) },
        ) { screen, key, arrow -> SettingsScreen(screen, key, screens::backBesideHome, arrow, beside = true) }
    }

    /** One page of the settings or of the accounts. [beside]: it stands beside the overview. */
    @Composable
    private fun SettingsScreen(screen: Screen, key: String, onBack: () -> Unit, arrow: Boolean = true, beside: Boolean = false) {
        if (screen is Screen.Settings) {
            val model = settingsModel()
            SettingsRoute(
                model, screen.page, onOpen = screens::openSettings, onBack = onBack, onOpenSignature = screens::openAccountSignature,
                onOpenFetch = screens::openAccountFetch, arrow = arrow,
                device = { DeviceCards(deviceHost, deviceSettings) }, diagnosticsFooter = diagnostics,
            ) {
                // Beside the overview a page this build does not have is the inbox page.
                if (beside) SettingsRoute(model, SettingsPages.INBOX, screens::openSettings, onBack, arrow = arrow) {}
                else SettingsHomeRoute(model, remember { homeActions.withBack(onBack) })
            }
        } else if (screen is Screen.Accounts) {
            AccountsRoute(
                accountsModel(screen, key),
                onClose = onBack,
                onWelcome = {
                    screens.accountGone(screen)
                    screens.openSetup()
                },
                onNotifications = { screens.openSettings(SettingsPages.NOTIFICATIONS) },
                onGone = { screens.accountGone(screen) },
                arrow = arrow,
            )
        }
    }

    /** The screen of [place]. It may be on its way out: only [place] says what to show, never the top of the stack. */
    @Composable
    private fun Shown(place: Place, places: SaveableStateHolder, sendBar: () -> Int, onSent: () -> Unit) {
        val screen = place.screen
        if (screen is Screen.Compose) {
            val factory = remember(screen.draftId) {
                viewModelFactory { initializer { ComposeViewModel(
                        composeHost, screen.draftId, createSavedStateHandle(),
                        signature = { account, kind -> sync.settings.sender(account).signatureFor(kind) },
                    ) } }
            }
            // A new state for every opening: the draft that comes back after "Undo" must not meet the closed one.
            val model = ViewModelProvider(this, factory)[place.key, ComposeViewModel::class.java]
            val ui by model.ui.collectAsStateWithLifecycle()
            val original = (ui as? ComposeUi.Editing)?.originalId
            val configuration = LocalConfiguration.current
            val twoPanes = original != null && configuration.screenWidthDp >= TWO_PANES_DP &&
                configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
            val compose: @Composable (Modifier) -> Unit = { modifier ->
                ComposeScreen(
                    model,
                    onClosed = { why ->
                        val told = when (why) {
                            ComposeClosed.KEPT -> com.prudii.mail.compose.R.string.compose_draft_saved
                            ComposeClosed.ACCOUNT_GONE -> com.prudii.mail.compose.R.string.compose_account_gone
                            ComposeClosed.GONE -> com.prudii.mail.compose.R.string.compose_draft_gone
                            else -> null
                        }
                        if (told != null) Toast.makeText(this@MainActivity, told, Toast.LENGTH_SHORT).show()
                        if (why == ComposeClosed.SENT) onSent()
                        screens.closeCompose(screen.draftId)
                        val wait = sync.outbox.takeDelay(screen.draftId) ?: 0L
                        // Waiting time 0: the mail goes out at once, there is nothing to take back.
                        if (why == ComposeClosed.SENT && wait > 0) screens.showSendNotice(SendNotice.Sending(screen.draftId, System.currentTimeMillis(), wait))
                    },
                    onOpenAccount = screens::signInAgain,
                    modifier = modifier,
                )
            }
            // A wide screen keeps the mail on the left and the draft on the right; else the draft has the whole width.
            if (twoPanes && original != null) {
                Row(Modifier.fillMaxSize()) {
                    Reader(original, null, Modifier.weight(1f).fillMaxHeight(), readOnly = true)
                    compose(Modifier.weight(1f).fillMaxHeight())
                }
            } else {
                compose(Modifier)
            }
        } else if (screen is Screen.Outbox) {
            val model = ViewModelProvider(this, boxFactory)["outbox", com.prudii.mail.compose.OutboxViewModel::class.java]
            com.prudii.mail.compose.OutboxScreen(
                model, onBack = screens::closeBox, onEdit = screens::openDraft, onOpenAccount = screens::signInAgain,
            )
        } else if (screen is Screen.Drafts) {
            val model = ViewModelProvider(this, boxFactory)["drafts", com.prudii.mail.compose.DraftsViewModel::class.java]
            com.prudii.mail.compose.DraftsScreen(model, onBack = screens::closeBox, onOpen = screens::openDraft)
        } else if (place.key == SETTINGS_PANES) {
            Panes()
        } else if (screen is Screen.Settings || screen is Screen.Accounts) {
            BackHandler { screens.back() }
            val page = @Composable { SettingsScreen(screen, place.key, onBack = { screens.back() }) }
            if (screen is Screen.Settings) places.SaveableStateProvider(place.key, page) else page()
        } else if (screen is Screen.Setup) {
            val setup = ViewModelProvider(this, setupFactory)[place.key, SetupViewModel::class.java]
            // Without an account there is nothing behind the setup: leaving ends the app.
            val close = { if (sync.currentState().accounts.isEmpty()) finish() else screens.closeSetup() }
            BackHandler(onBack = close)
            SetupRoute(setup, onClose = close, settings = remember { AppDeviceSettings(this@MainActivity) })
        } else {
            // The list is at the same place when the user comes back.
            places.SaveableStateProvider("inbox") { MailLayout(inbox, detail = { id, back, modifier -> Reader(id, back, modifier) }, search = search, onCompose = ::startMail, barBelow = sendBar) }
        }
    }

    @Composable
    private fun SendBar(onHeight: (Int) -> Unit, modifier: Modifier) {
        val notice by screens.sendNotices.collectAsStateWithLifecycle()
        MovingBar(notice, modifier, onHeight) { shown, here -> SendMessage(shown, here) }
    }

    @Composable
    private fun SendMessage(shown: SendNotice, here: Boolean) {
        val stillHere by rememberUpdatedState(here)
        val millis = if (shown is SendNotice.Sending) shown.millis else 8_000L
        MessageBar(
            text = stringResource(
                when (shown) {
                    is SendNotice.Sending -> com.prudii.mail.compose.R.string.compose_sending
                    is SendNotice.TooLate -> com.prudii.mail.compose.R.string.compose_too_late
                    is SendNotice.Offline -> com.prudii.mail.compose.R.string.compose_offline
                },
            ),
            icon = PrudiiIcons.Sent, key = shown, millis = millis, shownFor = System.currentTimeMillis() - shown.at,
            // Its time can run out while it is on its way; then it has been dealt with already.
            onTimeout = { if (stillHere) endSendNotice(shown) },
            actionLabel = if (shown is SendNotice.Sending) stringResource(com.prudii.mail.compose.R.string.compose_undo) else null,
            onAction = { if (shown is SendNotice.Sending) undoSend(shown) },
        )
    }

    /** The waiting time is over. A mail that cannot go out now is said to wait. */
    private fun endSendNotice(notice: SendNotice) {
        if (!screens.hideSendNotice(notice) || notice !is SendNotice.Sending) return
        lifecycleScope.launch {
            if (!onlineStates(applicationContext).first()) screens.showSendNotice(SendNotice.Offline(System.currentTimeMillis()))
        }
    }

    private fun undoSend(notice: SendNotice.Sending) {
        screens.undoSend(notice) { composeHost.undoSend(it) }
    }

    private val readerHost by lazy { ReaderBridge(applicationContext, sync) }
    private val composeHost by lazy { ComposeBridge(applicationContext, sync) }

    /** Starts an empty draft and opens the writing screen on it. */
    private fun startMail(accountId: String?) = screens.openCompose(fromButton = true) { composeHost.newDraft(accountId) }

    @Composable
    private fun Reader(id: Long, onBack: (() -> Unit)?, modifier: Modifier, readOnly: Boolean = false) {
        val factory = remember(id) { viewModelFactory { initializer { ReaderViewModel(readerHost, id, createSavedStateHandle()) } } }
        val model = ViewModelProvider(this, factory)["reader$id", ReaderViewModel::class.java]
        val scope = rememberCoroutineScope()
        val mailOf = { (model.ui.value as? ReaderUi.Shown)?.mail }
        val rowOf: suspend () -> List<com.prudii.mail.data.MailRow> = { sync.mail.repository.rows(setOf(id)).first() }
        val actions = remember(model, onBack, readOnly) {
            ReaderActions(
                onBack = onBack,
                onStar = { starred -> scope.launch { inbox.star(rowOf(), starred) } },
                onUnread = { scope.launch { inbox.markRead(rowOf(), false) } },
                onMove = { folder -> inbox.moveTo(setOf(id), folder) },
                onSpam = {
                    val spam = model.folders.value.firstOrNull { it.role == FolderRole.SPAM }
                    if (spam != null) inbox.moveTo(setOf(id), spam.id)
                },
                onDelete = { inbox.remove(setOf(id), mailOf()?.folderRole == FolderRole.TRASH) },
                onPrevious = if (readOnly) null else { { inbox.step(older = false) } },
                onNext = if (readOnly) null else { { inbox.step(older = true) } },
                onReply = { screens.openCompose { sync.replies.create(id, DraftKind.REPLY) } },
                onReplyAll = { screens.openCompose { sync.replies.create(id, DraftKind.REPLY_ALL) } },
                onForward = { screens.openCompose { sync.replies.create(id, DraftKind.FORWARD) } },
                onWrite = { link -> writeIfAsked(Intent(Intent.ACTION_SENDTO, android.net.Uri.parse(link))) },
                readOnly = readOnly,
            )
        }
        ReaderScreen(model, actions, modifier)
    }

    private suspend fun shareLog(): Boolean = shareCsv(sync.exportLog())

    override fun onStart() {
        super.onStart()
        val cold = coldStart
        coldStart = false
        sync.enteredApp(cold)
    }

    override fun onStop() {
        sync.stoppedApp(isChangingConfigurations)
        super.onStop()
    }

    // Not onStart: the battery dialog only pauses the activity.
    override fun onResume() {
        super.onResume()
        sync.returnedToApp()
        // The permission or a channel may have changed in the Android settings.
        sync.refresh()
    }

    override fun onPause() {
        sync.leftApp()
        super.onPause()
    }
}

/** From this width in landscape the mail stays beside its answer. */
private const val TWO_PANES_DP = 1000

/** The key of the place that holds the overview of the settings and the page beside it. */
private const val SETTINGS_PANES = "settings-panes"
