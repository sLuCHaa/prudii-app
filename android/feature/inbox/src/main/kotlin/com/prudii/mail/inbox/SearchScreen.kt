package com.prudii.mail.inbox

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.paging.LoadState
import androidx.paging.compose.collectAsLazyPagingItems
import com.prudii.mail.ui.LocalMailColors
import com.prudii.mail.ui.MailRowMotion
import com.prudii.mail.ui.PrudiiIcons
import java.time.LocalDate
import java.time.ZoneId

/** Marks the list of hits for tests. */
internal const val SEARCH_HITS = "search-hits"
internal const val SEARCH_FIELD = "search-field"

/** The search in place of the list. [openMail] is shown next to it, so the term stays while reading. */
@Composable
fun SearchScreen(
    viewModel: SearchViewModel,
    onOpen: (Long) -> Unit,
    modifier: Modifier = Modifier,
    openMail: Long? = null,
    zone: () -> ZoneId = ZoneId::systemDefault,
) {
    val input by viewModel.input.collectAsStateWithLifecycle()
    val settled by viewModel.settled.collectAsStateWithLifecycle()
    val recent by viewModel.recent.collectAsStateWithLifecycle()
    val unread by viewModel.unreadOnly.collectAsStateWithLifecycle()
    val files by viewModel.withFiles.collectAsStateWithLifecycle()
    val days by viewModel.lastDays.collectAsStateWithLifecycle()
    val filtered by viewModel.filtered.collectAsStateWithLifecycle()
    val hits = viewModel.results.collectAsLazyPagingItems()
    val context = LocalContext.current
    val clock = com.prudii.mail.ui.LocalAppearance.current.clock
    val time = remember(context, clock) { zone().let { MailTime(context, LocalDate.now(it), it, clock) } }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { if (input.isEmpty()) runCatching { focus.requestFocus() } }

    Surface(modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))) {
            Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(viewModel::close) { Icon(painterResource(PrudiiIcons.Back), stringResource(R.string.search_close)) }
                TextField(
                    input,
                    viewModel::type,
                    Modifier.weight(1f).focusRequester(focus).testTag(SEARCH_FIELD),
                    placeholder = { Text(stringResource(R.string.search_hint)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { viewModel.keep() }),
                    colors = TextFieldDefaults.colors(
                        focusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent,
                        unfocusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent,
                        focusedContainerColor = androidx.compose.ui.graphics.Color.Transparent,
                        unfocusedContainerColor = androidx.compose.ui.graphics.Color.Transparent,
                    ),
                )
                if (input.isNotEmpty()) IconButton(viewModel::clear) { Icon(painterResource(PrudiiIcons.Close), stringResource(R.string.search_clear)) }
            }
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), Arrangement.spacedBy(8.dp)) {
                FilterChip(unread, viewModel::toggleUnread, { Text(stringResource(R.string.filter_unread)) })
                FilterChip(files, viewModel::toggleFiles, { Text(stringResource(R.string.filter_attachments)) })
                FilterChip(days, viewModel::toggleRecent, { Text(stringResource(R.string.search_since)) })
            }
            Box(Modifier.weight(1f)) {
                when {
                    settled.isEmpty() && input.isBlank() -> RecentSearches(recent, viewModel)
                    settled.isEmpty() -> Unit
                    hits.itemCount == 0 && hits.loadState.refresh is LoadState.NotLoading ->
                        NoHits(filtered, viewModel::removeFilters)
                    else -> LazyColumn(Modifier.fillMaxSize().testTag(SEARCH_HITS)) {
                        items(hits.itemCount, key = { hits.peek(it)?.id ?: -1L - it }) { index ->
                            hits[index]?.let { row ->
                                MailRowMotion(row.id) {
                                    MailRowItem(
                                        row, time.moment(row.receivedAt), null,
                                        onClick = { viewModel.keep(); onOpen(row.id) }, onLongClick = null,
                                        open = row.id == openMail, chosen = null, actions = emptyList(),
                                    )
                                }
                            }
                        }
                    }
                }
            }
            Text(
                stringResource(R.string.search_device),
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                color = LocalMailColors.current.textFaint,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
private fun RecentSearches(recent: List<String>, model: SearchViewModel) {
    if (recent.isEmpty()) {
        Text(
            stringResource(R.string.search_empty_recent),
            Modifier.padding(16.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium,
        )
        return
    }
    Column {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.search_recent),
                Modifier.weight(1f).semantics { heading() },
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.labelLarge,
            )
            TextButton(model::forgetAll) { Text(stringResource(R.string.search_forget_all)) }
        }
        recent.forEach { query ->
            Row(Modifier.fillMaxWidth().clickable { model.use(query) }.padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(query, Modifier.weight(1f).padding(vertical = 12.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                IconButton({ model.forget(query) }) {
                    Icon(painterResource(PrudiiIcons.Close), stringResource(R.string.search_forget, query))
                }
            }
        }
    }
}

@Composable
private fun NoHits(filtered: Boolean, onRemoveFilters: () -> Unit) {
    Column(Modifier.fillMaxSize().padding(24.dp), Arrangement.Center, Alignment.CenterHorizontally) {
        Text(
            stringResource(if (filtered) R.string.search_none_filter else R.string.search_none),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyLarge,
        )
        if (filtered) TextButton(onRemoveFilters) { Text(stringResource(R.string.search_remove_filters)) }
    }
}
