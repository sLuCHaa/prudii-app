package com.prudii.mail.accounts

import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.prudii.mail.ui.NoteCard
import com.prudii.mail.ui.NoteKind
import com.prudii.mail.ui.PrudiiIcons
import com.prudii.mail.ui.RowCard
import com.prudii.mail.ui.SectionLabel
import com.prudii.mail.ui.SettingsPane

/** The longest signature, in characters. */
const val SIGNATURE_LIMIT = 2000

/** The longest name for sending. */
const val SENDER_NAME_LIMIT = 100

/** What an account writes under a mail and in From. Name and signature never appear in logs. */
data class SenderDraft(
    val name: String = "",
    val signature: String = "",
    val onNew: Boolean = true,
    val onReply: Boolean = true,
) {
    override fun toString() = "SenderDraft(redacted)"
}

/** The signature as plain text or HTML, the name for sending and the two switches; every change is saved at once. */
@Composable
internal fun SignaturePage(account: AccountUi, state: AccountsState, model: AccountsViewModel, modifier: Modifier, onBack: (() -> Unit)?) {
    SettingsPane(stringResource(R.string.signature_bar, account.title), onBack, stringResource(R.string.back), modifier) {
        val sender = state.sender ?: return@SettingsPane
        val html = state.signatureHtml
        RowCard {
            block {
                if (html == null) {
                    OutlinedTextField(
                        value = sender.signature,
                        onValueChange = model::setSignature,
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(stringResource(R.string.signature_title)) },
                        supportingText = { Text(stringResource(R.string.signature_count, sender.signature.length, SIGNATURE_LIMIT)) },
                        minLines = 4,
                    )
                } else {
                    HtmlPreview(html)
                }
                Hint(
                    stringResource(if (html == null) R.string.signature_placement else R.string.signature_placement_html),
                    Modifier.padding(top = 12.dp),
                )
            }
        }
        if (html != null && state.missingImages > 0) {
            Spacer(Modifier.height(12.dp))
            NoteCard(
                NoteKind.NEUTRAL, PrudiiIcons.Image, null,
                pluralStringResource(R.plurals.signature_images_missing, state.missingImages, state.missingImages),
            )
        }
        Spacer(Modifier.height(12.dp))
        HtmlRows(state, model)
        SectionLabel(stringResource(R.string.signature_section_insert))
        RowCard {
            switchRow(stringResource(R.string.signature_on_new), null, sender.onNew, onChange = model::setSignatureOnNew)
            switchRow(stringResource(R.string.signature_on_reply), null, sender.onReply, onChange = model::setSignatureOnReply)
        }
        SectionLabel(stringResource(R.string.signature_section_sender))
        RowCard {
            block {
                OutlinedTextField(
                    value = sender.name,
                    onValueChange = model::setSenderName,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.signature_name)) },
                    placeholder = { Text(account.address) },
                    singleLine = true,
                )
                Hint(stringResource(R.string.signature_name_hint), Modifier.padding(top = 8.dp))
            }
        }
    }
}

/** The signature as it will look, on white. No script, no network: only what is in the signature itself. */
@Composable
private fun HtmlPreview(html: String) {
    val page = remember(html) {
        "<html><head><meta name=\"viewport\" content=\"width=device-width, initial-scale=1\"></head>" +
            "<body style=\"margin:8px;color:#000;background:#fff\">$html</body></html>"
    }
    var view by remember { mutableStateOf<WebView?>(null) }
    DisposableEffect(Unit) { onDispose { view?.destroy() } }
    AndroidView(
        modifier = Modifier.fillMaxWidth().heightIn(min = 96.dp, max = 320.dp).testTag("signature_preview")
            .clip(RoundedCornerShape(10.dp)).background(Color.White)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(10.dp)),
        factory = { context ->
            WebView(context).apply {
                webViewClient = object : WebViewClient() {
                    // Links in the preview open nothing.
                    override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?) = true
                }
                settings.javaScriptEnabled = false
                settings.blockNetworkLoads = true
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                setBackgroundColor(android.graphics.Color.WHITE)
                isLongClickable = false
            }
        },
        update = { view = it; it.loadDataWithBaseURL(null, page, "text/html", "utf-8", null) },
    )
}

@Composable
private fun HtmlRows(state: AccountsState, model: AccountsViewModel) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                val bytes = withContext(Dispatchers.IO) { readLimited(context, uri) }
                model.importSignature(bytes)
            }
        }
    }
    var choosing by remember { mutableStateOf(false) }
    state.signatureProblem?.let { problem ->
        NoteCard(
            NoteKind.BAD, PrudiiIcons.Warning, null,
            stringResource(
                when (problem) {
                    SignatureProblem.EMPTY -> R.string.signature_file_empty
                    SignatureProblem.TOO_LARGE -> R.string.signature_file_too_large
                    SignatureProblem.UNREADABLE -> R.string.signature_file_unreadable
                },
            ),
        )
        Spacer(Modifier.height(12.dp))
    }
    RowCard {
        row(
            stringResource(R.string.signature_load_file), icon = PrudiiIcons.Upload, trailing = {},
            onClick = { picker.launch(arrayOf("text/html", "application/xhtml+xml", "text/plain")) },
        )
        row(
            stringResource(R.string.signature_paste_html), icon = PrudiiIcons.Copy, trailing = {},
            onClick = { model.importSignature(clipboardBytes(context)) },
        )
        if (state.signatureSources.isNotEmpty()) {
            row(stringResource(R.string.signature_take_from), icon = PrudiiIcons.Signature, trailing = {}, onClick = { choosing = true })
        }
        if (state.signatureHtml != null) {
            row(
                stringResource(R.string.signature_remove), icon = PrudiiIcons.Trash, titleColor = MaterialTheme.colorScheme.error,
                trailing = {}, onClick = model::removeSignatureHtml,
            )
        }
    }
    if (choosing) {
        AlertDialog(
            onDismissRequest = { choosing = false },
            title = { Text(stringResource(R.string.signature_take_from)) },
            text = {
                Column {
                    for (other in state.signatureSources) {
                        TextButton(onClick = { choosing = false; model.takeSignatureFrom(other.id) }) { Text(other.title) }
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { choosing = false }) { Text(stringResource(R.string.signature_cancel)) } },
        )
    }
}

private const val FILE_LIMIT = 1024 * 1024

/** At most one byte more than the limit, so that the import can tell "too large"; null if the file cannot be read. */
private fun readLimited(context: Context, uri: Uri): ByteArray? =
    try {
        context.contentResolver.openInputStream(uri)?.use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (out.size() <= FILE_LIMIT) {
                val n = input.read(buffer, 0, minOf(buffer.size, FILE_LIMIT + 1 - out.size()))
                if (n < 0) break
                out.write(buffer, 0, n)
            }
            out.toByteArray()
        }
    } catch (_: IOException) {
        null
    } catch (_: SecurityException) {
        null
    }

/** HTML from the clipboard if it has some, else its text; empty if there is nothing. */
private fun clipboardBytes(context: Context): ByteArray {
    val clip = (context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)?.primaryClip
    val item = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0) ?: return ByteArray(0)
    val text = item.htmlText ?: item.coerceToText(context)?.toString().orEmpty()
    return text.toByteArray(Charsets.UTF_8)
}
