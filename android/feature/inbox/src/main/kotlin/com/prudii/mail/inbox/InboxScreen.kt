package com.prudii.mail.inbox

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterExitState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.paging.LoadState
import androidx.paging.compose.LazyPagingItems
import androidx.paging.compose.collectAsLazyPagingItems
import com.prudii.mail.ui.LocalAppearance
import com.prudii.mail.ui.LocalMailColors
import com.prudii.mail.ui.LocalMailMotion
import com.prudii.mail.ui.LocalReducedMotion
import com.prudii.mail.ui.MailRowMotion
import com.prudii.mail.ui.SyncEdge
import com.prudii.mail.ui.inert
import com.prudii.mail.ui.rememberSyncLine
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

private const val SKELETONS = 6

/** The key of the card in the list. */
private const val FIRST_FETCH = "first-fetch"

/** Marks the list for tests, as the mail next to it scrolls too. */
internal const val MAIL_LIST = "mails"

/** Marks the bar and the list that are just going away, for tests. */
internal const val LEAVING_BAR = "leaving-bar"
internal const val LEAVING_LIST = "leaving-list"

/** The bar of the selection comes from this far above. */
private val BarWay = 10.dp

/**
 * [navigation] is the start of the title line. [openMail]: shown next to the list. [onAtTop] hears whether the list is
 * at its top. [spaceBelow] lets the last mail be scrolled clear of what lies over the list.
 */
@Composable
fun InboxScreen(
    viewModel: InboxViewModel,
    onOpen: (Long) -> Unit,
    modifier: Modifier = Modifier,
    openMail: Long? = null,
    onSearch: (() -> Unit)? = null,
    onAtTop: (Boolean) -> Unit = {},
    spaceBelow: Dp = 0.dp,
    navigation: @Composable () -> Unit,
) {
    val current by viewModel.state.collectAsStateWithLifecycle()
    // Only whether the card is there: its numbers must not draw the header and the list again.
    val firstPlace = remember(viewModel) { viewModel.firstFetchCard.value.place }
    val place by remember(viewModel) { viewModel.firstFetchCard.map { it.place }.distinctUntilChanged() }
        .collectAsStateWithLifecycle(firstPlace)
    var unfolded by rememberSaveable { mutableStateOf(false) }
    val places = rememberSaveableStateHolder()
    FollowTheDay(viewModel)
    Surface(modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        val state = current ?: return@Surface
        val time = rememberMailTime(state)
        val line = rememberSyncLine(state.runs)
        val sides = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)
        BoxWithConstraints(Modifier.windowInsetsPadding(sides)) {
            // On a low screen or with large text, a fixed banner would leave no room for the list.
            val fixedBanner = maxHeight / LocalDensity.current.fontScale >= 480.dp
            // The card says itself that there is no connection.
            val banner = state.banner.takeUnless { it == Banner.Offline && place == CardPlace.OPEN }
            val look = remember(state.names, state.colors, state.online) { CardLook(state.names, state.colors, state.online) }
            val most = maxHeight * .45f
            Column {
                TitleOrSelection(state) { shown, selecting ->
                    if (selecting) SelectionBar(shown, viewModel) else InboxTopBar(shown, time, line, viewModel::fetchAll, navigation, onSearch, viewModel::askEmptyTrash)
                }
                SyncEdge(line, state.colors.mapValues { Color(it.value) })
                if (fixedBanner) {
                    banner?.let { InboxBanner(it, viewModel, time) }
                    FirstFetchPlace(viewModel, look, unfolded, most) { unfolded = it }
                }
                if (state.hasAccounts) FilterChips(state.filter, viewModel::setFilter)
                ListOfEach(state) { shown, key, here ->
                    val above = if (fixedBanner) null else if (here) banner else shown.banner
                    // A list on its way out keeps the card's place.
                    val had = remember { booleanArrayOf(false) }
                    if (here) had[0] = !fixedBanner && place != CardPlace.NONE
                    val card: (@Composable () -> Unit)? = if (had[0]) {
                        { FirstFetchPlace(viewModel, look, unfolded, null) { unfolded = it } }
                    } else {
                        null
                    }
                    // Every list keeps its scroll place.
                    places.SaveableStateProvider(key) {
                        MailList(shown, viewModel, time, above, card, openMail, onAtTop.takeIf { here }, spaceBelow, onOpen)
                    }
                }
            }
        }
    }
}

/** The two lines change places; the one that goes keeps what it says. */
@Composable
private fun TitleOrSelection(state: InboxState, bar: @Composable (InboxState, selecting: Boolean) -> Unit) {
    val reduced = LocalReducedMotion.current
    val way = with(LocalDensity.current) { BarWay.roundToPx() }
    val selecting = state.selection.isNotEmpty()
    AnimatedContent(selecting, Modifier.fillMaxWidth(), { barChange(reduced, way) }, label = "title line") { its ->
        Box(Modifier.inert(its != selecting, LEAVING_BAR)) { bar(lastOf(state, its == selecting), its) }
    }
}

/** One list for each folder and filter, one fading into the next. The key is a text, so that it can be saved. */
@Composable
private fun ListOfEach(state: InboxState, list: @Composable (InboxState, key: String, here: Boolean) -> Unit) {
    val reduced = LocalReducedMotion.current
    val key = "${state.scope.saved()} ${state.filter}"
    AnimatedContent(key, Modifier.fillMaxSize(), { listChange(reduced) }, label = "list") { its ->
        val here = its == key
        // A mail can lie in both lists; only the row that stays may turn into the open mail.
        val motion = LocalMailMotion.current
        val own = remember(motion, transition) { motion?.unless { transition.targetState != EnterExitState.Visible } }
        CompositionLocalProvider(LocalMailMotion provides own) {
            Box(Modifier.fillMaxSize().inert(!here, LEAVING_LIST)) { list(lastOf(state, here), its, here) }
        }
    }
}

@Composable
internal fun rememberMailTime(state: InboxState): MailTime {
    val context = LocalContext.current
    val clock = LocalAppearance.current.clock
    return remember(context, state.today, state.zone, clock) { MailTime(context, state.today, state.zone, clock) }
}

@Composable
private fun FollowTheDay(model: InboxViewModel) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(model, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                model.resumed()
                delay(model.millisToMidnight().coerceAtLeast(1_000))
            }
        }
    }
}

@Composable
private fun MailList(
    state: InboxState,
    model: InboxViewModel,
    time: MailTime,
    banner: Banner?,
    card: (@Composable () -> Unit)?,
    openMail: Long?,
    onAtTop: ((Boolean) -> Unit)?,
    spaceBelow: Dp,
    onOpen: (Long) -> Unit,
) {
    val mails = state.mails.collectAsLazyPagingItems()
    // Stays true: a later reload must neither show the skeleton nor take away the empty state.
    var settled by remember(state.mails) { mutableStateOf(false) }
    if (!settled && mails.loadState.source.refresh is LoadState.NotLoading) SideEffect { settled = true }
    val list = rememberSaveable(saver = LazyListState.Saver) { LazyListState() }
    KeepTheTop(list, banner?.key ?: if (card != null) FIRST_FETCH else if (mails.itemCount > 0) mails.peek(0)?.key else null)
    if (onAtTop != null) TellAtTop(list, onAtTop)
    val entry = rememberListEntry(model, mails, list)
    val gap = rememberGap(model)

    var pulled by remember { mutableStateOf(false) }
    LaunchedEffect(pulled) {
        // The line under the title shows the progress; the indicator only answers the gesture.
        if (pulled) {
            withFrameNanos {}
            pulled = false
        }
    }
    PullToRefreshBox(
        isRefreshing = pulled,
        onRefresh = {
            if (state.hasAccounts) {
                pulled = true
                model.fetchAll()
            }
        },
        modifier = Modifier.fillMaxSize(),
    ) {
        LazyColumn(
            Modifier.fillMaxSize().testTag(MAIL_LIST),
            list,
            contentPadding = PaddingValues(bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + spaceBelow),
        ) {
            // Without the mails, it would be the whole list, and a restored place would be lost.
            if (banner != null && (settled || mails.itemCount > 0)) item("banner", "banner") {
                Box(closesUp(gap)) { InboxBanner(banner, model, time) }
            }
            if (card != null && (settled || mails.itemCount > 0)) item(FIRST_FETCH, FIRST_FETCH) { Box(closesUp(gap)) { card() } }
            when {
                mails.itemCount > 0 -> {
                    mails(mails, state, model, time, openMail, entry, gap, onOpen)
                    older(state.older, gap, model::loadOlder)
                }
                !settled -> Unit
                state.firstFetch != null || (state.syncing.isNotEmpty() && state.syncedAt == null) ->
                    items(SKELETONS, contentType = { "skeleton" }) { SkeletonRow() }
                else -> {
                    item("empty", "empty") {
                        val height = if (state.older == Older.HIDDEN) 0.8f else 0.6f
                        InboxEmpty(state, model::openAccounts, model::fetchAll, if (banner == null && card == null) Modifier.fillParentMaxHeight(height) else Modifier)
                    }
                    older(state.older, gap, model::loadOlder)
                }
            }
        }
    }
}

private fun LazyListScope.mails(
    mails: LazyPagingItems<InboxItem>,
    state: InboxState,
    model: InboxViewModel,
    time: MailTime,
    openMail: Long?,
    entry: ListEntry?,
    gap: Gap?,
    onOpen: (Long) -> Unit,
) = items(
    mails.itemCount,
    key = { mails.peek(it)?.key ?: "place-$it" },
    contentType = { mails.peek(it)?.let { item -> item::class } },
) { index ->
    // A row keeps its turn when new mail pushes it down meanwhile.
    val comes = if (entry == null) Modifier else entry.modifier(remember(entry) { entry.turn(index) })
    Box(closesUp(gap).then(comes)) {
        when (val item = mails[index]) {
            null -> SkeletonRow()
            is InboxItem.Header -> GroupHeading(item.group)
            is InboxItem.Mail -> MailRowMotion(item.row.id) {
                MailListRow(
                    item.row, time.inList(item.row.receivedAt, item.group), state, model, open = item.row.id == openMail,
                ) { onOpen(item.row.id) }
            }
        }
    }
}

private fun LazyListScope.older(older: Older, gap: Gap?, onLoad: () -> Unit) {
    if (older != Older.HIDDEN) item("older", "older") { Box(closesUp(gap)) { OlderMails(older, onLoad) } }
}

private val InboxItem.key: String
    get() = when (this) {
        is InboxItem.Header -> "group-$group"
        is InboxItem.Mail -> "mail-${row.id}"
    }

/** The list holds on to its first item. At the very top, what comes in above it should be seen instead. */
@Composable
private fun KeepTheTop(list: LazyListState, top: String?) {
    val seen = remember { arrayOf(top) }
    SideEffect {
        if (seen[0] != top) {
            if (list.firstVisibleItemIndex == 0 && list.firstVisibleItemScrollOffset == 0 && seen[0] != null) {
                list.requestScrollToItem(0)
            }
            seen[0] = top
        }
    }
}

/** Read from the list itself, so that scrolling by code or by TalkBack counts too; composes nothing while it scrolls. */
@Composable
private fun TellAtTop(list: LazyListState, onAtTop: (Boolean) -> Unit) {
    val tell by rememberUpdatedState(onAtTop)
    val slack = with(LocalDensity.current) { 8.dp.toPx() }
    LaunchedEffect(list, slack) {
        snapshotFlow { list.firstVisibleItemIndex == 0 && list.firstVisibleItemScrollOffset <= slack }.collect { tell(it) }
    }
}

@Composable
private fun OlderMails(older: Older, onLoad: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        Arrangement.spacedBy(4.dp),
        Alignment.CenterHorizontally,
    ) {
        if (older == Older.OFFLINE) Hint(stringResource(R.string.older_offline))
        if (older == Older.FAILED) Hint(stringResource(R.string.older_failed))
        if (older == Older.LOADING) {
            Row(Modifier.padding(vertical = 14.dp)) { Hint(stringResource(R.string.older_loading)) }
        } else {
            TextButton(onLoad) { Text(stringResource(R.string.older_load)) }
        }
    }
}

@Composable
private fun Hint(text: String) = Text(
    text,
    Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    color = LocalMailColors.current.textFaint,
    textAlign = TextAlign.Center,
    style = MaterialTheme.typography.bodySmall,
)
