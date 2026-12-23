package com.prudii.mail.compose

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.prudii.mail.data.db.DraftFileEntity
import com.prudii.mail.data.db.FileState
import com.prudii.mail.ui.PrudiiIcons

internal fun sizeText(bytes: Long): String = when {
    bytes >= 1 shl 20 -> "%.1f MB".format(bytes / (1024.0 * 1024.0))
    bytes >= 1 shl 10 -> "${bytes shr 10} KB"
    else -> "$bytes B"
}

/** What the file adds to the mail: the original if that is chosen. */
internal fun sentBytes(file: DraftFileEntity): Long = if (file.useOriginal) file.originalBytes ?: file.bytes else file.bytes

@OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun FileRow(file: DraftFileEntity, model: ComposeViewModel) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).testTag("file-${file.id}")) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(painterResource(if (file.mime.startsWith("image/")) PrudiiIcons.Image else PrudiiIcons.Drafts), null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Text(file.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
                val note = when {
                    file.state == FileState.LOADING -> stringResource(R.string.compose_file_loading)
                    file.state == FileState.FAILED -> stringResource(R.string.compose_file_failed)
                    file.originalFile != null && !file.useOriginal ->
                        stringResource(R.string.compose_file_shrunk, sizeText(file.originalBytes ?: file.bytes), sizeText(file.bytes))
                    else -> sizeText(sentBytes(file))
                }
                Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (file.state == FileState.FAILED && file.source != null) {
                    TextButton({ model.retryDraftFile(file.id) }) { Text(stringResource(R.string.compose_retry)) }
                }
                if (looksLikeVideo(file.mime, file.name) && file.state == FileState.READY) {
                    Text(stringResource(R.string.compose_video_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (file.state == FileState.LOADING) CircularProgressIndicator(Modifier.size(20.dp).clearAndSetSemantics { }, strokeWidth = 2.dp)
            IconButton({ model.removeFile(file.id) }) {
                Icon(painterResource(PrudiiIcons.Close), stringResource(R.string.compose_remove_file, file.name))
            }
        }
        if (file.state == FileState.READY && (file.originalFile != null || file.locationRemoved)) {
            FlowRow(Modifier.padding(start = 36.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.Center) {
                if (file.originalFile != null) {
                    FilterChip(file.useOriginal, { model.useOriginal(file.id, !file.useOriginal) }, { Text(stringResource(R.string.compose_original)) })
                }
                if (file.locationRemoved) {
                    Text(
                        stringResource(R.string.compose_location_removed), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 12.dp),
                    )
                }
            }
        }
    }
}

/** A picked file that is loading, was too large or could not be read. */
@Composable
internal fun PendingRow(file: PendingFile, model: ComposeViewModel) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).testTag("pending-${file.key}"), verticalAlignment = Alignment.CenterVertically) {
        Icon(
            painterResource(if (file.state == PendingState.LOADING) PrudiiIcons.Drafts else PrudiiIcons.Warning), null,
            tint = if (file.state == PendingState.LOADING) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
        )
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(file.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
            val (text, color) = when (file.state) {
                PendingState.LOADING -> stringResource(R.string.compose_file_loading) to MaterialTheme.colorScheme.onSurfaceVariant
                PendingState.FAILED -> stringResource(R.string.compose_file_failed) to MaterialTheme.colorScheme.error
                PendingState.TOO_LARGE -> stringResource(R.string.compose_file_too_large) to MaterialTheme.colorScheme.error
            }
            Text(text, style = MaterialTheme.typography.bodySmall, color = color)
            if (file.state == PendingState.FAILED) {
                TextButton({ model.retryFile(file.key) }) { Text(stringResource(R.string.compose_retry)) }
            }
        }
        if (file.state == PendingState.LOADING) {
            CircularProgressIndicator(Modifier.size(20.dp).clearAndSetSemantics { }, strokeWidth = 2.dp)
        } else {
            IconButton({ model.dropPending(file.key) }) {
                Icon(painterResource(PrudiiIcons.Close), stringResource(R.string.compose_remove_file, file.name))
            }
        }
    }
}

@Composable
internal fun FilesTotal(files: List<DraftFileEntity>) {
    val total = files.filter { it.state == FileState.READY }.sumOf(::sentBytes)
    Text(
        stringResource(R.string.compose_files_total, sizeText(total)), style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
    )
}

private val VIDEO_ENDINGS = setOf("mp4", "m4v", "mov", "mkv", "webm", "avi", "3gp", "3g2", "mpg", "mpeg", "wmv", "flv", "ts", "ogv")

/** A video by its type, or by its ending when the type is only "octet-stream" or missing. */
internal fun looksLikeVideo(mime: String, name: String): Boolean =
    mime.startsWith("video/") ||
        ((mime.isBlank() || mime == "application/octet-stream") && name.substringAfterLast('.', "").lowercase() in VIDEO_ENDINGS)
