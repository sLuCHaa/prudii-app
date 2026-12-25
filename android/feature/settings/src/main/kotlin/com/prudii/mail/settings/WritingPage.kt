package com.prudii.mail.settings

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.prudii.mail.ui.AccountCircle
import com.prudii.mail.ui.COMPOSE_SIZES
import com.prudii.mail.ui.ComposeFont
import com.prudii.mail.ui.LocalReducedMotion
import com.prudii.mail.ui.Option
import com.prudii.mail.ui.PrudiiIcons
import com.prudii.mail.ui.PrudiiMotion
import com.prudii.mail.ui.RowCard
import com.prudii.mail.ui.SectionLabel
import com.prudii.mail.ui.Segments
import com.prudii.mail.ui.SettingsPane
import com.prudii.mail.ui.UNDO_SECONDS
import com.prudii.mail.ui.PickRow
import com.prudii.mail.ui.family

@Composable
fun WritingRoute(model: SettingsViewModel, onBack: (() -> Unit)?, onOpenSignature: (String) -> Unit, modifier: Modifier = Modifier) {
    val prefs by model.preferences.collectAsStateWithLifecycle()
    val state by model.state.collectAsStateWithLifecycle()
    val signatures by model.signatures.collectAsStateWithLifecycle()
    // The user may come back from the page of a signature: read them again.
    LifecycleResumeEffect(model) {
        model.refreshSignatures()
        onPauseOrDispose {}
    }
    WritingPage(
        prefs, state?.accounts.orEmpty(), signatures, onBack, onOpenSignature,
        model::setUndoSendSeconds, model::setComposeFont, model::setComposeSizePt, modifier,
    )
}

/**
 * Font and size of what is written (with a sample), the time to take a mail back, and one line for each account with the
 * beginning of its signature; a line opens the page of that account's signature.
 */
@Composable
internal fun WritingPage(
    prefs: Preferences,
    accounts: List<SettingsAccount>,
    signatures: Map<String, SignatureHint>,
    onBack: (() -> Unit)?,
    onOpenSignature: (String) -> Unit,
    onUndoSeconds: (Int) -> Unit = {},
    onFont: (ComposeFont) -> Unit = {},
    onSize: (Int) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    SettingsPane(stringResource(R.string.page_writing), onBack, stringResource(R.string.settings_back), modifier) {
        RowCard {
            block { WritingSample(prefs.composeFont, prefs.composeSizePt) }
            PickRow(
                stringResource(R.string.writing_font),
                ComposeFont.entries.map { Option(it, it.label, font = it.family) },
                prefs.composeFont, onSelect = onFont,
            )
            block {
                Label(stringResource(R.string.writing_size), stringResource(R.string.writing_size_pt, prefs.composeSizePt))
                Segments(
                    COMPOSE_SIZES.map { it to stringResource(R.string.writing_size_pt, it) },
                    prefs.composeSizePt, stringResource(R.string.writing_size), onSize,
                )
            }
        }
        SectionLabel(stringResource(R.string.writing_after_send))
        RowCard {
            block {
                val seconds = prefs.undoSendSeconds
                Label(stringResource(R.string.writing_undo), if (seconds == 0) null else stringResource(R.string.writing_undo_seconds, seconds))
                Segments(
                    UNDO_SECONDS.map {
                        it to if (it == 0) stringResource(R.string.writing_undo_off) else stringResource(R.string.writing_undo_seconds, it)
                    },
                    seconds, stringResource(R.string.writing_undo), onUndoSeconds,
                )
                Hint(if (seconds == 0) stringResource(R.string.writing_undo_none) else stringResource(R.string.writing_undo_hint, seconds))
            }
        }
        SectionLabel(stringResource(R.string.writing_signatures))
        if (accounts.isEmpty()) {
            Hint(stringResource(R.string.signatures_empty))
        } else {
            RowCard {
                for (account in accounts) {
                    row(
                        account.title, signatureText(signatures[account.id] ?: SignatureHint.None),
                        leading = { AccountCircle(account.title, account.color, 40.dp) },
                    ) { onOpenSignature(account.id) }
                }
            }
            Hint(stringResource(R.string.writing_text))
        }
    }
}

@Composable
private fun signatureText(hint: SignatureHint): String = when (hint) {
    SignatureHint.None -> stringResource(R.string.sig_none)
    SignatureHint.Html -> stringResource(R.string.sig_html)
    is SignatureHint.Text -> hint.first
}

/** A line of a made-up mail in the font and size chosen; the size is a size, not a fade: with less motion it jumps. */
@Composable
private fun WritingSample(font: ComposeFont, sizePt: Int) {
    val size by animateFloatAsState(
        sizePt * SAMPLE_SCALE, if (LocalReducedMotion.current) snap() else PrudiiMotion.room(.01f), label = "writing size",
    )
    Column(Modifier.fillMaxWidth().clearAndSetSemantics {}) {
        Text(
            stringResource(R.string.sample_write), overflow = TextOverflow.Clip, fontFamily = font.family,
            style = MaterialTheme.typography.bodyLarge.copy(fontSize = size.sp, lineHeight = (size * LINE).sp),
        )
    }
}

/** A point of the mail is this many sp on the screen: 11 pt is as large as the text of a list, 16 sp. */
private const val SAMPLE_SCALE = 1.45f
private const val LINE = 1.45f
