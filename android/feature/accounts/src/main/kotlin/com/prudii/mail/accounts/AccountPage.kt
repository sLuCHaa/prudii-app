package com.prudii.mail.accounts

import android.text.format.DateUtils
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.db.ACCOUNT_COLORS
import com.prudii.mail.mail.pop3.Pop3Keep
import com.prudii.mail.mail.pop3.Pop3Rule
import com.prudii.mail.ui.AccountCircle
import com.prudii.mail.ui.ColorChoice
import com.prudii.mail.ui.ColorCircles
import com.prudii.mail.ui.DangerButton
import com.prudii.mail.ui.MainButton
import com.prudii.mail.ui.NoteCard
import com.prudii.mail.ui.NoteKind
import com.prudii.mail.ui.PrudiiIcons
import com.prudii.mail.ui.QuietButton
import com.prudii.mail.ui.RowCard
import com.prudii.mail.ui.SectionLabel
import com.prudii.mail.ui.SettingsPane
import com.prudii.mail.ui.SyncIcon

/** Servers can be changed unless the sign-in runs over Google or Microsoft. */
internal fun AccountUi.hasServerSettings() = when (kind) {
    AccountKind.OUTLOOK -> false
    AccountKind.GMAIL -> appPassword
    else -> true
}

@Composable
internal fun AccountDetail(
    state: AccountsState,
    account: AccountUi?,
    model: AccountsViewModel,
    wide: Boolean,
    onBack: (() -> Unit)?,
    modifier: Modifier,
    onNotifications: () -> Unit = {},
) {
    // The account may be gone for one frame before the model has gone back to the list.
    if (account == null) return
    when (state.page) {
        AccountsPage.FETCH -> FetchSubPage(account, model, modifier, onBack)
        AccountsPage.POP3_RULE -> RulePage(account, state, model, modifier, onBack)
        AccountsPage.SIGN_AGAIN -> SignInAgainPage(account, state, model, modifier, onBack)
        AccountsPage.SERVERS -> ServerSettingsPage(account, state, model, modifier, onBack)
        AccountsPage.SIGNATURE -> SignaturePage(account, state, model, modifier, onBack)
        else -> AccountPage(account, state, model, wide, onBack, modifier, onNotifications)
    }
}

@Composable
private fun FetchSubPage(account: AccountUi, model: AccountsViewModel, modifier: Modifier, onBack: (() -> Unit)?) {
    SettingsPane(stringResource(R.string.fetch_bar, account.title), onBack, stringResource(R.string.back), modifier) {
        FetchCards(
            account.kind, account.mode, account.minutesNow, account.slower,
            wifiOnly = account.wifiOnly, onWifiOnly = model::setWifiOnly, onMode = model::setMode,
        )
    }
}

@Composable
private fun RulePage(account: AccountUi, state: AccountsState, model: AccountsViewModel, modifier: Modifier, onBack: (() -> Unit)?) {
    SettingsPane(
        stringResource(R.string.pop3_rule_title), onBack, stringResource(R.string.back), modifier,
        foot = {
            MainButton(
                stringResource(R.string.account_save), { model.saveRule() },
                enabled = ruleSavable(state.rule, state.daysText, account.pop3Rule),
            )
        },
    ) {
        Pop3RuleCards(
            rule = state.rule, onChange = model::setRule, saved = account.pop3Rule,
            daysText = state.daysText, onDaysText = model::setDays,
        )
    }
}

@Composable
private fun AccountPage(
    account: AccountUi,
    state: AccountsState,
    model: AccountsViewModel,
    wide: Boolean,
    onBack: (() -> Unit)?,
    modifier: Modifier,
    onNotifications: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    SettingsPane(account.title, onBack, stringResource(R.string.back), modifier) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            AccountCircle(account.title, account.color, 56.dp)
            Column(Modifier.weight(1f)) {
                Text(account.title, style = MaterialTheme.typography.titleMedium)
                Text(
                    "${account.address} · ${account.kind.label()}", style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.height(14.dp))
        if (account.needsLogin) {
            NoteCard(
                NoteKind.BAD, PrudiiIcons.Warning, null, stringResource(R.string.account_needs_login),
                action = { DangerButton(stringResource(R.string.sign_again_button), { model.openSignAgain() }, solid = true) },
            )
            Spacer(Modifier.height(12.dp))
        } else if (account.failing) {
            NoteCard(
                NoteKind.BAD, PrudiiIcons.Warning, null,
                stringResource(R.string.account_failing) + (account.failCause?.let { "\n" + stringResource(R.string.account_failing_code, it) } ?: ""),
                action = { DangerButton(stringResource(R.string.account_try_now), { model.fetchNow() }, enabled = !account.fetching, solid = true) },
            )
            Spacer(Modifier.height(12.dp))
        }
        if (wide) {
            // The fetch is the most common change: it stands open.
            SectionLabel(
                stringResource(R.string.account_fetch), first = true,
                trailing = {
                    TextButton({ model.fetchNow() }, Modifier.heightIn(min = 48.dp), enabled = !account.fetching) {
                        SyncIcon(account.fetching, null, Modifier.padding(end = 8.dp).size(18.dp), rest = LocalContentColor.current)
                        Text(stringResource(if (account.fetching) R.string.account_fetching else R.string.account_fetch_now))
                    }
                },
            )
            FetchCards(
                account.kind, account.mode, account.minutesNow, account.slower,
                wifiOnly = account.wifiOnly, onWifiOnly = model::setWifiOnly, onMode = model::setMode,
            )
        } else {
            RowCard {
                row(stringResource(R.string.account_fetch), paceText(account), PrudiiIcons.Timer) { model.openFetch() }
                row(
                    stringResource(R.string.account_fetch_now), if (account.fetching) stringResource(R.string.account_fetching) else lastRunText(account.lastRunAt),
                    PrudiiIcons.Refresh, turns = account.fetching,
                    enabled = !account.fetching, trailing = {},
                ) { model.fetchNow() }
            }
        }
        SectionLabel(stringResource(R.string.account_section_look))
        RowCard {
            block {
                OutlinedTextField(
                    value = state.name,
                    onValueChange = model::setName,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.field_display_name)) },
                    placeholder = { Text(account.address) },
                    singleLine = true,
                )
                Text(
                    stringResource(R.string.account_color), Modifier.padding(top = 16.dp, bottom = 6.dp),
                    style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant,
                )
                ColorCircles(
                    ACCOUNT_COLORS.mapIndexed { i, color ->
                        ColorChoice(Color(color), stringResource(R.string.color_n, i + 1, ACCOUNT_COLORS.size))
                    },
                    selected = ACCOUNT_COLORS.indexOf(account.color).takeIf { it >= 0 },
                    onSelect = { model.setColor(ACCOUNT_COLORS[it]) },
                )
                QuietButton(stringResource(R.string.color_automatic), { model.setColorAuto() }, Modifier.padding(top = 10.dp))
            }
        }
        SectionLabel(stringResource(R.string.account_section_mail))
        RowCard {
            val notifications = stringResource(R.string.account_notifications)
            when (account.notify) {
                NotifyUi.ON, NotifyUi.OFF ->
                    switchRow(notifications, null, account.notify == NotifyUi.ON, icon = PrudiiIcons.Notifications, onChange = model::setNotify)
                // The switch would change nothing: the row leads to the page where it can be put right.
                NotifyUi.ALL_OFF -> row(notifications, stringResource(R.string.account_notify_all_off), PrudiiIcons.Notifications, onClick = onNotifications)
                NotifyUi.BLOCKED -> row(notifications, stringResource(R.string.account_notify_blocked), PrudiiIcons.Notifications, onClick = onNotifications)
            }
            row(stringResource(R.string.signature_title), stringResource(R.string.signature_row_text), PrudiiIcons.Signature) { model.openSignature() }
        }
        val servers = account.hasServerSettings()
        if (account.kind == AccountKind.POP3 || servers) {
            SectionLabel(stringResource(R.string.account_section_server))
            RowCard {
                if (account.kind == AccountKind.POP3) {
                    row(stringResource(R.string.pop3_rule_title), ruleText(account.pop3Rule), PrudiiIcons.Storage) { model.openRule() }
                }
                if (servers) {
                    row(stringResource(R.string.account_servers), serversRowText(account), PrudiiIcons.Servers) { model.openServers() }
                }
            }
        }
        Spacer(Modifier.height(26.dp))
        DangerButton(stringResource(R.string.account_remove), { model.askRemove() }, icon = PrudiiIcons.Trash)
    }
}

@Composable
private fun lastRunText(at: Long?): String {
    if (at == null) return stringResource(R.string.account_fetch_never)
    val ago = DateUtils.getRelativeTimeSpanString(at, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS, DateUtils.FORMAT_ABBREV_RELATIVE)
    return stringResource(R.string.account_fetch_last, ago)
}

@Composable
private fun ruleText(rule: Pop3Rule): String = when (rule.keep) {
    Pop3Keep.KEEP -> stringResource(R.string.pop3_keep)
    Pop3Keep.AFTER_FETCH -> stringResource(R.string.pop3_after_fetch)
    Pop3Keep.AFTER_DAYS -> pluralStringResource(R.plurals.pop3_after_days, rule.days, rule.days)
}

@Composable
internal fun RemoveDialog(ask: RemoveAsk, model: AccountsViewModel) {
    AlertDialog(
        onDismissRequest = model::cancelRemove,
        title = { Text(stringResource(R.string.remove_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(ask.title, fontWeight = FontWeight.Bold)
                Text(stringResource(if (ask.kind == AccountKind.POP3) R.string.remove_text_pop3 else R.string.remove_text))
                if (ask.waiting > 0) {
                    Text(pluralStringResource(R.plurals.remove_waiting, ask.waiting, ask.waiting))
                }
                if (ask.unsent > 0) {
                    Text(pluralStringResource(R.plurals.remove_unsent, ask.unsent, ask.unsent))
                } else if (ask.unsent == RemoveAsk.UNKNOWN) {
                    Text(stringResource(R.string.remove_unsent_unknown))
                }
            }
        },
        confirmButton = {
            TextButton({ model.confirmRemove() }, Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.remove_confirm), color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = {
            TextButton({ model.cancelRemove() }, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.cancel)) }
        },
    )
}
