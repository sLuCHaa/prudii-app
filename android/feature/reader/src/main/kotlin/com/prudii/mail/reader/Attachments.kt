package com.prudii.mail.reader

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.text.format.Formatter
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.prudii.mail.data.db.AttachmentInfo
import com.prudii.mail.mail.PartResult
import com.prudii.mail.ui.PrudiiIcons
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
private fun stateText(state: PartState?): String? = when (state) {
    is PartState.Done -> when (state.result) {
        PartResult.Offline -> stringResource(R.string.reader_att_offline)
        PartResult.Gone -> stringResource(R.string.reader_att_gone)
        PartResult.NoSpace -> stringResource(R.string.reader_att_space)
        PartResult.NeedsLogin -> stringResource(R.string.reader_att_login)
        PartResult.Failed -> stringResource(R.string.reader_att_failed)
        else -> null
    }
    PartState.NoApp -> stringResource(R.string.reader_att_noapp)
    PartState.Blocked -> stringResource(R.string.reader_att_installer)
    else -> null
}

/** One attachment: name, size, progress and a menu. A tap opens it (a picture opens in the viewer). */
@Composable
internal fun AttachmentRow(
    part: AttachmentInfo,
    state: PartState?,
    onAction: (PartAction) -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var menu by remember { mutableStateOf(false) }
    val size = Formatter.formatShortFileSize(context, part.bytes)
    val label = part.name
    Column(modifier.fillMaxWidth().heightIn(min = 56.dp)) {
        Row(
            Modifier.fillMaxWidth().clickable { onAction(if (isPicture(part)) PartAction.VIEW else PartAction.OPEN) }.padding(horizontal = 4.dp)
                .semantics(mergeDescendants = true) {},
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(painterResource(PrudiiIcons.Attachment), null, Modifier.padding(horizontal = 8.dp))
            Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                Text(label, style = MaterialTheme.typography.bodyLarge, maxLines = 2)
                Text(
                    if (state is PartState.Loading) stringResource(R.string.reader_att_progress, Formatter.formatShortFileSize(context, state.bytes), size) else size,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            if (state is PartState.Loading) {
                val cancelText = stringResource(R.string.reader_att_cancel, label)
                IconButton(onCancel, Modifier.semantics { contentDescription = cancelText }.testTag("cancel")) { Icon(painterResource(PrudiiIcons.Close), null) }
            } else {
                Box {
                    val menuText = stringResource(R.string.reader_att_menu, label)
                    IconButton({ menu = true }, Modifier.semantics { contentDescription = menuText }.testTag("attMenu")) { Icon(painterResource(PrudiiIcons.More), null) }
                    DropdownMenu(menu, { menu = false }) {
                        DropdownMenuItem(
                            { Text(stringResource(R.string.reader_att_open)) },
                            { menu = false; onAction(if (isPicture(part)) PartAction.VIEW else PartAction.OPEN) },
                        )
                        DropdownMenuItem({ Text(stringResource(R.string.reader_att_share)) }, { menu = false; onAction(PartAction.SHARE) })
                        DropdownMenuItem({ Text(stringResource(R.string.reader_att_save)) }, { menu = false; onAction(PartAction.SAVE) })
                    }
                }
            }
        }
        if (state is PartState.Loading) {
            val total = part.bytes.coerceAtLeast(1)
            LinearProgressIndicator(progress = { (state.bytes.toFloat() / total).coerceIn(0f, 1f) }, Modifier.fillMaxWidth().padding(horizontal = 12.dp))
        }
        stateText(state)?.let { Text(it, Modifier.padding(horizontal = 12.dp, vertical = 4.dp).testTag("attState"), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
    }
}

/** Largest side kept in memory: a 12000 × 9000 picture is read in a smaller size. */
private const val MAX_SIDE = 2048

internal fun sampleSize(width: Int, height: Int, max: Int = MAX_SIDE): Int {
    var sample = 1
    while (width / (sample * 2) >= max || height / (sample * 2) >= max) sample *= 2
    return sample
}

internal fun decode(file: File): Bitmap? = try {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, bounds)
    if (bounds.outWidth <= 0) null
    else BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight) })
} catch (_: Throwable) {
    null
}

/** Pictures of the mail, full screen, swiped one by one. Two fingers enlarge. */
@Composable
internal fun ImageViewer(files: List<Pair<File, String>>, start: Int, onClose: () -> Unit, modifier: Modifier = Modifier) {
    val pager = rememberPagerState(start.coerceIn(0, (files.size - 1).coerceAtLeast(0))) { files.size }
    val close = stringResource(R.string.reader_image_close)
    Box(modifier.fillMaxSize().testTag("viewer")) {
        HorizontalPager(pager, Modifier.fillMaxSize()) { page ->
            val (file, name) = files[page]
            val bitmap by produceState<Bitmap?>(null, file) { value = withContext(Dispatchers.IO) { decode(file) } }
            var scale by remember { mutableStateOf(1f) }
            val shown = bitmap
            if (shown == null) Text(stringResource(R.string.reader_image_failed), Modifier.align(Alignment.Center).padding(24.dp))
            else Image(
                shown.asImageBitmap(), name,
                Modifier.fillMaxSize().clipToBounds()
                    .pointerInput(Unit) { detectTransformGestures { _, _, zoom, _ -> scale = (scale * zoom).coerceIn(1f, 5f) } }
                    .graphicsLayer { scaleX = scale; scaleY = scale },
            )
        }
        IconButton(onClose, Modifier.align(Alignment.TopStart).padding(8.dp).semantics { contentDescription = close }.testTag("viewerClose")) {
            Icon(painterResource(PrudiiIcons.Close), null)
        }
        if (files.size > 1) {
            val label = stringResource(R.string.reader_image_page, pager.currentPage + 1, files.size)
            Text(label, Modifier.align(Alignment.BottomCenter).padding(16.dp), style = MaterialTheme.typography.labelLarge)
        }
    }
    LaunchedEffect(Unit) {}
}
