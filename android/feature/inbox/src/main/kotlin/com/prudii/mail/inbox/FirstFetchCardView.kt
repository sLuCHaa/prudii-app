package com.prudii.mail.inbox

import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.prudii.mail.ui.DangerButton
import com.prudii.mail.ui.FolderTicks
import com.prudii.mail.ui.LocalMailColors
import com.prudii.mail.ui.PrudiiIcons
import com.prudii.mail.ui.TickPhase
import com.prudii.mail.ui.Unfold
import com.prudii.mail.ui.UnfoldCaret
import java.text.NumberFormat

/** Marks what screen readers hear of the card by themselves, for tests. */
internal const val FETCH_NEWS = "fetch-news"

/** What the list has to know of the card; it does not change with the numbers. */
internal enum class CardPlace { NONE, OPEN, DONE }

internal val FirstFetchCard?.place: CardPlace
    get() = if (this == null) CardPlace.NONE else if (done) CardPlace.DONE else CardPlace.OPEN

/** Names and colours of the accounts, and what else the card has to know. */
internal class CardLook(val names: Map<String, String>, val colors: Map<String, Int>, val online: Boolean)

/**
 * The card of the first fetch. Only this reads the numbers, which change all the time. [open]: it shows every account.
 * [atMost]: how high the accounts may get before they scroll; null in a list, which scrolls itself.
 */
@Composable
internal fun FirstFetchPlace(model: InboxViewModel, look: CardLook, open: Boolean, atMost: Dp?, onOpen: (Boolean) -> Unit) {
    val card by model.firstFetchCard.collectAsStateWithLifecycle()
    // What goes away does not change on its way.
    val last = remember { arrayOfNulls<Pair<FirstFetchCard, Boolean>>(1) }
    card?.let { last[0] = it to open }
    // The next first fetch starts folded.
    val gone = card == null && last[0] != null
    LaunchedEffect(gone) { if (gone) onOpen(false) }
    Unfold(card != null) {
        last[0]?.let { (shown, wide) -> CardBody(shown, look, wide, atMost, onOpen, model::retryFetch) }
    }
}

@Composable
private fun CardBody(card: FirstFetchCard, look: CardLook, open: Boolean, atMost: Dp?, onOpen: (Boolean) -> Unit, onRetry: (String) -> Unit) {
    Surface(
        Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 12.dp),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceVariant,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(Modifier.padding(bottom = 13.dp)) {
            Column(
                Modifier.fillMaxWidth().clickable(role = Role.Button) { onOpen(!open) }
                    .semantics { if (open) collapse { onOpen(false); true } else expand { onOpen(true); true } }
                    .padding(start = 16.dp, end = 16.dp, top = 13.dp, bottom = 8.dp),
            ) {
                CardHeading(card, look, open)
                // Finished or searching, there is nothing under the first line; it folds away with what it said last.
                val told = remember { arrayOfNulls<FirstFetchCard>(1) }
                val tells = !card.done && card.head.tells
                if (tells) told[0] = card
                Unfold(tells && !open) { told[0]?.let { CardProgress(it, look) } }
            }
            Unfold(open) {
                val scrolls = if (atMost == null) Modifier else Modifier.heightIn(max = atMost).verticalScroll(rememberScrollState())
                Column(scrolls.padding(start = 16.dp, end = 16.dp, bottom = 5.dp)) {
                    card.accounts.forEachIndexed { index, fetch ->
                        key(fetch.accountId) {
                            if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            AccountProgress(fetch, look, onRetry)
                        }
                    }
                }
            }
            Text(
                stringResource(
                    when {
                        card.accounts.all { it.pop3 } -> R.string.fetch_window_pop3
                        card.done -> R.string.fetch_window_done
                        else -> R.string.fetch_window
                    },
                ),
                Modifier.padding(horizontal = 16.dp),
                color = LocalMailColors.current.textFaint,
                style = numbers,
            )
            News(card, look)
        }
    }
}

/** The first line: whose fetch it is and where it stands. */
@Composable
private fun CardHeading(card: FirstFetchCard, look: CardLook, open: Boolean) {
    val head = card.head
    val scheme = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        val name = look.names[head.accountId].orEmpty()
        when {
            card.done -> {
                Icon(painterResource(PrudiiIcons.AllDone), null, Modifier.size(20.dp), LocalMailColors.current.signal)
                // Numbers are never cut off.
                Text(mailsText(card.mails), Modifier.weight(1f), style = title)
            }
            open -> Text(stringResource(R.string.fetch_title), Modifier.weight(1f), style = title)
            head.phase == FetchPhase.FAILED -> {
                Icon(painterResource(PrudiiIcons.Warning), null, Modifier.size(20.dp), scheme.error)
                Text(stringResource(R.string.fetch_stopped_title, name), Modifier.weight(1f), style = title, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            else -> {
                AccountName(head.accountId, look, Modifier.weight(1f))
                head.stands()?.let { Text(it, color = scheme.onSurfaceVariant, style = numbers) }
            }
        }
        UnfoldCaret(open)
    }
}

/** Under the first line: the ticks and how many mails there are. */
@Composable
private fun CardProgress(card: FirstFetchCard, look: CardLook) {
    val head = card.head
    Column(Modifier.padding(top = 8.dp), Arrangement.spacedBy(8.dp)) {
        key(head.accountId) { Ticks(head, look) }
        val faint = MaterialTheme.colorScheme.onSurfaceVariant
        if (head.phase == FetchPhase.FAILED) {
            val again = stringResource(R.string.fetch_stopped_text)
            Text(if (look.online) again else "${stringResource(R.string.fetch_stopped_offline)} $again", color = faint, style = numbers)
        } else if (head.phase == FetchPhase.RUNNING) {
            // With large text, there is no room beside the number; then it stands below.
            FlowRow(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
                Text(mailsText(head.mails), Modifier.padding(end = 12.dp), faint, style = numbers)
                val beside = card.next?.let { stringResource(R.string.fetch_next, look.names[it].orEmpty()) } ?: head.folder?.let { it.role.word() ?: it.name }
                if (beside != null && !head.pop3) {
                    Text(beside, color = faint, maxLines = 1, overflow = TextOverflow.Ellipsis, style = numbers)
                }
            }
        }
    }
}

/** One account in the unfolded card. */
@Composable
private fun AccountProgress(fetch: FirstFetch, look: CardLook, onRetry: (String) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val failed = fetch.phase == FetchPhase.FAILED
    val done = fetch.phase == FetchPhase.DONE
    Column(Modifier.fillMaxWidth().padding(vertical = 13.dp), Arrangement.spacedBy(7.dp)) {
        Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, Arrangement.spacedBy(7.dp)) {
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                AccountName(fetch.accountId, look, Modifier.weight(1f))
                fetch.stands()?.let {
                    Text(
                        it,
                        color = if (failed) scheme.error else if (done) LocalMailColors.current.signal else scheme.onSurfaceVariant,
                        fontWeight = if (failed || done) FontWeight.SemiBold else null,
                        style = numbers,
                    )
                }
            }
            Ticks(fetch, look)
            val lines = fetch.lines(look.online)
            if (lines.isNotEmpty()) Text(lines.joinToString("\n"), color = scheme.onSurfaceVariant, style = numbers)
        }
        if (failed) DangerButton(stringResource(R.string.offline_retry), { onRetry(fetch.accountId) }, Modifier.width(IntrinsicSize.Max))
    }
}

@Composable
private fun FirstFetch.lines(online: Boolean): List<String> = when (phase) {
    FetchPhase.SEARCHING -> emptyList()
    FetchPhase.WAITING -> if (mails > 0) listOf(mailsText(mails)) else emptyList()
    FetchPhase.RUNNING -> listOfNotNull(mailsText(mails), folder?.takeUnless { pop3 }?.let { now ->
        val name = now.role.word() ?: now.name
        if (now.loaded == null || now.total == null) stringResource(R.string.fetch_now_in, name)
        else stringResource(R.string.fetch_now_in_part, name, number(now.loaded), number(now.total))
    })
    FetchPhase.FAILED -> listOfNotNull(
        if (online) null else stringResource(R.string.fetch_stopped_offline),
        if (mails > 0) stringResource(R.string.fetch_stopped_kept) else null,
    )
    FetchPhase.DONE -> listOf(mailsText(mails).let { if (folders > 1) stringResource(R.string.fetch_mails_folders, it, folders) else it })
}

/** "Folder 3 of 11", "waiting"; null if there is nothing to say. */
@Composable
private fun FirstFetch.stands(): String? = when (phase) {
    FetchPhase.SEARCHING -> if (pop3) null else stringResource(R.string.fetch_searching)
    FetchPhase.RUNNING -> if (folders > 0) stringResource(R.string.fetch_folder, minOf(foldersDone + 1, folders), folders) else null
    FetchPhase.WAITING -> stringResource(R.string.fetch_waiting)
    FetchPhase.FAILED -> stringResource(R.string.fetch_stopped)
    FetchPhase.DONE -> stringResource(R.string.fetch_done)
}

/** There is something to say under the first line. */
private val FirstFetch.tells: Boolean
    get() = phase == FetchPhase.RUNNING || phase == FetchPhase.FAILED || (phase == FetchPhase.WAITING && folders > 0)

@Composable
private fun Ticks(fetch: FirstFetch, look: CardLook) {
    if (fetch.folders == 0) return
    val now = fetch.folder
    val part = if (now?.loaded == null || now.total == null || now.total == 0) null else now.loaded.toFloat() / now.total
    val phase = when (fetch.phase) {
        FetchPhase.RUNNING -> TickPhase.RUNNING
        FetchPhase.FAILED -> TickPhase.FAILED
        else -> TickPhase.STILL
    }
    // A finished account may get another folder later; it stays finished.
    val done = if (fetch.phase == FetchPhase.DONE) fetch.folders else fetch.foldersDone
    FolderTicks(done, fetch.folders, part, phase, look.color(fetch.accountId))
}

@Composable
private fun AccountName(id: String, look: CardLook, modifier: Modifier) =
    Row(modifier, Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        Box(Modifier.size(8.dp).background(look.color(id), CircleShape))
        Text(look.names[id].orEmpty(), style = title, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }

/** Tells screen readers once that an account stopped or that all is done. The numbers alone never speak. */
@Composable
private fun News(card: FirstFetchCard, look: CardLook) {
    val text = when {
        card.done -> mailsText(card.mails)
        card.head.phase == FetchPhase.FAILED -> stringResource(R.string.fetch_stopped_title, look.names[card.head.accountId].orEmpty())
        else -> null
    }
    val about = if (card.done) "done" else if (text != null) "stopped ${card.head.accountId}" else null
    val said = remember(about) { text }
    Box(
        Modifier.size(1.dp).testTag(FETCH_NEWS).semantics {
            liveRegion = LiveRegionMode.Polite
            if (said != null) contentDescription = said
        },
    )
}

@Composable
private fun CardLook.color(id: String): Color = colors[id]?.let { Color(it) } ?: MaterialTheme.colorScheme.primary

/** A single line is as high as one of several, so the gaps in the card are even. */
private val FullLines = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None)

private val title: TextStyle
    @Composable get() = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum", lineHeightStyle = FullLines)

/** All digits are equally wide, so that a number that grows does not shake what is beside it. */
private val numbers: TextStyle
    @Composable get() = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum", lineHeightStyle = FullLines)

@Composable
private fun number(count: Int): String {
    val locale = LocalConfiguration.current.locales[0]
    return remember(locale) { NumberFormat.getIntegerInstance(locale) }.format(count)
}

@Composable
private fun mailsText(count: Int): String = pluralStringResource(R.plurals.fetch_mails, count, number(count))
