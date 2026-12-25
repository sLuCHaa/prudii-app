package com.prudii.mail.inbox

import androidx.activity.BackEventCompat
import androidx.activity.compose.BackHandler
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.animateIntAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Surface
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.adaptive.ExperimentalMaterial3AdaptiveApi
import androidx.compose.material3.adaptive.Posture
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfoV2
import androidx.compose.material3.adaptive.layout.AnimatedPane
import androidx.compose.material3.adaptive.layout.ListDetailPaneScaffold
import androidx.compose.material3.adaptive.layout.PaneAdaptedValue
import androidx.compose.material3.adaptive.layout.PaneScaffoldDirective
import androidx.compose.material3.adaptive.layout.ThreePaneScaffoldValue
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.prudii.mail.data.MailText
import com.prudii.mail.ui.BackPeek
import com.prudii.mail.ui.FADE_MILLIS
import com.prudii.mail.ui.LocalReducedMotion
import com.prudii.mail.ui.PrudiiMotion
import com.prudii.mail.ui.inert
import com.prudii.mail.ui.rememberBackPeek
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The list next to a mail. */
private val ListWidth = 336.dp

/** The same with the folders beside it: there the window is wider. */
private val ListWidthBesideRail = 384.dp

/** Between the "compose" button and a bar below it. */
private val ButtonOverBar = 12.dp

private val NoMenu = FolderMenu(emptyList(), null, emptyList())

/**
 * Folders, list and mail, side by side as far as the window has room. [actions] end the title line of an open mail. [barBelow] is the
 * height of a bar that others show at the bottom; the button makes way for it.
 */
@Composable
fun MailLayout(
    viewModel: InboxViewModel,
    modifier: Modifier = Modifier,
    actions: (@Composable RowScope.(MailText) -> Unit)? = null,
    detail: (@Composable (mailId: Long, onBack: (() -> Unit)?, modifier: Modifier) -> Unit)? = null,
    search: SearchViewModel? = null,
    onCompose: ((accountId: String?) -> Unit)? = null,
    barBelow: () -> Int = { 0 },
) = MailLayout(viewModel, currentWindowAdaptiveInfoV2().windowPosture, modifier, actions, detail, search, onCompose, barBelow)

@Composable
internal fun MailLayout(
    viewModel: InboxViewModel,
    posture: Posture,
    modifier: Modifier = Modifier,
    actions: (@Composable RowScope.(MailText) -> Unit)? = null,
    detail: (@Composable (mailId: Long, onBack: (() -> Unit)?, modifier: Modifier) -> Unit)? = null,
    search: SearchViewModel? = null,
    onCompose: ((accountId: String?) -> Unit)? = null,
    barBelow: () -> Int = { 0 },
) = BoxWithConstraints(
    modifier.fillMaxSize().onPreviewKeyEvent { event ->
        val down = event.type == KeyEventType.KeyDown && event.isCtrlPressed
        // Ctrl+F opens the search.
        val open = search != null && down && event.key == Key.F
        if (open) search?.open()
        // Ctrl+N writes a mail from the account that is chosen.
        val write = onCompose != null && down && event.key == Key.N
        if (write) onCompose?.invoke(viewModel.state.value?.menu?.chosen?.id)
        open || write
    },
) {
    val searching = search?.active?.collectAsStateWithLifecycle()?.value == true
    val state by viewModel.state.collectAsStateWithLifecycle()
    val mail by viewModel.openMail.collectAsStateWithLifecycle()
    val notice by viewModel.notice.collectAsStateWithLifecycle()
    val overlay by viewModel.overlay.collectAsStateWithLifecycle()
    val hinges = posture.hingeList.filter { it.isVertical && (it.isSeparating || it.isOccluding) }.map { it.bounds }
    val twoPanes = maxWidth >= 800.dp || (maxWidth >= 600.dp && hinges.isNotEmpty())
    val rail = maxWidth >= 1000.dp && maxWidth > maxHeight
    val time = state?.let { rememberMailTime(it) }
    // Saved, or the button would start with its word over a list that comes back scrolled.
    val listAtTop = rememberSaveable { mutableStateOf(true) }

    val drawer = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val reduced = LocalReducedMotion.current
    if (rail) LaunchedEffect(Unit) { drawer.snapTo(DrawerValue.Closed) }
    val inRail = MenuActions(
        viewModel::choose, viewModel::open, viewModel::openAccounts, viewModel::openOutbox, viewModel::openDrafts, viewModel::openSettings,
        viewModel::setFolderOrder, viewModel::setOwnFolders, viewModel::setAccountOrder, viewModel::resetOrder,
    )
    val inDrawer = MenuActions(
        viewModel::choose,
        open = {
            viewModel.open(it)
            scope.launch {
                if (!reduced) delay(DRAWER_STAYS)
                drawer.goAway()
            }
        },
        openOutbox = { scope.launch { drawer.snapTo(DrawerValue.Closed); viewModel.openOutbox() } },
        openDrafts = { scope.launch { drawer.snapTo(DrawerValue.Closed); viewModel.openDrafts() } },
        openSettings = { scope.launch { drawer.snapTo(DrawerValue.Closed); viewModel.openSettings() } },
        openAccounts = {
            // Closed before the screen goes, or it would be open when the user comes back.
            scope.launch {
                drawer.snapTo(DrawerValue.Closed)
                viewModel.openAccounts()
            }
        },
        orderFolders = viewModel::setFolderOrder,
        orderOwnFolders = viewModel::setOwnFolders,
        orderAccounts = viewModel::setAccountOrder,
        resetOrder = viewModel::resetOrder,
    )
    val arranging = remember { Arranging() }
    // However it was closed, it opens again as usual.
    LaunchedEffect(drawer.isClosed) { if (drawer.isClosed) arranging.on = false }

    BackHandler(drawer.isClosed && state?.atHome == false) { viewModel.openInbox() }
    val peek = rememberBackPeek()
    PredictiveBackHandler(drawer.isClosed && !twoPanes && mail != null) { gesture ->
        try {
            gesture.collect { if (!reduced) peek.follow(it.progress, it.awayFromEdge) }
            viewModel.closeMail()
        } finally {
            // The mail goes on from where the finger left it, to its row or back to its place.
            peek.release()
        }
    }
    val selecting = state?.selection?.isNotEmpty() == true && (twoPanes || mail == null)
    BackHandler(drawer.isClosed && selecting, viewModel::clearSelection)
    BackHandler(searching && (twoPanes || mail == null)) { search?.close() }

    // The branches keep the list at the same place in the tree; it would lose its scroll place otherwise.
    ModalNavigationDrawer(
        modifier = Modifier.endsBeside(arranging, DrawerWidth),
        drawerContent = {
            ModalDrawerSheet(
                drawer,
                Modifier.width(DrawerWidth),
                drawerShape = RoundedCornerShape(topEnd = 28.dp, bottomEnd = 28.dp),
                drawerContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                drawerContentColor = MaterialTheme.colorScheme.onSurface,
                windowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Vertical + WindowInsetsSides.Start),
            ) {
                if (!rail) FolderList(state?.menu ?: NoMenu, state?.scope, time, inDrawer, entries = rememberEntriesMotion(drawer), arranging = arranging)
            }
        },
        drawerState = drawer,
        gesturesEnabled = !rail && !arranging.on && (drawer.isOpen || (!selecting && (twoPanes || mail == null))),
    ) {
        Surface(Modifier.makesWayFor(drawer), color = MaterialTheme.colorScheme.background) {
            Row(Modifier.fillMaxSize()) {
                if (rail) {
                    FolderRail(state?.menu ?: NoMenu, state?.scope, time, inRail, onCompose = onCompose?.let { write -> { write(state?.menu?.chosen?.id) } })
                    VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
                val beside = if (rail) Modifier.consumeWindowInsets(WindowInsets.safeDrawing.only(WindowInsetsSides.Start)) else Modifier
                Box(Modifier.weight(1f).then(beside)) {
                    Panes(
                        viewModel, mail, time, twoPanes, peek, if (rail) ListWidthBesideRail else ListWidth, hinges, actions, detail,
                        search.takeIf { searching }, search?.let { { it.open() } },
                        onListAtTop = { listAtTop.value = it },
                        composeOverList = onCompose != null && !rail,
                    ) {
                        if (rail) Spacer(Modifier.width(6.dp)) else MenuButton { scope.launch { drawer.comeIn() } }
                    }
                    var noticeHeight by remember { mutableIntStateOf(0) }
                    if (onCompose != null && !rail) {
                        // On a fold the list reaches up to the hinge.
                        val pane = with(LocalDensity.current) { hinges.firstOrNull()?.left?.toDp() } ?: ListWidth
                        val place = if (twoPanes) {
                            Modifier.align(Alignment.BottomStart).width(pane)
                                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Vertical + WindowInsetsSides.Start))
                        } else Modifier.align(Alignment.BottomEnd).safeDrawingPadding()
                        val wanted = !searching && !selecting && (twoPanes || mail == null)
                        val bar = maxOf(noticeHeight, barBelow())
                        val lift = animateIntAsState(
                            if (bar == 0) 0 else bar + with(LocalDensity.current) { ButtonOverBar.roundToPx() },
                            if (reduced) snap() else PrudiiMotion.fast(1),
                            label = "button over bar",
                        )
                        Box(place.offset { IntOffset(0, -lift.value) }, Alignment.BottomEnd) {
                            ButtonOverList(wanted, { listAtTop.value }) { onCompose(state?.menu?.chosen?.id) }
                        }
                    }
                    MovingBar(notice, Modifier.align(Alignment.BottomCenter).safeDrawingPadding().padding(16.dp), { noticeHeight = it }) { its, _ ->
                        NoticeBar(its, viewModel)
                    }
                }
            }
        }
    }
    when (val shown = overlay) {
        null -> Unit
        is Overlay.DeleteForever ->
            DeleteQuestion(shown.mailIds.size, shown.kind, onDelete = { viewModel.deleteForever(shown.mailIds) }, onCancel = viewModel::closeOverlay)
        Overlay.FailedActions -> FailedActionsSheet(viewModel)
    }
}

private const val BUTTON_SMALL = .8f
private const val BUTTON_MILLIS = 80

/** The "compose" button, as long as it is [wanted]. */
@Composable
private fun ButtonOverList(wanted: Boolean, listAtTop: () -> Boolean, onClick: () -> Unit) {
    val reduced = LocalReducedMotion.current
    AnimatedVisibility(wanted, enter = buttonComes(reduced), exit = buttonLeaves(reduced)) {
        // The space around it is inside, or its shadow would be cut off.
        Box(Modifier.inert(!wanted, "compose-fab-leaving").padding(16.dp)) {
            ComposeButton(listAtTop, onClick, Modifier.testTag("compose-fab"))
        }
    }
}

private fun buttonComes(reduced: Boolean) =
    if (reduced) fadeIn(tween(FADE_MILLIS)) else fadeIn(PrudiiMotion.fast()) + scaleIn(PrudiiMotion.fast(), BUTTON_SMALL)

private fun buttonLeaves(reduced: Boolean): ExitTransition {
    if (reduced) return fadeOut(tween(FADE_MILLIS))
    val way = tween<Float>(BUTTON_MILLIS, easing = PrudiiMotion.Accelerate)
    return fadeOut(way) + scaleOut(way, BUTTON_SMALL)
}

/** The way a screen makes for the finger: to the right from the left edge. */
private val BackEventCompat.awayFromEdge: Float
    get() = when (swipeEdge) {
        BackEventCompat.EDGE_LEFT -> 1f
        BackEventCompat.EDGE_RIGHT -> -1f
        else -> 0f
    }

@OptIn(ExperimentalMaterial3AdaptiveApi::class)
@Composable
private fun Panes(
    viewModel: InboxViewModel,
    mail: OpenMail?,
    time: MailTime?,
    twoPanes: Boolean,
    peek: BackPeek,
    listWidth: Dp,
    hinges: List<Rect>,
    actions: (@Composable RowScope.(MailText) -> Unit)?,
    detail: (@Composable (mailId: Long, onBack: (() -> Unit)?, modifier: Modifier) -> Unit)?,
    search: SearchViewModel?,
    onSearch: (() -> Unit)?,
    onListAtTop: (Boolean) -> Unit,
    composeOverList: Boolean,
    navigation: @Composable () -> Unit,
) {
    // A list that makes way for a mail comes back at the same place.
    val places = rememberSaveableStateHolder()
    // A closed mail is still seen while it goes away.
    var last by remember { mutableStateOf(mail) }
    if (mail != null && last != mail) last = mail
    val reader = rememberReader(viewModel, time, actions, detail)
    MailOverList(
        mail?.id,
        beside = twoPanes,
        peek,
        list = {
            ListDetailPaneScaffold(
                // Set by hand: Material shows the second pane only from 840 dp on.
                directive = PaneScaffoldDirective(
                    maxHorizontalPartitions = if (twoPanes) 2 else 1,
                    horizontalPartitionSpacerSize = 0.dp,
                    maxVerticalPartitions = 1,
                    verticalPartitionSpacerSize = 0.dp,
                    defaultPanePreferredWidth = listWidth,
                    excludedBounds = hinges,
                ),
                value = ThreePaneScaffoldValue(
                    primary = if (twoPanes) PaneAdaptedValue.Expanded else PaneAdaptedValue.Hidden,
                    secondary = PaneAdaptedValue.Expanded,
                    tertiary = PaneAdaptedValue.Hidden,
                ),
                listPane = {
                    AnimatedPane {
                        places.SaveableStateProvider("list") {
                            val beside = if (twoPanes) Modifier.consumeWindowInsets(WindowInsets.safeDrawing.only(WindowInsetsSides.End)) else Modifier
                            if (search != null) SearchScreen(search, viewModel::openMail, beside, openMail = if (twoPanes) mail?.id else null)
                            else InboxScreen(
                                viewModel,
                                viewModel::openMail,
                                beside,
                                openMail = if (twoPanes) mail?.id else null,
                                onSearch = onSearch,
                                onAtTop = onListAtTop,
                                spaceBelow = if (composeOverList) 104.dp else 0.dp,
                                navigation = navigation,
                            )
                        }
                    }
                },
                detailPane = {
                    AnimatedPane {
                        // The reader is in one place at a time; a pane on its way out has none.
                        if (twoPanes) Row {
                            VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            reader(mail, true)
                        }
                    }
                },
            )
        },
        mail = { reader(last, false) },
    )
}

/** The open mail, next to the list or alone. It moves between the two places without losing its own. */
@Composable
private fun rememberReader(
    viewModel: InboxViewModel,
    time: MailTime?,
    actions: (@Composable RowScope.(MailText) -> Unit)?,
    detail: (@Composable (mailId: Long, onBack: (() -> Unit)?, modifier: Modifier) -> Unit)?,
): @Composable (OpenMail?, Boolean) -> Unit {
    val now by rememberUpdatedState(time)
    val ownActions by rememberUpdatedState(actions)
    val ownDetail by rememberUpdatedState(detail)
    // What is saved must not depend on the place either.
    val saved = LocalSaveableStateRegistry.current
    return remember(viewModel, saved) {
        movableContentOf { shown: OpenMail?, beside: Boolean ->
            CompositionLocalProvider(LocalSaveableStateRegistry provides saved) {
                val inset = if (beside) Modifier.consumeWindowInsets(WindowInsets.safeDrawing.only(WindowInsetsSides.Start)) else Modifier
                val back = if (beside) null else viewModel::closeMail
                val screen = ownDetail
                if (screen != null) {
                    // One reader per mail: its loads and open parts belong to that mail.
                    if (shown != null) key(shown.id) { screen(shown.id, back, inset) }
                } else MailTextScreen(
                    shown,
                    now,
                    back,
                    inset,
                    onStar = { viewModel.star(listOf(it.row), !it.row.starred) },
                    actions = ownActions ?: { MessageActions(it, viewModel) },
                )
            }
        }
    }
}
