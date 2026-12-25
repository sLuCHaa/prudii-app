package com.prudii.mail

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.rememberLifecycleOwner
import com.prudii.mail.settings.HomeChoice
import com.prudii.mail.settings.SettingsPages
import com.prudii.mail.ui.FADE_MILLIS
import com.prudii.mail.ui.LocalReducedMotion
import com.prudii.mail.ui.LocalScreenVisibility
import com.prudii.mail.ui.LocalSharedTransition
import com.prudii.mail.ui.givesUpFocus
import com.prudii.mail.ui.inert

/** Test tags of the two sides, and of a page on its way out. */
internal const val OVERVIEW_PANE = "overview-pane"
internal const val PAGE_PANE = "page-pane"
internal const val LEAVING_PAGE = "page-leaving"

private val OverviewWidth = 348.dp
private val PaneWay = 48.dp

/** What stands beside the overview while the screens [run] are open: its top, or the inbox page if that is the overview itself. */
internal fun besideOverview(run: List<Screen>): Screen = run.last().let { if (it.isOverview) Screen.Settings(SettingsPages.INBOX) else it }

/** What was chosen in the overview to get to the top of [run]. */
internal fun chosenIn(run: List<Screen>): HomeChoice? {
    val overview = run.indexOfFirst { it.isOverview }
    return when (val first = run.getOrNull(overview + 1) ?: run[overview]) {
        is Screen.Settings -> HomeChoice.Page(SettingsPages.canonical(first.page) ?: SettingsPages.INBOX)
        is Screen.Accounts -> first.id?.let(HomeChoice::Account)
        else -> null
    }
}

/** A page on the right. [key]: two values with the same one are the same page. [path] is the run it lies on top of. */
private data class Page(val path: List<Screen>, val key: String)

/**
 * The overview on the left, the top of [run] on the right with a change of its own. [page] gets the screen, its key and whether
 * "back" stays in the settings; on its way out it is no longer the top, so it must use only these.
 */
@Composable
internal fun SettingsPanes(
    run: List<Screen>,
    keyOf: (Screen) -> String,
    overview: @Composable (selected: HomeChoice?) -> Unit,
    page: @Composable (screen: Screen, key: String, arrow: Boolean) -> Unit,
) {
    val direction = LocalLayoutDirection.current
    val safe = WindowInsets.safeDrawing
    val start = safe.asPaddingValues().calculateStartPadding(direction)
    // Nothing in here turns into a part of another screen.
    CompositionLocalProvider(LocalSharedTransition provides null, LocalScreenVisibility provides null) {
        Row(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
            Box(
                Modifier.width(OverviewWidth + start).fillMaxHeight()
                    .consumeWindowInsets(safe.only(WindowInsetsSides.End)).testTag(OVERVIEW_PANE),
            ) { overview(chosenIn(run)) }
            Box(Modifier.width(1.dp).fillMaxHeight().background(MaterialTheme.colorScheme.outlineVariant))
            Box(Modifier.weight(1f).fillMaxHeight().consumeWindowInsets(safe.only(WindowInsetsSides.Start)).clipToBounds()) {
                Pages(Page(run, keyOf(besideOverview(run))), page)
            }
        }
    }
}

@Composable
private fun Pages(top: Page, page: @Composable (Screen, String, Boolean) -> Unit) {
    val reduced = LocalReducedMotion.current
    val way = with(LocalDensity.current) { PaneWay.roundToPx() } * (if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1 else 1)
    val transition = updateTransition(top, label = "pages")
    transition.AnimatedContent(transitionSpec = { pageChange(way, reduced) }, contentKey = { it.key }) { shown ->
        val leaving = transition.targetState.key != shown.key
        val lifecycle = rememberLifecycleOwner(maxLifecycle = if (leaving) Lifecycle.State.CREATED else Lifecycle.State.RESUMED)
        CompositionLocalProvider(LocalLifecycleOwner provides lifecycle) {
            Box(Modifier.fillMaxSize().givesUpFocus(leaving).then(if (leaving) Modifier.inert(true, LEAVING_PAGE) else Modifier.testTag(PAGE_PANE))) {
                page(besideOverview(shown.path), shown.key, backInRun(shown.path).isNotEmpty())
            }
        }
    }
}

private fun AnimatedContentTransitionScope<Page>.pageChange(way: Int, reduced: Boolean): ContentTransform {
    if (reduced) {
        val fade = androidx.compose.animation.core.tween<Float>(FADE_MILLIS)
        return ContentTransform(fadeIn(fade), fadeOut(fade), sizeTransform = null)
    }
    val from = initialState.path
    val to = targetState.path
    // Only a page that lay below comes back; what was chosen in the overview is always new.
    val back = to.size < from.size && from.take(to.size) == to
    val (enter, exit) = pageMove(if (back) -way else way)
    return ContentTransform(enter, exit, targetContentZIndex = if (back) -1f else 1f, sizeTransform = null)
}
