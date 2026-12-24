package com.prudii.mail.inbox

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.runtime.key
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.prudii.mail.data.MailText
import kotlinx.coroutines.launch

/** The list next to a mail. */
private val ListWidth = 336.dp

/** The same with the folders beside it: there the window is wider. */
private val ListWidthBesideRail = 384.dp

private val NoMenu = FolderMenu(emptyList(), null, emptyList())

/** Folders, list and mail, side by side as far as the window has room. [actions] end the title line of an open mail. */
@Composable
fun MailLayout(
    viewModel: InboxViewModel,
    modifier: Modifier = Modifier,
    actions: (@Composable RowScope.(MailText) -> Unit)? = null,
    detail: (@Composable (mailId: Long, onBack: (() -> Unit)?, modifier: Modifier) -> Unit)? = null,
    search: SearchViewModel? = null,
    onCompose: ((accountId: String?) -> Unit)? = null,
) = MailLayout(viewModel, currentWindowAdaptiveInfoV2().windowPosture, modifier, actions, detail, search, onCompose)

@Composable
internal fun MailLayout(
    viewModel: InboxViewModel,
    posture: Posture,
    modifier: Modifier = Modifier,
    actions: (@Composable RowScope.(MailText) -> Unit)? = null,
    detail: (@Composable (mailId: Long, onBack: (() -> Unit)?, modifier: Modifier) -> Unit)? = null,
    search: SearchViewModel? = null,
    onCompose: ((accountId: String?) -> Unit)? = null,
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
    if (rail) LaunchedEffect(Unit) { drawer.snapTo(DrawerValue.Closed) }
    val inRail = MenuActions(viewModel::choose, viewModel::open, viewModel::openAccounts, viewModel::openOutbox, viewModel::openDrafts)
    val inDrawer = MenuActions(
        viewModel::choose,
        open = {
            viewModel.open(it)
            scope.launch { drawer.close() }
        },
        openOutbox = { scope.launch { drawer.snapTo(DrawerValue.Closed); viewModel.openOutbox() } },
        openDrafts = { scope.launch { drawer.snapTo(DrawerValue.Closed); viewModel.openDrafts() } },
        openAccounts = {
            // Closed before the screen goes, or it would be open when the user comes back.
            scope.launch {
                drawer.snapTo(DrawerValue.Closed)
                viewModel.openAccounts()
            }
        },
    )

    BackHandler(drawer.isClosed && state?.atHome == false) { viewModel.openInbox() }
    BackHandler(drawer.isClosed && !twoPanes && mail != null, viewModel::closeMail)
    val selecting = state?.selection?.isNotEmpty() == true && (twoPanes || mail == null)
    BackHandler(drawer.isClosed && selecting, viewModel::clearSelection)
    BackHandler(searching && (twoPanes || mail == null)) { search?.close() }

    // The branches keep the list at the same place in the tree; it would lose its scroll place otherwise.
    ModalNavigationDrawer(
        drawerContent = {
            ModalDrawerSheet(
                drawer,
                Modifier.width(320.dp),
                drawerShape = RoundedCornerShape(topEnd = 28.dp, bottomEnd = 28.dp),
                drawerContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                drawerContentColor = MaterialTheme.colorScheme.onSurface,
                windowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Vertical + WindowInsetsSides.Start),
            ) {
                if (!rail) FolderList(state?.menu ?: NoMenu, state?.scope, time, inDrawer)
            }
        },
        drawerState = drawer,
        gesturesEnabled = !rail && (drawer.isOpen || (!selecting && (twoPanes || mail == null))),
    ) {
        Surface(color = MaterialTheme.colorScheme.background) {
            Row(Modifier.fillMaxSize()) {
                if (rail) {
                    FolderRail(state?.menu ?: NoMenu, state?.scope, time, inRail, onCompose = onCompose?.let { write -> { write(state?.menu?.chosen?.id) } })
                    VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
                val beside = if (rail) Modifier.consumeWindowInsets(WindowInsets.safeDrawing.only(WindowInsetsSides.Start)) else Modifier
                Box(Modifier.weight(1f).then(beside)) {
                    Panes(
                        viewModel, mail, time, twoPanes, if (rail) ListWidthBesideRail else ListWidth, hinges, actions, detail,
                        search.takeIf { searching }, search?.let { { it.open() } },
                        onListAtTop = { listAtTop.value = it },
                        composeOverList = onCompose != null && !rail,
                    ) {
                        if (rail) Spacer(Modifier.width(6.dp)) else MenuButton { scope.launch { drawer.open() } }
                    }
                    if (onCompose != null && !rail && !searching && !selecting && (twoPanes || mail == null)) {
                        // On a fold the list reaches up to the hinge.
                        val pane = with(LocalDensity.current) { hinges.firstOrNull()?.left?.toDp() } ?: ListWidth
                        val place = if (twoPanes) {
                            Modifier.align(Alignment.BottomStart).width(pane)
                                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Vertical + WindowInsetsSides.Start))
                        } else Modifier.align(Alignment.BottomEnd).safeDrawingPadding()
                        Box(place.padding(16.dp), Alignment.BottomEnd) {
                            ComposeButton({ listAtTop.value }, { onCompose(state?.menu?.chosen?.id) }, Modifier.testTag("compose-fab"))
                        }
                    }
                    notice?.let { NoticeBar(it, viewModel, Modifier.align(Alignment.BottomCenter).safeDrawingPadding().padding(16.dp)) }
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

@OptIn(ExperimentalMaterial3AdaptiveApi::class)
@Composable
private fun Panes(
    viewModel: InboxViewModel,
    mail: OpenMail?,
    time: MailTime?,
    twoPanes: Boolean,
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
    // A closed mail is still seen while it slides away.
    var last by remember { mutableStateOf(mail) }
    if (mail != null && last != mail) last = mail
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
            primary = if (twoPanes || mail != null) PaneAdaptedValue.Expanded else PaneAdaptedValue.Hidden,
            secondary = if (twoPanes || mail == null) PaneAdaptedValue.Expanded else PaneAdaptedValue.Hidden,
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
                        if (twoPanes) Modifier.consumeWindowInsets(WindowInsets.safeDrawing.only(WindowInsetsSides.End)) else Modifier,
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
                Row {
                    if (twoPanes) VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    val shown = if (twoPanes) mail else last
                    if (detail != null) {
                        if (shown != null) {
                            val inset = if (twoPanes) Modifier.consumeWindowInsets(WindowInsets.safeDrawing.only(WindowInsetsSides.Start)) else Modifier
                            // One reader per mail: its loads and open parts belong to that mail.
                            key(shown.id) { detail(shown.id, if (twoPanes) null else viewModel::closeMail, inset) }
                        }
                    } else MailTextScreen(
                        shown,
                        time,
                        if (twoPanes) null else viewModel::closeMail,
                        if (twoPanes) Modifier.consumeWindowInsets(WindowInsets.safeDrawing.only(WindowInsetsSides.Start)) else Modifier,
                        onStar = { viewModel.star(listOf(it.row), !it.row.starred) },
                        actions = actions ?: { MessageActions(it, viewModel) },
                    )
                }
            }
        },
    )
}
