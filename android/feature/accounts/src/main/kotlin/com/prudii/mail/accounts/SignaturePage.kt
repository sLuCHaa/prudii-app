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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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

/** The signature as plain text, the name for sending and the two switches; every change is saved at once. */
@Composable
internal fun SignaturePage(account: AccountUi, state: AccountsState, model: AccountsViewModel, modifier: Modifier, onBack: () -> Unit) {
    SetupScaffold(
        title = stringResource(R.string.signature_bar, account.title), step = null, onBack = onBack, modifier = modifier,
    ) {
        val sender = state.sender ?: return@SetupScaffold
        Text(
            stringResource(if (state.signatureHtml == null) R.string.signature_placement else R.string.signature_placement_html), style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        val html = state.signatureHtml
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
            if (state.missingImages > 0) {
                Text(
                    pluralStringResource(R.plurals.signature_images_missing, state.missingImages, state.missingImages),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error,
                )
            }
        }
        HtmlButtons(state, model)
        SwitchRow(stringResource(R.string.signature_on_new), sender.onNew, model::setSignatureOnNew)
        SwitchRow(stringResource(R.string.signature_on_reply), sender.onReply, model::setSignatureOnReply)
        OutlinedTextField(
            value = sender.name,
            onValueChange = model::setSenderName,
            modifier = Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.signature_name)) },
            placeholder = { Text(account.address) },
            supportingText = { Text(stringResource(R.string.signature_name_hint)) },
            singleLine = true,
        )
    }
}

@Composable
private fun SwitchRow(text: String, on: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).toggleable(on, onValueChange = onChange, role = Role.Switch)
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) { Text(text, style = MaterialTheme.typography.titleMedium) }
        Switch(on, onCheckedChange = null)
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
            .background(Color.White),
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HtmlButtons(state: AccountsState, model: AccountsViewModel) {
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
    val problem = state.signatureProblem
    if (problem != null) {
        Text(
            stringResource(
                when (problem) {
                    SignatureProblem.EMPTY -> R.string.signature_file_empty
                    SignatureProblem.TOO_LARGE -> R.string.signature_file_too_large
                    SignatureProblem.UNREADABLE -> R.string.signature_file_unreadable
                },
            ),
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error,
        )
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        OutlinedButton(onClick = { picker.launch(arrayOf("text/html", "application/xhtml+xml", "text/plain")) }) {
            Text(stringResource(R.string.signature_load_file))
        }
        OutlinedButton(onClick = { model.importSignature(clipboardBytes(context)) }) {
            Text(stringResource(R.string.signature_paste_html))
        }
        if (state.signatureSources.isNotEmpty()) {
            OutlinedButton(onClick = { choosing = true }) { Text(stringResource(R.string.signature_take_from)) }
        }
        if (state.signatureHtml != null) {
            OutlinedButton(onClick = model::removeSignatureHtml) { Text(stringResource(R.string.signature_remove)) }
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
