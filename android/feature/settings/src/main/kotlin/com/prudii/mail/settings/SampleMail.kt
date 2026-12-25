package com.prudii.mail.settings

import android.text.format.DateUtils
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.prudii.mail.ui.Avatar
import com.prudii.mail.ui.ClockMode
import com.prudii.mail.ui.Density
import java.util.Formatter
import java.util.Locale
import java.util.TimeZone

/** The address behind the made-up sender: it only picks the colours of the picture. */
private const val SAMPLE_ADDRESS = "anna@example.org"

/** The time of day the samples show: 18:30. */
private const val SAMPLE_HOURS = 18
private const val SAMPLE_MINUTES = 30

/**
 * 18:30 as the list would show it: [ClockMode.SYSTEM] follows the device, the others force 12 or 24 hours. Fixed to UTC, so
 * the sample does not shift with the zone of the device.
 */
internal fun sampleTime(context: android.content.Context, clock: ClockMode): String {
    val at = (SAMPLE_HOURS * 60L + SAMPLE_MINUTES) * DateUtils.MINUTE_IN_MILLIS
    val hours = when (clock) {
        ClockMode.SYSTEM -> 0
        ClockMode.H12 -> DateUtils.FORMAT_12HOUR
        ClockMode.H24 -> DateUtils.FORMAT_24HOUR
    }
    return DateUtils.formatDateRange(
        context, Formatter(Locale.getDefault()), at, at, DateUtils.FORMAT_SHOW_TIME or hours, TimeZone.getTimeZone("UTC").id,
    ).toString()
}

/**
 * A mail as the list shows it, with made-up sender, subject and text. It is only a picture: screen readers skip it, the page
 * says what it is for. [density] gives the height, [clock] the way the time is written. Pages that show the look of the list
 * can use it as well.
 */
@Composable
internal fun SampleMail(density: Density, clock: ClockMode, modifier: Modifier = Modifier, read: Boolean = false) {
    val scheme = MaterialTheme.colorScheme
    val name = stringResource(R.string.sample_name)
    val context = LocalContext.current
    val time = remember(clock, context) { sampleTime(context, clock) }
    val quiet = if (read) scheme.onSurfaceVariant else scheme.onSurface
    val weight = if (read) FontWeight.Normal else FontWeight.SemiBold
    Row(
        modifier.fillMaxWidth().heightIn(min = density.rowDp.dp).padding(start = 16.dp, end = 14.dp, top = 11.dp, bottom = 11.dp)
            .clearAndSetSemantics {},
        horizontalArrangement = Arrangement.spacedBy(13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Avatar(name, SAMPLE_ADDRESS, 44.dp)
        Column(Modifier.weight(1f)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    name, Modifier.weight(1f), color = quiet, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = weight),
                )
                Text(
                    time, maxLines = 1, style = MaterialTheme.typography.labelSmall, fontWeight = weight,
                    color = if (read) scheme.onSurfaceVariant else scheme.onPrimaryContainer,
                )
            }
            Text(
                stringResource(R.string.sample_subject), color = quiet, maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = weight),
            )
            Text(
                stringResource(R.string.sample_preview), color = scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}
