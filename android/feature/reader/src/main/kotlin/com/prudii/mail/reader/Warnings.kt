package com.prudii.mail.reader

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.prudii.mail.rules.BlockedTracker
import com.prudii.mail.rules.LinkWarning
import com.prudii.mail.rules.ScamLevel
import com.prudii.mail.rules.ScamReason
import com.prudii.mail.ui.PrudiiIcons

/** Resource of the sentence for a reason; null for a code this version does not know. */
internal fun reasonRes(code: String): Int? = when (code) {
    "auth_fail" -> R.string.scam_reason_auth_fail
    "link_mismatch" -> R.string.scam_reason_link_mismatch
    "lookalike_domain" -> R.string.scam_reason_lookalike_domain
    "name_brand_mismatch" -> R.string.scam_reason_name_brand_mismatch
    "name_has_other_address" -> R.string.scam_reason_name_has_other_address
    "new_address_on_known_domain" -> R.string.scam_reason_new_address_on_known_domain
    "punycode_domain" -> R.string.scam_reason_punycode_domain
    "reply_to_differs" -> R.string.scam_reason_reply_to_differs
    else -> null
}

/** Fills the `{{name}}` places of a template. A missing value leaves nothing odd behind. */
internal fun fill(template: String, params: Map<String, String>): String =
    Regex("\\{\\{(\\w+)}}").replace(template) { params[it.groupValues[1]].orEmpty() }

/** A reason in words; one this version does not know gives a general sentence, never nothing. */
@Composable
internal fun reasonText(reason: ScamReason): String {
    val res = reasonRes(reason.code) ?: return stringResource(R.string.scam_caution_title)
    return fill(stringResource(res), reason.params)
}

@Composable
internal fun ScamBanner(
    level: ScamLevel,
    reasons: List<ScamReason>,
    onAllow: () -> Unit,
    onSpam: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (level == ScamLevel.NONE) return
    val warning = level == ScamLevel.WARNING
    val colors = MaterialTheme.colorScheme
    Card(
        modifier.fillMaxWidth().testTag("scam"),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(
            containerColor = if (warning) colors.errorContainer else colors.tertiaryContainer,
            contentColor = if (warning) colors.onErrorContainer else colors.onTertiaryContainer,
        ),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(painterResource(PrudiiIcons.Warning), null)
                Text(
                    stringResource(if (warning) R.string.scam_warning_title else R.string.scam_caution_title),
                    Modifier.semantics { heading() },
                    style = MaterialTheme.typography.titleMedium,
                )
            }
            for (reason in reasons) Text("• " + reasonText(reason), style = MaterialTheme.typography.bodyMedium)
            // With large letters the two do not fit side by side.
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onAllow, Modifier.testTag("scamAllow")) { Text(stringResource(R.string.scam_allow)) }
                Button(onSpam, Modifier.testTag("scamSpam")) { Text(stringResource(R.string.scam_move_to_spam)) }
            }
        }
    }
}

/** The quiet line: how many trackers stayed out, and how many pictures wait. Nothing if there is nothing to say. */
@Composable
internal fun TrackerLine(
    trackers: List<BlockedTracker>,
    heldBack: Int,
    canLoad: Boolean,
    onLoad: () -> Unit,
    onDetails: () -> Unit,
    modifier: Modifier = Modifier,
    failed: Int = 0,
    onRetry: () -> Unit = {},
    missing: Int = 0,
    heldTracked: Int = 0,
    onShowTracked: () -> Unit = {},
    onRefetch: () -> Unit = {},
) {
    if (trackers.isEmpty() && heldBack == 0 && failed == 0 && missing == 0 && heldTracked == 0) return
    Column(modifier.fillMaxWidth().testTag("trackerLine")) {
        if (failed > 0) {
            Text(stringResource(R.string.reader_images_failed, failed), Modifier.testTag("imagesFailed"), style = MaterialTheme.typography.bodyMedium)
            TextButton(onRetry, Modifier.testTag("retryImages")) { Text(stringResource(R.string.reader_retry_images)) }
        }
        if (missing > 0) {
            Text(stringResource(R.string.reader_images_missing, missing), Modifier.testTag("imagesMissing"), style = MaterialTheme.typography.bodyMedium)
            TextButton(onRefetch, Modifier.testTag("refetchImages")) { Text(stringResource(R.string.reader_retry_images)) }
        }
        if (trackers.isNotEmpty()) {
            TextButton(onDetails, Modifier.testTag("trackers")) {
                Icon(painterResource(PrudiiIcons.AllDone), null, tint = MaterialTheme.colorScheme.tertiary)
                Text("  " + stringResource(R.string.reader_trackers, trackers.size))
            }
        }
        if (heldTracked > 0) {
            Text(stringResource(R.string.reader_tracked_held), style = MaterialTheme.typography.bodyMedium)
            TextButton(onShowTracked, Modifier.testTag("showTracked")) { Text(stringResource(R.string.reader_show_tracked)) }
        }
        if (heldBack > 0) {
            Text(stringResource(R.string.reader_images_held, heldBack), style = MaterialTheme.typography.bodyMedium)
            if (canLoad) TextButton(onLoad, Modifier.testTag("loadImages")) { Text(stringResource(R.string.reader_load_images)) }
        }
    }
}

/** The company and where the picture came from; without a known company the address alone, like the desktop list. */
internal fun trackerLine(tracker: BlockedTracker, unknownCompany: String): String = when {
    tracker.domain.isEmpty() -> tracker.company ?: unknownCompany
    tracker.company == null -> tracker.domain
    else -> "${tracker.company} (${tracker.domain})"
}

@Composable
internal fun TrackerSheet(trackers: List<BlockedTracker>, canLoad: Boolean, onLoad: () -> Unit, onClose: () -> Unit) {
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(stringResource(R.string.reader_trackers_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                val unknown = stringResource(R.string.reader_unknown_company)
                for (line in trackers.map { trackerLine(it, unknown) }.distinct()) Text("• $line", Modifier.padding(vertical = 2.dp))
            }
        },
        confirmButton = {
            if (canLoad) TextButton(onClick = { onLoad(); onClose() }) { Text(stringResource(R.string.reader_load_images)) }
            else TextButton(onClose) { Text(stringResource(R.string.reader_close)) }
        },
        dismissButton = if (canLoad) ({ TextButton(onClose) { Text(stringResource(R.string.reader_close)) } }) else null,
    )
}

@Composable
private fun warningText(w: LinkWarning): String = stringResource(
    when (w) {
        LinkWarning.IP_ADDRESS -> R.string.reader_link_ip
        LinkWarning.PUNYCODE -> R.string.reader_link_punycode
        LinkWarning.TYPOSQUATTING -> R.string.reader_link_typo
        LinkWarning.OTHER_TEXT -> R.string.reader_link_text
        else -> R.string.reader_link_other
    },
)

/** The real destination in large type; cancelling is the big button, opening anyway the small one. */
@Composable
internal fun LinkSheet(ask: LinkAsk, onCancel: () -> Unit, onOpen: () -> Unit) {
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(stringResource(R.string.reader_link_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(ask.host, Modifier.testTag("linkHost"), style = MaterialTheme.typography.headlineSmall)
                for (w in ask.warnings.distinct().filter { it != LinkWarning.URL_SHORTENER && it != LinkWarning.NOT_ENCRYPTED }) {
                    Text("• " + warningText(w), style = MaterialTheme.typography.bodyMedium)
                }
            }
        },
        confirmButton = { Button(onCancel, Modifier.testTag("linkCancel")) { Text(stringResource(R.string.reader_link_cancel)) } },
        dismissButton = { TextButton(onOpen, Modifier.testTag("linkOpen")) { Text(stringResource(R.string.reader_link_open), style = MaterialTheme.typography.bodySmall) } },
    )
}
