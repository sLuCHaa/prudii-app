package com.prudii.mail.settings

import android.text.format.Formatter
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.prudii.mail.ui.LocalReducedMotion
import com.prudii.mail.ui.PrudiiIcons
import com.prudii.mail.ui.PrudiiMotion
import com.prudii.mail.ui.QuietButton
import com.prudii.mail.ui.RowCard
import com.prudii.mail.ui.SectionLabel
import com.prudii.mail.ui.SettingsPane

@Composable
fun StorageRoute(model: SettingsViewModel, onBack: (() -> Unit)?, modifier: Modifier = Modifier, onOpenImport: () -> Unit = {}, onOpenExport: () -> Unit = {}) {
    val use by model.storage.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { model.measureStorage() }
    StoragePage(use, onBack, model::clearAttachments, modifier, if (model.importAvailable) onOpenImport else null,
        if (model.exportAvailable) onOpenExport else null)
}

/**
 * What the app holds on the device: the sum, a bar of three parts, the parts and the one thing that can go (the loaded
 * attachments). The bar shrinks when they go. [onOpenImport] is null without a way to take accounts over from the PC.
 */
@Composable
internal fun StoragePage(
    use: StorageUse?,
    onBack: (() -> Unit)?,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
    onOpenImport: (() -> Unit)? = null,
    onOpenExport: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    fun size(bytes: Long) = Formatter.formatShortFileSize(context, bytes)
    val scheme = MaterialTheme.colorScheme
    val colors = listOf(scheme.primary, lerp(scheme.surface, scheme.primary, .55f), lerp(scheme.surface, scheme.primary, .28f))
    val parts = listOf(
        stringResource(R.string.storage_database) to use?.database,
        stringResource(R.string.storage_sources) to use?.sources,
        stringResource(R.string.storage_attachments) to use?.attachments,
    )
    SettingsPane(stringResource(R.string.page_storage), onBack, stringResource(R.string.settings_back), modifier) {
        RowCard {
            block {
                BigValue(
                    if (use == null) "…" else size(use.database + use.sources + use.attachments),
                    stringResource(if (use == null) R.string.storage_measuring else R.string.storage_on_device),
                )
                UseBar(parts.map { it.second }, colors, Modifier.padding(top = 14.dp, bottom = 6.dp))
                for ((index, part) in parts.withIndex()) {
                    Row(
                        Modifier.fillMaxWidth().padding(top = 8.dp).semantics(mergeDescendants = true) {},
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Spacer(Modifier.size(10.dp).background(colors[index], CircleShape))
                        Text(part.first, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                        Text(part.second?.let(::size) ?: "…", style = MaterialTheme.typography.titleMedium)
                    }
                }
                Spacer(Modifier.height(16.dp))
                QuietButton(stringResource(R.string.storage_clear), onClear, icon = PrudiiIcons.Trash, enabled = (use?.attachments ?: 0L) > 0L)
                Text(
                    stringResource(R.string.storage_clear_text), Modifier.padding(top = 12.dp), style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                )
            }
        }
        if (onOpenImport != null) {
            SectionLabel(stringResource(R.string.import_start))
            RowCard {
                row(
                    stringResource(R.string.import_title), stringResource(R.string.settings_import_text), PrudiiIcons.Computer,
                    onClick = onOpenImport,
                )
            }
        }
        if (onOpenExport != null) {
            SectionLabel(stringResource(R.string.export_section))
            RowCard {
                row(
                    stringResource(R.string.export_title), stringResource(R.string.settings_export_text), PrudiiIcons.Upload,
                    onClick = onOpenExport,
                )
            }
        }
    }
}

/** Three parts side by side; each takes its share of the sum with the spring of the page. All zero (or unknown): an empty bar. */
@Composable
private fun UseBar(sizes: List<Long?>, colors: List<Color>, modifier: Modifier = Modifier) {
    val reduced = LocalReducedMotion.current
    val sum = sizes.sumOf { it ?: 0L }
    val shares = sizes.map { part ->
        val share by animateFloatAsState(
            if (sum > 0L && part != null) part.toFloat() / sum else 0f,
            if (reduced) snap() else PrudiiMotion.room(.001f), label = "storage part",
        )
        share
    }
    val track = MaterialTheme.colorScheme.onSurface.copy(alpha = .08f)
    Canvas(modifier.fillMaxWidth().height(12.dp).clearAndSetSemantics {}) {
        val round = CornerRadius(size.height / 2)
        drawRoundRect(track, cornerRadius = round)
        val clip = Path().apply { addRoundRect(androidx.compose.ui.geometry.RoundRect(0f, 0f, size.width, size.height, round)) }
        val rtl = layoutDirection == LayoutDirection.Rtl
        clipPath(clip) {
            var at = 0f
            for ((index, share) in shares.withIndex()) {
                val width = share * size.width
                if (width > 0f) {
                    drawRect(colors[index], Offset(if (rtl) size.width - at - width else at, 0f), Size(width, size.height))
                }
                at += width
            }
        }
    }
}
